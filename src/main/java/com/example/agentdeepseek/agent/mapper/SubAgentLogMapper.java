package com.example.agentdeepseek.agent.mapper;

import com.example.agentdeepseek.agent.model.entity.SubAgentLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 子 Agent 执行记录数据访问接口（{@code sub_agent_log}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/agent/SubAgentLogMapper.xml}（批次 10b）。</p>
 *
 * <p><b>带 Meta 前缀的方法是轻量查询</b>：不查 {@code full_messages}（整段消息历史 JSON，
 * 单条可达数十 KB）。详情页元信息区与列表面板都用它们，消息历史另走完整版接口。</p>
 */
@Mapper
@Repository
public interface SubAgentLogMapper {

    /** 新增执行记录，回填自增主键 */
    int insert(SubAgentLog subAgentLog);

    /** 按主键取完整记录（含 full_messages） */
    Optional<SubAgentLog> selectById(Long id);

    /** 按 agentId 取最近一条完整记录（含 full_messages，详情页拉消息历史用） */
    Optional<SubAgentLog> selectByAgentId(@Param("agentId") String agentId);

    /** 按 agentId 取最近一条元信息（不含 full_messages） */
    Optional<SubAgentLog> selectMetaByAgentId(@Param("agentId") String agentId);

    /** 某会话下全部子 Agent 完整记录（含 full_messages，慎用：长会话下体积很大） */
    List<SubAgentLog> selectByConversationId(@Param("conversationId") Long conversationId);

    /** 某会话下全部子 Agent 元信息（不含 full_messages，面板列表用） */
    List<SubAgentLog> selectMetaByConversationId(@Param("conversationId") Long conversationId);

    /** 执行结束时回填终态 */
    int update(SubAgentLog subAgentLog);

    /** 会话级联删除 */
    int deleteByConversationId(@Param("conversationId") Long conversationId);

    /** 按轮次清理 */
    int deleteByParentTurnId(@Param("turnId") String turnId);

    /** 按主键删除 */
    int deleteById(Long id);
}