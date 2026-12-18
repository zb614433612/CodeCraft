package com.example.agentdeepseek.agent.service.impl;

import com.example.agentdeepseek.agent.mapper.AgentConfigMapper;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.agent.service.AgentConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpServerConfigService;
import com.example.agentdeepseek.ops.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Agent配置服务实现
 */
@Slf4j
@Service
public class AgentConfigServiceImpl implements AgentConfigService {

    private final AgentConfigMapper agentConfigMapper;
    private final ProviderConfigService providerConfigService;
    private final JdbcTemplate jdbcTemplate;
    /** 读 sys_config：仅用于取内置 ACP 智能体 id（做可见性排除），不引入 ops 的实现类 */
    private final ConfigService configService;

    public AgentConfigServiceImpl(AgentConfigMapper agentConfigMapper, ProviderConfigService providerConfigService,
                                  JdbcTemplate jdbcTemplate, ConfigService configService) {
        this.agentConfigMapper = agentConfigMapper;
        this.providerConfigService = providerConfigService;
        this.jdbcTemplate = jdbcTemplate;
        this.configService = configService;
    }

    /**
     * 内置 ACP 智能体不可见（A-07）：它只服务方向 A 的内部会话，不得出现在智能体列表 /
     * 设为默认候选 / 定时任务目标 / 技能作用域 / 委托目标五处选择器里。
     *
     * <p>判据 = {@code sys_config['acp.server.agent-config-id']} 的 id（**不是** {@code is_builtin}：
     * 既有的内置「AI 助手」也是 is_builtin=1 且必须可见）。</p>
     */
    public boolean isAcpBuiltinAgent(Long id) {
        if (id == null || configService == null) {
            return false;
        }
        String raw = configService.getValue(AcpServerConfigService.KEY_AGENT_CONFIG_ID);
        return raw != null && raw.trim().equals(String.valueOf(id));
    }

    /** 统一的可见性过滤（新增列举入口时必须复用本方法，不要在调用方各自 if） */
    private List<AgentConfig> visibleOnly(List<AgentConfig> list) {
        if (list == null || list.isEmpty()) {
            return list == null ? new ArrayList<>() : list;
        }
        List<AgentConfig> out = new ArrayList<>(list.size());
        for (AgentConfig a : list) {
            if (a != null && !isAcpBuiltinAgent(a.getId())) {
                out.add(a);
            }
        }
        return out;
    }

    @Override
    public List<AgentConfig> listByUser(Long userId) {
        List<AgentConfig> list = visibleOnly(agentConfigMapper.selectByUser(userId));
        log.info("AgentConfigService.listByUser: userId={}, total={}", userId, list.size());
        for (AgentConfig a : list) {
            log.info("  Agent id={}, name={}, enabled={}, userId={}, isBuiltin={}",
                    a.getId(), a.getName(), a.getEnabled(), a.getUserId(), a.getIsBuiltin());
        }
        return list;
    }

    @Override
    public AgentConfig getById(Long id) {
        if (id == null) {
            return null;
        }
        return agentConfigMapper.selectById(id).orElse(null);
    }

    @Override
    public List<AgentConfig> listAllEnabled() {
        return visibleOnly(agentConfigMapper.selectAllEnabled());
    }

    @Override
    @Transactional
    public AgentConfig create(AgentConfig agentConfig) {
        agentConfig.setCreatedAt(LocalDateTime.now());
        agentConfig.setUpdatedAt(LocalDateTime.now());
        if (agentConfig.getEnabled() == null) {
            agentConfig.setEnabled(1);
        }
        if (agentConfig.getIsDefault() == null) {
            agentConfig.setIsDefault(0);
        }
        if (agentConfig.getIsBuiltin() == null) {
            agentConfig.setIsBuiltin(0);
        }
        if (agentConfig.getProviderId() == null) {
            agentConfig.setProviderId(1L);  // 默认 DeepSeek Provider
        }
        if (agentConfig.getSortOrder() == null) {
            agentConfig.setSortOrder(0);
        }
        if (agentConfig.getAvatar() == null || agentConfig.getAvatar().isEmpty()) {
            agentConfig.setAvatar("🤖");
        }
        agentConfigMapper.insert(agentConfig);
        log.info("用户 {} 创建Agent配置: {} (ID={})", agentConfig.getUserId(), agentConfig.getName(), agentConfig.getId());
        return agentConfig;
    }

