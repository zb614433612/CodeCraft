package com.example.agentdeepseek.ops.model.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * MCP 服务器配置 + 连接状态的展示对象。
 *
 * <p>批次 11c：从 {@code McpServerService} 的内部类提为顶层 VO，
 * 统一放到 {@code ops/model/vo}（模型不放在 service 包里）。</p>
 *
 * <p><b>headers 只回显布尔值</b>：{@code hasHeaders} 表示「是否已配置请求头」，
 * 绝不回显明文 —— 里面装的是 Authorization 之类的密钥。前端编辑时拿不到原值，
 * 留空即表示保持原值（更新 SQL 是动态的，见 McpServerMapper.xml）。</p>
 */
@Data
public class McpServerVO {

    private Long id;
    private String name;
    private String type;
    private String url;
    private String command;

    /** 是否已配置请求头（不回显明文，避免密钥泄露） */
    private boolean hasHeaders;

    private String toolPrefix;
    private String permissionLevel;
    private Integer enabled;
    private Integer autoRegister;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 连接状态：CONNECTED / FAILED / DISABLED */
    private String status;

    private String errorMessage;
    private LocalDateTime connectedAt;

    /** 拉取到的外部工具数量 */
    private int toolCount;

    /** 实际注册进 ToolRegistry 的工具数量 */
    private int registeredToolCount;
}
