package com.example.agentdeepseek.conversation.service;

import com.example.agentdeepseek.conversation.model.entity.ToolResultRaw;

/**
 * 工具结果原文存档服务（统一截断的配套：原文存档 + 按引用号取回）。
 *
 * <p>跨域调用方（tool / chat）只能走本接口，不得直接依赖 conversation 域的 Mapper。</p>
 */
public interface ToolResultRawService {

    /**
     * 保存一份被截断的工具结果原文（不进上下文）。
     *
     * @param conversationId 会话ID
     * @param toolCallId     工具调用ID（= 截断标记里的 result_id）
     * @param toolName       工具名
     * @param content        未截断的原文
     */
    void saveRaw(Long conversationId, String toolCallId, String toolName, String content);

    /**
     * 按引用号取回原文；不存在返回 null。
     *
     * @param conversationId 会话ID（隔离维度，跨会话查不到）
     * @param toolCallId     引用号（= 截断标记里的 result_id）
     */
    ToolResultRaw findByToolCallId(Long conversationId, String toolCallId);

    /** 会话级清理（删除会话时调用） */
    void deleteByConversationId(Long conversationId);
}
