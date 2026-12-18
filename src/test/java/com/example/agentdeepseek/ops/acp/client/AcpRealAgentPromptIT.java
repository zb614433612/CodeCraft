package com.example.agentdeepseek.ops.acp.client;

import com.example.agentdeepseek.agent.model.dto.DelegateProgressEvent;
import com.example.agentdeepseek.agent.service.SubAgentProgressService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 ACP 适配器的 prompt 级往返（2026-12-17 二期 AC5 补充验证）。
 *
 * <p><b>默认不跑</b>：类名以 {@code IT} 结尾，surefire 默认 include 不含它；且带
 * {@link Assumptions#assumeTrue} 守卫 —— 必须显式给 {@code -Dacp.real.agent=<可执行文件绝对路径>}
 * 才执行。<b>不会干扰 CI / 既有 632 例</b>。</p>
 *
 * <pre>
 * mvn -DskipFrontend=true test -Dtest=AcpRealAgentPromptIT ^
 *     -Dacp.real.agent="C:\Users\61443\AppData\Roaming\npm\claude-agent-acp.cmd"
 * </pre>
 *
 * <p>走的是**产品真实类**（{@code AcpConnection} / {@code AcpClientHandshake} / {@code AcpClientSession} /
 * {@code AcpPermissionGate}），只把两处外侧桩掉：进度事件收集器（打印到控制台）与权限审批（**一律自动拒绝**，
 * 不会让它写文件或执行命令）。提示词极简、不触发工具；整轮 90s 看门狗，超时只 fail 不挂死。</p>
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS)
class AcpRealAgentPromptIT {

    private static final String CMD_PROP = "acp.real.agent";
    private static final String CWD_PROP = "acp.real.cwd";
    private static final String PROMPT_PROP = "acp.real.prompt";
    private static final int PROMPT_TIMEOUT_SEC = 90;

