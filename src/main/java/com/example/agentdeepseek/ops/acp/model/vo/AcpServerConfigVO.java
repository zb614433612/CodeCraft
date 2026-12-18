package com.example.agentdeepseek.ops.acp.model.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 方向 A 配置出参（A-1 / A-2）。
 */
@Data
public class AcpServerConfigVO {

    /** 对外提供开关（运行时闸，sys_config: acp.server.enabled） */
    private boolean enabled;

    /** 白名单模式：READONLY_SET / SPECIFIED / ALL */
    private String whitelistMode;

    /** 指定工具（SPECIFIED 时生效） */
    private List<String> toolWhitelist = new ArrayList<>();

    /** 允许目录（空 = 以会话 cwd 为限） */
    private List<String> allowedDirs = new ArrayList<>();

    /** 权限档位：manual（默认）/ readonly */
    private String permissionMode;

    /** 允许的档位全集（前端渲染用，固定 [manual, readonly]） */
    private List<String> permissionModes = new ArrayList<>();

    /** 同时活跃会话上限（进程级配置，重启生效） */
    private int maxActiveSessions;

    /** 当前活跃会话数（RUNNING 记录数；ARCH-1 / EX-04 的条件弹判据） */
    private int activeSessionCount;

    /** 记录保留条数 */
    private int retentionMax;

    /** 记录保留天数 */
    private int retentionDays;

    /**
     * 供外部编辑器复制的启动命令（形如 {@code java -jar <jar 绝对路径> --acp-stdio --port=8084}）。
     * 取不到 jar 路径（IDE 直跑）时为 null。
     */
    private String launchCommand;
}
