package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.model.dto.PendingQuestion;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 待处理问题存储
 * 管理所有正在等待用户回答的问题
 */
@Slf4j
@Component
public class PendingQuestionStore {

    private final ConcurrentHashMap<String, PendingQuestion> store = new ConcurrentHashMap<>();

    /** 问题 TTL：5 分钟 */
    private static final long TTL_MS = 5 * 60 * 1000;

    public void put(String uuid, PendingQuestion pendingQuestion) {
        store.put(uuid, pendingQuestion);
        log.debug("存储待处理问题: uuid={}, question={}", uuid, pendingQuestion.getQuestion());
    }

    /**
     * 创建并登记一条待处理问题（跨域调用方使用：无需依赖 PendingQuestion 类型）。
     */
    public void open(String uuid, String question, Long conversationId) {
        put(uuid, new PendingQuestion(uuid, question, conversationId));
    }

    /**
     * 以回答完成指定问题的等待（跨域调用方使用）。
     *
     * @return true=本次确实完成了等待；false=问题不存在、已超时或已被回答
     */
    public boolean answer(String uuid, String answer) {
        PendingQuestion pq = get(uuid);
        if (pq == null) {
            return false;
        }
        return pq.getFuture().complete(answer);
    }

    /**
     * 阻塞等待指定问题的回答（跨域调用方使用）。
     *
     * @throws InterruptedException 等待线程被中断
     * @throws ExecutionException   Future 异常完成
     * @throws TimeoutException     等待超时
     */
    public String awaitAnswer(String uuid, long timeout, TimeUnit unit)
            throws InterruptedException, ExecutionException, TimeoutException {
        PendingQuestion pq = get(uuid);
        if (pq == null) {
            throw new IllegalStateException("待处理问题不存在或已超时: " + uuid);
        }
        return pq.getFuture().get(timeout, unit);
    }

    public PendingQuestion get(String uuid) {
        PendingQuestion pq = store.get(uuid);
        if (pq == null) return null;
        if (System.currentTimeMillis() - pq.getCreatedAt() > TTL_MS) {
            store.remove(uuid);
            log.warn("待处理问题已超时: uuid={}", uuid);
            return null;
        }
        return pq;
    }

    public void remove(String uuid) {
        store.remove(uuid);
    }

    /**
     * 移除某会话的全部待处理问题（任务被取消时调用，2026-12-07 补）。
     *
     * <p>不清理的话，已取消的任务仍会阻塞在等待 future 上；用户之后点「批准」，
     * 该任务会在取消检查点之外继续执行受限工具（取消形同虚设）。</p>
     *
     * @return 被移除的问题数
     */
    public int removeByConversation(Long conversationId) {
        if (conversationId == null) {
            return 0;
        }
        int before = store.size();
        store.values().removeIf(pq -> conversationId.equals(pq.getConversationId()));
        return before - store.size();
    }

    /** 清理所有超时问题 */
    public void cleanup() {
        long now = System.currentTimeMillis();
        store.values().removeIf(pq -> now - pq.getCreatedAt() > TTL_MS);
    }
}
