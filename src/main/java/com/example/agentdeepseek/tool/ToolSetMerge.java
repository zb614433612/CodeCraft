package com.example.agentdeepseek.tool;

import java.util.ArrayList;
import java.util.List;

/**
 * 工具清单的「稳定合并」—— 决定工具下发的顺序，只此一套规则。
 *
 * <h3>为什么需要它</h3>
 * <p>工具定义是请求体的头部（在 messages 之前），而上下文缓存按「前缀完全匹配」命中。
 * 若把旧清单整份换成新清单并按新清单的排列顺序下发，模型输入从 tools 段第一个不同处起
 * 就全部未命中 —— 一个新加的工具会把整个会话的前缀缓存打掉。</p>
 *
 * <p>但把新清单<b>追加在旧顺序之后</b>就不会：旧工具的相对顺序一字不改，前缀里
 * 「system + 旧工具」这一段仍然完全一致、照常命中，只有「新工具 + 后面的 messages」
 * 这一段按未命中重新预填。这是变更工具集所能做到的最小代价。</p>
 *
 * <h3>两个调用方，必须完全一致</h3>
 * <ol>
 *   <li><b>写配置时</b>（{@code AgentConfigManagerTool#update_tools}）：把模型提交的清单与
 *       「当前在下发的顺序」合并后再落库 —— 库里的顺序就等于在飞顺序；</li>
 *   <li><b>工具循环每轮刷新时</b>（{@code DeepSeekServiceImpl#refreshToolSetForIteration}）：
 *       读库拿到的清单再与在飞顺序合并，做一次防御性收敛。</li>
 * </ol>
 * <p><b>为什么两处都用它</b>：只要有一处按「模型给的原序」处理，下一轮从数据库重建时
 * 顺序就与上一轮下发的不一致，同一次改动会把缓存前缀打断<b>两次</b>（第二次从 tools 段
 * 第一个字节起全断，代价更大）。把顺序收敛成「库 = 在飞」这一条规则，就只剩一次尾部未命中。</p>
 *
 * <h3>语义</h3>
 * <ul>
 *   <li><b>删掉的工具确实会消失</b>——以最新清单为准，不是只增不减；</li>
 *   <li>旧清单里还在的 → 保持原有相对顺序排在前面；</li>
 *   <li>最新清单里新出现的 → 按最新清单的顺序追加在末尾；</li>
 *   <li>去重；空串 / null 忽略。</li>
 * </ul>
 */
public final class ToolSetMerge {

    private ToolSetMerge() {
        // 工具类，禁止实例化
    }

    /**
     * 稳定合并：旧顺序优先保留，新工具追加在末尾。
     *
     * @param previous 当前在飞的工具名（顺序即正在下发的顺序，可为 null）
     * @param latest   最新想要的工具名（顺序为它自己的顺序，可为 null）
     * @return 合并后的工具名；两者皆空时返回空列表
     */
    public static List<String> stableMerge(List<String> previous, List<String> latest) {
        List<String> result = new ArrayList<>();
        List<String> newest = latest == null ? List.of() : latest;

        // 1) 旧清单里仍然有效的，按旧顺序保留（这是缓存前缀能延续的关键）
        if (previous != null) {
            for (String name : previous) {
                if (isBlank(name)) {
                    continue;
                }
                if (newest.contains(name) && !result.contains(name)) {
                    result.add(name);
                }
            }
        }

        // 2) 新增的，按最新清单的顺序追加到末尾
        for (String name : newest) {
            if (isBlank(name) || result.contains(name)) {
                continue;
            }
            result.add(name);
        }
        return result;
    }

    /**
     * 两份清单是否「等价」（集合相同即视为无变化）。
     *
     * <p>只比集合、不比顺序：顺序的差异由 {@link #stableMerge} 收敛掉，
     * 不需要为了「顺序不同」走一次重建与告警。</p>
     */
    public static boolean sameSet(List<String> a, List<String> b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.size() == b.size() && a.containsAll(b) && b.containsAll(a);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isEmpty();
    }
}
