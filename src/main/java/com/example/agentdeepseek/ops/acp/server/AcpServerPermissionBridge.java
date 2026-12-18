package com.example.agentdeepseek.ops.acp.server;

import com.example.agentdeepseek.ops.acp.protocol.AcpMethods;
import com.example.agentdeepseek.ops.acp.protocol.JsonRpcMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 方向 A 的「权限请求桥」：把后端 {@code ask_user(permission)} 变成 ACP 的
 * {@code session/request_permission}，再把客户端的回答送回后端。
 *
 * <p><b>硬规则（A-02）</b>：客户端回答只有两种——{@code allow_once} → approve、
 * 其它（{@code reject_once} / 取消 / 超时 / 报错）→ reject。<b>没有 allow_always</b>：
 * 那等于给会话开「会话级免检」，会绕过「越界路径 / 受保护目录必确认」。</p>
 *
 * <p>线程：回答写回走 {@code acp-bridge-answer}（1 个线程）；超时由 {@code acp-bridge-timer} 兜。
 * 本类<b>不阻塞读线程</b>（SSE 读完继续读，审批是异步的，不会死锁）。</p>
 */
public final class AcpServerPermissionBridge {

    /** 把一条出向报文写回客户端（由 Endpoint 提供，内部已保证单写者） */
    public interface Sender {
        void send(JsonRpcMessage msg);
    }

    private final AcpBridgeClient client;
    private final AcpServerEventTranslator translator;
    private final Sender sender;
    private final int timeoutSec;

    /** 出向请求 id → 后端 uuid */
    private final Map<String, String> requestToUuid = new ConcurrentHashMap<>();
    /** 后端 uuid → 等待中的回答 */
    private final Map<String, CompletableFuture<Boolean>> answers = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();

    private final ThreadPoolExecutor answerPool;
    private final ScheduledThreadPoolExecutor timer;

    public AcpServerPermissionBridge(AcpBridgeClient client, AcpServerEventTranslator translator,
                                     Sender sender, int timeoutSec) {
        this.client = client;
        this.translator = translator;
        this.sender = sender;
        this.timeoutSec = timeoutSec <= 0 ? 120 : timeoutSec;
        AtomicInteger n = new AtomicInteger();
        this.answerPool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), r -> {
                    Thread t = new Thread(r, "acp-bridge-answer-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.timer = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "acp-bridge-perm-timer");
            t.setDaemon(true);
            return t;
        });
        this.timer.setRemoveOnCancelPolicy(true);
    }

    /** 发一次 {@code session/request_permission} 并登记等待（不阻塞） */
    public void ask(String sessionKey, AcpServerEventTranslator.PermissionAsk ask, String toolCallId) {
        String requestId = "perm-" + seq.incrementAndGet();
        sender.send(translator.buildPermissionRequest(TextNode.valueOf(requestId),
                sessionKey, ask, toolCallId));
        requestToUuid.put(requestId, ask.uuid());

        CompletableFuture<Boolean> future = new CompletableFuture<>();
        answers.put(ask.uuid(), future);
        timer.schedule(() -> future.complete(Boolean.FALSE), timeoutSec, TimeUnit.SECONDS);
        future.whenComplete((approved, err) -> {
            boolean allow = Boolean.TRUE.equals(approved);
            requestToUuid.values().removeIf(ask.uuid()::equals);
            answers.remove(ask.uuid());
            try {
                answerPool.submit(() -> writeBack(ask.uuid(), allow));
            } catch (Exception e) {
                System.err.println("[acp-bridge] 提交权限回答任务失败: " + e.getMessage());
            }
        });
    }

    /** 客户端回答了某个权限请求（RESPONSE 报文） */
    public void onResponse(JsonRpcMessage msg) {
        String requestId = msg.idText();
        String uuid = requestToUuid.remove(requestId);
        if (uuid == null) {
            return;   // 不是我们发出的请求（或已超时）：忽略
        }
        boolean allowOnce = false;
        if (msg.result() != null) {
            JsonNode outcome = msg.result().path("outcome");
            if ("selected".equals(outcome.path("outcome").asText())) {
                allowOnce = AcpMethods.OPTION_ALLOW_ONCE.equals(outcome.path("optionId").asText());
            }
        }
        CompletableFuture<Boolean> future = answers.get(uuid);
        if (future != null) {
            future.complete(allowOnce);
        }
    }

    /** 取消 / 进程退出：全部挂起的问答按「拒绝」收尾（RA-5 / RA-6） */
    public void rejectAllPending() {
        answers.values().forEach(f -> f.complete(Boolean.FALSE));
    }

    public void shutdown() {
        rejectAllPending();
        answerPool.shutdownNow();
        timer.shutdownNow();
    }

    private void writeBack(String uuid, boolean allow) {
        try {
            client.answerPermission(uuid, allow);
        } catch (IOException e) {
            System.err.println("[acp-bridge] 回写权限回答失败: " + e.getMessage());
        }
    }
}
