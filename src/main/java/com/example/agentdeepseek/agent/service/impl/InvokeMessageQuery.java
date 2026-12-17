package com.example.agentdeepseek.agent.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 委托进度与结果的消息/任务查询（批次 10d-3b 从 {@code AgentInvokeServiceImpl} 抽出）。
 *
 * <h3>为什么抽出来</h3>
 * <p>这 11 个方法全是 {@code JdbcTemplate} 查询 + 结果整形，没有任何状态、也不改变任何东西。
 * 留在 1340 行的 service 里时，它们既难单独测（要起 service 的 8 个依赖），
 * 又让 service 读起来像是在做两种事：调度委托，（顺带）查库拼文案。</p>
 *
 * <h3>几条容易踩的约定（都来自真实故障）</h3>
 * <ol>
 *   <li><b>role 列存的是枚举名（大写）</b>：{@code conversation_message.role} 经 EnumTypeHandler
 *       存为 {@code 'TOOL'} / {@code 'ASSISTANT'}。H2 比较<b>大小写敏感</b>，写成小写会静默查不到；
 *       {@link #maxUserMessageId} 用 {@code UPPER(role) = 'USER'} 是历史写法，效果等价。</li>
 *   <li><b>所有查询都带 {@code id > baselineMsgId} / {@code id > baselineTaskId}</b>：
 *       只认「本次调用之后」产生的新行。少这个条件就会把上次委托的结果当成本次结果
 *       （continue_session 复用会话时尤其明显）。</li>
 *   <li><b>查询失败一律降级返回 null / 0 / 空列表，不抛异常</b>：
 *       进度查询失败不该让整个委托失败，poll 只是「顺便看看进展」。</li>
 *   <li><b>最终答复取最后一条 assistant</b>，content 优先、reasoning 兜底 ——
 *       工具循环跑到最后一步时，答复可能只有 reasoning 落库、content 为空。</li>
 * </ol>
 */
@Slf4j
@Component
public class InvokeMessageQuery {

    /** 工具轨迹摘要：每条截断字符数 */
    private static final int TRACE_PER_LINE_CHARS = 300;
    /** 工具轨迹摘要：最多几条 */
    private static final int TRACE_MAX_LINES = 20;
    /** 工具轨迹全文：总长上限 */
    private static final int TRACE_FULL_MAX_CHARS = 20000;

    private final JdbcTemplate jdbcTemplate;

    public InvokeMessageQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ==================== 任务行 / 进度 ====================

    /**
     * 查询指定会话在 baselineTaskId 之后创建的最新任务行（防读到历史旧行）；无新行返回 null。
     *
     * <p>created_at / event_count 供「运行中进度快照」使用。</p>
     */
    public Map<String, Object> queryTaskRowAfter(Long conversationId, Long baselineTaskId) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, status, error_message, created_at, event_count FROM agent_task "
                            + "WHERE conversation_id = ? AND id > ? ORDER BY id DESC LIMIT 1",
                    conversationId, baselineTaskId != null ? baselineTaskId : 0L);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.warn("[AgentInvoke] 查询任务状态失败: conversationId={}, err={}", conversationId, e.getMessage());
            return null;
        }
    }

    /**
     * 运行中进度快照：已运行时长 + 事件数 + 最近动作 + 等待建议。
     *
     * <p>目的是让 A 的查询有信息量，而不是反复看到「仍在执行中」这种空转答复。</p>
     */
    public String buildRunningProgress(InvokeRecord record, Map<String, Object> row, Long baselineMsgId) {
        StringBuilder sb = new StringBuilder();
        sb.append("⏳ 智能体 B「").append(record.targetAgentName).append("」任务仍在执行中\n");
        sb.append("【调用 ID】").append(record.callId).append("\n");
        sb.append("【B 会话 ID】").append(record.sessionId).append("\n");
        Long taskId = num(row.get("id"));
        sb.append("【进度】已运行 ").append(formatElapsed(elapsedSinceRow(row.get("created_at"), record.createdAt)));
        if (taskId != null) {
            sb.append("（任务 ").append(taskId).append("）");
        }
        Object eventCount = row.get("event_count");
        if (eventCount != null) {
            sb.append(" · 事件数 ").append(eventCount);
        }
        sb.append("\n");
        String action = queryLatestToolAction(record.sessionId, baselineMsgId);
        if (action != null && !action.isBlank()) {
            sb.append("【最近动作】").append(truncate(action, 150)).append("\n");
        }
        /*
          2026-12-17：连续无进展判定。把「事件数 + 最近动作」当作进度签名，与上一次 poll 对比：
          连续无变化时在结果里明确提示——A 可据此判断「B 可能卡住」，主动 action=cancel 取消后重新委托。
          （是否结束由 A 自行决定，这里只提供判断依据与建议，不自动取消。）
         */
        String signature = "ev=" + (eventCount == null ? "-" : eventCount)
                + "|act=" + (action == null ? "" : action);
        if (record.lastProgressSignature != null) {
            if (record.lastProgressSignature.equals(signature)) {
                record.noProgressPolls++;
                sb.append("【进展】⚠️ 与上次查询相比无任何新进展（连续 ").append(record.noProgressPolls).append(" 次）\n");
                if (record.noProgressPolls >= 2) {
                    sb.append("【判断】连续 ").append(record.noProgressPolls).append(" 次 poll 无新进展，B 可能已卡住。")
                            .append("如判定卡住：agent_invoke action=cancel call_id=").append(record.callId)
                            .append("（或 session_id=").append(record.sessionId).append("）取消，再重新委托")
                            .append("（create_session 重做，或 continue_session 让 B 带着现状续跑）\n");
                }
            } else {
                record.noProgressPolls = 0;
                sb.append("【进展】✅ 与上次查询相比有新进展\n");
            }
        } else {
            record.noProgressPolls = 0;
        }
        record.lastProgressSignature = signature;
        sb.append("【建议】稍后再 poll；或 poll wait_sec=60 等待（任务完成会立即返回，无需空转轮询）");
        if (record.degraded) {
            sb.append("\n【注意】内存调用记录缺失，按会话最新任务/最近委托消息近似查询——多任务历史时请核对");
        }
        return sb.toString();
    }

    /** 距任务行创建时间的已运行秒数（created_at 不可解析时回退到内存记录创建时间） */
    public long elapsedSinceRow(Object createdAt, long fallbackStartMs) {
        try {
            if (createdAt instanceof java.sql.Timestamp ts) {
                return Math.max(0, (System.currentTimeMillis() - ts.getTime()) / 1000);
            }
            if (createdAt instanceof java.time.LocalDateTime ldt) {
                return Math.max(0, java.time.Duration.between(ldt, java.time.LocalDateTime.now()).getSeconds());
            }
        } catch (Exception ignored) {
        }
        return Math.max(0, (System.currentTimeMillis() - fallbackStartMs) / 1000);
    }

    /** 秒数友好格式化（90 → 「1 分 30 秒」） */
    public String formatElapsed(long sec) {
        if (sec < 60) return sec + " 秒";
        if (sec < 3600) return (sec / 60) + " 分 " + (sec % 60) + " 秒";
        return (sec / 3600) + " 小时 " + ((sec % 3600) / 60) + " 分";
    }

    /** 最近一条 TOOL 消息（截断由调用方处理；无则 null）——B 的「当前在做什么」 */
    public String queryLatestToolAction(Long conversationId, Long baselineMsgId) {
        try {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT reasoning FROM conversation_message WHERE conversation_id = ? AND id > ? "
                            + "AND role = 'TOOL' AND reasoning IS NOT NULL AND reasoning <> '' ORDER BY id DESC LIMIT 1",
                    String.class, conversationId, baselineMsgId != null ? baselineMsgId : 0L);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.warn("[AgentInvoke] 查询最近工具动作失败: conversationId={}, err={}", conversationId, e.getMessage());
            return null;
        }
    }

    // ==================== 基线 ====================

    /** 会话当前最大任务 id（await/poll 基线：只认本次调用之后的新行） */
    public Long maxTaskId(Long conversationId) {
        try {
            Long max = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(id), 0) FROM agent_task WHERE conversation_id = ?",
                    Long.class, conversationId);
            return max != null ? max : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    public Long maxMessageId(Long conversationId) {
        try {
            Long max = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(id), 0) FROM conversation_message WHERE conversation_id = ?",
                    Long.class, conversationId);
            return max != null ? max : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 会话最后一条 USER 消息 id（降级记录的委托指令边界近似） */
    public Long maxUserMessageId(Long conversationId) {
        try {
            Long max = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(MAX(id), 0) FROM conversation_message WHERE conversation_id = ? AND UPPER(role) = 'USER'",
                    Long.class, conversationId);
            return max != null ? max : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    // ==================== 结果 ====================

    /**
     * 最终答复：注入点之后最后一条 assistant 消息（content 优先，reasoning 兜底）。
     *
     * <p>工具循环跑到最后一步时，答复可能只有 reasoning 落库、content 为空。
     * role 列存枚举名（大写 'ASSISTANT'），H2 大小写敏感，必须用大写匹配。</p>
     */
    public String queryFinalReply(Long conversationId, Long baselineMsgId) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT content, reasoning FROM conversation_message WHERE conversation_id = ? AND id > ? "
                            + "AND role = 'ASSISTANT' AND (content IS NOT NULL AND content <> '' "
                            + "OR reasoning IS NOT NULL AND reasoning <> '') ORDER BY id DESC LIMIT 1",
                    conversationId, baselineMsgId);
            if (rows.isEmpty()) {
                return null;
            }
            Map<String, Object> row = rows.get(0);
            String content = (String) row.get("content");
            String reasoning = (String) row.get("reasoning");
            if (content != null && !content.isBlank()) {
                return content;
            }
            if (reasoning != null && !reasoning.isBlank()) {
                return reasoning;
            }
            return null;
        } catch (Exception e) {
            log.warn("[AgentInvoke] 查询最终答复失败: conversationId={}, err={}", conversationId, e.getMessage());
            return null;
        }
    }

    /** 工具轨迹摘要：每条截断 300 字符、最多 20 条（role 列存枚举名 'TOOL'，大写匹配） */
    public List<String> queryToolTraceSummary(Long conversationId, Long baselineMsgId) {
        List<String> result = new ArrayList<>();
        try {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT reasoning FROM conversation_message WHERE conversation_id = ? AND id > ? "
                            + "AND role = 'TOOL' AND reasoning IS NOT NULL AND reasoning <> '' ORDER BY id ASC",
                    String.class, conversationId, baselineMsgId);
            for (String line : rows) {
                if (result.size() >= TRACE_MAX_LINES) {
                    result.add("…共 " + rows.size() + " 条工具调用，其余省略（scope=full 查看完整轨迹）");
                    break;
                }
                result.add(truncate(line, TRACE_PER_LINE_CHARS));
            }
        } catch (Exception e) {
            log.warn("[AgentInvoke] 查询工具轨迹失败: conversationId={}, err={}", conversationId, e.getMessage());
        }
        return result;
    }

    /** 工具轨迹全文（总长上限保护；role 列存枚举名 'TOOL'，大写匹配） */
    public List<String> queryToolTraceFull(Long conversationId, Long baselineMsgId) {
        List<String> result = new ArrayList<>();
        int total = 0;
        try {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT reasoning FROM conversation_message WHERE conversation_id = ? AND id > ? "
                            + "AND role = 'TOOL' AND reasoning IS NOT NULL AND reasoning <> '' ORDER BY id ASC",
                    String.class, conversationId, baselineMsgId);
            for (String line : rows) {
                if (total >= TRACE_FULL_MAX_CHARS) {
                    result.add("…轨迹总长超限（" + TRACE_FULL_MAX_CHARS + " 字符），已截断");
                    break;
                }
                String t = line;
                if (t.length() > 3000) {
                    t = t.substring(0, 3000) + "…";
                }
                result.add(t);
                total += t.length();
            }
        } catch (Exception e) {
            log.warn("[AgentInvoke] 查询工具轨迹失败: conversationId={}, err={}", conversationId, e.getMessage());
        }
        return result;
    }

    // ==================== 结果整形工具（service 也在用） ====================

    /** 压缩空白并截断（进度/轨迹文案统一走这里，避免各写一套换行处理） */
    public String truncate(String s, int max) {
        if (s == null) return "";
        // 压缩空白便于阅读
        String oneLine = s.replaceAll("\\s+", " ").trim();
        return oneLine.length() > max ? oneLine.substring(0, max) + "…" : oneLine;
    }

    public String str(Object o) {
        return o != null ? o.toString() : null;
    }

    public Long num(Object o) {
        return o != null ? ((Number) o).longValue() : null;
    }
}