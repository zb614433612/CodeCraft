package com.example.agentdeepseek.ops.acp.model.vo;

import lombok.Data;

/**
 * ACP 会话记录（A-4 出参，前端记录表 6 列：时间 / 客户端 / 目录 / 结果 / 条数 / 工具数）。
 */
@Data
public class AcpSessionRecordVO {

    private String sessionKey;

    private String clientName;

    private String clientVersion;

    private String workDir;

    private int messageCount;

    private int toolCallCount;

    /** RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED */
    private String resultStatus;

    private String resultReason;

    /** 服务端统一格式化的时间串（前端不做时区推断，沿用委托 VO 的口径） */
    private String startedAt;

    private String endedAt;
}
