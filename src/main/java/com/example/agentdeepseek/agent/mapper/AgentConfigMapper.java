package com.example.agentdeepseek.agent.mapper;

import com.example.agentdeepseek.agent.model.entity.AgentConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Agent 配置数据访问接口（{@code agent_config}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/agent/AgentConfigMapper.xml}（批次 10b）。</p>
 */
@Mapper
@Repository
public interface AgentConfigMapper {

    /** 按主键取配置 */
    Optional<AgentConfig> selectById(Long id);

    /**
     * 用户可见的配置：自己的 + 系统内置（{@code user_id IS NULL}）；
     * 调用方不传 userId 时不过滤（单机产品语义）。
     */
    List<AgentConfig> selectByUser(@Param("userId") Long userId);

    /** 全部系统内置（{@code user_id IS NULL}）且启用中的配置 */
    List<AgentConfig> selectAllSystem();

    /**
     * 全部启用中的配置，不做用户过滤。
     *
     * <p>用于 agent_invoke 工具描述动态注入「可用智能体清单」，
     * 与调用链 resolveAgent（数字 ID 走 selectById）语义一致。</p>
     */
    List<AgentConfig> selectAllEnabled();

    /** 新增，回填自增主键 */
    int insert(AgentConfig agentConfig);

    /** 按主键更新（不含 is_builtin / user_id / created_at） */
    int update(AgentConfig agentConfig);

    /** 按主键删除 */
    int delete(Long id);

    /** 该用户的默认配置（用户自己的优先，其次系统内置） */
    Optional<AgentConfig> selectDefaultByUser(@Param("userId") Long userId);
}