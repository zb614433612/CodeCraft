package com.example.agentdeepseek.agent.mapper;

import com.example.agentdeepseek.agent.model.entity.AgentInvokeLog;
import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 跨智能体委托记录数据访问（{@code agent_invoke_log}）。
 *
 * <p>写入路径只有两条：invoke 开始时 INSERT。所有终态/超时 UPDATE 都按 callId 定位。
 * 查询按「调用方会话 + 可选轮次」走索引，供消息行固定入口拉历史。</p>
 */
@Mapper
@Repository
public interface AgentInvokeLogMapper {

    @Insert("INSERT INTO agent_invoke_log (call_id, caller_conversation_id, caller_turn_id, " +
            "caller_agent_config_id, target_agent_config_id, target_agent_name, target_session_id, " +
            "baseline_message_id, mode, status, error_message, elapsed_sec, created_at, updated_at) " +
            "VALUES (#{callId}, #{callerConversationId}, #{callerTurnId}, #{callerAgentConfigId}, " +
            "#{targetAgentConfigId}, #{targetAgentName}, #{targetSessionId}, #{baselineMessageId}, " +
            "#{mode}, #{status}, #{errorMessage}, #{elapsedSec}, #{createdAt}, #{updatedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(AgentInvokeLog log);

    @Update("UPDATE agent_invoke_log SET status = #{status}, error_message = #{errorMessage}, " +
            "elapsed_sec = #{elapsedSec}, updated_at = #{updatedAt} WHERE call_id = #{callId}")
    int updateByCallId(AgentInvokeLog log);

    @Select("SELECT id, call_id, caller_conversation_id, caller_turn_id, caller_agent_config_id, " +
            "target_agent_config_id, target_agent_name, target_session_id, baseline_message_id, mode, " +
            "status, error_message, elapsed_sec, created_at, updated_at " +
            "FROM agent_invoke_log WHERE call_id = #{callId} ORDER BY id DESC LIMIT 1")
    @Results(id = "agentInvokeLogResultMap", value = {
        @Result(property = "id", column = "id"),
        @Result(property = "callId", column = "call_id"),
        @Result(property = "callerConversationId", column = "caller_conversation_id"),
        @Result(property = "callerTurnId", column = "caller_turn_id"),
        @Result(property = "callerAgentConfigId", column = "caller_agent_config_id"),
        @Result(property = "targetAgentConfigId", column = "target_agent_config_id"),
        @Result(property = "targetAgentName", column = "target_agent_name"),
        @Result(property = "targetSessionId", column = "target_session_id"),
        @Result(property = "baselineMessageId", column = "baseline_message_id"),
        @Result(property = "mode", column = "mode"),
        @Result(property = "status", column = "status"),
        @Result(property = "errorMessage", column = "error_message"),
        @Result(property = "elapsedSec", column = "elapsed_sec"),
        @Result(property = "createdAt", column = "created_at"),
        @Result(property = "updatedAt", column = "updated_at")
    })
    Optional<AgentInvokeLog> selectByCallId(@Param("callId") String callId);

    /**
     * 按调用方会话查询（可选轮次过滤）。
     * <p>用 {@code <script>} 而不是 {@code turnId IS NULL OR ...}：后者在 H2/MySQL 下
     * 参数类型推断容易踩坑，动态 SQL 更稳定。</p>
     */
    @Select("<script>" +
            "SELECT id, call_id, caller_conversation_id, caller_turn_id, caller_agent_config_id, " +
            "target_agent_config_id, target_agent_name, target_session_id, baseline_message_id, mode, " +
            "status, error_message, elapsed_sec, created_at, updated_at " +
            "FROM agent_invoke_log WHERE caller_conversation_id = #{conversationId}" +
            "<if test='turnId != null and turnId != \"\"'> AND caller_turn_id = #{turnId}</if>" +
            " ORDER BY created_at ASC" +
            "</script>")
    @ResultMap("agentInvokeLogResultMap")
    List<AgentInvokeLog> selectByConversation(@Param("conversationId") Long conversationId,
                                              @Param("turnId") String turnId);

    @Delete("DELETE FROM agent_invoke_log WHERE caller_turn_id = #{turnId}")
    int deleteByCallerTurnId(@Param("turnId") String turnId);

    /**
     * 会话级联删除（2026-12-08 审查补漏）。
     *
     * <p>删会话时若只清理 sub_agent_log 而不清理本表，{@code caller_conversation_id} 指向已删会话的
     * 委托记录会永久残留：列表接口按会话查不到它们，但表会一直膨胀，且 if 将来做全局搜索会冒出
     * 「打不开的委托」。与子Agent日志保持同一套级联口径。</p>
     */
    @Delete("DELETE FROM agent_invoke_log WHERE caller_conversation_id = #{conversationId}")
    int deleteByCallerConversationId(@Param("conversationId") Long conversationId);
}
