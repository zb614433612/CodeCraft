package com.example.agentdeepseek.ops.acp.service;

import com.example.agentdeepseek.ops.acp.model.vo.AcpSessionRecordVO;

import java.util.List;

/**
 * 方向 A 会话记录服务（表 {@code acp_session_record}）。
 *
 * <p>记录只留计数与终态原因，不落提示词全文与工具输出原文（FA8）。</p>
 */
public interface AcpSessionRecordService {

    /** 会话开始：插一行 RUNNING（session/new 成功后调用） */
    void recordStart(String sessionKey, String clientName, String clientVersion,
                     String protocolVersion, String workDir, Long conversationId);

    /** 流内累计计数（提示数 / 工具调用数） */
    void updateCounts(String sessionKey, int messageCount, int toolCallCount);

    /** 落终态（resultStatus + resultReason + endedAt），顺带写最终计数（null 表示不改） */
    void recordEnd(String sessionKey, String resultStatus, String resultReason,
                   Integer messageCount, Integer toolCallCount);

    /** A-4：最近 limit 条（按开始时间倒序） */
    List<AcpSessionRecordVO> listRecent(int limit);

    /** A-5：清空 ACP 会话记录（不含方向 B 的调用记录） */
    int clearAll();

    /** 当前活跃会话数（RUNNING 记录数；A-1 的 activeSessionCount / EX-04 条件弹判据） */
    int countActive();

    /** 启动修复：上次遗留的 RUNNING 置 FAILED（ARCH-3 ①） */
    int repairOnStartup();

    /** 按保留期裁剪（retention-max 先到者优先，其次 retention-days） */
    int trimByRetention();
}
