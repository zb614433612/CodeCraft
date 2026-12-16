package com.example.agentdeepseek.conversation.service.impl;

import com.example.agentdeepseek.conversation.mapper.ToolResultRawMapper;
import com.example.agentdeepseek.conversation.model.entity.ToolResultRaw;
import com.example.agentdeepseek.conversation.service.ToolResultRawService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 工具结果原文存档服务实现（构造器注入）。
 */
@Slf4j
@Service
public class ToolResultRawServiceImpl implements ToolResultRawService {

    private final ToolResultRawMapper toolResultRawMapper;

    public ToolResultRawServiceImpl(ToolResultRawMapper toolResultRawMapper) {
        this.toolResultRawMapper = toolResultRawMapper;
    }

    @Override
    public void saveRaw(Long conversationId, String toolCallId, String toolName, String content) {
        if (conversationId == null || conversationId <= 0 || content == null) {
            log.warn("保存工具结果原文跳过（参数不完整）: conversationId={}, tool={}, toolCallId={}",
                    conversationId, toolName, toolCallId);
            return;
        }
        if (toolCallId == null || toolCallId.isEmpty() || "null".equals(toolCallId)) {
            log.warn("保存工具结果原文跳过（引用号无效）: conversationId={}, tool={}", conversationId, toolName);
            return;
        }
        ToolResultRaw raw = new ToolResultRaw(conversationId, toolCallId, toolName, content);
        toolResultRawMapper.insert(raw);
        log.debug("工具结果原文已存档: conversationId={}, tool={}, resultId={}, chars={}",
                conversationId, toolName, toolCallId, raw.getTotalChars());
    }

    @Override
    public ToolResultRaw findByToolCallId(Long conversationId, String toolCallId) {
        if (conversationId == null || conversationId <= 0
                || toolCallId == null || toolCallId.isEmpty()) {
            return null;
        }
        return toolResultRawMapper.selectLatest(conversationId, toolCallId);
    }

    @Override
    public void deleteByConversationId(Long conversationId) {
        if (conversationId == null || conversationId <= 0) {
            return;
        }
        int removed = toolResultRawMapper.deleteByConversationId(conversationId);
        if (removed > 0) {
            log.info("会话删除联动清理工具结果原文: conversationId={}, 删除={}条", conversationId, removed);
        }
    }
}
