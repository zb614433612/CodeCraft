package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.model.dto.AcpServerConfigUpdateRequest;
import com.example.agentdeepseek.ops.acp.model.vo.AcpServerConfigVO;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.acp.service.impl.AcpServerConfigServiceImpl;
import com.example.agentdeepseek.ops.acp.support.AcpToolWhitelistResolver;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermissionMetadata;
import com.example.agentdeepseek.tool.permission.ToolPermissionRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 方向 A 配置服务（{@code AcpServerConfigServiceImpl}）的行为护栏 —— 第 2 轮补齐。
 *
 * <p>覆盖三类「写错了不报错、只会静默放开」的语义：</p>
 * <ol>
 *   <li><b>二次确认</b>：开启对外提供 / 切到「全部开放」必须带 {@code riskAcknowledged=true}；</li>
 *   <li><b>白名单三态解析</b>：{@code READONLY_SET} 只取只读工具；未知工具名要报错（不静默忽略）；</li>
 *   <li><b>内置 ACP 智能体</b>：首次开启时创建（{@code is_builtin=1}）并把白名单同步进它的 tool_names。</li>
 * </ol>
 */
class AcpServerConfigServiceTest {

    /** 内存版 ConfigService（避免 mock setValue/getValue 的来回打桩） */
    private static final class MapConfigService implements ConfigService {
        final Map<String, String> map = new HashMap<>();

        @Override
        public String getValue(String key) {
            return map.get(key);
        }

        @Override
        public void setValue(String key, String value) {
            map.put(key, value);
        }
    }

    private MapConfigService configService;
    private AgentConfigService agentConfigService;
    private AcpServerConfigServiceImpl service;

    private static Tool tool(String name, String desc) {
        Tool t = mock(Tool.class);
        when(t.getName()).thenReturn(name);
        when(t.getDescription()).thenReturn(desc);
        return t;
    }

    @BeforeEach
    void setUp() {
        configService = new MapConfigService();
        agentConfigService = mock(AgentConfigService.class);

        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        // ⚠️ 先把 mock 建完再起一次 when(...)：在 when(...) 里嵌套调用另一个 when(...) 会触发 Mockito 的
        //    UnfinishedStubbing（外层桩未完成又开了新桩）。
        Tool t1 = tool("file_explorer", "读取文件与目录");
        Tool t2 = tool("git_query", "查询 Git 历史");
        Tool t3 = tool("file_writer", "写入与修改文件");
        when(toolRegistry.getAllTools()).thenReturn(List.of(t1, t2, t3));

        ToolPermissionRegistry permissionRegistry = mock(ToolPermissionRegistry.class);
        when(permissionRegistry.getMetadata("file_explorer"))
                .thenReturn(new ToolPermissionMetadata(OperationCategory.READ, false, true, false, "只读"));
        when(permissionRegistry.getMetadata("git_query"))
                .thenReturn(new ToolPermissionMetadata(OperationCategory.GIT, false, false, false, "只读"));
        when(permissionRegistry.getMetadata("file_writer"))
                .thenReturn(new ToolPermissionMetadata(OperationCategory.WRITE, true, true, false, "写文件"));

        AcpProperties props = new AcpProperties();
        service = new AcpServerConfigServiceImpl(configService, agentConfigService, toolRegistry,
                permissionRegistry, props, 8084);
    }

    @Test
    @DisplayName("默认态：未开对外提供、白名单=只读集、权限档位=manual、上限 3（只有 manual / readonly 两档）")
    void defaultsWhenNothingConfigured() {
        AcpServerConfigVO vo = service.getConfig();
        assertFalse(vo.isEnabled());
        assertEquals(AcpToolWhitelistResolver.MODE_READONLY_SET, vo.getWhitelistMode());
        assertEquals("manual", vo.getPermissionMode());
        assertEquals(List.of("manual", "readonly"), vo.getPermissionModes(), "方向 A 不含 auto 档");
        assertEquals(3, vo.getMaxActiveSessions());
        assertEquals(200, vo.getRetentionMax());
        assertEquals(30, vo.getRetentionDays());
    }

