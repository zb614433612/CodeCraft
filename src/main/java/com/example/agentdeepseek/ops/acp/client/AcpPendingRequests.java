package com.example.agentdeepseek.ops.acp.client;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 方向 B 出向请求的「id → 等待表」。
 *
 * <p>读线程只做 `读一行 → 解析 → 完成对应 future`；**等待方不占读线程**（超时由
 * {@code acp-client-timer} 兜，见 {@link AcpConnection#sendRequest}）。</p>
 */
public final class AcpPendingRequests {

    private final AtomicLong seq = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();

    public long nextId() {
        return seq.incrementAndGet();
    }

    public CompletableFuture<JsonNode> register(long id) {
        CompletableFuture<JsonNode> f = new CompletableFuture<>();
        pending.put(id, f);
        return f;
    }

    /** 收到响应（result 树；error 情形由调用方转成异常后调 {@link #fail}） */
    public void complete(long id, JsonNode result) {
        CompletableFuture<JsonNode> f = pending.remove(id);
        if (f != null) {
            f.complete(result);
        }
    }

    public void fail(long id, Throwable error) {
        CompletableFuture<JsonNode> f = pending.remove(id);
        if (f != null) {
            f.completeExceptionally(error);
        }
    }

    /** 进程退出 / 连接关闭：所有等待中的请求一起失败（不留下悬挂） */
    public void failAll(Throwable error) {
        for (Long id : pending.keySet()) {
            fail(id, error);
        }
    }

    public void timeout(long id) {
        fail(id, new TimeoutException("等待外部 Agent 响应超时"));
    }

    public int size() {
        return pending.size();
    }
}
