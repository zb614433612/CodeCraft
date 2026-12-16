package com.example.agentdeepseek.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具集稳定合并的护栏测试（缓存前缀保护的核心约定）。
 *
 * <p>锁住三件事：旧顺序保留、新工具追加末尾、删掉的工具真的消失。</p>
 *
 * <p><b>为何这组用例值钱</b>：{@code ToolSetMerge} 被「写配置时」与「工具循环每轮刷新时」
 * 两处共用，任一处改成「直接用模型给的原序」都会让同一次改动把缓存前缀打断两次。</p>
 */
class ToolSetMergeTest {

    @Test
    @DisplayName("旧工具的原有顺序必须保留（否则前缀缓存全断）")
    void keepsPreviousOrder() {
        List<String> previous = List.of("a", "b", "c");
        // 新清单是 c 在前的顺序，若按新清单顺序下发就会打断前缀
        List<String> latest = List.of("c", "b", "a", "d");

        List<String> merged = ToolSetMerge.stableMerge(previous, latest);

        assertEquals(List.of("a", "b", "c", "d"), merged);
    }

    @Test
    @DisplayName("新工具追加在末尾，顺序跟随最新清单")
    void appendsNewToolsAtTail() {
        List<String> previous = List.of("a", "b");
        List<String> latest = List.of("x", "a", "y", "b");

        List<String> merged = ToolSetMerge.stableMerge(previous, latest);

        assertEquals(List.of("a", "b", "x", "y"), merged);
    }

    @Test
    @DisplayName("删掉的工具确实消失，不是只增不减")
    void removedToolsDisappear() {
        List<String> previous = List.of("a", "b", "c");
        List<String> latest = List.of("a", "c");

        List<String> merged = ToolSetMerge.stableMerge(previous, latest);

        assertEquals(List.of("a", "c"), merged);
    }

    @Test
    @DisplayName("去重；null / 空串被忽略")
    void dedupesAndSkipsBlank() {
        List<String> previous = Arrays.asList("a", null, "b", "a");
        List<String> latest = Arrays.asList("b", "", "c");

        List<String> merged = ToolSetMerge.stableMerge(previous, latest);

        assertEquals(List.of("b", "c"), merged);
    }

    @Test
    @DisplayName("旧清单为空时等价于直接用新清单")
    void previousEmptyFallsBackToLatest() {
        assertEquals(List.of("a", "b"), ToolSetMerge.stableMerge(List.of(), List.of("a", "b")));
        assertEquals(List.of("a", "b"), ToolSetMerge.stableMerge(null, List.of("a", "b")));
    }

    @Test
    @DisplayName("新清单为空时清空全部（确实以最新清单为准）")
    void latestEmptyClearsAll() {
        assertEquals(List.of(), ToolSetMerge.stableMerge(List.of("a", "b"), List.of()));
    }

    @Test
    @DisplayName("sameSet 只比集合不比顺序；含空时的恒等语义")
    void sameSetIgnoresOrder() {
        assertTrue(ToolSetMerge.sameSet(List.of("a", "b"), List.of("b", "a")));
        assertFalse(ToolSetMerge.sameSet(List.of("a", "b"), List.of("a")));
        assertFalse(ToolSetMerge.sameSet(List.of("a"), List.of("a", "b")));
        assertTrue(ToolSetMerge.sameSet(List.of(), List.of()));
        assertTrue(ToolSetMerge.sameSet(null, null));
        assertFalse(ToolSetMerge.sameSet(List.of(), null));
    }

    @Test
    @DisplayName("库=在飞：合并结果幂等（再合并一次不再变）")
    void mergeIsIdempotent() {
        // 这一条保证「写库时合并一次」与「循环里再合并一次」不会互相改序
        List<String> current = List.of("a", "b", "c");
        List<String> submitted = List.of("c", "a", "x");

        List<String> first = ToolSetMerge.stableMerge(current, submitted);
        List<String> second = ToolSetMerge.stableMerge(first, submitted);

        assertEquals(List.of("a", "c", "x"), first);
        assertEquals(first, second);
    }

    @Test
    @DisplayName("顺序与现有清单一致时合并结果就是原清单（无意义改动不扰动缓存）")
    void unchangedOrderStaysStable() {
        List<String> current = List.of("a", "b", "c");
        assertEquals(current, ToolSetMerge.stableMerge(current, List.of("a", "b", "c")));
        // 只是重排、集合未变时，结果仍是原顺序
        assertEquals(current, ToolSetMerge.stableMerge(current, List.of("c", "b", "a")));
    }
}
