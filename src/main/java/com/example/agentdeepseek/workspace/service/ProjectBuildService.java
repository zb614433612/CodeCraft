package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.scheduler.RunningProcessManager;
import com.example.agentdeepseek.service.ShellDiscoveryService;
import com.example.agentdeepseek.util.CommandUtils;
import com.example.agentdeepseek.util.ProjectRootContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 项目编译/运行服务
 * 支持 Maven、npm、Gradle 项目的编译和运行
 */
@Slf4j
@Service
public class ProjectBuildService {

    private final RunningProcessManager processManager;
    private final ShellDiscoveryService shellService;

    public ProjectBuildService(RunningProcessManager processManager, ShellDiscoveryService shellService) {
        this.processManager = processManager;
        this.shellService = shellService;
    }

    /**
     * 一键编译的超时上限（10 分钟）。
     *
     * <p>构建可能很久（首次下载依赖 / 前端打包），但不能无限等：命令挂住时接口会一直
     * 占着线程与前端请求，用户只能重启。超时后终止整棵进程树并返回失败。</p>
     */
    private static final long BUILD_TIMEOUT_MS = 10 * 60 * 1000L;

    /**
     * 编译项目
     *
     * @param projectRoot 项目根目录
     * @return 编译结果
     */
    public BuildResult build(String projectRoot) {
        String projectDir = projectRoot != null && !projectRoot.isEmpty() ? projectRoot : ProjectRootContext.get();

        String buildCommand = detectBuildCommand(projectDir);
        if (buildCommand == null) {
            return new BuildResult(false, "无法识别的项目类型，未找到 pom.xml / package.json / build.gradle", -1, 0);
        }

        log.info("开始编译项目: dir={}, command={}", projectDir, buildCommand);

        // 读取线程与主线程并发访问，必须用同步容器 + 拼接时加锁
        List<String> outputLines = java.util.Collections.synchronizedList(new ArrayList<>());
        long startTime = System.currentTimeMillis();
        Process process = null;
        Thread readerThread = null;
        try {
            // 通过 Shell 发现服务包装命令（自动选择最佳 Shell）
            List<String> cmdList = shellService.wrap(buildCommand, projectDir);
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            pb.directory(new java.io.File(projectDir));
            /*
              错误流必须并入标准输出（2026-12-07 修复）。

              旧实现只读标准输出、错误流完全没人读：构建工具向错误流写满管道缓冲后，
              子进程会卡在写操作上，而这边 readLine() 永远等不到下一行 —— 接口就此挂死；
              就算没挂住，编译失败的报错通常写在错误流里，也被直接丢弃。

              合并成一条流后，读取线程只需消费一个管道，既不会互相阻塞，也不丢错误输出。
             */
            pb.redirectErrorStream(true);
            process = pb.start();

            final Process running = process;
            readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(running.getInputStream(), CommandUtils.getProcessOutputCharset()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        outputLines.add(line);
                    }
                } catch (Exception e) {
                    log.warn("读取编译输出异常: {}", e.getMessage());
                }
            }, "project-build-reader-" + System.currentTimeMillis());
            readerThread.setDaemon(true);
            readerThread.start();

            boolean finished = process.waitFor(BUILD_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                /*
                  超时：终止整棵进程树（2026-12-07 修复）。
                  只杀直接子进程会让 mvn / java 变孤儿 —— 界面显示「编译超时」，
                  它却还在写产物、占端口、锁 .m2。
                 */
                CommandUtils.terminateProcessTree(process);
                try {
                    process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
                    readerThread.join(1000);
                } catch (InterruptedException ie) {
                    // 中断不改变结论：进程树已终止，下面照常返回超时结果
                    Thread.currentThread().interrupt();
                }
                long duration = System.currentTimeMillis() - startTime;
                log.warn("编译超时: dir={}, command={}, timeout={}ms", projectDir, buildCommand, BUILD_TIMEOUT_MS);
                return new BuildResult(false,
                        "编译超时（" + (BUILD_TIMEOUT_MS / 60000) + " 分钟），已终止整棵进程树。\n" + joinOutput(outputLines),
                        -1, duration);
            }

            /*
              进程退出 ≠ 输出读完（2026-12-07 修复，与命令工具的 awaitReaderDrain 同口径）：
              秒退命令会出现进程已结束、读取线程还没把管道余量读完；此时直接取结果会少最后几行。
              给读取线程最多 1 秒收尾，卡住也不把接口永久挂住。
             */
            readerThread.join(1000);

            int exitCode = process.exitValue();
            long duration = System.currentTimeMillis() - startTime;
            String output = joinOutput(outputLines);

            log.info("编译完成: exitCode={}, duration={}ms, lines={}", exitCode, duration, outputLines.size());

            return new BuildResult(exitCode == 0, output, exitCode, duration);

        } catch (Exception e) {
            // 异常出口同样要清理进程树，避免失败时留下正在跑的构建
            if (process != null && process.isAlive()) {
                CommandUtils.terminateProcessTree(process);
            }
            long duration = System.currentTimeMillis() - startTime;
            log.error("编译失败: {}", e.getMessage(), e);
            return new BuildResult(false, "编译异常: " + e.getMessage(), -1, duration);
        }
    }

    /** 线程安全地拼接输出行（读取线程可能仍在追加） */
    private static String joinOutput(List<String> lines) {
        synchronized (lines) {
            return String.join("\n", lines);
        }
    }

    /**
     * 运行项目（后台进程）
     *
     * @param projectRoot 项目根目录
     * @return 运行结果
     */
    public RunResult run(String projectRoot) {
        String projectDir = projectRoot != null && !projectRoot.isEmpty() ? projectRoot : ProjectRootContext.get();

        if (processManager.isRunning()) {
            return new RunResult(false, "已有服务在运行中 (PID: " + processManager.getPid() + ")", null);
        }

        String runCommand = detectRunCommand(projectDir);
        if (runCommand == null) {
            return new RunResult(false, "无法识别的项目类型，未找到 pom.xml / package.json / build.gradle", null);
        }

        log.info("启动项目: dir={}, command={}", projectDir, runCommand);

        processManager.clearOutput();
        processManager.start(runCommand, projectDir);

        if (processManager.isRunning()) {
            return new RunResult(true, "服务已启动 (PID: " + processManager.getPid() + ")", processManager.getPid());
        } else {
            List<String> output = processManager.getOutput(10);
            String lastLines = String.join("\n", output);
            return new RunResult(false, "服务启动失败:\n" + lastLines, null);
        }
    }

    /**
     * 停止运行中的项目
     */
    public StopResult stop() {
        if (!processManager.isRunning()) {
            return new StopResult(false, "当前没有运行中的服务");
        }
        long pid = processManager.getPid();
        processManager.stop();
        return new StopResult(true, "服务已停止 (PID: " + pid + ")");
    }

    /**
     * 获取运行状态
     */
    public StatusResult getStatus() {
        boolean running = processManager.isRunning();
        return new StatusResult(
                running,
                running ? processManager.getPid() : null,
                running ? processManager.getElapsed() : 0
        );
    }

    /**
     * 获取控制台输出
     *
     * @param tail 获取最近的行数，null 则返回全部
     */
    public OutputResult getOutput(Integer tail) {
        List<String> lines = processManager.getOutput(tail != null ? tail : 0);
        return new OutputResult(true, lines, processManager.isRunning());
    }

    /**
     * 执行自定义命令（终端命令行用）
     *
     * @param command         要执行的命令
     * @param workingDirectory 工作目录，为空则使用 ProjectRootContext
     * @param timeoutMs       超时时间（毫秒），默认 30000
     * @return 执行结果
     */
    public ExecResult exec(String command, String workingDirectory, Long timeoutMs) {
        String projectDir = workingDirectory != null && !workingDirectory.isEmpty()
                ? workingDirectory : ProjectRootContext.get();

        if (command == null || command.trim().isEmpty()) {
            return new ExecResult(false, "命令不能为空", -1, false);
        }

        log.info("执行命令: dir={}, command={}", projectDir, command);

        long timeout = timeoutMs != null && timeoutMs > 0 ? timeoutMs : 30000L;

        try {
            List<String> cmdList = shellService.wrap(command, projectDir);
            ProcessBuilder pb = new ProcessBuilder(cmdList);
            pb.directory(new java.io.File(projectDir));
            pb.redirectErrorStream(true);

            Process process = pb.start();

            // 在独立线程中读取输出，防止缓冲区阻塞
            // 读取线程并发追加，必须用同步容器（拼接时再加锁），否则可能 ConcurrentModificationException
            List<String> outputLines = java.util.Collections.synchronizedList(new ArrayList<>());
            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), CommandUtils.getProcessOutputCharset()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        outputLines.add(line);
                    }
                } catch (Exception e) {
                    log.warn("读取命令输出异常: {}", e.getMessage());
                }
            }, "exec-reader-" + System.currentTimeMillis());
            readerThread.setDaemon(true);
            readerThread.start();

            // 等待命令执行完成
            boolean finished = process.waitFor(timeout, java.util.concurrent.TimeUnit.MILLISECONDS);
            boolean timedOut = false;

            if (!finished) {
                /*
                  超时收尾（2026-12-07 修复）：
                  ① 只杀直接子进程会让真正干活的孙进程变孤儿（占端口 / 锁文件），
                     必须走与命令工具相同的整树终止；
                  ② 终止后要等进程真正结束再取退出码 —— 立刻取会在进程尚未退出时
                     抛 IllegalThreadStateException，把「已超时」覆盖成「命令执行异常」。
                 */
                CommandUtils.terminateProcessTree(process);
                try {
                    process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                timedOut = true;
                log.warn("命令执行超时: command={}, timeout={}ms", command, timeout);
            }

            /*
              等待读取线程完成。必须单独捕获中断：上面超时分支若被中断，已经复位了中断标志，
              这里的 join 会立刻抛 InterruptedException，被外层 catch 当成「命令执行异常」，
              把「已超时」这个真实结果覆盖掉（2026-12-07 自审修复）。
             */
            try {
                readerThread.join(2000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }

            // 进程可能仍未退出（极少数情况）：用 -1 表示无退出码，避免 exitValue() 抛异常
            int exitCode = process.isAlive() ? -1 : process.exitValue();
            String output = joinOutput(outputLines);

            log.info("命令执行完成: exitCode={}, lines={}, timedOut={}", exitCode, outputLines.size(), timedOut);
            return new ExecResult(exitCode == 0, output, exitCode, timedOut);

        } catch (Exception e) {
            log.error("命令执行失败: {}", e.getMessage(), e);
            return new ExecResult(false, "命令执行异常: " + e.getMessage(), -1, false);
        }
    }

    /**
     * 检测项目类型并返回编译命令
     */
    private String detectBuildCommand(String projectDir) {
        java.io.File dir = new java.io.File(projectDir);
        if (new java.io.File(dir, "pom.xml").exists()) {
            return "mvn compile -DskipTests -Dmaven.test.skip=true";
        }
        if (new java.io.File(dir, "build.gradle").exists()) {
            return "gradle build -x test";
        }
        if (new java.io.File(dir, "package.json").exists()) {
            return "npm run build";
        }
        return null;
    }

    /**
     * 检测项目类型并返回运行命令
     */
    private String detectRunCommand(String projectDir) {
        java.io.File dir = new java.io.File(projectDir);
        if (new java.io.File(dir, "pom.xml").exists()) {
            return "mvn spring-boot:run";
        }
        if (new java.io.File(dir, "build.gradle").exists()) {
            return "gradle bootRun";
        }
        if (new java.io.File(dir, "package.json").exists()) {
            return "npm run dev";
        }
        return null;
    }

    // ===== 结果封装类 =====

    public record BuildResult(boolean success, String output, int exitCode, long duration) {}

    public record RunResult(boolean success, String message, Long pid) {}

    public record StopResult(boolean success, String message) {}

    public record StatusResult(boolean running, Long pid, long elapsed) {}

    public record OutputResult(boolean success, List<String> lines, boolean running) {}

    public record ExecResult(boolean success, String output, int exitCode, boolean timedOut) {}
}
