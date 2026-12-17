package com.example.agentdeepseek.tool.desktop;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按住不放的键账本（{@code key_down} / {@code key_up} / {@code release_held} 用）。
 *
 * <p><b>为什么要有账本</b>：{@code key_down} 按下后不释放，键就一直是按下状态——
 * 之后所有输入都会被它「粘住」（例如按住 Ctrl 时再点一下就是 Ctrl+点）。所以必须记住
 * 「这个会话现在还按着哪些键」：成功回执里提醒模型释放、取消/失败时由工具自动释放。</p>
 *
 * <p>只记账，不解释键名：键名由 {@code DesktopControlTool#resolveKeyCode} 在释放时再解析一次
 * （键名→键码的映照表只存一份）。</p>
 */
@Component
public class DesktopHeldInputRegistry {

    /** 会话 → 仍按住的键名（小写规范化，按按下顺序保存） */
    private final Map<Long, Set<String>> held = new ConcurrentHashMap<>();

    /**
     * 记下「按住了这个键」。
     *
     * @param conversationId 会话ID（null 时忽略——没有会话就没有可清理的归属）
     * @param key            键名（大小写不敏感，内部统一小写保存）
     */
    public void hold(Long conversationId, String key) {
        if (conversationId == null || key == null || key.isBlank()) {
            return;
        }
        held.computeIfAbsent(conversationId, id -> Collections.synchronizedSet(new LinkedHashSet<>()))
                .add(normalize(key));
    }

    /**
     * 记下「这个键已经释放」。
     */
    public void release(Long conversationId, String key) {
        if (conversationId == null || key == null || key.isBlank()) {
            return;
        }
        Set<String> set = held.get(conversationId);
        if (set == null) {
            return;
        }
        set.remove(normalize(key));
        if (set.isEmpty()) {
            held.remove(conversationId, set);
        }
    }

    /**
     * 当前仍按住的键（快照副本；调用方可直接遍历）。
     */
    public List<String> heldKeys(Long conversationId) {
        Set<String> set = conversationId == null ? null : held.get(conversationId);
        if (set == null) {
            return List.of();
        }
        synchronized (set) {
            return new ArrayList<>(set);
        }
    }

    /**
     * 清空某会话的账本（调用方已经把这些键实际释放完了）。
     */
    public void clear(Long conversationId) {
        if (conversationId != null) {
            held.remove(conversationId);
        }
    }

    private static String normalize(String key) {
        return key.trim().toLowerCase(Locale.ROOT);
    }
}
