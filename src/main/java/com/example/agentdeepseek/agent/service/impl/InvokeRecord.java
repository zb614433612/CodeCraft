package com.example.agentdeepseek.agent.service.impl;

import java.util.List;

/**
 * 一次跨智能体委托的内存溯源记录（批次 10d-3 从 {@code AgentInvokeServiceImpl} 内部类提出）。
 *
 * <p><b>为什么提为独立文件</b>：它原本是 service 的包级内部类，
 * 导致注册表（{@link InvokeRecordRegistry}）无法作为独立组件存在、也就无法单独测试。
 * 提出来之后，注册表的容量淘汰与 TTL 清理可以脱离 1400 行的 service 单独验证。</p>
 *
 * <p><b>不可变 vs 可变</b>：前半段（callId / 归属 / 目标 / 模式 / 信任链）构造后不变；
 * 后半段（status / errorMessage / baselineMsgId / baselineTaskId / finishedAt）由执行过程回填。
 * 其中 status / errorMessage / finishedAt 是 {@code volatile} —— 它们是跨线程可见的运行态
 * （主循环写、poll 线程读、活动快照读），去掉 volatile 会出现「状态已终态但读方看不到」。</p>
 *
 * <p><b>字段为包级可见</b>（无修饰符）：注册表与 service 同包，直接读写比加一堆 getter 更直观；
 * 但意味着这个类不能被包外依赖——它本来就是内部运行态，不是对外模型。</p>
 */
public class InvokeRecord {

    final String callId;
    final Long callerAgentConfigId;
    final Long callerConversationId;
    /** 委托发起自哪个任务（agent_task.id；2026-09-21 任务级精确级联取消依据；null=未知则不级联） */
    final Long callerTaskId;
    /** 发起该委托的轮次（消息行固定入口按它挂载；可为 null=老链路） */
    final String callerTurnId;
    final Long targetAgentConfigId;
    final String targetAgentName;
    final Long sessionId;
    final String mode;
    final List<Long> trustChain;
    final long createdAt;

    Long baselineMsgId;
    /** dispatch 前会话最大任务 id：await/poll 只认本次调用之后创建的任务行（防 continue_session 读旧行） */
    Long baselineTaskId;
    /** 降级记录标记（2026-09-21）：内存注册表缺失时按 session_id 直查 DB 构建，结果中附加提示 */
    boolean degraded = false;
    /**
     * 外部 ACP Agent 委托标记（2026-12-17，BUG-08）：
     * true = callId 为 {@code acp-} 前缀的外部任务（无 B 会话、无 agent_task 行）；
     * poll/cancel 见到它就转走外部分支（读 AcpExternalTaskRegistry）而不是读库里的会话任务。
     */
    boolean acpExternal = false;
    volatile String status = "INVOKED";
    /** 终态错误信息（落库用；成功时为 null） */
    volatile String errorMessage;
    /** 调用方（A）智能体名称（全局活动快照展示用；降级路径可为 null） */
    final String callerAgentName;
    /** 调用方（A）归属用户 id（全局活动快照归属过滤用；null=归属未知，快照接口不返回该记录） */
    final Long callerUserId;
    /** 终态时间戳（COMPLETED/FAILED/CANCELLED 时写入；全局活动快照的终态窗口按此计算） */
    volatile Long finishedAt;
    /**
     * 上一次 poll 观察到的进度签名（事件数|最近动作，2026-12-17）。
     *
     * <p>用于「连续无新进展」判定：两次 poll 签名一致 → noProgressPolls 累加，
     * 在 poll 结果里提示 A——A 可据此自行判断「B 卡住了」，主动 action=cancel 后重新委托。
     * 不自动取消（是否结束由 A 决定）。</p>
     */
    volatile String lastProgressSignature;
    /** 连续「无新进展」的 poll 次数（进度变化时归零） */
    volatile int noProgressPolls;

    InvokeRecord(String callId, Long callerAgentConfigId, Long callerConversationId, Long callerTaskId,
                 String callerTurnId,
                 Long targetAgentConfigId, String targetAgentName, Long sessionId,
                 String mode, List<Long> trustChain, String callerAgentName, Long callerUserId) {
        this.callId = callId;
        this.callerAgentConfigId = callerAgentConfigId;
        this.callerConversationId = callerConversationId;
        this.callerTaskId = callerTaskId;
        this.callerTurnId = callerTurnId;
        this.targetAgentConfigId = targetAgentConfigId;
        this.targetAgentName = targetAgentName;
        this.sessionId = sessionId;
        this.mode = mode;
        this.trustChain = trustChain;
        this.callerAgentName = callerAgentName;
        this.callerUserId = callerUserId;
        this.createdAt = System.currentTimeMillis();
    }
}