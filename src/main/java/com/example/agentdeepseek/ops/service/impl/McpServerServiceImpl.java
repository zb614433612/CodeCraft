package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.ops.mapper.McpServerMapper;
import com.example.agentdeepseek.ops.mcp.client.McpClientManager;
import com.example.agentdeepseek.ops.mcp.client.McpConnection;
import com.example.agentdeepseek.ops.model.entity.McpServerConfig;
import com.example.agentdeepseek.ops.model.vo.McpServerVO;
import com.example.agentdeepseek.ops.service.McpServerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * MCP 外部服务器配置服务
 * 提供 mcp_server 配置的 CRUD，并在创建/更新/删除时联动 McpClientManager
 * 完成连接的建立、重连与断开（enabled=1 且 autoRegister=1 时自动注册工具）。
 */
@Slf4j
@Service
public class McpServerServiceImpl implements McpServerService {

    private final McpServerMapper mcpServerMapper;
    private final McpClientManager mcpClientManager;

    public McpServerServiceImpl(McpServerMapper mcpServerMapper, McpClientManager mcpClientManager) {
        this.mcpServerMapper = mcpServerMapper;
        this.mcpClientManager = mcpClientManager;
    }

    // ==================== 查询 ====================

    /**
     * 查询全部服务器配置（合并连接状态）
     */
    @Override
    public List<McpServerVO> listAll() {
        List<McpServerConfig> configs = mcpServerMapper.selectAll();
        List<McpServerVO> result = new ArrayList<>();
        for (McpServerConfig config : configs) {
            result.add(toVO(config, mcpClientManager.getConnection(config.getId())));
        }
        return result;
    }

    /**
     * 查询单个服务器配置（合并连接状态）
     */
    @Override
    public McpServerVO getById(Long id) {
        McpServerConfig config = mcpServerMapper.selectById(id);
        if (config == null) {
            return null;
        }
        return toVO(config, mcpClientManager.getConnection(id));
    }

    // ==================== 写操作 ====================

    /**
     * 新增服务器配置；enabled=1 且 autoRegister=1 时立即尝试连接。
     * 注意：不加 @Transactional——连接/工具注册属于不可回滚的副作用，
     * 若包裹在事务内，事务回滚时会出现「配置不存在但连接已建立」的幽灵连接。
     */
    @Override
    public McpServerVO create(McpServerConfig config) {
        validate(config, null);
        config.setId(null);
        config.setCreatedAt(LocalDateTime.now());
        config.setUpdatedAt(LocalDateTime.now());
        mcpServerMapper.insert(config);
        log.info("MCP 服务器配置已创建: id={}, name={}, type={}", config.getId(), config.getName(), config.getType());

        McpConnection conn = null;
        if (isAutoConnect(config)) {
            conn = mcpClientManager.connectAndRegister(config);
        }
        return toVO(config, conn);
    }

    /**
     * 按 ID 查配置实体（含 headers 等敏感字段）；不存在返回 null。
     */
    @Override
    public McpServerConfig findConfigById(Long id) {
        return mcpServerMapper.selectById(id);
    }

    /**
     * 更新服务器配置；启用状态变化时自动重连/断开。
     * 同 create：不加 @Transactional（连接副作用不可回滚）。
     */
    @Override
    public McpServerVO update(Long id, McpServerConfig config) {
        McpServerConfig existing = mcpServerMapper.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("MCP 服务器配置不存在: " + id);
        }
        validate(config, id);
        config.setId(id);
        config.setCreatedAt(existing.getCreatedAt());
        config.setUpdatedAt(LocalDateTime.now());
        mcpServerMapper.update(config);
        log.info("MCP 服务器配置已更新: id={}, name={}", id, config.getName());

