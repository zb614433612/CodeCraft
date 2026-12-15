package com.example.agentdeepseek.agent.service;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;

import java.util.List;

/**
 * Agent配置服务接口
 */
public interface AgentConfigService {

    /**
     * 获取用户可见的Agent配置列表（包含用户自己的 + 系统级的）
     */
    List<AgentConfig> listByUser(Long userId);

    /**
     * 创建新的Agent配置
     */
    AgentConfig create(AgentConfig agentConfig);

    /**
     * 更新Agent配置
     */
    AgentConfig update(Long id, AgentConfig agentConfig);

    /**
     * 删除Agent配置
     */
    void delete(Long id);

    /**
     * 设置为默认Agent（取消其他Agent的isDefault）
     */
    AgentConfig setDefault(Long id, Long userId);

    /**
     * 更新 Agent 运行时配置（模型、思考模式、执行模式、工作目录）
     */
    AgentConfig updateRuntime(Long id, AgentConfig runtimeConfig);

    /**
     * 按 ID 取配置（内部用，不做归属校验）。
     *
     * <p>供跨域调用方在「取名字 / 头像 / 描述 / 可用清单」这类场景直接用，
     * 避免各域自己注入 Mapper（会触发跨域规则）。</p>
     *
     * @param id 配置 ID
     * @return 配置；不存在返回 null（调用方多拿它做名字/头像的降级取值）
     */
    AgentConfig getById(Long id);

    /** 全部启用中的配置（工具描述动态注入「可用智能体清单」用） */
    List<AgentConfig> listAllEnabled();
}