    @Test
    @DisplayName("真实适配器：initialize → session/new → session/prompt → session/update → stopReason")
    void realAgentPromptRoundTrip() throws Exception {
        String cmd = System.getProperty(CMD_PROP);
        Assumptions.assumeTrue(cmd != null && !cmd.isBlank(),
                "未提供 -Dacp.real.agent=<可执行文件绝对路径>，跳过真实适配器联调");

        String workDir = System.getProperty(CWD_PROP, System.getProperty("user.dir"));
        String prompt = System.getProperty(PROMPT_PROP, "Reply with exactly one word: PONG");

        AcpProperties props = new AcpProperties();
        props.setClientIoThreads(4);
        props.setClientWriteQueue(128);
        AcpClientExecutors executors = new AcpClientExecutors(props);

        AcpAgentConfig cfg = new AcpAgentConfig();
        cfg.setId(9001L);
        cfg.setName("claude-agent-acp(it)");
        cfg.setCommand(cmd);
        cfg.setArgs("[]");
        cfg.setWorkDir(workDir);
        cfg.setPermissionLevel("MANUAL");
        cfg.setConnectTimeoutSec(30);
        cfg.setTaskTimeoutSec(PROMPT_TIMEOUT_SEC);
        cfg.setEnabled(true);

        AcpConnection conn = new AcpConnection(cfg, executors);
        List<String> notifLog = new CopyOnWriteArrayList<>();
        List<String> reverseLog = new CopyOnWriteArrayList<>();
        List<DelegateProgressEvent> events = new CopyOnWriteArrayList<>();
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicReference<String> finalStatus = new AtomicReference<>();
        AtomicReference<String> finalError = new AtomicReference<>();

        SubAgentProgressService progress = new SubAgentProgressService() {
            @Override
            public void emit(Long callerConversationId, DelegateProgressEvent event) {
                events.add(event);
            }

            @Override
            public boolean hasChannel(Long callerConversationId) {
                return true;
            }
        };

        try {
            conn.start();
            System.out.println("[IT] 已拉起子进程 pid=" + conn.pid() + " cmd=" + cmd);

            AcpClientHandshake.HandshakeResult hs = AcpClientHandshake.connect(conn, cfg);
            // handshake 内部已严格校验 protocolVersion == 1，走到这里说明对方回的正是 1
            System.out.println("[IT] 握手通过（对方 protocolVersion=1，本端 CURRENT=1）: sessionId=" + hs.sessionId()
                    + " agentName=" + hs.agentName()
                    + " state=" + conn.state());

            AcpPermissionGate gate = new AcpPermissionGate(conn, "it-call-1", workDir, "MANUAL",
                    (kind, title, detail, allowAlwaysInTask) -> {
                        System.out.println("[IT] 权限请求 → 自动拒绝: kind=" + kind
                                + " allowAlwaysInTask=" + allowAlwaysInTask
                                + " title=" + title + " detail=" + String.valueOf(detail).replace('\n', ' '));
                        return CompletableFuture.completedFuture(Boolean.FALSE);
                    });

            AcpClientSession session = new AcpClientSession("it-call-1", hs.agentName(), hs.sessionId(), 1L,
                    conn, progress,
                    (s, status, error) -> {
                        finalStatus.set(status);
                        finalError.set(error);
                        terminal.countDown();
                    },
                    gate, PROMPT_TIMEOUT_SEC);

            conn.setReverseHandler(msg -> {
                reverseLog.add(msg.method());
                gate.accept(msg);
            });
            conn.setNotificationHandler(msg -> {
                String upd = msg.params() == null ? ""
                        : msg.params().path("update").path("sessionUpdate").asText("");
                notifLog.add(msg.method() + (upd.isEmpty() ? "" : ":" + upd));
                session.onNotification(msg);
            });

            long t0 = System.currentTimeMillis();
            session.startPrompt(prompt);
            boolean done = terminal.await(PROMPT_TIMEOUT_SEC, TimeUnit.SECONDS);
            long elapsedMs = System.currentTimeMillis() - t0;

            // ---- 汇总打印（真实输出摘要）----
            Map<String, Integer> counts = new TreeMap<>();
            for (String m : notifLog) {
                counts.merge(m, 1, Integer::sum);
            }
            StringBuilder text = new StringBuilder();
            for (DelegateProgressEvent e : events) {
                if (e.textDelta() != null) {
                    text.append(e.textDelta());
                }
            }
            System.out.println("[IT] ===== 结果摘要 =====");
            System.out.println("[IT] 提示词           = " + prompt);
            System.out.println("[IT] 终态             = " + finalStatus.get() + " (err=" + finalError.get() + ")");
            System.out.println("[IT] 耗时             = " + elapsedMs + " ms");
            System.out.println("[IT] 收到通知 method  = " + counts);
            System.out.println("[IT] 反向请求 method  = " + reverseLog);
            System.out.println("[IT] 进度事件条数     = " + events.size()
                    + "，首个 status=" + (events.isEmpty() ? "-" : events.get(0).status())
                    + "，末个 status=" + (events.isEmpty() ? "-" : events.get(events.size() - 1).status()));
            System.out.println("[IT] 累计文本增量     = " + text.toString().replace('\n', ' '));
            System.out.println("[IT] 子进程仍存活     = " + (conn.pid() != null
                    && ProcessHandle.of(conn.pid()).map(ProcessHandle::isAlive).orElse(false)));

            assertTrue(done, "90s 内未收到终态；已收到通知=" + counts + " 反向请求=" + reverseLog);
            assertEquals("COMPLETED", finalStatus.get(),
                    "终态应为 COMPLETED（err=" + finalError.get() + "，通知=" + counts + "）");
            assertTrue(conn.pid() != null, "应能拿到子进程 PID");
        } finally {
            try {
                conn.close();     // 关 stdin → destroy → 3s → forcibly（不残留进程）
            } catch (Exception ignored) {
                // 清理失败不影响断言
            }
            executors.shutdown();
        }
    }
}
