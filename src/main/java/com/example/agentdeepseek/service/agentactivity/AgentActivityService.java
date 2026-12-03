package com.example.agentdeepseek.service.agentactivity;

import com.example.agentdeepseek.model.vo.AgentActivitySnapshotVO;

/**
 * 智能体全局活动快照服务（只读聚合）。
 * <p>
 * 数据来源：① agent_task（会话任务执行真相）② AgentInvokeService 内存注册表（跨智能体委托）。
 * 以 conversationId 为唯一键合并，状态真相以 agent_task.status 为准。
 * </p>
 * <p>
 * ⚠️ 与 fork 子 Agent（sub_agent_log / AgentForkManager）无关，本服务不读取该模块任何数据。
 * </p>
 */
public interface AgentActivityService {

    /**
     * 生成当前用户的全局活动快照。
     *
     * @param userId        当前登录用户 id（为 null 时返回空快照，fail-closed）
     * @param includeRecent 是否包含最近窗口内已终态的委托
     * @return 活动快照（最多 200 条活动）
     */
    AgentActivitySnapshotVO snapshot(Long userId, boolean includeRecent);
}
