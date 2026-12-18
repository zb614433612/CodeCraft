package com.example.agentdeepseek.ops.acp.service.impl;

import com.example.agentdeepseek.AgentDeepseekApplication;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.ops.acp.AcpProperties;
import com.example.agentdeepseek.ops.acp.model.dto.AcpServerConfigUpdateRequest;
import com.example.agentdeepseek.ops.acp.model.vo.AcpServerConfigVO;
import com.example.agentdeepseek.ops.acp.model.vo.AcpToolVO;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.acp.support.AcpPermissionLevels;
import com.example.agentdeepseek.ops.acp.support.AcpToolWhitelistResolver;
import com.example.agentdeepseek.ops.service.ConfigService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.ToolRegistry;
import com.example.agentdeepseek.tool.permission.ToolPermissionMetadata;
import com.example.agentdeepseek.tool.permission.ToolPermissionRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 方向 A 配置服务实现。
 *
 * <p>配置真源 = {@code sys_config} 的 {@code acp.*} 键；工具白名单的<b>执行点</b> =
 * 一条内置 {@code agent_config} 记录的 {@code tool_names}（DeepSeekServiceImpl 据此生成
 * {@code _allowedToolNames} → {@code ToolExecutor} 的授权校验）。</p>
 *
 * <p>内置 ACP 智能体：{@code is_builtin=1}（复用它「内置、不可删除」的既有语义），
 * 但「不出现在智能体管理页 / 各类选择器」靠 {@code agent} 域的 id 排除实现 —— 不能拿
 * {@code is_builtin} 当隐藏判据（既有可见的内置「AI 助手」也是 1）。</p>
 */
@Slf4j
@Service
public class AcpServerConfigServiceImpl implements AcpServerConfigService {

    /** sys_config 键（唯一写法；页面可改，即时生效）。
     *  {@link #KEY_ENABLED} / {@link #KEY_AGENT_CONFIG_ID} 的定义在接口里（agent 域排除时也要用）。 */
    public static final String KEY_ENABLED = AcpServerConfigService.KEY_ENABLED;
    public static final String KEY_AGENT_CONFIG_ID = AcpServerConfigService.KEY_AGENT_CONFIG_ID;
    public static final String KEY_WHITELIST_MODE = "acp.server.tool-whitelist-mode";
    public static final String KEY_WHITELIST = "acp.server.tool-whitelist";
    public static final String KEY_ALLOWED_DIRS = "acp.server.allowed-dirs";
    public static final String KEY_PERMISSION_MODE = "acp.server.permission-mode";
    public static final String KEY_RETENTION_MAX = "acp.session.retention-max";
    public static final String KEY_RETENTION_DAYS = "acp.session.retention-days";

    public static final int DEFAULT_RETENTION_MAX = 200;
    public static final int DEFAULT_RETENTION_DAYS = 30;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ConfigService configService;
    private final AgentConfigService agentConfigService;
    private final ToolRegistry toolRegistry;
    private final ToolPermissionRegistry permissionRegistry;
    private final AcpProperties properties;
    private final int serverPort;

    public AcpServerConfigServiceImpl(ConfigService configService,
                                      AgentConfigService agentConfigService,
                                      ToolRegistry toolRegistry,
                                      ToolPermissionRegistry permissionRegistry,
                                      AcpProperties properties,
                                      @Value("${server.port:8084}") int serverPort) {
        this.configService = configService;
        this.agentConfigService = agentConfigService;
        this.toolRegistry = toolRegistry;
        this.permissionRegistry = permissionRegistry;
        this.properties = properties;
        this.serverPort = serverPort;
    }

    // ==================== 读 ====================

