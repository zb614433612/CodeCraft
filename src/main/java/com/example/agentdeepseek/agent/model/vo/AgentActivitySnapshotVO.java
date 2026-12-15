package com.example.agentdeepseek.agent.model.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体全局活动快照（GET /api/agent-activity 的返回体）。
 * <p>
 * 聚合两类活动：会话任务（agent_task running）与跨智能体委托（agent_invoke 注册表）。
 * 归属过滤由服务层保证：只返回当前用户会话名下的活动；userId 为空时返回空快照（fail-closed）。
 * </p>
 */
@Data
public class AgentActivitySnapshotVO {

    /** 快照生成时间（yyyy-MM-dd HH:mm:ss） */
    private String generatedAt;

    /** 快照生成时间戳（毫秒） */
    private Long ts;

    /** 运行中条数（status=RUNNING） */
    private Integer runningCount;

    /** 委托条数（kind=DELEGATION） */
    private Integer delegationCount;

    /** 活动列表（最多 200 条） */
    private List<AgentActivityVO> activities = new ArrayList<>();
}
