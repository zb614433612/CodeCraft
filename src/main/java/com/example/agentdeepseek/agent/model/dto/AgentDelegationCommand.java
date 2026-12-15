package com.example.agentdeepseek.agent.model.dto;

import lombok.Data;

import java.util.List;

/**
 * 智能体委托执行命令（agent → chat 的门面入参，Phase 19 智能体互调）。
 *
 * <p><b>为什么由 agent 域定义</b>：委托派发的语义属于智能体互调，agent 是调用方；
 * 契约放在调用方域，chat 引擎只做参数适配（转成内部请求对象）。
 * 这样 chat 之外的域不需要反向引用 chat 的请求模型，依赖方向保持单向。</p>
 */
@Data
public class AgentDelegationCommand {

    /** 发给目标智能体会话的任务指令（user 消息正文） */
    private String message;

    /** 目标会话 ID（B 的会话；create_session 时由 AgentInvokeService 提前创建） */
    private Long sessionId;

    /** 目标智能体配置 ID */
    private Long agentConfigId;

    /** 执行模式：auto / manual */
    private String executionMode;

    /** 工作目录（可空，为空则由 chat 引擎用默认值） */
    private String projectRoot;

    /** 模型 Provider 编码（可空） */
    private String providerCode;

    /** 调用方用户 ID（可空） */
    private Long userId;

    /** 工具循环迭代上限（可空；为空用服务端默认） */
    private Integer maxIterations;

    /** 本轮 turnId（用于快照/轮次对齐） */
    private String turnId;

    /** 调用方智能体配置 ID（非 null 即视为内部委托，跳过审批弹窗）；系统级直派为 null */
    private Long callerAgentConfigId;

    /** 调用方（A）会话 ID（溯源/审计，可空） */
    private Long callerConversationId;

    /** 信任链（途经 agentConfigId 列表，供审计与环检测） */
    private List<Long> trustChain;
}
