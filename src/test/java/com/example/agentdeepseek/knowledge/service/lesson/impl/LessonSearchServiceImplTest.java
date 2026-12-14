package com.example.agentdeepseek.knowledge.service.lesson.impl;

import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRanker;
import com.example.agentdeepseek.knowledge.service.lesson.LessonSearchService;
import com.example.agentdeepseek.knowledge.service.lesson.QueryAliasExpander;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 经验检索服务测试（批次 6c-2 新增）。
 *
 * <p>压三类会静默出错的行为：</p>
 * <ul>
 *   <li><b>被动提示只看 FAILURE</b>：DETOUR 弯路经验是任务规划时主动检索的，
 *       若混进失败注入会给出「与当前报错无关」的提示；</li>
 *   <li><b>命中追踪队列的生命周期</b>：投递 → 领取必须恰好一次，重复领取会让同一批命中被重复计数；</li>
 *   <li><b>空会话防护</b>：会话 ID 为空时不能 NPE（工具线程与主循环可能拿不到会话）。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class LessonSearchServiceImplTest {

    @Mock
    private LessonMapper lessonMapper;

    @Mock
    private FailureNormalizer normalizer;

    @Mock
    private LessonRanker ranker;

    @Mock
    private QueryAliasExpander aliasExpander;

    private LessonSearchServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LessonSearchServiceImpl(lessonMapper, normalizer, new ObjectMapper(), ranker, aliasExpander);
    }

    @Test
    @DisplayName("被动提示：只检索 FAILURE 类型，DETOUR 不参与失败注入")
    void retrieveHintsOnlyQueriesFailureType() {
        when(lessonMapper.selectByScope(any(), any(), any(), any(), eq(Lesson.TYPE_FAILURE), anyInt()))
                .thenReturn(List.of());

        List<LessonSearchService.LessonHint> hints = service.retrieveLessonHints("proj", "command", "E1", null, "报错");

        assertTrue(hints.isEmpty());
        verify(lessonMapper).selectByScope(eq("proj"), eq("command"), any(), eq("E1"),
                eq(Lesson.TYPE_FAILURE), anyInt());
    }

    @Test
    @DisplayName("命中追踪：投递后能领到，且只领一次（防止重复计数）")
    void searchHitsDrainedExactlyOnce() {
        LessonSearchService.SearchHitTrack track =
                new LessonSearchService.SearchHitTrack(7L, "sig", 1, 0);

        service.registerSearchHits(100L, List.of(track));
        List<LessonSearchService.SearchHitTrack> first = service.drainSearchHits(100L);
        List<LessonSearchService.SearchHitTrack> second = service.drainSearchHits(100L);

        assertEquals(1, first.size());
        assertEquals(7L, first.get(0).lessonId);
        assertEquals(1, first.get(0).baselineSuccess);
        assertTrue(second.isEmpty(), "第二次领取必须为空，否则同一批命中会被重复计数");
    }

    @Test
    @DisplayName("命中追踪：多会话互不干扰")
    void searchHitsIsolatedPerConversation() {
        service.registerSearchHits(1L, List.of(new LessonSearchService.SearchHitTrack(11L, "a", 0, 0)));
        service.registerSearchHits(2L, List.of(new LessonSearchService.SearchHitTrack(22L, "b", 0, 0)));

        assertEquals(11L, service.drainSearchHits(1L).get(0).lessonId);
        assertEquals(22L, service.drainSearchHits(2L).get(0).lessonId);
    }

    @Test
    @DisplayName("命中追踪：空会话 ID 与空命中列表都安全（不抛异常）")
    void searchHitsHandlesNullSafely() {
        service.registerSearchHits(null, List.of(new LessonSearchService.SearchHitTrack(1L, "s", 0, 0)));
        service.registerSearchHits(5L, null);
        service.registerSearchHits(5L, List.of());

        assertTrue(service.drainSearchHits(null).isEmpty());
        assertTrue(service.drainSearchHits(5L).isEmpty());
        assertTrue(service.drainSearchHits(999L).isEmpty(), "从未投递过的会话返回空列表而不是 null");
    }
}