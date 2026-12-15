package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.service.AgentActivityService;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.agent.model.dto.DelegationSnapshot;
import com.example.agentdeepseek.agent.model.vo.AgentActivitySnapshotVO;
import com.example.agentdeepseek.agent.model.vo.AgentActivityVO;
import com.example.agentdeepseek.agent.service.AgentInvokeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 智能体全局活动快照实现（只读聚合）。
 * <p>
 * 合并规则（严格实现，避免前端重复计数 / 误报失败）：
 * <ol>
 *   <li>以 conversationId 为唯一键：先用 agent_task WHERE status='running' 建 map（执行真相）；</li>
 *   <li>再用委托记录的 targetSessionId 命中该 map，仅补 caller 字段，不新增行；</li>
 *   <li>委托有、running 集合没有 → 单独出行（key="delegation:"+callId，status=PENDING）；</li>
 *   <li>状态真相以 agent_task.status 为准；注册表 TIMEOUT 只表示 A 侧等待超时 → waitTimedOut=true；</li>
 *   <li>running 且 updated_at 超过 {@link #STALE_TASK_MS} → status=STALE；</li>
 *   <li>agent_task.agent_config_id 为空时用 conversation.agent_config_id 兜底；</li>
 *   <li>conversation_id IS NULL 的任务直接丢弃（无法归属用户）。</li>
 * </ol>
 * </p>
 * <p>
 * ⚠️ 本服务只读 agent_task / conversation / agent_config 与 agent_invoke 注册表，
 * 不涉及 fork 子 Agent（sub_agent_log / AgentForkManager）。
 * </p>
 */
@Slf4j
@Service
public class AgentActivityServiceImpl implements AgentActivityService {

    /** 服务端统一时间格式（与 SubAgentController 保持一致，避免前端各自处理序列化差异） */
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 活动列表上限 */
    private static final int MAX_ACTIVITIES = 200;

    /** 运行中任务心跳超时阈值：15 分钟（updated_at 每 50 事件才刷新，阈值需容忍长工具调用） */
    private static final long STALE_TASK_MS = 15 * 60 * 1000L;

    /** 终态委托保留窗口（includeRecent=true 时生效） */
    private static final long RECENT_TERMINAL_WINDOW_MS = 60_000L;

    /** 指令摘要截断长度 */
    private static final int BRIEF_MAX_CHARS = 60;

    private final JdbcTemplate jdbcTemplate;
    private final AgentInvokeService agentInvokeService;
    private final ConversationService conversationService;

    public AgentActivityServiceImpl(JdbcTemplate jdbcTemplate,
                                    AgentInvokeService agentInvokeService,
                                    ConversationService conversationService) {
        this.jdbcTemplate = jdbcTemplate;
        this.agentInvokeService = agentInvokeService;
        this.conversationService = conversationService;
    }

    @Override
    public AgentActivitySnapshotVO snapshot(Long userId, boolean includeRecent) {
        // fail-closed：无登录用户一律返回空快照，绝不返回全量
        if (userId == null) {
            return emptySnapshot();
        }
        try {
            long now = System.currentTimeMillis();
            // 1. 运行中任务（执行真相）→ 以 conversationId 为唯一键建 map
            Map<Long, AgentActivityVO> byConversation = new LinkedHashMap<>();
            for (Map<String, Object> row : queryRunningTasks(userId)) {
                AgentActivityVO vo = toSessionVO(row, now);
                if (vo == null || vo.getConversationId() == null) {
                    continue; // conversation_id 为空无法归属用户，直接丢弃
                }
                // 同一会话若残留多条 running 行，SQL 已按 created_at DESC 排序，putIfAbsent 保留最新一条
                byConversation.putIfAbsent(vo.getConversationId(), vo);
            }

            // 2. 委托快照：命中「执行任务行」只补 caller 字段；其余（无任务行 / 命中的是另一条委托行）单独出行
            //    委托行按 callId 独立追加，不以 conversationId 作 map key，避免同会话多委托互相覆盖
            List<AgentActivityVO> delegationRows = new ArrayList<>();
            Set<String> seenCallIds = new HashSet<>();
            List<DelegationSnapshot> delegations =
                    agentInvokeService.listActiveDelegations(userId, includeRecent, RECENT_TERMINAL_WINDOW_MS);
            // 调用方会话名称：先收集全部 callerConversationId，一次批量查回（纵深防御：限定 user_id）
            Map<Long, String> convNameCache = loadConversationNames(userId, delegations);
            if (delegations != null) {
                for (DelegationSnapshot d : delegations) {
                    if (d == null) continue;
                    AgentActivityVO hit = d.getTargetSessionId() != null ? byConversation.get(d.getTargetSessionId()) : null;
                    // 仅当命中的是真正的执行任务行（taskId 非空）才补字段；
                    // 否则命中的是同一会话的另一条委托行，补字段会覆盖 callId 而 key 仍是旧的 → 走新增行
                    if (hit != null && hit.getTaskId() != null) {
                        fillCallerFields(hit, d, convNameCache);
                    } else {
                        AgentActivityVO vo = toDelegationVO(d, now, convNameCache);
                        if (vo != null && (vo.getCallId() == null || seenCallIds.add(vo.getCallId()))) {
                            delegationRows.add(vo);
                        }
                    }
                }
            }

            // 3. 组装列表（上限 200）：先放会话任务/已合并项，再追加委托行
            //    委托行按 callId 独立追加，不以 conversationId 作 map key，避免同会话多委托互相覆盖
            List<AgentActivityVO> activities = new ArrayList<>();
            for (AgentActivityVO vo : byConversation.values()) {
                if (activities.size() >= MAX_ACTIVITIES) break;
                activities.add(vo);
            }
            for (AgentActivityVO vo : delegationRows) {
                if (activities.size() >= MAX_ACTIVITIES) break;
                activities.add(vo);
            }

            // 4. 智能体名称兜底（查不到留空，不抛异常）
            fillAgentNames(activities);

            // 5. 统计
            int runningCount = 0;
            int delegationCount = 0;
            for (AgentActivityVO vo : activities) {
                if ("RUNNING".equals(vo.getStatus())) runningCount++;
                if ("DELEGATION".equals(vo.getKind())) delegationCount++;
            }

            AgentActivitySnapshotVO snapshot = new AgentActivitySnapshotVO();
            snapshot.setGeneratedAt(TS.format(LocalDateTime.now()));
            snapshot.setTs(now);
            snapshot.setRunningCount(runningCount);
            snapshot.setDelegationCount(delegationCount);
            snapshot.setActivities(activities);
            return snapshot;
        } catch (Exception e) {
            // 快照属可降级场景：失败返回空快照，不把前端轮询打崩
            log.warn("[AgentActivity] 生成活动快照失败: userId={}, err={}", userId, e.getMessage());
            return emptySnapshot();
        }
    }

    // ==================== 内部：查询与转换 ====================

    /** 查询当前用户名下运行中的会话任务（LEFT JOIN conversation 取会话名/兜底智能体/归属） */
    private List<Map<String, Object>> queryRunningTasks(Long userId) {
        try {
            return jdbcTemplate.queryForList(
                    "SELECT t.id, t.conversation_id, t.agent_config_id, t.status, t.event_count, t.created_at, t.updated_at, "
                            + "c.name AS conv_title, c.agent_config_id AS conv_agent_id, c.user_id "
                            + "FROM agent_task t LEFT JOIN conversation c ON c.id = t.conversation_id "
                            + "WHERE t.status = 'running' AND t.conversation_id IS NOT NULL AND c.user_id = ? "
                            + "ORDER BY t.created_at DESC LIMIT " + MAX_ACTIVITIES,
                    userId);
        } catch (Exception e) {
            // 查询失败不是「可降级空数据」：必须能被发现（否则 SESSION 行会静默消失）
            log.error("[AgentActivity] 查询运行中任务失败: userId={}, err={}", userId, e.getMessage(), e);
            return new ArrayList<>();
        }
    }

    /** agent_task 行 → 活动条目（kind=SESSION） */
    private AgentActivityVO toSessionVO(Map<String, Object> row, long now) {
        Long taskId = num(row.get("id"));
        Long conversationId = num(row.get("conversation_id"));
        if (taskId == null || conversationId == null) {
            return null;
        }
        AgentActivityVO vo = new AgentActivityVO();
        vo.setKey("task:" + taskId);
        vo.setKind("SESSION");
        vo.setTaskId(taskId);
        vo.setConversationId(conversationId);
        vo.setConversationName(str(row.get("conv_title")));

        // 执行方智能体：agent_task.agent_config_id 为空时用 conversation.agent_config_id 兜底
        Long agentId = num(row.get("agent_config_id"));
        if (agentId == null) {
            agentId = num(row.get("conv_agent_id"));
        }
        vo.setAgentId(agentId);

        String status = str(row.get("status"));
        // 库中为小写 running：统一转大写，保证 runningCount 统计与前端判断口径一致
        vo.setStatus(status == null ? null : status.trim().toUpperCase());
        vo.setEventCount(intNum(row.get("event_count")));

        LocalDateTime createdAt = dateTime(row.get("created_at"));
        LocalDateTime updatedAt = dateTime(row.get("updated_at"));
        vo.setStartedAt(format(createdAt));
        vo.setUpdatedAt(format(updatedAt));
        vo.setElapsedSec(createdAt != null ? Math.max(0L, (now - toMillis(createdAt)) / 1000) : null);

        // 运行中但心跳超时 → STALE（不误报失败，只提示可能卡住）
        if ("running".equalsIgnoreCase(status) && updatedAt != null
                && now - toMillis(updatedAt) > STALE_TASK_MS) {
            vo.setStatus("STALE");
        }
        return vo;
    }

    /** 委托快照 → 活动条目（kind=DELEGATION，无对应任务行时使用） */
    private AgentActivityVO toDelegationVO(DelegationSnapshot d, long now, Map<Long, String> convNameCache) {
        AgentActivityVO vo = new AgentActivityVO();
        vo.setKey("delegation:" + d.getCallId());
        vo.setKind("DELEGATION");
        // 无任务行：尚未建任务（await=false）或任务已结束 → 状态由注册表状态映射（INVOKED/null → PENDING）
        vo.setStatus(mapDelegationStatus(d.getStatus()));
        vo.setTaskId(null);
        vo.setConversationId(d.getTargetSessionId());
        vo.setAgentId(d.getTargetAgentId());
        vo.setAgentName(d.getTargetAgentName());
        vo.setElapsedSec(d.getElapsedSec() != null ? d.getElapsedSec() : 0L);
        if (d.getStartedAtMs() != null) {
            vo.setStartedAt(format(LocalDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(d.getStartedAtMs()), java.time.ZoneId.systemDefault())));
        }
        fillCallerFields(vo, d, convNameCache);
        return vo;
    }

    /** 注册表状态 → 活动条目状态：INVOKED/null 视为 PENDING，其余原样返回（RUNNING/TIMEOUT/COMPLETED/FAILED/CANCELLED） */
    private String mapDelegationStatus(String registryStatus) {
        if (registryStatus == null || registryStatus.isBlank() || "INVOKED".equals(registryStatus)) {
            return "PENDING";
        }
        return registryStatus;
    }

    /** 补 caller 字段（命中任务行时也走这里，只补字段不新增行） */
    private void fillCallerFields(AgentActivityVO vo, DelegationSnapshot d, Map<Long, String> convNameCache) {
        vo.setKind("DELEGATION");
        vo.setCallerAgentId(d.getCallerAgentId());
        vo.setCallerAgentName(d.getCallerAgentName());
        vo.setCallerConversationId(d.getCallerConversationId());
        vo.setCallId(d.getCallId());
        vo.setMode(d.getMode());
        vo.setChainDepth(d.getChainDepth());
        vo.setWaitTimedOut(d.getWaitTimedOut());
        if (vo.getInstructionBrief() == null && d.getInstructionBrief() != null) {
            vo.setInstructionBrief(truncate(d.getInstructionBrief(), BRIEF_MAX_CHARS));
        }
        // 调用方会话名称：从批量加载的 map 取（同一 caller 会话只查一次）
        if (vo.getCallerConversationName() == null && d.getCallerConversationId() != null) {
            vo.setCallerConversationName(convNameCache != null ? convNameCache.get(d.getCallerConversationId()) : null);
        }
    }

    /** 批量补智能体名称：JdbcTemplate 直查 agent_config.name（查不到留空，不抛异常） */
    private void fillAgentNames(List<AgentActivityVO> activities) {
        List<Long> ids = new ArrayList<>();
        for (AgentActivityVO vo : activities) {
            if (vo.getAgentId() != null && vo.getAgentName() == null && !ids.contains(vo.getAgentId())) {
                ids.add(vo.getAgentId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, String> names = new HashMap<>();
        try {
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) in.append(',');
                in.append('?');
            }
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, name FROM agent_config WHERE id IN (" + in + ")", ids.toArray());
            for (Map<String, Object> row : rows) {
                Long id = num(row.get("id"));
                String name = str(row.get("name"));
                if (id != null && name != null) {
                    names.put(id, name);
                }
            }
        } catch (Exception e) {
            log.debug("[AgentActivity] 查询智能体名称失败（忽略）: {}", e.getMessage());
        }
        for (AgentActivityVO vo : activities) {
            if (vo.getAgentName() == null && vo.getAgentId() != null) {
                vo.setAgentName(names.get(vo.getAgentId()));
            }
        }
    }

    /**
     * 批量加载调用方会话名称（一次 DB 往返）。
     * <p>纵深防御：SQL 限定 {@code user_id = ?}，即使上游归属过滤有疏漏也不会泄露他人会话名。</p>
     *
     * @param userId      当前用户 id（非空）
     * @param delegations 委托快照（可为 null）
     * @return conversationId → name（查不到的不放入 map）
     */
    private Map<Long, String> loadConversationNames(Long userId, List<DelegationSnapshot> delegations) {
        Map<Long, String> names = new HashMap<>();
        if (userId == null || delegations == null || delegations.isEmpty()) {
            return names;
        }
        List<Long> ids = new ArrayList<>();
        for (DelegationSnapshot d : delegations) {
            if (d == null || d.getCallerConversationId() == null) continue;
            if (!ids.contains(d.getCallerConversationId())) {
                ids.add(d.getCallerConversationId());
            }
        }
        if (ids.isEmpty()) {
            return names;
        }
        try {
            StringBuilder in = new StringBuilder();
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) in.append(',');
                in.append('?');
            }
            List<Object> args = new ArrayList<>();
            args.add(userId);
            args.addAll(ids);
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, name FROM conversation WHERE user_id = ? AND id IN (" + in + ")", args.toArray());
            for (Map<String, Object> row : rows) {
                Long id = num(row.get("id"));
                String name = str(row.get("name"));
                if (id != null) {
                    names.put(id, name);
                }
            }
        } catch (Exception e) {
            log.warn("[AgentActivity] 批量查询调用方会话名称失败（忽略）: userId={}, err={}", userId, e.getMessage());
        }
        return names;
    }

    private AgentActivitySnapshotVO emptySnapshot() {
        AgentActivitySnapshotVO snapshot = new AgentActivitySnapshotVO();
        snapshot.setGeneratedAt(TS.format(LocalDateTime.now()));
        snapshot.setTs(System.currentTimeMillis());
        snapshot.setRunningCount(0);
        snapshot.setDelegationCount(0);
        snapshot.setActivities(new ArrayList<>());
        return snapshot;
    }

    // ==================== 内部：类型转换 ====================

    private String format(LocalDateTime time) {
        return time == null ? null : TS.format(time);
    }

    private long toMillis(LocalDateTime time) {
        return time.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private LocalDateTime dateTime(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDateTime ldt) return ldt;
        if (o instanceof Timestamp ts) return ts.toLocalDateTime();
        if (o instanceof java.util.Date d) return new Timestamp(d.getTime()).toLocalDateTime();
        return null;
    }

    private String str(Object o) {
        return o != null ? o.toString() : null;
    }

    private Long num(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private Integer intNum(Object o) {
        return o instanceof Number n ? n.intValue() : null;
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        String oneLine = s.replaceAll("\\s+", " ").trim();
        return oneLine.length() > max ? oneLine.substring(0, max) + "…" : oneLine;
    }
}
