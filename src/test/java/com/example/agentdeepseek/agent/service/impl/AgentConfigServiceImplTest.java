package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.ops.service.ConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 智能体配置服务的行为护栏（批次 10c）。
 *
 * <p>覆盖三类「出错不会崩、只会静默错」的语义：</p>
 * <ol>
 *   <li><b>创建时的默认值</b> —— 漏填会让 enabled/avatar 等字段为 null，
 *       表现为列表里智能体不显示或头像空白；</li>
 *   <li><b>内置不可删</b> —— 删掉系统智能体会让所有默认会话找不到配置；</li>
 *   <li><b>providerCode / providerId 同步</b> —— v3「切换 Provider 无效」的根因就在这里：
 *       前端只传 code，若不清旧 id，请求仍发往旧端点。</li>
 * </ol>
 */
class AgentConfigServiceImplTest {

    private AgentConfigMapper mapper;
    private ProviderConfigService providerConfigService;
    private JdbcTemplate jdbcTemplate;
    private ConfigService configService;
    private AgentConfigServiceImpl service;

    @BeforeEach
    void setUp() {
        mapper = mock(AgentConfigMapper.class);
        providerConfigService = mock(ProviderConfigService.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        // 2026-12-17：构造函数新增 ConfigService（只用于读内置 ACP 智能体 id 做可见性排除）
        configService = mock(ConfigService.class);
        service = new AgentConfigServiceImpl(mapper, providerConfigService, jdbcTemplate, configService);
    }

    // ==================== 创建 ====================

    @Test
    @DisplayName("create：未传的可选字段被填成默认值（enabled=1 / 头像 / providerId=1）")
    void createFillsDefaults() {
        AgentConfig input = new AgentConfig();
        input.setName("新助手");
        input.setUserId(7L);
        // 其余字段全部留空
        when(mapper.insert(any(AgentConfig.class))).thenAnswer(inv -> {
            inv.getArgument(0, AgentConfig.class).setId(99L);
            return 1;
        });

        AgentConfig saved = service.create(input);

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(mapper).insert(captor.capture());
        AgentConfig actual = captor.getValue();

        assertEquals(1, actual.getEnabled(), "未传 enabled 时应默认启用，否则列表里看不到");
        assertEquals(0, actual.getIsDefault(), "新配置不应自动成为默认");
        assertEquals(0, actual.getIsBuiltin(), "用户创建的都不是内置");
        assertEquals(1L, actual.getProviderId(), "未指定 Provider 时回落到 1（DeepSeek）");
        assertEquals(0, actual.getSortOrder(), "未传排序时应为 0");
        assertEquals("🤖", actual.getAvatar(), "未传头像时应补默认头像");
        assertNotNull(actual.getCreatedAt(), "创建时间必须填，否则按时间排序会失效");
        assertNotNull(actual.getUpdatedAt());
        assertEquals(99L, saved.getId(), "insert 回填的主键应透传给调用方");
    }

    @Test
    @DisplayName("create：调用方显式传的值不能被默认值覆盖")
    void createKeepsExplicitValues() {
        AgentConfig input = new AgentConfig();
        input.setName("关掉的助手");
        input.setEnabled(0);
        input.setIsDefault(1);
        input.setProviderId(5L);
        input.setSortOrder(42);
        input.setAvatar("🐱");
        when(mapper.insert(any(AgentConfig.class))).thenReturn(1);

        service.create(input);

        ArgumentCaptor<AgentConfig> captor = ArgumentCaptor.forClass(AgentConfig.class);
        verify(mapper).insert(captor.capture());
        AgentConfig actual = captor.getValue();

        assertEquals(0, actual.getEnabled(), "显式传 0 表示停用，不能被默认值改成 1");
        assertEquals(1, actual.getIsDefault(), "显式设为默认应保留");
        assertEquals(5L, actual.getProviderId());
        assertEquals(42, actual.getSortOrder());
        assertEquals("🐱", actual.getAvatar());
    }

    // ==================== 查询 ====================

    @Test
    @DisplayName("getById：null 与不存在都返回 null（调用方据此做名字/头像降级）")
    void getByIdReturnsNullWhenAbsent() {
        assertNull(service.getById(null), "null id 直接返回 null，不查库");
        verify(mapper, never()).selectById(any());

        when(mapper.selectById(404L)).thenReturn(Optional.empty());
        assertNull(service.getById(404L), "不存在的配置应返回 null 而非抛异常");

        AgentConfig existing = new AgentConfig();
        existing.setId(1L);
        existing.setName("系统助手");
        when(mapper.selectById(1L)).thenReturn(Optional.of(existing));
        assertEquals("系统助手", service.getById(1L).getName());
    }

    @Test
    @DisplayName("listAllEnabled：直接透传启用清单（工具描述注入「可用智能体」用）")
    void listAllEnabledPassesThrough() {
        when(mapper.selectAllEnabled()).thenReturn(List.of(new AgentConfig(), new AgentConfig()));
        assertEquals(2, service.listAllEnabled().size());
    }

    // ==================== 删除 ====================

    @Test
    @DisplayName("delete：内置 Agent 拒绝删除")
    void deleteRejectsBuiltin() {
        AgentConfig builtin = new AgentConfig();
        builtin.setId(1L);
        builtin.setName("系统助手");
        builtin.setIsBuiltin(1);
        when(mapper.selectById(1L)).thenReturn(Optional.of(builtin));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.delete(1L));
        assertTrue(ex.getMessage().contains("内置"), "错误信息要能让人看懂是内置保护");

        verify(mapper, never()).delete(anyLong());
        verify(jdbcTemplate, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("delete：普通 Agent 按「子日志→消息→会话→技能→定时任务→配置」顺序级联")
    void deleteCascadesInOrder() {
        AgentConfig normal = new AgentConfig();
        normal.setId(2L);
        normal.setName("我的助手");
        normal.setIsBuiltin(0);
        when(mapper.selectById(2L)).thenReturn(Optional.of(normal));

        service.delete(2L);

        // 5 条级联 SQL + 1 次配置删除，顺序即调用顺序
        var inOrder = org.mockito.Mockito.inOrder(jdbcTemplate, mapper);
        inOrder.verify(jdbcTemplate).update(contains("sub_agent_log"), eq(2L));
        inOrder.verify(jdbcTemplate).update(contains("conversation_message"), eq(2L));
        inOrder.verify(jdbcTemplate).update(contains("DELETE FROM conversation"), eq(2L));
        inOrder.verify(jdbcTemplate).update(contains("skill"), eq(2L));
        inOrder.verify(jdbcTemplate).update(contains("schedule_task"), eq(2L));
        inOrder.verify(mapper).delete(2L);
    }

    @Test
    @DisplayName("delete：不存在的 ID 抛异常（而不是静默成功）")
    void deleteMissingThrows() {
        when(mapper.selectById(404L)).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service.delete(404L));
        verify(mapper, never()).delete(anyLong());
    }

    // ==================== 默认切换 ====================

    @Test
    @DisplayName("setDefault：先清该用户旧默认（含系统级），再把目标置为默认")
    void setDefaultClearsPreviousThenSets() {
        AgentConfig target = new AgentConfig();
        target.setId(3L);
        target.setName("我的助手");
        when(mapper.selectById(3L)).thenReturn(Optional.of(target));

        AgentConfig result = service.setDefault(3L, 7L);

        var inOrder = org.mockito.Mockito.inOrder(jdbcTemplate, mapper);
        // 先清旧默认：userId 非空时要连系统级一起清（否则系统默认与用户默认同时生效）
        inOrder.verify(jdbcTemplate).update(contains("is_default = 0"), eq(7L));
        inOrder.verify(mapper).update(target);

        assertEquals(1, result.getIsDefault(), "目标必须被置为默认");
        assertEquals(1, target.getIsDefault(), "传出去的对象与落库的是同一个");
        assertNotNull(target.getUpdatedAt());
    }

    @Test
    @DisplayName("setDefault：userId 为空时清掉全局默认（不按用户过滤）")
    void setDefaultWithoutUserClearsGlobally() {
        AgentConfig target = new AgentConfig();
        target.setId(4L);
        when(mapper.selectById(4L)).thenReturn(Optional.of(target));

        service.setDefault(4L, null);

        verify(jdbcTemplate).update(contains("is_default = 0"));
        verify(jdbcTemplate, never()).update(contains("is_default = 0"), any(Object[].class));
    }

    // ==================== Provider 绑定同步 ====================

    @Test
    @DisplayName("updateRuntime：只传 providerCode 时按 code 反查 id 同步（v3「切换 Provider 无效」的修复）")
    void updateRuntimeSyncsProviderIdFromCode() {
        AgentConfig existing = new AgentConfig();
        existing.setId(5L);
        existing.setProviderId(1L);       // 旧绑定
        existing.setProviderCode("deepseek");
        when(mapper.selectById(5L)).thenReturn(Optional.of(existing));

        ProviderConfig kimi = new ProviderConfig();
        kimi.setId(9L);
        kimi.setCode("kimi");
        when(providerConfigService.getByCode("kimi")).thenReturn(kimi);

        AgentConfig runtime = new AgentConfig();
        runtime.setProviderCode(" kimi ");  // 带空格，必须 trim 后再查

        service.updateRuntime(5L, runtime);

        assertEquals(" kimi ", existing.getProviderCode(), "code 原样落库（不做 trim 改名）");
        assertEquals(9L, existing.getProviderId(),
                "providerId 必须跟着 code 一起改，否则运行时仍按旧 id 选型 → 请求发往旧端点");
        verify(providerConfigService).getByCode("kimi");
    }

    @Test
    @DisplayName("updateRuntime：providerCode 查不到时清空 providerId（回退默认 Provider）")
    void updateRuntimeClearsProviderIdWhenCodeUnknown() {
        AgentConfig existing = new AgentConfig();
        existing.setId(6L);
        existing.setProviderId(9L);
        when(mapper.selectById(6L)).thenReturn(Optional.of(existing));
        when(providerConfigService.getByCode("已删除的provider")).thenReturn(null);

        AgentConfig runtime = new AgentConfig();
        runtime.setProviderCode("已删除的provider");

        service.updateRuntime(6L, runtime);

        assertNull(existing.getProviderId(),
                "Provider 已删除时必须清空绑定，让运行时回退默认，而不是继续指向不存在的 id");
    }

    @Test
    @DisplayName("updateRuntime：providerCode 为空串时清空绑定（= 跟随默认 Provider）")
    void updateRuntimeClearsProviderIdOnBlankCode() {
        AgentConfig existing = new AgentConfig();
        existing.setId(7L);
        existing.setProviderId(9L);
        when(mapper.selectById(7L)).thenReturn(Optional.of(existing));

        AgentConfig runtime = new AgentConfig();
        runtime.setProviderCode("");

        service.updateRuntime(7L, runtime);

        assertNull(existing.getProviderId(), "空串语义是「跟随默认」，必须清掉旧 id");
        verify(providerConfigService, never()).getByCode(anyString());
    }

    @Test
    @DisplayName("updateRuntime：传了 providerId 就不再反查（显式优先）")
    void updateRuntimePrefersExplicitProviderId() {
        AgentConfig existing = new AgentConfig();
        existing.setId(8L);
        when(mapper.selectById(8L)).thenReturn(Optional.of(existing));

        AgentConfig runtime = new AgentConfig();
        runtime.setProviderCode("kimi");
        runtime.setProviderId(11L);

        service.updateRuntime(8L, runtime);

        assertEquals(11L, existing.getProviderId());
        verify(providerConfigService, never()).getByCode(anyString());
    }

    @Test
    @DisplayName("updateRuntime：null 字段不覆盖已有值（局部更新语义）")
    void updateRuntimeIgnoresNullFields() {
        AgentConfig existing = new AgentConfig();
        existing.setId(9L);
        existing.setModelName("deepseek-v4-pro");
        existing.setThinkingMode("high");
        existing.setTemperature(0.9);
        when(mapper.selectById(9L)).thenReturn(Optional.of(existing));

        AgentConfig runtime = new AgentConfig();   // 全 null

        service.updateRuntime(9L, runtime);

        assertEquals("deepseek-v4-pro", existing.getModelName(), "没传的字段不能被清空");
        assertEquals("high", existing.getThinkingMode());
        assertEquals(0.9, existing.getTemperature());
        verify(mapper, times(1)).update(existing);
    }
}