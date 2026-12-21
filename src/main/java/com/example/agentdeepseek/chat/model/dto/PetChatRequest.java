package com.example.agentdeepseek.chat.model.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 桌宠对话请求（{@code POST /api/pet/chat}）。
 */
@Data
public class PetChatRequest {

    /** 用户输入（必填，trim 后 ≤200 字） */
    private String text;

    /** chat | proactive；缺省或非法 → chat */
    private String scene;

    /** 最近对话历史（可选；服务层只取最后 20 条 = 10 轮，单条截 200 字） */
    private List<PetChatTurn> history = new ArrayList<>();

    /**
     * 桌宠设置里选中的 Provider 编码（可选）。
     * <p>空 / 未启用 / 已删除 → 后端回退到「第一个可用 Provider」，行为与改动前一致。</p>
     */
    private String provider;

    /** 桌宠设置里选中的模型名（可选）。空 → 用该 Provider 的默认模型 */
    private String model;

    /** 一条历史消息（role: user | pet） */
    @Data
    public static class PetChatTurn {
        private String role;
        private String text;
    }
}