    @Test
    @DisplayName("白名单三态：READONLY_SET 只取只读工具（不含 file_writer）")
    void readonlySetOnlyPicksReadOnlyTools() {
        List<String> wl = service.resolveWhitelist();
        assertTrue(wl.contains("file_explorer"));
        assertTrue(wl.contains("git_query"));
        assertFalse(wl.contains("file_writer"), "改数据的工具不得进只读集");
    }

    @Test
    @DisplayName("A-2：开启对外提供但没勾二次确认 → 抛 IllegalArgumentException")
    void enablingRequiresRiskAcknowledgement() {
        AcpServerConfigUpdateRequest req = new AcpServerConfigUpdateRequest();
        req.setEnabled(true);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.updateConfig(req));
        assertTrue(ex.getMessage().contains("二次确认"), "错误消息要说明需要二次确认：" + ex.getMessage());
    }

    @Test
    @DisplayName("A-2：切到「全部开放」也要二次确认")
    void openAllRequiresRiskAcknowledgement() {
        AcpServerConfigUpdateRequest req = new AcpServerConfigUpdateRequest();
        req.setWhitelistMode(AcpToolWhitelistResolver.MODE_ALL);
        assertThrows(IllegalArgumentException.class, () -> service.updateConfig(req));
    }

    @Test
    @DisplayName("A-2：白名单里写了未知工具名 → 400 语义（抛异常并点名，不静默忽略）")
    void unknownToolNameIsRejected() {
        AcpServerConfigUpdateRequest req = new AcpServerConfigUpdateRequest();
        req.setWhitelistMode(AcpToolWhitelistResolver.MODE_SPECIFIED);
        req.setToolWhitelist(List.of("file_explorer", "not_a_tool"));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.updateConfig(req));
        assertTrue(ex.getMessage().contains("not_a_tool"));
    }

    @Test
    @DisplayName("A-2：SPECIFIED 但一个都没选 → 拒绝（空白名单会被当「全部工具」）")
    void specifiedWithEmptyListIsRejected() {
        AcpServerConfigUpdateRequest req = new AcpServerConfigUpdateRequest();
        req.setWhitelistMode(AcpToolWhitelistResolver.MODE_SPECIFIED);
        req.setToolWhitelist(List.of());
        assertThrows(IllegalArgumentException.class, () -> service.updateConfig(req));
    }

    @Test
    @DisplayName("A-2：带二次确认开启 → 建内置 ACP 智能体（is_builtin=1）并把白名单同步进 tool_names")
    void enablingCreatesBuiltinAgentAndSyncsWhitelist() {
        when(agentConfigService.create(any(AgentConfig.class))).thenAnswer(inv -> {
            AgentConfig c = inv.getArgument(0);
            c.setId(77L);
            return c;
        });
        when(agentConfigService.getById(77L)).thenReturn(new AgentConfig());

        AcpServerConfigUpdateRequest req = new AcpServerConfigUpdateRequest();
        req.setEnabled(true);
        req.setRiskAcknowledged(true);
        AcpServerConfigVO vo = service.updateConfig(req);

        assertTrue(vo.isEnabled(), "开关应已持久化到 sys_config");
        assertEquals("true", configService.getValue(AcpServerConfigService.KEY_ENABLED));
        assertEquals("77", configService.getValue(AcpServerConfigService.KEY_AGENT_CONFIG_ID)
                , "内置智能体 id 要记进 sys_config（agent 域据此做可见性排除）");
        verify(agentConfigService).create(any(AgentConfig.class));
        verify(agentConfigService).update(eq(77L), any(AgentConfig.class));
        assertNotNull(service.getBuiltinAgentConfigId());
    }
}
