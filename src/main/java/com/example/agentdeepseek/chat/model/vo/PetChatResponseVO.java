package com.example.agentdeepseek.chat.model.vo;

import lombok.Data;

/**
 * 桌宠对话响应（{@code POST /api/pet/chat}）。
 *
 * <p>降级（{@code degraded=true}）**一律 HTTP 200**：主进程据此静默回落预设句，不把"没配 provider/超时"
 * 当成故障去弹错。</p>
 */
@Data
public class PetChatResponseVO {

    /** 回复正文（≤60 字，超出截断 + "…"）；degraded=true 时为空串 */
    private String reply = "";

    /** true = 这次没拿到模型回复，前端用预设句库（外观无差别） */
    private boolean degraded;

    /** NO_PROVIDER | TIMEOUT | EMPTY_REPLY | UPSTREAM_ERROR；成功时 null */
    private String reason;

    private String provider;
    private String model;
    private long elapsedMs;

    /** token 计数（无 usage 时三项为 0） */
    private Tokens tokens = new Tokens();

    /** 生成时刻（毫秒时间戳） */
    private long at = System.currentTimeMillis();

    @Data
    public static class Tokens {
        private int prompt;
        private int completion;
        private int total;
    }

    public static PetChatResponseVO degradedOf(String reason, long elapsedMs) {
        PetChatResponseVO vo = new PetChatResponseVO();
        vo.setReply("");
        vo.setDegraded(true);
        vo.setReason(reason);
        vo.setElapsedMs(elapsedMs);
        return vo;
    }
}
