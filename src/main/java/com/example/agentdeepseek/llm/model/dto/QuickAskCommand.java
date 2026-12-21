package com.example.agentdeepseek.llm.model.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次性短文本补全的请求。
 */
@Data
public class QuickAskCommand {

    /** 系统提示词（必填） */
    private String systemPrompt;

    /** 历史消息：每项 {role: user|assistant, content}，可为空；最多取最近 20 条由调用方决定 */
    private List<HistoryTurn> history = new ArrayList<>();

    /** 本次用户输入（必填） */
    private String userText;

    /** 指定 Provider 编码（可空）：空 / 未启用 / 已删除 → 沿用第一个可用 Provider */
    private String provider;

    /** 指定模型名（可空）：空 → 用该 Provider 的默认模型 */
    private String model;

    /** 输出 token 上限 */
    private int maxTokens = 200;

    /** 超时（毫秒） */
    private long timeoutMs = 8000;

    /** 采样温度 */
    private double temperature = 0.8;

    /** 一条历史消息 */
    @Data
    public static class HistoryTurn {
        /** user | assistant */
        private String role;
        private String content;

        public HistoryTurn() {
        }

        public HistoryTurn(String role, String content) {
            this.role = role;
            this.content = content;
        }
    }
}
