package com.example.agentdeepseek.util;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 上下文模式追踪（前缀监控附属，2026-12-08）。
 *
 * <p>前缀监控要比对「上一次请求 vs 本轮请求」，但有两类变化属于用户主动操作，不能当故障：
 * 压缩（历史被摘要替换）与<b>上下文模式切换</b>（full / balanced / compact）。
 * 本类只管后者：记住每个会话上一次生效的模式，供比对器在切档时清基线、跳过告警。</p>
 *
 * <p><b>为什么切档必须识别</b>：均衡/精简档会把历史 reasoning 置空、精简档还会把工具结果
 * 摘要化——消息形态整体不同，逐条比对必然报「改写型断裂」。而真实原因只是用户改了个设置，
 * 不识别就会在切档后第一轮产生假阳性，把真问题淹没。</p>
 *
 * <p><b>为什么独立成类</b>：比对器本身已承担「三档指纹 + 压缩识别 + 档案协作」，
 * 再叠加模式状态会让单文件越过规模红线。</p>
 */
class ContextModeTracker {

    /** conversationId → 上一次请求生效的模式值 */
    private final Map<Long, String> lastModes = new ConcurrentHashMap<>();

    /**
     * 是否与上一次不同。
     *
     * @param conversationId 会话 ID
     * @param mode           本次生效的模式值；null/空白表示调用方未提供，不判定（兼容旧链路）
     * @return true 表示模式变化
     */
    boolean changed(Long conversationId, String mode) {
        if (mode == null || mode.isBlank()) {
            return false;
        }
        String prev = lastModes.get(conversationId);
        return prev != null && !prev.equals(mode);
    }

    /** 记录本次模式（null/空白忽略；ConcurrentHashMap 不接受 null 值） */
    void put(Long conversationId, String mode) {
        if (mode != null && !mode.isBlank()) {
            lastModes.put(conversationId, mode);
        }
    }

    void remove(Long conversationId) {
        lastModes.remove(conversationId);
    }

    void clear() {
        lastModes.clear();
    }
}
