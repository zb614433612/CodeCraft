package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.support.AcpAgentConfigCodec;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 外部 ACP Agent 子进程的启动器。
 *
 * <p><b>永不经 shell</b>：一律 {@code new ProcessBuilder(List)} —— 参数按行切分，不做展开 / 管道，
 * 避免命令注入（S-3）。stdout 是协议通道，stderr 由 {@link AcpConnection} 单独收进环形缓冲。</p>
 */
public final class AcpProcessLauncher {

    private AcpProcessLauncher() {
    }

    /** 组装完整命令行（命令 + 参数） */
    public static List<String> commandLine(AcpAgentConfig cfg) {
        List<String> cmd = new ArrayList<>();
        cmd.add(cfg.getCommand());
        cmd.addAll(AcpAgentConfigCodec.parseArgs(cfg.getArgs()));
        return cmd;
    }

    /**
     * 拉起子进程。
     *
     * @throws IOException 命令不存在 / 工作目录非法（由调用方 {@code AcpClientHandshake.classify} 分类）
     */
    public static Process launch(AcpAgentConfig cfg) throws IOException {
        List<String> cmd = commandLine(cfg);
        if (cmd.isEmpty() || cmd.get(0) == null || cmd.get(0).isBlank()) {
            throw new IOException("启动命令为空");
        }
        File workDir = new File(cfg.getWorkDir());
        if (!workDir.isDirectory()) {
            throw new IOException("工作目录不存在: " + cfg.getWorkDir());
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(false);   // stdout=协议通道，stderr 单独读
        // 环境变量：父环境 + 配置 env（敏感值只在内存里）
        Map<String, String> env = pb.environment();
        Map<String, String> extra = AcpAgentConfigCodec.parseEnvValues(cfg.getEnv());
        if (!extra.isEmpty()) {
            env.putAll(extra);
        }
        return pb.start();
    }
}
