package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.util.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「可持久化表面」raw 估算护栏（2026-12-17）。
 *
 * <p>展示端从 DB 只能重建落库的那部分内容（system / 注入块 / user 文本 / assistant / tool），
 * 重建不出来的瞬态内容有两类：latest_reminder 合成行、user 消息里的图片/文件块。
 * 如果锥点只记完整 raw、展示端按持久化表面算增量，差值会系统性把这两类去掉 → 显示值偏低。
 * 因此请求侧必须用同一份「剔除瞬态」的口径算 base raw，与完整 raw 成对落进锥点。</p>
 */
class PersistedSurfaceRawTest {

    @DisplayName("瞬态内容（latest_reminder 行 / 图片文件块）不计入可持久化表面 raw")
    @Test
    void stripsTransientParts() {
        List<Map<String, Object>> full = new ArrayList<>();

        // latest_reminder 合成行：重建时才生成，DB 里没有独立行
        Map<String, Object> reminder = new LinkedHashMap<>();
        reminder.put("role", LLMClient.LATEST_REMINDER_ROLE);
        reminder.put("content", "{\"current_date\":\"2026-12-17\",\"user_timezone\":\"Asia/Shanghai\"}");
        full.add(reminder);

        // 带图片块的 user 消息：DB 里只存文本，图片块是重建时按 file_reference 拼回来的
        Map<String, Object> userWithImage = new LinkedHashMap<>();
        userWithImage.put("role", "user");
        List<Map<String, Object>> parts = new ArrayList<>();
        Map<String, Object> textBlock = new LinkedHashMap<>();
        textBlock.put("type", "text");
        textBlock.put("text", "看看这张图");
        parts.add(textBlock);
        Map<String, Object> imageBlock = new LinkedHashMap<>();
        imageBlock.put("type", "image_url");
        imageBlock.put("image_url", "data:image/png;base64,AAAA");
        parts.add(imageBlock);
        userWithImage.put("content", parts);
        full.add(userWithImage);

        // 普通文本消息（可持久化部分，必须保留）
        Map<String, Object> plainUser = new LinkedHashMap<>();
        plainUser.put("role", "user");
        plainUser.put("content", "普通提问：把上面的步骤整理成清单");
        full.add(plainUser);

        int fullRaw = TokenEstimator.estimateTotalRaw(full, null);
        int baseRaw = DeepSeekServiceImpl.estimatePersistedSurfaceRaw(full);

        assertTrue(baseRaw > 0, "可持久化表面 raw 不应为 0");
        assertTrue(baseRaw < fullRaw,
                "剔除 reminder 行与图片块后必须变小：full=" + fullRaw + " base=" + baseRaw);

        // 预期：仅剩两条消息（图片消息的文本块 + 普通提问），每条 4 结构开销
        List<Map<String, Object>> baseEquivalent = new ArrayList<>();
        Map<String, Object> t1 = new LinkedHashMap<>();
        t1.put("role", "user");
        t1.put("content", "看看这张图");
        baseEquivalent.add(t1);
        baseEquivalent.add(plainUser);
        assertEquals(TokenEstimator.estimateMessagesRaw(baseEquivalent), baseRaw);

        assertEquals(0, DeepSeekServiceImpl.estimatePersistedSurfaceRaw(null));
        assertEquals(0, DeepSeekServiceImpl.estimatePersistedSurfaceRaw(List.of()));
    }
}
