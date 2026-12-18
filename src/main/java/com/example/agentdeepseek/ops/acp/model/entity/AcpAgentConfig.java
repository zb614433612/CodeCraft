package com.example.agentdeepseek.ops.acp.model.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 外部 ACP Agent 配置（表 {@code acp_agent_config}，方向 B）。
 *
 * <p><b>为什么不进 {@code agent_config}</b>（04 AD-2）：字段体系不相容（启动命令 / 参数 / 环境变量 /
 * 两种超时 / 自动连接），且外部 ACP Agent 不得享受「委托即授权」豁免 —— 合并会把这条安全口径
 * 散落到各处 if 里去防。配置独立建表，委托链路与记录表（{@code agent_invoke_log}）复用。</p>
 *
 * <p><b>敏感值</b>：{@link #env} 整列永不回显（VO 只给 hasEnv / envCount / secretCount / envKeys），
 * 更新时传 null 表示保持原值。</p>
 */
@Data
public class AcpAgentConfig {

    private Long id;

    /** 名称（全局唯一） */
    private String name;

    private String description;

    /** 启动命令（绝对路径或 PATH 上的可执行名；spawn 时不经 shell） */
    private String command;

    /** 参数（JSON 数组字符串） */
    private String args;

    /** 环境变量（JSON 数组 [{key,value,secret}]；value 永不回显 / 不进日志） */
    private String env;

    /** 工作目录（必需，保存时须存在） */
    private String workDir;

    /** 权限档位：MANUAL / AUTO */
    private String permissionLevel;

    /** 连接超时（秒，5~300） */
    private Integer connectTimeoutSec;

    /** 单任务超时（秒，30~3600） */
    private Integer taskTimeoutSec;

    /** 是否启用 */
    private Boolean enabled;

    /** 应用启动时是否自动连接（失败不阻塞启动） */
    private Boolean autoConnect;

    /** 上次运行态（展示用）：DISABLED / IDLE / FAILED（真实六态由 AcpClientManager 内存态提供） */
    private String lastStatus;

    /** 最近一次拉起的子进程 PID（孤儿清理用） */
    private Long lastChildPid;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
