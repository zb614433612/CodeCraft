package com.example.agentdeepseek.knowledge.service.skill.impl;

import com.example.agentdeepseek.knowledge.mapper.SkillMapper;
import com.example.agentdeepseek.knowledge.model.entity.Skill;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 技能服务实现测试（批次 6b 新增，对应 7.4 DoD 的 service 层）。
 *
 * <p>压三类会静默出错的行为：</p>
 * <ul>
 *   <li><b>创建时的字段兜底</b>：confidence / 三组计数 / agentType 若不初始化，
 *       落库为 NULL，后续排序与统计会踩空指针；</li>
 *   <li><b>补丁语义</b>：更新时 null 必须保持原值，否则老调用点会清空新字段；</li>
 *   <li><b>越权保护</b>：改/删他人技能必须抛 SecurityException，不能静默执行。</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class SkillServiceImplTest {

    @Mock
    private SkillMapper skillMapper;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private SkillServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SkillServiceImpl(skillMapper, new ObjectMapper(), jdbcTemplate);
    }

    @Test
    @DisplayName("创建技能：置信度、三组计数、agentType 必须兜底初始化")
    void createSkillFillsRuntimeDefaults() {
        Skill input = new Skill();
        input.setName("查天气");
        input.setDescription("查询城市天气");
        input.setToolNames("[\"web_search\"]");
        input.setUserId(1L);

        service.createSkill(input);

        ArgumentCaptor<Skill> captor = ArgumentCaptor.forClass(Skill.class);
        verify(skillMapper).insert(captor.capture());
        Skill saved = captor.getValue();

        assertEquals(0.5, saved.getConfidence(), "初始置信度必须是 0.5（Beta(1,1) 先验）");
        assertEquals(0, saved.getUsageCount());
        assertEquals(0, saved.getSuccessCount());
        assertEquals(0, saved.getFailCount());
        assertEquals("custom", saved.getAgentType(), "agent_type 是 NOT NULL 列，缺省必须是 custom");
        assertTrue(saved.getCreatedAt() != null && saved.getUpdatedAt() != null);
    }

    @Test
    @DisplayName("更新技能：未提供的字段保持原值，不被清空")
    void updateSkillKeepsUnsetFields() {
        Skill existing = new Skill();
        existing.setId(7L);
        existing.setName("原名");
        existing.setDescription("原描述");
        existing.setToolNames("[\"a\"]");
        existing.setInstructions("原步骤");
        existing.setUserId(1L);
        when(skillMapper.selectById(7L)).thenReturn(Optional.of(existing));

        Skill patch = new Skill();
        patch.setDescription("新描述");

        Skill result = service.updateSkill(7L, patch, 1L);

        assertEquals("新描述", result.getDescription());
        assertEquals("原名", result.getName(), "未提供的字段必须保持原值");
        assertEquals("原步骤", result.getInstructions());
        assertEquals("[\"a\"]", result.getToolNames());
    }

    @Test
    @DisplayName("更新技能：改他人技能必须抛 SecurityException")
    void updateSkillRejectsForeignOwner() {
        Skill existing = new Skill();
        existing.setId(7L);
        existing.setUserId(99L);
        when(skillMapper.selectById(7L)).thenReturn(Optional.of(existing));

        assertThrows(SecurityException.class, () -> service.updateSkill(7L, new Skill(), 1L));
        verify(skillMapper, never()).update(any());
    }

    @Test
    @DisplayName("删除技能：删他人技能必须抛 SecurityException，且不落删除")
    void deleteSkillRejectsForeignOwner() {
        Skill existing = new Skill();
        existing.setId(7L);
        existing.setUserId(99L);
        when(skillMapper.selectById(7L)).thenReturn(Optional.of(existing));

        assertThrows(SecurityException.class, () -> service.deleteSkill(7L, 1L));
        verify(skillMapper, never()).delete(anyLong());
    }

    @Test
    @DisplayName("报告执行结果：成功与失败必须落到对应计数列")
    void reportResultRoutesToCorrectCounter() {
        Skill after = new Skill();
        after.setId(3L);
        when(skillMapper.selectById(3L)).thenReturn(Optional.of(after));

        service.reportResult(3L, true);
        verify(skillMapper).atomicReportResult(eq(3L), eq(1), eq(0));

        service.reportResult(3L, false);
        verify(skillMapper).atomicReportResult(eq(3L), eq(0), eq(1));
    }

    @Test
    @DisplayName("相似度：文本相同且工具相同 → 1.0；完全无关 → 接近 0")
    void similarityWeightsTextAndTools() {
        Skill a = new Skill();
        a.setName("查天气");
        a.setDescription("查询城市天气");
        a.setToolNames("[\"web_search\",\"web_fetch\"]");

        Skill same = new Skill();
        same.setName("查天气");
        same.setDescription("查询城市天气");
        same.setToolNames("[\"web_search\",\"web_fetch\"]");

        Skill different = new Skill();
        different.setName("跑构建");
        different.setDescription("执行 maven 编译");
        different.setToolNames("[\"command\"]");

        assertEquals(1.0, service.calculateSimilarity(a, same), 0.0001);
        assertTrue(service.calculateSimilarity(a, different) < 0.2,
                "无关技能相似度应接近 0，实际=" + service.calculateSimilarity(a, different));
        // 对称性：相似度不该依赖参数顺序
        assertEquals(service.calculateSimilarity(a, different),
                service.calculateSimilarity(different, a), 0.0001);
    }
}