    @Override
    public AcpServerConfigVO getConfig() {
        AcpServerConfigVO vo = new AcpServerConfigVO();
        vo.setEnabled(isEnabled());
        vo.setWhitelistMode(readWhitelistMode());
        vo.setToolWhitelist(parseStringList(configService.getValue(KEY_WHITELIST)));
        vo.setAllowedDirs(parseStringList(configService.getValue(KEY_ALLOWED_DIRS)));
        vo.setPermissionMode(readPermissionMode());
        vo.setPermissionModes(AcpPermissionLevels.allModes());
        vo.setMaxActiveSessions(properties.getMaxActiveSessions());
        vo.setRetentionMax(readInt(KEY_RETENTION_MAX, DEFAULT_RETENTION_MAX));
        vo.setRetentionDays(readInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS));
        vo.setLaunchCommand(launchCommand());
        return vo;
    }

    @Override
    public List<AcpToolVO> listTools() {
        List<AcpToolVO> result = new ArrayList<>();
        for (Tool tool : toolRegistry.getAllTools()) {
            String name = tool.getName();
            ToolPermissionMetadata meta = permissionRegistry.getMetadata(name);
            AcpToolVO vo = new AcpToolVO();
            vo.setName(name);
            vo.setTitle(firstLine(tool.getDescription(), name));
            vo.setModifiesFiles(meta.affectsData());
            vo.setHighRisk(meta.highRisk());
            vo.setReadOnly(!meta.affectsData() && !meta.highRisk());
            result.add(vo);
        }
        result.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return result;
    }

    @Override
    public List<String> resolveWhitelist() {
        List<AcpToolVO> tools = listTools();
        List<String> all = new ArrayList<>();
        List<String> readOnly = new ArrayList<>();
        for (AcpToolVO t : tools) {
            all.add(t.getName());
            if (t.isReadOnly()) {
                readOnly.add(t.getName());
            }
        }
        List<String> specified = parseStringList(configService.getValue(KEY_WHITELIST));
        return AcpToolWhitelistResolver.resolve(readWhitelistMode(), specified, all, readOnly);
    }

    @Override
    public String getPermissionMode() {
        return readPermissionMode();
    }

    @Override
    public boolean isEnabled() {
        return "true".equalsIgnoreCase(String.valueOf(configService.getValue(KEY_ENABLED)));
    }

    // ==================== 写 ====================

    @Override
    public AcpServerConfigVO updateConfig(AcpServerConfigUpdateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String mode = isBlank(request.getWhitelistMode())
                ? readWhitelistMode() : AcpToolWhitelistResolver.normalize(request.getWhitelistMode());
        boolean enabling = Boolean.TRUE.equals(request.getEnabled());
        boolean openAll = AcpToolWhitelistResolver.MODE_ALL.equals(mode);
        if ((enabling || openAll) && !Boolean.TRUE.equals(request.getRiskAcknowledged())) {
            throw new IllegalArgumentException(enabling
                    ? "开启「对外提供」需要二次确认（riskAcknowledged=true）"
                    : "把暴露范围切到「全部开放」需要二次确认（riskAcknowledged=true）");
        }

        List<String> specified = request.getToolWhitelist() == null ? List.of() : request.getToolWhitelist();
        List<String> allNames = new ArrayList<>();
        for (AcpToolVO t : listTools()) {
            allNames.add(t.getName());
        }
        List<String> unknown = AcpToolWhitelistResolver.unknownNames(specified, allNames);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("未知的工具名：" + String.join("、", unknown));
        }
        if (AcpToolWhitelistResolver.MODE_SPECIFIED.equals(mode) && specified.isEmpty()) {
            throw new IllegalArgumentException("「指定工具」模式至少要选择一个工具");
        }

        String permissionMode = isBlank(request.getPermissionMode())
                ? readPermissionMode() : AcpPermissionLevels.normalize(request.getPermissionMode());
        List<String> allowedDirs = normalizeAllowedDirs(request.getAllowedDirs());

        if (request.getEnabled() != null) {
            configService.setValue(KEY_ENABLED, String.valueOf(request.getEnabled()));
        }
        configService.setValue(KEY_WHITELIST_MODE, mode);
        configService.setValue(KEY_WHITELIST, toJsonArray(specified));
        configService.setValue(KEY_ALLOWED_DIRS, toJsonArray(allowedDirs));
        configService.setValue(KEY_PERMISSION_MODE, permissionMode);

        syncBuiltinAgentTools();
        log.info("[ACP] 方向 A 配置已保存: enabled={}, mode={}, permission={}",
                request.getEnabled(), mode, permissionMode);
        return getConfig();
    }

    @Override
    public void syncBuiltinAgentTools() {
        List<String> whitelist = resolveWhitelist();
        if (whitelist.isEmpty()) {
            // 空白名单会被 AgentConfigService 归一成 NULL（= 全部工具），必须拒绝而不是静默放开
            throw new IllegalArgumentException("白名单解析为空：拒绝同步（空白名单会被当作「全部工具」）");
        }
        Long id = getOrCreateBuiltinAgentConfigId();
        AgentConfig patch = new AgentConfig();
        patch.setToolNames(toJsonArray(whitelist));
        agentConfigService.update(id, patch);
        log.info("[ACP] 内置 ACP 智能体工具白名单已同步: id={}, count={}", id, whitelist.size());
    }

    @Override
    public Long getOrCreateBuiltinAgentConfigId() {
        Long id = getBuiltinAgentConfigId();
        if (id != null && agentConfigService.getById(id) != null) {
            return id;
        }
        List<String> whitelist = resolveWhitelist();
        if (whitelist.isEmpty()) {
            throw new IllegalArgumentException("白名单为空，无法创建内置 ACP 智能体");
        }
        AgentConfig cfg = new AgentConfig();
        cfg.setName(ACP_AGENT_NAME);
        cfg.setDescription("ACP 会话（内置）：它的工具清单就是 ACP 对外白名单，请在「ACP 管理」页维护");
        cfg.setAvatar("🔌");
        cfg.setToolNames(toJsonArray(whitelist));
        cfg.setEnabled(1);
        cfg.setIsDefault(0);
        cfg.setIsBuiltin(1);
        cfg.setUserId(null);
        AgentConfig created = agentConfigService.create(cfg);
        configService.setValue(KEY_AGENT_CONFIG_ID, String.valueOf(created.getId()));
        log.info("[ACP] 已创建内置 ACP 智能体: id={}", created.getId());
        return created.getId();
    }

    @Override
    public Long getBuiltinAgentConfigId() {
        String raw = configService.getValue(KEY_AGENT_CONFIG_ID);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            log.warn("[ACP] sys_config 的 {} 不是合法 id: {}", KEY_AGENT_CONFIG_ID, raw);
            return null;
        }
    }

    @Override
    public String launchCommand() {
        String jar = currentJarPath();
        if (jar == null) {
            return null;
        }
        return "java -jar \"" + jar + "\" --acp-stdio --port=" + serverPort;
    }

    // ==================== 内部 ====================

    private String readWhitelistMode() {
        String raw = configService.getValue(KEY_WHITELIST_MODE);
        try {
            return AcpToolWhitelistResolver.normalize(raw);
        } catch (IllegalArgumentException e) {
            log.warn("[ACP] sys_config 的白名单模式非法，回退默认只读集: {}", raw);
            return AcpToolWhitelistResolver.MODE_READONLY_SET;
        }
    }

    private String readPermissionMode() {
        try {
            return AcpPermissionLevels.normalize(configService.getValue(KEY_PERMISSION_MODE));
        } catch (IllegalArgumentException e) {
            log.warn("[ACP] sys_config 的权限档位非法，回退 manual");
            return AcpPermissionLevels.MODE_MANUAL;
        }
    }

    private int readInt(String key, int defaultValue) {
        String raw = configService.getValue(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /** 允许目录：必须是存在的目录；归一化（去 .. / 统一分隔符）后落库（S-04） */
    private List<String> normalizeAllowedDirs(List<String> dirs) {
        List<String> out = new ArrayList<>();
        if (dirs == null) {
            return out;
        }
        for (String d : dirs) {
            if (d == null || d.isBlank()) {
                continue;
            }
            Path p = Path.of(d.trim());
            if (!p.isAbsolute()) {
                throw new IllegalArgumentException("允许目录必须是绝对路径：" + d);
            }
            if (!java.nio.file.Files.isDirectory(p)) {
                throw new IllegalArgumentException("允许目录不存在或不是目录：" + d);
            }
            try {
                String real = p.toRealPath().toString();
                if (!out.contains(real)) {
                    out.add(real);
                }
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("允许目录无法解析：" + d);
            }
        }
        return out;
    }

    private String currentJarPath() {
        try {
            URL url = AgentDeepseekApplication.class.getProtectionDomain().getCodeSource().getLocation();
            if (url == null) {
                return null;
            }
            Path path = Path.of(url.toURI());
            if (!path.toString().toLowerCase().endsWith(".jar")) {
                return null;   // IDE / classes 目录直跑：没有可复制的启动命令
            }
            return path.toAbsolutePath().toString();
        } catch (Exception e) {
            log.debug("[ACP] 取 jar 路径失败: {}", e.getMessage());
            return null;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String firstLine(String desc, String fallback) {
        if (desc == null || desc.isBlank()) {
            return fallback;
        }
        String flat = desc.replace('\r', ' ').replace('\n', ' ').trim();
        return flat.length() <= 60 ? flat : flat.substring(0, 60);
    }

    private static List<String> parseStringList(String json) {
        List<String> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            ArrayNode arr = (ArrayNode) MAPPER.readTree(json);
            arr.forEach(n -> {
                String s = n.asText("");
                if (!s.isBlank() && !out.contains(s)) {
                    out.add(s);
                }
            });
        } catch (Exception e) {
            log.warn("[ACP] sys_config 的 JSON 数组解析失败，按空处理: {}", e.getMessage());
        }
        return out;
    }

    private static String toJsonArray(List<String> values) {
        ArrayNode arr = MAPPER.createArrayNode();
        if (values != null) {
            values.forEach(arr::add);
        }
        return arr.toString();
    }
}
