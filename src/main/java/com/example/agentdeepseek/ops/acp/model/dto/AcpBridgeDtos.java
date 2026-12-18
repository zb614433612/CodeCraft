package com.example.agentdeepseek.ops.acp.model.dto;

import lombok.Data;

/**
 * 桥进程专用端点（{@code /api/acp/bridge/**}）的入参载体。
 *
 * <p>只被桥进程（本机回环 + 一次性握手令牌）调用，不对外暴露给前端。</p>
 */
public final class AcpBridgeDtos {

    private AcpBridgeDtos() {
    }

    /** C-1 建会话 */
    @Data
    public static class SessionCreate {
        private String clientName;
        private String clientVersion;
        private String protocolVersion;
        /** 客户端传入的工作目录（绝对路径，须存在） */
        private String cwd;
    }

    /** C-2 一轮 prompt */
    @Data
    public static class Prompt {
        private String text;
    }

    /** C-3 权限回答（action 只允许 approve / reject） */
    @Data
    public static class Answer {
        private String action;
        private String answer;
    }

    /** C-5 关闭会话（落终态 + 计数） */
    @Data
    public static class Close {
        private String resultStatus;
        private String resultReason;
        private Integer messageCount;
        private Integer toolCallCount;
    }
}
