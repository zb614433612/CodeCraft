package com.example.agentdeepseek.agent.model.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 创建子Agent请求参数
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ForkAgentRequest {
    /** 子Agent唯一标识，如 sub-dal-1 */
    private String agentId;

    /** 子Agent名称 */
    private String name;

    /** 子Agent的完整任务描述 */
    private String instructions;

    /** 子Agent可用的工具列表 */
    private List<String> tools;

    /** 子Agent可用的技能列表（名称或ID） */
    private List<String> skills;

    /** 上下文继承模式：inherit_summary / inherit_full / none */
    private String contextMode;

    /** 最大迭代次数，默认30 */
    private Integer maxIterations;

    /** 采样温度（可选）：控制子Agent输出随机性，为空则使用默认值0.3 */
    private Double temperature;
    /** LLM Provider Code（可选）：指定子Agent使用的LLM平台，为空则跟随主Agent配置 */
    private String providerCode;

    /**
     * 思考深度（可选，2026-12-08）：由主Agent在派活时显式指定，
     * 取值 auto / none / low / medium / high / max；空或 auto 等同于跟随 Provider 默认。
     */
    private String thinkingMode;
}
