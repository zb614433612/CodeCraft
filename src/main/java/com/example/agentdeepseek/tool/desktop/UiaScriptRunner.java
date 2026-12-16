package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 常驻 PowerShell 执行器（UIA 脚本复用同一个进程）。
 *
 * <p><b>为什么不再每次现起 powershell.exe</b>：实测这台机器上「起进程 + 加载
 * UIAutomation 程序集 + 跑脚本」整轮约 2.1 秒，其中真正的 UIA 枚举只占约 0.8 秒 ——
 * 每次调用都要重付一遍那 1.3 秒的固定开销，而一个任务里截图 + 语义操作往往要调十几次。
 * 常驻进程实测：首次 1.7 秒（含预热），之后每次 0.85 秒。</p>
 *
 * <p><b>协议</b>（行式、stdin/stdout 传 base64，彻底绕开 Windows 控制台代码页）：</p>
 * <pre>
 *   →  base64(utf8({"op":"dump","script":"<ps1 绝对路径>","params":{"Region":"0,0,w,h","OutFile":"..."}}))
 *   ←  "OK dump" / "ERR <消息>"
 * </pre>
 *
 * <p><b>生命周期</b>：懒启动（首次调用才起进程）、JVM 退出时销毁、启动后若失败会自动重启
 * （命令超时被杀 / 管道断开 → 下一次调用重建连接）。{@link #execute} 串行化，
 * 因为同一台桌面不能并发做两件 UIA 操作。</p>
 *
 * <p><b>为什么做成 Spring 单例并把同一实例给检测器和操作器</b>：两者都是同一个桌面上的
 * UIA 操作，串行执行本就不会互相干扰；分开各自一个进程反而多一份 1.3 秒的启动开销。</p>
 */
@Slf4j
@Component
final class UiaScriptRunner {

    /** worker 脚本的 classpath 路径 */
    private static final String WORKER_RESOURCE = "/tool/desktop/uia-worker.ps1";

    /** worker 预热完成后打印的标记（确认程序集已加载） */
    private static final String READY_MARKER = "DSH_UIA_WORKER_READY";

    /** 预热超时（毫秒）：实测约 0.4 秒，给足余量 */
    private static final long WARMUP_TIMEOUT_MS = 20_000L;

    /** 单次命令超时兜底（毫秒；调用方会传入更紧的超时） */
    private static final long DEFAULT_TIMEOUT_MS = 15_000L;

    private final ObjectMapper objectMapper;

    /** 同一时刻只允许一个脚本在跑（UIA 是桌面级单例） */
    private final ReentrantLock lock = new ReentrantLock();

    private Process process;
    private BufferedWriter toWorker;
    private BufferedReader fromWorker;

    UiaScriptRunner(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @jakarta.annotation.PreDestroy
    void onShutdown() {
        shutdown();
    }

    /**
     * 在常驻 worker 里执行一次内嵌脚本。
     *
     * @param op        操作名（仅用于响应行回显，便于排查）
     * @param resourcePath 脚本文本类路径（如 {@code /tool/desktop/uia-dump.ps1}）
     * @param tempPrefix  释放脚本用的临时文件前缀
     * @param params      命名参数（键为脚本的 param 名，值为字符串）
     * @param timeoutMs   本次调用的超时（毫秒）；超时会杀掉 worker 并返回失败
     * @return 是否成功（false 时 {@link Result#error()} 给出原因）
     */
    Result execute(String op, String resourcePath, String tempPrefix,
                   Map<String, String> params, long timeoutMs) {
        lock.lock();
        try {
            if (!ensureStarted()) {
                return Result.failure("常驻脚本进程未就绪");
            }
            String script = EmbeddedScript.ensureExtracted(resourcePath, tempPrefix).toString();
            String request = buildRequest(op, script, params);
            long deadline = System.currentTimeMillis() + Math.max(timeoutMs, 1_000L);
            try {
                toWorker.write(request);
                toWorker.newLine();
                toWorker.flush();
            } catch (IOException e) {
                kill();
                return Result.failure("向脚本进程写入请求失败: " + e.getMessage());
            }
            String response = readLineWithDeadline(deadline);
            if (response == null) {
                // 超时或管道断开：进程状态已不可信，杀掉等下次重建
                kill();
                return Result.failure("脚本执行超时（" + timeoutMs + "ms）");
            }
            if (response.startsWith("OK")) {
                return Result.success();
            }
            if (response.startsWith("ERR")) {
                return Result.failure(response.length() > 4 ? response.substring(4).trim() : "脚本执行失败");
            }
            // 未知响应（例如脚本自己往 stdout 写了东西被当成响应行）：按失败处理但不杀进程
            log.debug("脚本进程返回了非协议响应: {}", response);
            return Result.failure("脚本进程响应异常: " + response);
        } catch (Exception e) {
            kill();
            log.debug("常驻脚本进程执行异常: {}", e.getMessage());
            return Result.failure(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    /** 请求体：base64(utf8(json))；用 JSON 而不是分隔符串，避免路径里的逗号/空格干扰 */
    private String buildRequest(String op, String scriptPath, Map<String, String> params) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("op", op == null ? "" : op);
            payload.put("script", scriptPath);
            payload.put("params", params == null ? Map.of() : params);
            byte[] json = objectMapper.writeValueAsBytes(payload);
            return Base64.getEncoder().encodeToString(json);
        } catch (Exception e) {
            throw new IllegalStateException("构造脚本请求失败: " + e.getMessage(), e);
        }
    }

    /** 确保 worker 进程存活（懒启动 + 启动预热） */
    private boolean ensureStarted() {
        if (process != null && process.isAlive()) {
            return true;
        }
        kill();
        try {
            Path worker = EmbeddedScript.ensureExtracted(WORKER_RESOURCE, "codecraft-uia-worker-");
            List<String> command = List.of(
                    "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", worker.toString());
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(false);
            process = pb.start();
            startStderrDrainer(process);
            toWorker = new BufferedWriter(
                    new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            fromWorker = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            String ready = readLineWithDeadline(System.currentTimeMillis() + WARMUP_TIMEOUT_MS);
            if (!READY_MARKER.equals(ready)) {
                log.debug("脚本常驻进程预热失败，返回: {}", ready);
                kill();
                return false;
            }
            log.info("UIA 脚本常驻进程已就绪: pid={}", process.pid());
            return true;
        } catch (Exception e) {
            log.debug("启动 UIA 脚本常驻进程失败: {}", e.getMessage());
            kill();
            return false;
        }
    }

    /**
     * 持续消费子进程的 stderr（守护线程，只记 debug 日志）。
     *
     * <p><b>为什么必须有</b>：worker 的 stdout 是协议通道，stderr 是另一根独立管道 —— 没人读它时，
     * PowerShell 一写到管道缓冲上限（约 4~8KB）就会阻塞在写 stderr 上，连 stdout 的响应也一起卡住，
     * 直到调用超时被杀（表现为「偶尔整轮操作全超时」）。单独起一条守护线程把 stderr 读空，
     * 既不会挤占协议通道，也不会让错误输出攒在管道里。</p>
     */
    private void startStderrDrainer(Process worker) {
        Thread drainer = new Thread(() -> {
            try (BufferedReader err = new BufferedReader(
                    new InputStreamReader(worker.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = err.readLine()) != null) {
                    if (!line.isBlank()) {
                        log.debug("UIA 脚本进程 stderr: {}", line);
                    }
                }
            } catch (IOException ignored) {
                // 进程退出 / 被 kill 时读流会抛异常，属正常路径
            }
        }, "uia-script-stderr");
        drainer.setDaemon(true);
        drainer.start();
    }

    /**
     * 带截止时间的读一行（读超时由调用方控制）。
     *
     * <p>用的是「看门狗 + 关闭管道」而不是 {@code BufferedReader.ready()} 轮询：
     * 阻塞读被 close 打断后会立刻返回 null，比轮询可靠且不空转 CPU。</p>
     */
    private String readLineWithDeadline(long deadlineEpochMs) throws IOException, InterruptedException {
        long waitMs = Math.max(0, deadlineEpochMs - System.currentTimeMillis());
        // 用一个极小的守护线程做超时兜底：到点就关掉管道，把阻塞读唤醒
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(waitMs);
            } catch (InterruptedException ignored) {
                return;
            }
            Process current = process;
            if (current != null && current.isAlive()) {
                current.destroyForcibly();
            }
        }, "uia-script-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        try {
            return fromWorker.readLine();
        } finally {
            watchdog.interrupt();
        }
    }

    /** 关掉 worker 并清空句柄（下次调用会重建） */
    void kill() {
        try {
            if (process != null) {
                process.destroyForcibly();
            }
        } catch (Exception ignored) {
            // 已经退出就算了
        }
        process = null;
        toWorker = null;
        fromWorker = null;
    }

    /** 优雅关闭（JVM 退出钩子调用） */
    void shutdown() {
        lock.lock();
        try {
            if (toWorker != null && process != null && process.isAlive()) {
                try {
                    toWorker.write("quit");
                    toWorker.newLine();
                    toWorker.flush();
                    process.waitFor(1, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 超时/写失败就直接强杀
                }
            }
            kill();
        } finally {
            lock.unlock();
        }
    }

    /** 执行结果 */
    record Result(boolean ok, String error) {
        static Result success() {
            return new Result(true, "");
        }

        static Result failure(String error) {
            return new Result(false, error == null ? "" : error);
        }
    }
}
