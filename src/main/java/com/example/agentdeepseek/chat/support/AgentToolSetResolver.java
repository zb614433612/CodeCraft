package com.example.agentdeepseek.chat.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体工具清单的解析规则（唯一实现）。
 *
 * <p><b>为什么抽出来</b>：这条规则原来写在「准备会话上下文」里（读配置 → 解析 JSON → 空则回退默认工具组），
 * 现在工具循环每一轮都要重新算一次清单（模型可能刚用 agent_config_manager 改了它）。
 * 两处各写一份必然漂移 —— 出现「准备时按 A 规则、循环里按 B 规则」的鬼故事，
 * 所以统一收在这里，两处都调它。</p>
 *
 * <h3>规则</h3>
 * <ol>
 *   <li>配置里的清单为空 / 是空串 / 解析失败 → 用默认工具组（= 「全部工具」）；</li>
 *   <li>能解析成数组 → 原样返回（顺序保留）；</li>
 *   <li>其余任何异常都不抛 —— 工具清单是主链路的必需输入，解析失败必须能兜底。</li>
 * </ol>
 */
public final class AgentToolSetResolver {

    private AgentToolSetResolver() {
        // 工具类，禁止实例化
    }

    /**
     * 解析智能体配置里存的工具清单，解析不出来就用默认工具组。
     *
     * @param storedToolNamesJson 数据库 agent_config.tool_names 的原文（可为 null / 空串）
     * @param defaultToolGroup    默认工具组（application.yml → code_agent_prompt.txt 那一组）
     * @param mapper              JSON 解析器
     * @return 工具名列表；永不返回 null（两端皆空时返回空列表）
     */
    public static List<String> resolve(String storedToolNamesJson, List<String> defaultToolGroup, ObjectMapper mapper) {
        List<String> fallback = defaultToolGroup == null ? List.of() : defaultToolGroup;
        if (storedToolNamesJson == null || storedToolNamesJson.trim().isEmpty()) {
            return new ArrayList<>(fallback);
        }
        try {
            List<?> parsed = mapper.readValue(storedToolNamesJson, List.class);
            if (parsed == null) {
                return new ArrayList<>(fallback);
            }
            List<String> result = new ArrayList<>(parsed.size());
            for (Object item : parsed) {
                if (item == null) {
                    continue;
                }
                String name = String.valueOf(item).trim();
                if (!name.isEmpty()) {
                    result.add(name);
                }
            }
            // 解析出空数组（历史脏数据）同样回退默认工具组：
            // 「一个工具都没有」不是任何一方的意图，而 NULL/空 的语义本来就是「用全部工具」
            return result.isEmpty() ? new ArrayList<>(fallback) : result;
        } catch (Exception e) {
            return new ArrayList<>(fallback);
        }
    }
}
