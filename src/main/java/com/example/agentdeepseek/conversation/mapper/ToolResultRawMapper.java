package com.example.agentdeepseek.conversation.mapper;

import com.example.agentdeepseek.conversation.model.entity.ToolResultRaw;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/**
 * 工具结果原文存档数据访问接口。
 *
 * <p>SQL 外置在 {@code src/main/resources/mapper/conversation/ToolResultRawMapper.xml}。
 * 查询键是 (conversation_id, tool_call_id)：同一会话内 tool_call_id 由模型生成、
 * 正常唯一；出现重复时取最新一条（selectLatest）。</p>
 */
@Mapper
@Repository
public interface ToolResultRawMapper {

    int insert(ToolResultRaw raw);

    /** 按引用号取最新一份原文；不存在返回 null */
    ToolResultRaw selectLatest(@Param("conversationId") Long conversationId,
                               @Param("toolCallId") String toolCallId);

    /** 会话级清理（删除会话时调用；正常由外键级联兜底，显式删除便于测试与旧库兼容） */
    int deleteByConversationId(@Param("conversationId") Long conversationId);
}