    @Override
    @Transactional
    public AgentConfig update(Long id, AgentConfig updated) {
        AgentConfig existing = agentConfigMapper.selectById(id)
                .orElseThrow(() -> new IllegalArgumentException("Agent配置不存在: " + id));

        if (updated.getName() != null) existing.setName(updated.getName());
        if (updated.getDescription() != null) existing.setDescription(updated.getDescription());
        if (updated.getAvatar() != null) existing.setAvatar(updated.getAvatar());
        // ★ 防御性修复：systemPrompt 为空字符串且数据库原值为 null 时不覆盖（保留 NULL = 使用内置默认提示词）
        if (updated.getSystemPrompt() != null) {
            if (updated.getSystemPrompt().trim().isEmpty() && existing.getSystemPrompt() == null) {
                // 保持数据库 NULL，不覆盖
            } else {
                existing.setSystemPrompt(updated.getSystemPrompt());
            }
        }
        // toolNames：`"[]"` 与空串都表示「使用全部工具」，统一归一为 NULL。
        // 若把 `"[]"` 原样写进库，DeepSeekServiceImpl 的 objectMapper.readValue 会解析出空列表，
        // 该 Agent 会变成「一个工具都没有」；而 NULL 才会命中「回退默认工具集」分支。
        // 前端「全部工具」提交的是空串，这里一并归一，避免依赖调用方的写法。
        if (updated.getToolNames() != null) {
            String rawToolNames = updated.getToolNames().trim();
            existing.setToolNames(("[]".equals(rawToolNames) || rawToolNames.isEmpty()) ? null : updated.getToolNames());
        }
        if (updated.getModelName() != null) existing.setModelName(updated.getModelName());
        if (updated.getThinkingMode() != null) existing.setThinkingMode(updated.getThinkingMode());
        if (updated.getExecutionMode() != null) existing.setExecutionMode(updated.getExecutionMode());
        if (updated.getTemperature() != null) existing.setTemperature(updated.getTemperature());
        if (updated.getWorkDir() != null) existing.setWorkDir(updated.getWorkDir());
        if (updated.getSortOrder() != null) existing.setSortOrder(updated.getSortOrder());
        if (updated.getEnabled() != null) existing.setEnabled(updated.getEnabled());
        if (updated.getIsDefault() != null) existing.setIsDefault(updated.getIsDefault());
        if (updated.getProviderId() != null) existing.setProviderId(updated.getProviderId());
        // ★ 修复：添加 characterProfile 更新（之前遗漏导致编辑性格后无法保存）
        if (updated.getCharacterProfile() != null) {
            existing.setCharacterProfile(updated.getCharacterProfile());
        }

        existing.setUpdatedAt(LocalDateTime.now());
        agentConfigMapper.update(existing);
        log.info("更新Agent配置: {} (ID={})", existing.getName(), id);
        return existing;
    }

