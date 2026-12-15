package com.example.agentdeepseek.agent.mapper;

import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 跨智能体委托记录数据访问（{@code agent_invoke_log}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/agent/AgentInvokeLogMapper.xml}（批次 10b）。</p>
 *
 * <p>写入路径只有两条：invoke 开始时 INSERT。所有终态/超时 UPDATE 都按 callId 定位。
 * 查询按「调用方会话 + 可选轮次」走索引，供消息行固定入口拉历史。</p>
 */
@Mapper
@Repository
public interface AgentInvokeLogMapper {

    /** 新增委托记录，回填自增主键 */
    int insert(AgentInvokeLog log);

    /** 按 callId 回填终态（status / errorMessage / elapsedSec / updatedAt） */
    int updateByCallId(AgentInvokeLog log);

    /** 按 callId 取单条（同一 callId 理论上只有一条，重复调用会新建 callId） */
    Optional<AgentInvokeLog> selectByCallId(@Param("callId") String callId);

    /**
     * 按调用方会话查询委托记录。
     *
     * @param conversationId 调用方会话 ID
     * @param turnId         轮次 ID；为空时查该会话全部
     */
    List<AgentInvokeLog> selectByConversation(@Param("conversationId") Long conversationId,
                                              @Param("turnId") String turnId);

    /** 按轮次清理（重跑同一轮时先删旧记录） */
    int deleteByCallerTurnId(@Param("turnId") String turnId);

    /**
     * 会话级联删除。
     *
     * <p>与子 Agent 日志保持同一套级联口径：只清 sub_agent_log 而不清本表时，
     * 指向已删会话的委托记录会永久残留（列表查不到但表持续膨胀）。</p>
     */
    int deleteByCallerConversationId(@Param("conversationId") Long conversationId);
}