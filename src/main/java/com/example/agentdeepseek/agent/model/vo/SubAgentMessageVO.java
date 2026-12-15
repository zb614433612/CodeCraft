package com.example.agentdeepseek.agent.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 子Agent对话消息（详情页渲染用）。
 *
 * <p>由后端把 {@code sub_agent_log.full_messages} 的 LLM 消息格式转成前端可渲染的结构：
 * 过滤 system、工具结果截断、tool_calls 拍平成列表。前端不再解析原始 JSON。</p>
 */
@Data
@Schema(description = "子Agent对话消息")
public class SubAgentMessageVO {

    /** user / assistant / tool */
    private String role;

    /** 正文（tool 消息为工具输出） */
    private String content;

    /** 思考过程（assistant 的 reasoning_content） */
    private String reasoning;

    /** 本轮工具调用（assistant 专有） */
    private List<ToolCall> toolCalls;

    /** 工具调用 id（role=tool 时用于回填对应卡片） */
    private String toolCallId;

    /** 工具结果状态：success / error / unknown（role=tool 时） */
    private String status;

    /** 单条工具调用（OpenAI 结构拍平） */
    @Data
    @Schema(description = "单条工具调用")
    public static class ToolCall {
        private String id;
        private String name;
        /** 原始参数 JSON 字符串（前端按工具类型渲染，不做二次解析） */
        private String arguments;
    }
}