        // 同步连接状态：原连接与目标状态不一致时重连
        McpConnection conn = mcpClientManager.getConnection(id);
        boolean wasConnected = conn != null && conn.getClient() != null;
        if (wasConnected && !isAutoConnect(config)) {
            mcpClientManager.disconnect(id);
            return toVO(config, null);
        }
        if (isAutoConnect(config)) {
            if (wasConnected) {
                mcpClientManager.disconnect(id);
            }
            conn = mcpClientManager.connectAndRegister(config);
        }
        return toVO(config, conn);
    }

    /**
     * 删除服务器配置（先断开连接再删除）。
     * 同 create/update：不加 @Transactional（断开副作用不可回滚）。
     */
    @Override
    public void delete(Long id) {
        McpServerConfig existing = mcpServerMapper.selectById(id);
        if (existing == null) {
            return;
        }
        mcpClientManager.removeConnection(id);
        mcpServerMapper.delete(id);
        log.info("MCP 服务器配置已删除: id={}, name={}", id, existing.getName());
    }

    // ==================== 连接操作 ====================

    /**
     * 手动连接指定服务器
     */
    @Override
    public McpServerVO connect(Long id) {
        McpServerConfig config = mcpServerMapper.selectById(id);
        if (config == null) {
            throw new IllegalArgumentException("MCP 服务器配置不存在: " + id);
        }
        McpConnection conn = mcpClientManager.connectAndRegister(config);
        return toVO(config, conn);
    }

    /**
     * 手动断开指定服务器
     */
    @Override
    public McpServerVO disconnect(Long id) {
        McpServerConfig config = mcpServerMapper.selectById(id);
        if (config == null) {
            throw new IllegalArgumentException("MCP 服务器配置不存在: " + id);
        }
        mcpClientManager.disconnect(id);
        return toVO(config, null);
    }

    /**
     * 重新拉取指定服务器的工具列表（断开后重连）
     */
    @Override
    public McpServerVO refresh(Long id) {
        McpServerConfig config = mcpServerMapper.selectById(id);
        if (config == null) {
            throw new IllegalArgumentException("MCP 服务器配置不存在: " + id);
        }
        mcpClientManager.refreshTools(id);
        return toVO(config, mcpClientManager.getConnection(id));
    }

    // ==================== 内部方法 ====================

    private boolean isAutoConnect(McpServerConfig config) {
        return Integer.valueOf(1).equals(config.getEnabled())
                && Integer.valueOf(1).equals(config.getAutoRegister());
    }

    private void validate(McpServerConfig config, Long excludeId) {
        if (config == null) {
            throw new IllegalArgumentException("配置不能为空");
        }
        if (!StringUtils.hasText(config.getName())) {
            throw new IllegalArgumentException("服务器名称不能为空");
        }
        String type = config.getType() == null ? "" : config.getType().toLowerCase();
        if (!"http".equals(type) && !"stdio".equals(type)) {
            throw new IllegalArgumentException("传输类型必须为 http 或 stdio");
        }
        if ("http".equals(type) && !StringUtils.hasText(config.getUrl())) {
            throw new IllegalArgumentException("http 类型必须配置 url");
        }
        if ("stdio".equals(type) && !StringUtils.hasText(config.getCommand())) {
            throw new IllegalArgumentException("stdio 类型必须配置 command");
        }
        config.setType(type);
        // 默认值
        if (config.getEnabled() == null) {
            config.setEnabled(0);
        }
        if (config.getAutoRegister() == null) {
            config.setAutoRegister(0);
        }
        if (!StringUtils.hasText(config.getPermissionLevel())) {
            config.setPermissionLevel("SAFE");
        }
        // 名称唯一性校验
        for (McpServerConfig c : mcpServerMapper.selectAll()) {
            if (c.getName().equalsIgnoreCase(config.getName()) && !c.getId().equals(excludeId)) {
                throw new IllegalArgumentException("服务器名称已存在: " + config.getName());
            }
        }
    }

    /**
     * 合并配置与连接状态为展示 VO
     */
    private McpServerVO toVO(McpServerConfig config, McpConnection conn) {
        McpServerVO vo = new McpServerVO();
        vo.setId(config.getId());
        vo.setName(config.getName());
        vo.setType(config.getType());
        vo.setUrl(config.getUrl());
        vo.setCommand(config.getCommand());
        // 敏感信息不回显明文：仅暴露是否已配置请求头（避免 Authorization 等密钥泄露）
        vo.setHasHeaders(StringUtils.hasText(config.getHeaders()));
        vo.setToolPrefix(config.getToolPrefix());
        vo.setPermissionLevel(config.getPermissionLevel());
        vo.setEnabled(config.getEnabled());
        vo.setAutoRegister(config.getAutoRegister());
        vo.setCreatedAt(config.getCreatedAt());
        vo.setUpdatedAt(config.getUpdatedAt());

        if (conn != null) {
            vo.setStatus(conn.getStatus().name());
            vo.setErrorMessage(conn.getErrorMessage());
            vo.setConnectedAt(conn.getConnectedAt());
            vo.setToolCount(conn.getTools().size());
            vo.setRegisteredToolCount(conn.getRegisteredToolNames().size());
        } else {
            vo.setStatus("DISABLED");
            vo.setToolCount(0);
            vo.setRegisteredToolCount(0);
        }
        return vo;
    }

}
