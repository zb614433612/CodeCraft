package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部 ACP 任务的运行态快照登记表（2026-12-17，BUG-08）。
 *
 * <p>为什么要有它：外部任务没有 B 会话、没有 {@code agent_task} 行，{@code agent_invoke poll}
 * 无法像内部委托那样读库 —— 只能读这份内存快照（**文本 = 外部 Agent 的累计输出**）。</p>
 *
 * <p>从 {@link AcpClientManager} 抽出来的原因：管理器已经接近 400 行红线（AGENTS.md §8）。</p>
 *
 * <p>❗ 进程内状态：重启即丢（poll 会如实回「任务不在内存中」）；快照保留 30 分钟。</p>
 */
public final class AcpExternalTaskRegistry {

    /** 文本累计上限（poll 返回的文本不能无限长） */
    private static final int TEXT_CAP = 8000;
    /** 快照保留时长：超过则在下次登记时清理 */
    private static final long TTL_MS = 30 * 60 * 1000L;

    /** 外部任务快照（只读视图，给 poll 用） */
    public record View(String callId, Long acpConfigId, String agentName, String status,
                       String text, String error, long elapsedSec) {
    }

    private static final class State {
        final String callId;
        final Long acpConfigId;
        final String agentName;
        final StringBuilder text = new StringBuilder();
        volatile String status = "INVOKED";
        volatile String error;
        volatile long elapsedSec;
        final long createdAt = System.currentTimeMillis();

        State(String callId, Long acpConfigId, String agentName) {
            this.callId = callId;
            this.acpConfigId = acpConfigId;
            this.agentName = agentName;
        }
    }

    private final Map<String, State> tasks = new ConcurrentHashMap<>();

    /**
     * 登记一次外部任务，并返回「包了一层的进度发射器」。
     *
     * <p>包的一层只干两件事：把 {@code textDelta} 累下来（供 poll 返回文本）、把 {@code status/elapsedSec}
     * 记下来；**转发给下游原样不动**（SSE {@code delegate_progress} 的语义不受影响）。</p>
     */
    public SubAgentProgressService wrap(String callId, Long acpConfigId, String agentName,
                                        SubAgentProgressService downstream) {
        purgeStale();
        State st = new State(callId, acpConfigId, agentName);
        tasks.put(callId, st);
        // 不能写成 lambda：SubAgentProgressService 有 emit + hasChannel 两个抽象方法（不是函数式接口）
        return new SubAgentProgressService() {
            @Override
            public void emit(Long cid, DelegateProgressEvent ev) {
                if (ev != null) {
                    if (ev.status() != null) {
                        st.status = ev.status();
                    }
                    st.elapsedSec = ev.elapsedSec();
                    if (ev.textDelta() != null && !ev.textDelta().isEmpty()) {
                        synchronized (st.text) {
                            st.text.append(ev.textDelta());
                            if (st.text.length() > TEXT_CAP) {
                                st.text.delete(0, st.text.length() - TEXT_CAP);
                            }
                        }
                    }
                }
                if (downstream != null) {
                    downstream.emit(cid, ev);
                }
            }

            @Override
            public boolean hasChannel(Long cid) {
                return downstream == null || downstream.hasChannel(cid);
            }
        };
    }

    /** 终态回填（任务结束时调） */
    public void finish(String callId, String status, String error, long elapsedSec) {
        State st = callId == null ? null : tasks.get(callId);
        if (st == null) {
            return;
        }
        st.status = status == null ? "FAILED" : status;
        st.error = error;
        st.elapsedSec = elapsedSec;
    }

    /** 取快照（null = 内存里没有该任务） */
    public View get(String callId) {
        State st = callId == null ? null : tasks.get(callId);
        if (st == null) {
            return null;
        }
        String text;
        synchronized (st.text) {
            text = st.text.toString();
        }
        return new View(st.callId, st.acpConfigId, st.agentName, st.status, text, st.error, st.elapsedSec);
    }

    /** 清掉过期快照（超过 30 分钟） */
    public void purgeStale() {
        long cutoff = System.currentTimeMillis() - TTL_MS;
        tasks.entrySet().removeIf(e -> e.getValue().createdAt < cutoff);
    }

    /** 仅供测试：直接设置文本/状态，避免起真子进程 */
    void putForTest(String callId, Long acpConfigId, String agentName, String status, String text,
                    String error, long elapsedSec) {
        State st = new State(callId, acpConfigId, agentName);
        st.status = status;
        st.error = error;
        st.elapsedSec = elapsedSec;
        if (text != null) {
            st.text.append(text);
        }
        tasks.put(callId, st);
    }

    /** 仅供测试：把一条进度事件喂给快照（验证累加逻辑） */
    void acceptForTest(String callId, DelegateProgressEvent ev) {
        State st = tasks.get(callId);
        if (st == null || ev == null) {
            return;
        }
        if (ev.status() != null) {
            st.status = ev.status();
        }
        st.elapsedSec = ev.elapsedSec();
        if (ev.textDelta() != null) {
            synchronized (st.text) {
                st.text.append(ev.textDelta());
            }
        }
    }
}
