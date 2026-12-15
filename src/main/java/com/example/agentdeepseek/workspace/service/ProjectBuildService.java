package com.example.agentdeepseek.workspace.service;

import java.util.List;

/**
 * 项目编译 / 运行服务（workspace 域）。
 *
 * <p>支持 Maven、npm、Gradle 项目的编译与启动。构建可能很久（首次下载依赖 / 前端打包），
 * 因此有超时上限：命令挂住时接口会一直占着线程与前端请求，超时后终止整棵进程树并返回失败。</p>
 *
 * <p>批次 9b 起为接口，实现见 {@code impl/ProjectBuildServiceImpl}。</p>
 */
public interface ProjectBuildService {

    /**
     * 一键编译项目（按项目类型自动选择 Maven / npm / Gradle）。
     *
     * @param projectRoot 项目根目录
     * @return 编译结果（含输出与耗时）
     */
    BuildResult build(String projectRoot);

    /**
     * 启动项目（常用于前端 dev server 或后端 jar）。
     *
     * @param projectRoot 项目根目录
     * @return 启动结果（成功时带 pid）
     */
    RunResult run(String projectRoot);

    /** 停止当前正在运行的项目进程（终止整棵进程树） */
    StopResult stop();

    /** 查询当前运行状态 */
    StatusResult getStatus();

    /**
     * 取最近输出。
     *
     * @param tail 只取最后 N 行；0 或 null 表示全部
     */
    OutputResult getOutput(Integer tail);

    /**
     * 在指定目录执行任意命令（受限的通用执行入口）。
     *
     * @param command          命令文本
     * @param workingDirectory 工作目录（为空时用项目根）
     * @param timeoutMs        超时毫秒数（为空时用默认上限）
     */
    ExecResult exec(String command, String workingDirectory, Long timeoutMs);

    // ==== 结果类型（record：既是返回值也是接口契约的一部分，必须随接口暴露） ====

    record BuildResult(boolean success, String output, int exitCode, long duration) {
    }

    record RunResult(boolean success, String message, Long pid) {
    }

    record StopResult(boolean success, String message) {
    }

    record StatusResult(boolean running, Long pid, long elapsed) {
    }

    record OutputResult(boolean success, List<String> lines, boolean running) {
    }

    record ExecResult(boolean success, String output, int exitCode, boolean timedOut) {
    }
}