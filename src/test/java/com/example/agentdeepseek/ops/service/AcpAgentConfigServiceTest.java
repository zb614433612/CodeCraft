package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.ops.acp.client.AcpConnectionState;
import com.example.agentdeepseek.ops.acp.client.AcpLinkState;
import com.example.agentdeepseek.ops.acp.mapper.AcpAgentConfigMapper;
import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.impl.AcpAgentConfigServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 方向 B 配置服务（2026-12-17 二期 F-78）：校验 / 脱敏 / env 空值保持原值 / 可委托解析。
 */
class AcpAgentConfigServiceTest {

    private AcpAgentConfigMapper mapper;
    private AcpAgentConfigServiceImpl service;
    private String workDir;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        mapper = mock(AcpAgentConfigMapper.class);
        ObjectProvider<AcpLinkState> links = mock(ObjectProvider.class);
        when(links.getIfAvailable()).thenReturn(null);
        service = new AcpAgentConfigServiceImpl(mapper, links);
        workDir = System.getProperty("java.io.tmpdir");
    }

    private AcpAgentDtos.SaveRequest req(String name) {
        AcpAgentDtos.SaveRequest r = new AcpAgentDtos.SaveRequest();
        r.setName(name);
        r.setCommand("node");
        r.setWorkDir(workDir);
        r.setConnectTimeoutSec(30);
        r.setTaskTimeoutSec(600);
        r.setPermissionLevel("MANUAL");
        r.setRiskAcknowledged(true);
        List<AcpAgentDtos.EnvVar> env = new ArrayList<>();
        AcpAgentDtos.EnvVar e1 = new AcpAgentDtos.EnvVar();
        e1.setKey("API_KEY");
        e1.setValue("s3cret-value");
        e1.setSecret(true);
        env.add(e1);
        AcpAgentDtos.EnvVar e2 = new AcpAgentDtos.EnvVar();
        e2.setKey("MODE");
        e2.setValue("fast");
        e2.setSecret(false);
        env.add(e2);
        r.setEnv(env);
        return r;
    }

    @Test
    @DisplayName("B-3：新建必须带 riskAcknowledged（否则抛异常，不静默放行）")
    void createRequiresRiskAck() {
        AcpAgentDtos.SaveRequest r = req("agent-a");
        r.setRiskAcknowledged(null);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> service.create(r));
        assertTrue(e.getMessage().contains("风险确认"));
    }

    @Test
    @DisplayName("B-3：新建成功 → 落库 + VO 只给 hasEnv/envCount/secretCount（不出现 env value）")
    void createMasksEnv() {
        when(mapper.insert(any(AcpAgentConfig.class))).thenAnswer(inv -> {
            inv.getArgument(0, AcpAgentConfig.class).setId(9L);
            return 1;
        });
        AcpAgentDtos.AgentVO vo = service.create(req("agent-a"));
        assertNotNull(vo.getId());
        assertTrue(vo.isHasEnv());
        assertEquals(2, vo.getEnvCount());
        assertEquals(1, vo.getSecretCount());
        assertEquals(2, vo.getEnvKeys().size(), "详情回填 envKeys（只有 key + secret，无 value）");
        assertFalse(vo.getEnvKeys().toString().contains("s3cret-value"), "env value 绝不能出现在出参里");
        verify(mapper).insert(any(AcpAgentConfig.class));
    }

    @Test
    @DisplayName("B-3：重名 → 抛「名称已存在」；工作目录相对路径 → 抛异常")
    void createValidates() {
        AcpAgentConfig exists = new AcpAgentConfig();
        exists.setId(1L);
        exists.setName("agent-a");
        when(mapper.selectByName("agent-a")).thenReturn(exists);
        IllegalArgumentException dup = assertThrows(IllegalArgumentException.class,
                () -> service.create(req("agent-a")));
        assertTrue(dup.getMessage().contains("已存在"));

        AcpAgentConfigMapper mapper2 = mapper;
        when(mapper2.selectByName("agent-b")).thenReturn(null);
        AcpAgentDtos.SaveRequest rel = req("agent-b");
        rel.setWorkDir("relative/dir");
        assertThrows(IllegalArgumentException.class, () -> service.create(rel));
    }

    @Test
    @DisplayName("B-3：超时越界 → 抛异常（连接 5~300 / 任务 30~3600）")
    void rejectsTimeoutOutOfRange() {
        AcpAgentDtos.SaveRequest r = req("agent-c");
        r.setConnectTimeoutSec(2);
        assertThrows(IllegalArgumentException.class, () -> service.create(r));
        r.setConnectTimeoutSec(30);
        r.setTaskTimeoutSec(99999);
        assertThrows(IllegalArgumentException.class, () -> service.create(r));
    }

    @Test
    @DisplayName("B-4：更新时 env 的 value 为空 → 保持原值（密钥不被清空）")
    void updateKeepsEnvValueWhenBlank() {
        AcpAgentConfig existing = new AcpAgentConfig();
        existing.setId(5L);
        existing.setName("agent-x");
        existing.setEnv("[{\"key\":\"API_KEY\",\"value\":\"old-secret\",\"secret\":true}]");
        existing.setWorkDir(workDir);
        when(mapper.selectById(5L)).thenReturn(existing);

        AcpAgentDtos.SaveRequest r = new AcpAgentDtos.SaveRequest();
        List<AcpAgentDtos.EnvVar> env = new ArrayList<>();
        AcpAgentDtos.EnvVar e = new AcpAgentDtos.EnvVar();
        e.setKey("API_KEY");
        e.setValue("");       // 空 = 保持原值
        e.setSecret(true);
        env.add(e);
        r.setEnv(env);

        service.update(5L, r);

        ArgumentCaptor<AcpAgentConfig> captor = ArgumentCaptor.forClass(AcpAgentConfig.class);
        verify(mapper).update(captor.capture());
        String envJson = captor.getValue().getEnv();
        assertNotNull(envJson);
        assertTrue(envJson.contains("old-secret"), "value 为空时必须保住原密钥，实际：" + envJson);
    }

    @Test
    @DisplayName("findDelegatable：数字 id / 名称都能解析；未启用返回 null")
    void findDelegatable() {
        AcpAgentConfig enabled = new AcpAgentConfig();
        enabled.setId(7L);
        enabled.setName("外部助手");
        enabled.setEnabled(true);
        when(mapper.selectById(7L)).thenReturn(enabled);
        when(mapper.selectByName("外部助手")).thenReturn(enabled);

        assertNotNull(service.findDelegatable("7"));
        assertNotNull(service.findDelegatable("外部助手"));

        AcpAgentConfig disabled = new AcpAgentConfig();
        disabled.setId(8L);
        disabled.setName("停用的");
        disabled.setEnabled(false);
        when(mapper.selectById(8L)).thenReturn(disabled);
        assertNull(service.findDelegatable("8"), "未启用的外部配置不得成为委托目标");
        assertNull(service.findDelegatable("不存在的名字"));
    }

    @Test
    @DisplayName("BUG-05：enabled=false 时优先报 DISABLED（即便内存态是 IDLE）；DISCONNECTING 过渡态保留")
    @SuppressWarnings("unchecked")
    void disabledWinsOverIdleMemoryState() {
        AcpLinkState link = mock(AcpLinkState.class);
        when(link.stateOf(11L)).thenReturn(AcpConnectionState.IDLE);
        when(link.stateOf(12L)).thenReturn(AcpConnectionState.DISCONNECTING);
        when(link.stateOf(13L)).thenReturn(AcpConnectionState.CONNECTED);
        ObjectProvider<AcpLinkState> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(link);
        AcpAgentConfigServiceImpl svc = new AcpAgentConfigServiceImpl(mapper, provider);

        // 停用 + 内存态 IDLE（就是 BUG-05 的现场）→ 必须报 DISABLED
        AcpAgentConfig disabled = new AcpAgentConfig();
        disabled.setId(11L);
        disabled.setEnabled(false);
        disabled.setLastStatus("IDLE");
        when(mapper.selectById(11L)).thenReturn(disabled);
        assertEquals("DISABLED", svc.getDetail(11L).getState(), "停用后即使内存态是 IDLE 也必须报 DISABLED");

        // 列表同一口径
        when(mapper.selectAll()).thenReturn(List.of(disabled));
        assertEquals("DISABLED", svc.listAll().get(0).getState());

        // 「断开中」是进行态，要留给用户看到
        AcpAgentConfig disconnecting = new AcpAgentConfig();
        disconnecting.setId(12L);
        disconnecting.setEnabled(false);
        when(mapper.selectById(12L)).thenReturn(disconnecting);
        assertEquals("DISCONNECTING", svc.getDetail(12L).getState(), "断开中的过渡态不得被打平成 DISABLED");

        // 启用时仍以内存实时态为准
        AcpAgentConfig enabled = new AcpAgentConfig();
        enabled.setId(13L);
        enabled.setEnabled(true);
        when(mapper.selectById(13L)).thenReturn(enabled);
        assertEquals("CONNECTED", svc.getDetail(13L).getState());
    }

    @Test
    @DisplayName("BUG-06：enabled=true 时不得信内存里的 DISABLED（上次停用的残留）→ 回退 lastStatus=IDLE")
    @SuppressWarnings("unchecked")
    void enabledTrueIgnoresStaleDisabledMemoryState() {
        AcpLinkState link = mock(AcpLinkState.class);
        // 现场：disable 把内存置为 DISABLED；接着 enable 只写库（enabled=true, lastStatus=IDLE），
        // 此时内存仍是 DISABLED —— enable 的响应快照不得报 DISABLED
        when(link.stateOf(31L)).thenReturn(AcpConnectionState.DISABLED);
        when(link.stateOf(32L)).thenReturn(AcpConnectionState.DISABLED);
        ObjectProvider<AcpLinkState> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(link);
        AcpAgentConfigServiceImpl svc = new AcpAgentConfigServiceImpl(mapper, provider);

        AcpAgentConfig enabled = new AcpAgentConfig();
        enabled.setId(31L);
        enabled.setEnabled(true);
        enabled.setLastStatus("IDLE");   // setEnabled(true) 写入的值
        when(mapper.selectById(31L)).thenReturn(enabled);
        assertEquals("IDLE", svc.getDetail(31L).getState(), "enabled=true 时 state 不得为 DISABLED（BUG-06）");

        // autoConnect:false 路径（无内存态）同样应为 IDLE —— 没被改坏
        AcpAgentConfig firstEnable = new AcpAgentConfig();
        firstEnable.setId(32L);
        firstEnable.setEnabled(true);
        firstEnable.setLastStatus("IDLE");
        when(mapper.selectById(32L)).thenReturn(firstEnable);
        assertEquals("IDLE", svc.getDetail(32L).getState(), "autoConnect=false 首次 enable 仍应为 IDLE");

        // 其它真实运行态（CONNECTING/CONNECTED/FAILED）照旧采用
        when(link.stateOf(33L)).thenReturn(AcpConnectionState.CONNECTING);
        AcpAgentConfig connecting = new AcpAgentConfig();
        connecting.setId(33L);
        connecting.setEnabled(true);
        connecting.setLastStatus("IDLE");
        when(mapper.selectById(33L)).thenReturn(connecting);
        assertEquals("CONNECTING", svc.getDetail(33L).getState());
    }

    @Test
    @DisplayName("B-4：权限档位只收 MANUAL / AUTO；未知值抛异常")
    void permissionLevelValidated() {
        AcpAgentConfig existing = new AcpAgentConfig();
        existing.setId(6L);
        existing.setEnabled(true);
        when(mapper.selectById(6L)).thenReturn(existing);

        AcpAgentDtos.SaveRequest r = new AcpAgentDtos.SaveRequest();
        r.setPermissionLevel("READONLY");
        assertThrows(IllegalArgumentException.class, () -> service.update(6L, r));
    }
}
