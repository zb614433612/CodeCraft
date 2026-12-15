package com.example.agentdeepseek.chat.support;

import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRecordService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonSearchService;
import com.example.agentdeepseek.tool.ToolExecutor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 踩坑经验追踪子系统的行为护栏（批次 12d-3）。
 *
 * <p>这批逻辑原本长在 DeepSeekServiceImpl 里（靠 12c 的反射护栏间接覆盖），
 * 搬进 {@link LessonTracker} 后可以直接构造假依赖来测：注入去重、再犯判无效、
 * 会话结束判有效（基线防重复记账）、中断清理、search 命中并入、定时兜底。</p>
 */
@ExtendWith(MockitoExtension.class)
class LessonTrackerTest {

    @Mock
    private LessonRecordService lessonRecordService;

    @Mock
    private LessonSearchService lessonSearchService;

    @Mock
    private FailureNormalizer failureNormalizer;

    private LessonTracker tracker;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        tracker = new LessonTracker(lessonRecordService, lessonSearchService, failureNormalizer);
    }

    private static LessonSearchService.LessonHint solutionHint(long lessonId, String signature) {
        return new LessonSearchService.LessonHint(lessonId, "解法：" + lessonId,
                LessonSearchService.HINT_TYPE_SOLUTION, signature, 0, 0);
    }

    @Test
    @DisplayName("注入去重：同会话同经验同类型只放行一次；类型/会话/经验不同互不干扰；缺上下文不去重")
    void markLessonHintInjected() {
        assertTrue(tracker.markLessonHintInjected(1L, 10L, "SOLUTION"));
        assertFalse(tracker.markLessonHintInjected(1L, 10L, "SOLUTION"));
        assertTrue(tracker.markLessonHintInjected(1L, 10L, "HINT"));
        assertTrue(tracker.markLessonHintInjected(2L, 10L, "SOLUTION"));
        assertTrue(tracker.markLessonHintInjected(1L, 11L, "SOLUTION"));
        // 无会话 / 无经验上下文时不启用去重
        assertTrue(tracker.markLessonHintInjected(null, 10L, "SOLUTION"));
        assertTrue(tracker.markLessonHintInjected(1L, null, "SOLUTION"));
        // type=null 与空串归一到同一个 key
        assertTrue(tracker.markLessonHintInjected(1L, 10L, null));
        assertFalse(tracker.markLessonHintInjected(1L, 10L, ""));
    }

    @Test
    @DisplayName("findArgumentsForToolCall：按 toolCallId 找到 arguments；未命中/空入参返回 null")
    void findArgumentsForToolCall() throws Exception {
        JsonNode calls = objectMapper.readTree("""
                [{"id":"c1","function":{"name":"command","arguments":"{\\"cmd\\":\\"mvn test\\"}"}},
                 {"id":"c2","function":{"name":"read_file","arguments":null}}]
                """);
        assertEquals("{\"cmd\":\"mvn test\"}", LessonTracker.findArgumentsForToolCall(calls, "c1"));
        assertNull(LessonTracker.findArgumentsForToolCall(calls, "c2"));
        assertNull(LessonTracker.findArgumentsForToolCall(calls, "nope"));
        assertNull(LessonTracker.findArgumentsForToolCall(null, "c1"));
        assertNull(LessonTracker.findArgumentsForToolCall(calls, null));
    }

    @Test
    @DisplayName("再犯检查：同错误签名 → 自动 feedback(false) 并移出追踪，一条只判一次")
    void checkLessonTrackingFailsSameSignature() {
        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));

        FailureNormalizer.NormalizedFailure nf = new FailureNormalizer.NormalizedFailure();
        when(failureNormalizer.normalize(anyString(), any(), anyString())).thenReturn(nf);
        when(failureNormalizer.fingerprintNoProject(nf)).thenReturn("sig-1");

        ToolExecutor.ToolCallResult fail =
                new ToolExecutor.ToolCallResult("c1", "command", "工具调用失败: boom");

        tracker.checkLessonTracking(1L, List.of(fail), null);
        verify(lessonRecordService).feedbackLesson(7L, false);

        // 已移出追踪表，再查不会重复反馈
        tracker.checkLessonTracking(1L, List.of(fail), null);
        verify(lessonRecordService, times(1)).feedbackLesson(7L, false);
    }

    @Test
    @DisplayName("再犯检查：不同签名与成功结果不触发反馈")
    void checkLessonTrackingIgnoresDifferentSignature() {
        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));

        FailureNormalizer.NormalizedFailure nf = new FailureNormalizer.NormalizedFailure();
        when(failureNormalizer.normalize(anyString(), any(), anyString())).thenReturn(nf);
        when(failureNormalizer.fingerprintNoProject(nf)).thenReturn("sig-other");

        ToolExecutor.ToolCallResult fail =
                new ToolExecutor.ToolCallResult("c1", "command", "工具调用失败: boom");
        ToolExecutor.ToolCallResult ok =
                new ToolExecutor.ToolCallResult("c2", "read_file", "文件内容");

        tracker.checkLessonTracking(1L, List.of(fail, ok), null);
        verify(lessonRecordService, never()).feedbackLesson(7L, false);
    }

    @Test
    @DisplayName("会话结束清算：计数与基线一致 → 自动 feedback(true)")
    void settleFeedbackValidWhenBaselineUnchanged() {
        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));
        when(lessonRecordService.getLesson(7L)).thenReturn(Optional.of(new Lesson()));

        tracker.settleLessonTracking(1L);
        verify(lessonRecordService).feedbackLesson(7L, true);
    }

    @Test
    @DisplayName("会话结束清算：计数已变化（LLM 已主动反馈）→ 跳过；经验已删除 → 跳过")
    void settleSkipsWhenAlreadyFeedbackOrDeleted() {
        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));
        Lesson changed = new Lesson();
        changed.setSuccessCount(1);
        when(lessonRecordService.getLesson(7L)).thenReturn(Optional.of(changed));
        tracker.settleLessonTracking(1L);
        verify(lessonRecordService, never()).feedbackLesson(7L, true);

        tracker.trackLessonInjected(2L, solutionHint(8L, "sig-2"));
        when(lessonRecordService.getLesson(8L)).thenReturn(Optional.empty());
        tracker.settleLessonTracking(2L);
        verify(lessonRecordService, never()).feedbackLesson(8L, true);
    }

    @Test
    @DisplayName("中断出口清理：清掉后不再参与清算，也不触发反馈")
    void clearRemovesSessionTracks() {
        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));
        tracker.clearLessonTracking(1L);
        tracker.clearLessonTracking(null); // null 安全

        tracker.settleLessonTracking(1L);
        verifyNoInteractions(lessonRecordService);
    }

    @Test
    @DisplayName("search 命中并入追踪：drain 后走同一套清算逻辑验证")
    void drainSearchHitsRegistersTracks() {
        when(lessonSearchService.drainSearchHits(5L)).thenReturn(List.of(
                new LessonSearchService.SearchHitTrack(8L, "sig-8", 0, 0)));
        tracker.drainSearchHitsToTrack(5L, 100L);

        when(lessonRecordService.getLesson(8L)).thenReturn(Optional.of(new Lesson()));
        tracker.settleLessonTracking(100L);
        verify(lessonRecordService).feedbackLesson(8L, true);
    }

    @Test
    @DisplayName("定时兜底清理：空表安全；未过期的追踪条目不被误清")
    void cleanExpiredKeepsFreshTracks() {
        tracker.cleanExpiredLessonTracks(); // 空表安全

        tracker.trackLessonInjected(1L, solutionHint(7L, "sig-1"));
        tracker.cleanExpiredLessonTracks(); // TTL 未过，不应清掉
        when(lessonRecordService.getLesson(7L)).thenReturn(Optional.of(new Lesson()));
        tracker.settleLessonTracking(1L);
        verify(lessonRecordService).feedbackLesson(7L, true);
    }

    @Test
    @DisplayName("空入参防御：check/settle/drain 对 null 输入不抛异常")
    void nullSafety() {
        tracker.checkLessonTracking(null, List.of(), null);
        tracker.checkLessonTracking(1L, List.of(), null);
        tracker.settleLessonTracking(null);
        tracker.drainSearchHitsToTrack(null, null);
    }
}
