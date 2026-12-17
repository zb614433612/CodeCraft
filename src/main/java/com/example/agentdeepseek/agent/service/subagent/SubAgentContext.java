package com.example.agentdeepseek.agent.service.subagent;

import com.example.agentdeepseek.agent.model.dto.SubAgentResult;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 子Agent运行上下文（内部状态）。
 *
 * <p>从 {@code AgentForkManager} 尾部提取为独立类（2026-12-08 架构规整）：
 * 原先它是 1700 行文件里的包级类，域包化后独立成文件，便于后续承载运行中快照等状态。</p>
 *
 * <p>2026-12-15 批次 10a：改为 public。原因：{@code SubAgentQueryServiceImpl} 搬到
 * {@code agent/service/impl/} 后跨包读取运行中快照（liveMessages / liveIteration），
 * 包级私有无法访问。它仍是「运行时内部状态」而非对外模型，因此留在 subagent 子包、
 * 不进 {@code model/}——只有查询服务与 fork 管理器用得到。</p>
 */
@Data
public class SubAgentContext {
    private Long logId;
    private String agentId;
    private String name;
    private String status;
    private List<Map<String, Object>> messages;
    private List<String> tools;
    private int maxIterations;
    private SubAgentResult result;
    private String error;
    private Long userId;
    private String mode;
    private Long conversationId;
    private Double temperature;
    private String providerCode;
    /** 思考深度（由主Agent在 fork 时指定；null/auto=跟随 Provider 默认） */
    private String thinkingMode;
    /** 权限档位（定时任务链路继承）：read / workspace / full；普通会话为 null */
    private String permissionLevel;
    /** 无人值守标记（定时任务链路继承）：子 Agent 同样不弹确认框 */
    private boolean unattended;

    /**
     * 运行中消息快照（详情页读取用）。
     *
     * <p>只保留最近 {@code LIVE_SNAPSHOT_LIMIT} 条，且工具结果已截断——
     * 子Agent 可能跑到 30 轮、每轮工具输出几十 KB，全量留在内存会把 20 并发的堆吃穿。
     * 写入方式是「构造副本后整体替换引用」，读方永远看到完整的一份，不会读到半截。</p>
     */
    private volatile List<Map<String, Object>> liveMessages;

    /** 当前迭代轮次（运行中详情页展示；结束后以结果里的 iterationsUsed 为准） */
    private volatile int liveIteration;

    /**
     * 最近一次活动时间（毫秒时间戳，2026-12-17）。
     *
     * <p>流式收到增量或每个工具循环轮次刷新快照时更新；{@code inspect} 用它产出
     * 「最近活动 N 秒前」，供主 Agent 通过两次 inspect 的对比判断子Agent 有没有新进展
     * （长时间无变化 → 判定可能卡住 → agent action=cancel 取消后重新 fork）。</p>
     */
    private volatile long lastActivityAt = System.currentTimeMillis();
}
