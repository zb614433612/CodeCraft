package com.example.agentdeepseek.knowledge.service.lesson.impl;

import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.mapper.LessonRuleMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonNormalizerService;
import com.example.agentdeepseek.knowledge.support.LessonMergeSelector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 经验库管理服务测试（批次 6c-1 新增）。
 *
 * <p>压三类会静默出错的边界：</p>
 * <ul>
 *   <li><b>查全部 vs 按项目</b>：管理通道传空串必须查全项目，否则管理员查不到明明存在的经验；</li>
 *   <li><b>分页参数夹取</b>：size 传 1000 若不夹到 100，一次拉全表会拖垮页面；</li>
 *   <li><b>归并选主</b>：选错主记录等于丢掉有解法的那条。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class LessonAdminServiceImplTest {

    @Mock
    private LessonMapper lessonMapper;

    @Mock
    private FailureNormalizer normalizer;

    @Mock
    private LessonNormalizerService normalizerService;

    @Mock
    private LessonRuleMapper ruleMapper;

    private LessonAdminServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LessonAdminServiceImpl(lessonMapper, normalizer, normalizerService, ruleMapper);
    }

    @Test
    @DisplayName("分页：projectKey 空串查全部，size 超限被夹到 100")
    void pageQueryNormalizesBlankProjectAndCapsSize() {
        when(lessonMapper.selectPage(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(100)))
                .thenReturn(List.of());
        when(lessonMapper.countByFilter(isNull(), isNull(), isNull(), isNull(), isNull(), isNull()))
                .thenReturn(0L);

        Map<String, Object> result = service.pageQuery("  ", null, null, null, null, null, 1, 1000);

        assertEquals(100, result.get("size"), "size 必须被夹到 100");
        assertEquals(1, result.get("page"));
        assertEquals(0L, result.get("total"));
        verify(lessonMapper).selectPage(isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), eq(0), eq(100));
    }

    @Test
    @DisplayName("分页：page 小于 1 时按 1 处理，偏移量不出现负数")
    void pageQueryClampsNegativePage() {
        when(lessonMapper.selectPage(any(), any(), any(), any(), any(), any(), eq(0), anyInt()))
                .thenReturn(List.of());
        when(lessonMapper.countByFilter(any(), any(), any(), any(), any(), any())).thenReturn(0L);

        Map<String, Object> result = service.pageQuery("proj", null, null, null, null, null, -5, 10);

        assertEquals(1, result.get("page"));
        verify(lessonMapper).selectPage(eq("proj"), any(), any(), any(), any(), any(), eq(0), eq(10));
    }

    @Test
    @DisplayName("统计：成功率按已验证次数计算；规则统计异常时降级为 0 不抛")
    void getStatsComputesSuccessRateAndDegradesOnFailure() {
        Map<String, Object> raw = new HashMap<>();
        raw.put("total", 10L);
        raw.put("total_success", 3L);
        raw.put("total_fail", 1L);
        raw.put("draft_count", 2L);
        when(lessonMapper.selectStats(eq("proj"), any())).thenReturn(raw);
        when(ruleMapper.count()).thenThrow(new RuntimeException("db down"));

        Map<String, Object> stats = service.getStats("proj");

        assertEquals(10L, stats.get("total"));
        // 3 成功 / 4 已验证 = 75.0%
        assertEquals(75.0, stats.get("successRate"));
        assertEquals(0L, stats.get("ruleTotalCount"), "规则统计异常时必须降级为 0，不能让看板整体 500");
    }

    @Test
    @DisplayName("删除：id 为空时直接返回 false，不触碰数据访问层")
    void deleteLessonRejectsNullId() {
        assertFalse(service.deleteLesson(null));
        verify(lessonMapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("归并：参数不足直接返回提示，不查库")
    void mergeGroupRequiresAllParameters() {
        String result = service.mergeGroup("proj", "", "COMPILE", "E1");
        assertTrue(result.startsWith("参数不足"), "实际=" + result);
        verify(lessonMapper, never()).selectByScope(any(), any(), any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("归并：组内不足 2 条时不删除任何记录")
    void mergeGroupSkipsSingleItem() {
        Lesson only = lesson(1L, 5, true);
        when(lessonMapper.selectByScope("proj", "command", "COMPILE", "E1", null, 100))
                .thenReturn(List.of(only));

        String result = service.mergeGroup("proj", "command", "COMPILE", "E1");

        assertTrue(result.startsWith("无需合并"), "实际=" + result);
        verify(lessonMapper, never()).deleteById(anyLong());
    }

    @Test
    @DisplayName("归并选主：有解法的优先于命中次数高的")
    void mergeSelectorPrefersUsableSolution() {
        Lesson noSolution = lesson(1L, 99, false);
        Lesson withSolution = lesson(2L, 1, true);
        Lesson anotherNoSolution = lesson(3L, 5, false);

        Lesson picked = LessonMergeSelector.pick(List.of(noSolution, withSolution, anotherNoSolution));

        assertSame(withSolution, picked, "有解法的记录必须被选为主记录");
    }

    @Test
    @DisplayName("归并选主：都没解法时命中次数高的优先，打平取 id 小的")
    void mergeSelectorFallsBackToHitCountThenId() {
        Lesson low = lesson(1L, 1, false);
        Lesson high = lesson(2L, 50, false);
        assertEquals(2L, LessonMergeSelector.pick(List.of(low, high)).getId());

        Lesson sameHitSmallId = lesson(10L, 7, false);
        Lesson sameHitLargeId = lesson(11L, 7, false);
        assertEquals(10L, LessonMergeSelector.pick(List.of(sameHitLargeId, sameHitSmallId)).getId());
    }

    @Test
    @DisplayName("列表：没有经验时给出引导而不是空串")
    void listLessonsExplainsWhenEmpty() {
        when(normalizer.extractProjectKey()).thenReturn("demo");
        when(lessonMapper.selectRecent("demo", 10)).thenReturn(List.of());

        String text = service.listLessons(null, 0);

        assertTrue(text.contains("暂无踩坑经验"), "实际=" + text);
        assertTrue(text.contains("action=record"), "应引导用户如何记录");
    }

    // ==================== 辅助 ====================

    private Lesson lesson(Long id, int hitCount, boolean hasSolution) {
        Lesson lesson = new Lesson();
        lesson.setId(id);
        lesson.setHitCount(hitCount);
        lesson.setSuccessCount(0);
        lesson.setFailCount(0);
        lesson.setSolution(hasSolution ? "换端口即可" : Lesson.PLACEHOLDER_SOLUTION);
        return lesson;
    }
}