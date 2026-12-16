package com.example.agentdeepseek.util;

import java.util.Map;

/**
 * assistant 消息 {@code reasoning_content} 回传策略（全局唯一收口点）
 *
 * <h3>为什么必须有这个类</h3>
 * <p>
 * DeepSeek 在 <b>thinking 模式</b>（尤其请求体携带 {@code tools} 时）会对历史消息做<b>强校验</b>：
 * 只要有一条 assistant 消息缺少 {@code reasoning_content} 字段，就直接返回 400：
 * </p>
 * <pre>
 * The `reasoning_content` in the thinking mode must be passed back to the API.
 * </pre>
 * <p>
 * 官方文档：<a href="https://api-docs.deepseek.com/guides/thinking_mode">guides/thinking_mode</a>
 * </p>
 *
 * <h3>取值规则（上下文固定全量）</h3>
 * <p>
 * 上下文注入固定为全量模式：<b>字段始终存在，值一律为真实思考内容</b>（reasoning 为 null 时写空串占位）。
 * 历史注入、当前工具循环、兜底补齐三条路径必须用同一套规则，保证同一条消息在任何一次请求里形态一致
 * （前缀缓存命中的前提）。
 * </p>
 *
 * <p><b>注意</b>：{@code reasoning_content} 为空的 assistant 消息同样要写入空串 ——
 * 模型在长工具链后段有时只返回裸 tool_call、不带任何思考内容，
 * 此时「字段缺失」一样会触发 400。</p>
 */
public final class ReasoningPassback {

    /** 字段名常量：避免各处字符串字面量漂移 */
    public static final String FIELD = "reasoning_content";

    private ReasoningPassback() {
    }

    /**
     * 写入「本轮工具循环」的 assistant 消息：字段一定存在，值取真实思考内容。
     *
     * @param message   目标消息（调用方需已设置 {@code role=assistant}）
     * @param reasoning 模型本轮返回的思考内容；为 {@code null} 时写入空串（字段不能缺）
     */
    public static void putCurrentTurn(Map<String, Object> message, String reasoning) {
        putHistory(message, reasoning);
    }

    /**
     * 写入「历史」assistant 消息：字段一定存在，值取真实思考内容。
     *
     * @param message   目标消息（调用方需已设置 {@code role=assistant}）
     * @param reasoning DB 中保存的思考内容（可为 null / 空）
     */
    public static void putHistory(Map<String, Object> message, String reasoning) {
        if (message == null) {
            return;
        }
        message.put(FIELD, reasoning != null ? reasoning : "");
    }

    /**
     * 判断消息是否为「需要补齐字段」的 assistant 消息（role=assistant 且缺字段）。
     * <p>
     * 供最终发送前的兜底净化器使用：任何路径漏写都会被补成空串，
     * 作为「400 不再复发」的最后一道防线。
     * </p>
     */
    public static boolean needsPadding(Map<String, Object> message) {
        return message != null
                && "assistant".equals(message.get("role"))
                && !message.containsKey(FIELD);
    }
}
