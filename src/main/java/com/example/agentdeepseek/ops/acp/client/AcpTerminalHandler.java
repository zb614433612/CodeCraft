package com.example.agentdeepseek.ops.acp.client;

import lombok.extern.slf4j.Slf4j;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 方向 B 的终端类反向请求处理者（T16，Q-5 已裁定：首版开放）。
 *
 * <p><b>每次人工确认</b>（弹窗展示完整命令行 + 工作目录），不提供「本次任务内始终允许」。
 * 子进程**永不经 shell**（{@code ProcessBuilder(List)}），登记在本对象里并随任务终态 / 应用退出回收。</p>
 */
@Slf4j
public final class AcpTerminalHandler {

    /** 单个终端输出缓存上限（字符） */
    private static final int OUTPUT_CAP = 64 * 1024;

    private static final class Terminal {
        final Process process;
        final StringBuilder output = new StringBuilder();

        Terminal(Process process) {
            this.process = process;
        }
    }

    private final Map<String, Terminal> terminals = new ConcurrentHashMap<>();

    /** terminal/create：返回新终端 id */
    public String create(String workDir, List<String> command) throws IOException {
        if (command == null || command.isEmpty() || command.get(0) == null || command.get(0).isBlank()) {
            throw new IOException("terminal/create 缺少 command");
        }
        ProcessBuilder pb = new ProcessBuilder(command);   // 永不经 shell
        pb.directory(new java.io.File(workDir));
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String id = "term-" + UUID.randomUUID().toString().substring(0, 8);
        Terminal term = new Terminal(p);
        terminals.put(id, term);
        Thread t = new Thread(() -> drain(term), "acp-terminal-" + id);
        t.setDaemon(true);
        t.start();
        return id;
    }

    private void drain(Terminal term) {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(term.process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                synchronized (term.output) {
                    if (term.output.length() < OUTPUT_CAP) {
                        term.output.append(line).append('\n');
                    }
                }
            }
        } catch (Exception ignored) {
            // 进程结束：流关闭属正常
        }
    }

    /** terminal/output：当前已收集的输出 */
    public String output(String terminalId) {
        Terminal t = terminals.get(terminalId);
        if (t == null) {
            return "";
        }
        synchronized (t.output) {
            return t.output.toString();
        }
    }

    /** terminal/wait_for_exit：等退出（最多 timeoutSec 秒） */
    public Integer waitForExit(String terminalId, int timeoutSec) {
        Terminal t = terminals.get(terminalId);
        if (t == null) {
            return null;
        }
        try {
            if (t.process.waitFor(Math.max(1, timeoutSec), TimeUnit.SECONDS)) {
                return t.process.exitValue();
            }
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** terminal/kill：强杀（含子进程树） */
    public void kill(String terminalId) {
        Terminal t = terminals.get(terminalId);
        if (t == null) {
            return;
        }
        t.process.descendants().forEach(ProcessHandle::destroyForcibly);
        t.process.destroyForcibly();
    }

    /** terminal/release：回收并移除登记 */
    public void release(String terminalId) {
        kill(terminalId);
        terminals.remove(terminalId);
    }

    /** 任务终态 / 断连 / 应用退出：回收全部终端（AC6「不残留进程」） */
    public void releaseAll() {
        for (String id : terminals.keySet()) {
            try {
                release(id);
            } catch (Exception e) {
                log.warn("[ACP] 回收终端失败: id={}, err={}", id, e.getMessage());
            }
        }
    }

    public int size() {
        return terminals.size();
    }
}
