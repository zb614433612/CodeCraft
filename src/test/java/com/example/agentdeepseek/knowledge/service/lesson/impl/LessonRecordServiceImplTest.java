package com.example.agentdeepseek.knowledge.service.lesson.impl;

import com.example.agentdeepseek.knowledge.mapper.LessonMapper;
import com.example.agentdeepseek.knowledge.mapper.LessonRuleMapper;
import com.example.agentdeepseek.knowledge.model.entity.Lesson;
import com.example.agentdeepseek.knowledge.service.lesson.FailureNormalizer;
import com.example.agentdeepseek.knowledge.service.lesson.LessonNormalizerService;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRanker;
import com.example.agentdeepseek.knowledge.service.lesson.LessonRecordService;
import com.example.agentdeepseek.knowledge.service.lesson.QueryAliasExpander;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 经验写入与反馈实现测试（批次 6c-3 新增）。
 *
 * <p>这是经验库的写入闭环，压三条不能破的规则：</p>
 * <ul>
 *   <li><b>同坑不重复入库</b>：同指纹再次记录必须命中已有记录，而不是插一条新的；</li>
 *   <li><b>并发竞态降级</b>：两个线程同时先查后插时，唯一键冲突要降级为查已有，不能把异常抛给用户；</li>
 *   <li><b>类型归一化</b>：未知 type 一律按 FAILURE 落库，防止脏值污染检索维度。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class LessonRecordServiceImplTest {

    @Mock
    private LessonMapper lessonMapper;

    @Mock
    private FailureNormalizer normalizer;

    @Mock
    private LessonNormalizerService normalizerService;

    @Mock
    private LessonRuleMapper ruleMapper;

    @Mock
    private LessonRanker ranker;

    @Mock
    private QueryAliasExpander aliasExpander;

    private LessonRecordServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LessonRecordServiceImpl(lessonMapper, normalizer, new ObjectMapper(),
                normalizerService, ruleMapper, ranker, aliasExpander);
    }

    @Test
    @DisplayName("首次记录：指纹不存在时插入新行，created=true")
    void recordCreatesNewLesson() {
        when(normalizer.canonicalizeCode(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(normalizer.fingerprint(anyString(), any())).thenReturn("sig-new");
        when(lessonMapper.selectBySignature("sig-new")).thenReturn(Optional.empty());

        LessonRecordService.RecordResult result = service.recordLessonWithResult(
                "proj", "command", "COMPILE", "E1", "编译失败", "缺依赖", "补依赖",
                null, null, "maven", "auto", null, null);

        assertTrue(result.created, "首次记录应标记为新增");
        assertFalse(result.merged);
        assertEquals(Lesson.TYPE_FAILURE, result.lesson.getType(), "未知 type 必须归一化为 FAILURE");
        verify(lessonMapper).insert(any(Lesson.class));
    }

    @Test
    @DisplayName("重复记录：同指纹命中已有记录，不再插入新行")
    void recordHitsExistingBySignature() {
        Lesson existing = new Lesson();
        existing.setId(9L);
        existing.setHitCount(3);
        existing.setSolution("已有解法");
        existing.setType(Lesson.TYPE_FAILURE);

        when(normalizer.canonicalizeCode(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(normalizer.fingerprint(anyString(), any())).thenReturn("sig-dup");
        when(lessonMapper.selectBySignature("sig-dup")).thenReturn(Optional.of(existing));

        LessonRecordService.RecordResult result = service.recordLessonWithResult(
                "proj", "command", "COMPILE", "E1", "编译失败", "缺依赖", "补依赖",
                null, null, "maven", "auto", null, null);

        assertFalse(result.created, "命中已有记录时不应标记为新增");
        assertEquals(9L, result.lesson.getId());
        verify(lessonMapper, never()).insert(any(Lesson.class));
    }

    @Test
    @DisplayName("并发竞态：插入撞唯一键时降级为查已有记录，不向上抛")
    void recordFallsBackOnDuplicateKey() {
        Lesson existing = new Lesson();
        existing.setId(12L);
        existing.setHitCount(1);
        existing.setSolution("已有解法");
        existing.setType(Lesson.TYPE_FAILURE);

        when(normalizer.canonicalizeCode(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(normalizer.fingerprint(anyString(), any())).thenReturn("sig-race");
        // 第一次查不到（另一个线程还没提交），插入时撞唯一键，再查就查到了
        when(lessonMapper.selectBySignature("sig-race"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(existing));
        when(lessonMapper.insert(any(Lesson.class))).thenThrow(new DuplicateKeyException("dup"));

        LessonRecordService.RecordResult result = service.recordLessonWithResult(
                "proj", "command", "COMPILE", "E1", "编译失败", "缺依赖", "补依赖",
                null, null, "maven", "auto", null, null);

        assertFalse(result.created, "唯一键冲突后应视为命中已有记录");
        assertEquals(12L, result.lesson.getId());
    }

    @Test
    @DisplayName("只补空不覆盖：旧草稿无解法时用新内容补全，已有解法则保持原样")
    void mergeOnlyFillsBlankFields() {
        when(normalizer.canonicalizeCode(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(normalizer.fingerprint(anyString(), any())).thenReturn("sig-merge");

        // 旧记录：无解法（占位符）→ 应被补全
        Lesson draft = new Lesson();
        draft.setId(20L);
        draft.setHitCount(1);
        draft.setSolution(Lesson.PLACEHOLDER_SOLUTION);
        draft.setType(Lesson.TYPE_FAILURE);

        when(lessonMapper.selectBySignature("sig-merge")).thenReturn(Optional.of(draft));

        LessonRecordService.RecordResult result = service.recordLessonWithResult(
                "proj", "command", "COMPILE", "E1", "编译失败", "缺少依赖", "在 pom 里补依赖",
                null, null, "maven", "auto", null, null);

        assertTrue(result.merged, "旧草稿无解法时应发生合并");
        // 合并是「写库」而不是「改内存对象」：断言走 updateContent，不检查返回对象的字段
        verify(lessonMapper).updateContent(anyLong(), any(), any(), any(), any(), any(), any(), any());
        verify(lessonMapper, never()).insert(any(Lesson.class));
    }

    @Test
    @DisplayName("反馈：经验不存在时返回错误提示而不是抛异常")
    void feedbackHandlesMissingLesson() {
        when(lessonMapper.selectById(404L)).thenReturn(Optional.empty());

        String result = service.feedbackLesson(404L, true);

        assertTrue(result.startsWith("错误"), "实际=" + result);
    }
}