    @Override
    @Transactional
    public void delete(Long id) {
        AgentConfig existing = agentConfigMapper.selectById(id)
                .orElseThrow(() -> new IllegalArgumentException("Agent配置不存在: " + id));
        if (existing.getIsBuiltin() != null && existing.getIsBuiltin() == 1) {
            throw new IllegalArgumentException("内置Agent不允许删除");
        }
        // 级联删除：子Agent日志 ← 会话消息 ← 会话
        jdbcTemplate.update("DELETE FROM sub_agent_log WHERE parent_conversation_id IN (SELECT id FROM conversation WHERE agent_config_id = ?)", id);
        jdbcTemplate.update("DELETE FROM conversation_message WHERE conversation_id IN (SELECT id FROM conversation WHERE agent_config_id = ?)", id);
        jdbcTemplate.update("DELETE FROM conversation WHERE agent_config_id = ?", id);
        // 级联删除关联的技能
        jdbcTemplate.update("DELETE FROM skill WHERE agent_config_id = ?", id);
        // 级联删除定时任务
        jdbcTemplate.update("DELETE FROM schedule_task WHERE agent_config_id = ?", id);
        // 最后删除 Agent 配置
        agentConfigMapper.delete(id);
        log.info("删除Agent配置及所有关联数据: {} (ID={})", existing.getName(), id);
    }

    @Override
    @Transactional
    public AgentConfig setDefault(Long id, Long userId) {
        AgentConfig target = agentConfigMapper.selectById(id)
                .orElseThrow(() -> new IllegalArgumentException("Agent配置不存在: " + id));

        // 取消该用户其他Agent的isDefault标记（同时取消系统级默认Agent）
        if (userId != null) {
            jdbcTemplate.update(
                    "UPDATE agent_config SET is_default = 0, updated_at = NOW() WHERE is_default = 1 AND (user_id = ? OR user_id IS NULL)",
                    userId);
        } else {
            jdbcTemplate.update(
                    "UPDATE agent_config SET is_default = 0, updated_at = NOW() WHERE is_default = 1");
        }

        // 设置目标Agent为默认
        target.setIsDefault(1);
        target.setUpdatedAt(LocalDateTime.now());
        agentConfigMapper.update(target);
        log.info("设置默认Agent: {} (ID={})", target.getName(), id);
        return target;
    }

    @Override
    @Transactional
    public AgentConfig updateRuntime(Long id, AgentConfig runtimeConfig) {
        AgentConfig existing = agentConfigMapper.selectById(id)
                .orElseThrow(() -> new IllegalArgumentException("Agent配置不存在: " + id));
        if (runtimeConfig.getModelName() != null) existing.setModelName(runtimeConfig.getModelName());
        if (runtimeConfig.getThinkingMode() != null) existing.setThinkingMode(runtimeConfig.getThinkingMode());
        if (runtimeConfig.getExecutionMode() != null) existing.setExecutionMode(runtimeConfig.getExecutionMode());
        if (runtimeConfig.getTemperature() != null) existing.setTemperature(runtimeConfig.getTemperature());
        if (runtimeConfig.getWorkDir() != null) existing.setWorkDir(runtimeConfig.getWorkDir());
        if (runtimeConfig.getProviderCode() != null) {
            // providerCode 出现在请求体中 = 本次要更新 Provider 绑定，以它为语义源同步 providerId：
            // 两字段必须一致，否则运行时按 providerId 选型会命中旧 Provider
            // （v3「切换 Provider 无效」根因：前端只写 code，providerId 残留旧值 → 请求仍发往旧端点）
            existing.setProviderCode(runtimeConfig.getProviderCode());
            if (runtimeConfig.getProviderId() != null) {
                existing.setProviderId(runtimeConfig.getProviderId());
            } else if (!runtimeConfig.getProviderCode().isBlank()) {
                // 只传了 code：按 code 反查 id 同步；code 无效（Provider 已删除）则清空绑定，运行时回退默认
                ProviderConfig provider = providerConfigService.getByCode(runtimeConfig.getProviderCode().trim());
                existing.setProviderId(provider != null ? provider.getId() : null);
            } else {
                existing.setProviderId(null); // 空串 = 跟随默认 Provider，清掉旧 id 绑定
            }
        } else if (runtimeConfig.getProviderId() != null) {
            existing.setProviderId(runtimeConfig.getProviderId());
        }
        existing.setUpdatedAt(LocalDateTime.now());
        agentConfigMapper.update(existing);
        log.info("更新Agent运行时配置: {} (ID={})", existing.getName(), id);
        return existing;
    }
}
