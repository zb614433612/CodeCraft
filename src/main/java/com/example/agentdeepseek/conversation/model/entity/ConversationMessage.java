package com.example.agentdeepseek.conversation.model.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 会话消息实体类
 * 存储会话中的每条消息
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConversationMessage {
    /**
     * 消息ID，自增主键
     */
    private Long id;

    /**
     * 会话ID，外键关联Conversation表
     */
    private Long conversationId;

    /**
     * 消息角色
     */
    private MessageRole role;

    /**
     * 消息内容
     */
    private String content;

    /**
     * 思考过程（仅ASSISTANT角色有效）
     */
    private String reasoning;

    /**
     * 工具调用数据块（JSON格式）
     */
    private String toolCalls;

    /**
     * turnId（前端生成，用于匹配回滚快照）
     */
    private String turnId;

    /**
     * 消息类型（NULL=普通消息；desktop_inject=桌面截图自动注入——role 仍为 USER 以兼容 API 消息还原，
     * 但前端历史渲染时跳过该消息、不作为用户气泡显示）
     */
    private String messageType;

    /**
     * DeepSeek latest_reminder 内容（每轮用户消息一条；仅 DeepSeek 适配器下发，
     * 其他 Provider 由适配器统一过滤）。重建上下文时会在该 user 消息之前合成
     * {@code role=latest_reminder} 的消息。
     */
    private String latestReminder;

    /**
     * 工具结果的结构化状态（仅 role=TOOL 有效）：{@code success / error / cancelled}。
     *
     * <p><b>为什么要落库</b>：历史会话回放时，前端过去只能拿正文前缀「猜」成败——
     * 工具一旦换措辞就误判（已有「正常完成显示失败」与「真的失败显示成功」两类事故）。
     * 状态随消息落库后，历史卡片与实时卡片走同一份事实。</p>
     *
     * <p>{@code NULL} 表示历史数据（本字段上线前落库的消息），前端按既有文本判据兜底，
     * 不需要回填迁移。</p>
     */
    private String toolStatus;

    /**
     * 工具结果的结构化错误码（仅 role=TOOL 且失败时有效）。
     *
     * <p>取值是<b>失败类别</b>而非失败清单：{@code INVALID_ARGS / NOT_FOUND / PERMISSION_DENIED /
     * TIMEOUT}（工具自报）或 {@code BUSINESS_ERROR / INTERNAL}（执行器兜底）。
     * 只有「需要跑不同处理逻辑」才新增编码。</p>
     */
    private String toolErrorCode;


    /**
     * 创建时间
     */
    private LocalDateTime createdAt;

    /**
     * 构造函数，用于创建新消息
     * @param conversationId 会话ID
     * @param role 消息角色
     * @param content 消息内容
     */
    public ConversationMessage(Long conversationId, MessageRole role, String content) {
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.createdAt = LocalDateTime.now();
    }

    /**
     * 构造函数，用于创建ASSISTANT消息（包含思考过程和内容）
     * @param conversationId 会话ID
     * @param role 消息角色
     * @param content 消息内容
     * @param reasoning 思考过程
     */
    public ConversationMessage(Long conversationId, MessageRole role, String content, String reasoning) {
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.reasoning = reasoning;
        this.createdAt = LocalDateTime.now();
    }

    /**
     * 构造函数，用于创建ASSISTANT消息（包含思考过程、内容和工具调用数据）
     * @param conversationId 会话ID
     * @param role 消息角色
     * @param content 消息内容
     * @param reasoning 思考过程
     * @param toolCalls 工具调用数据块（JSON格式）
     */
    public ConversationMessage(Long conversationId, MessageRole role, String content, String reasoning, String toolCalls) {
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.reasoning = reasoning;
        this.toolCalls = toolCalls;
        this.createdAt = LocalDateTime.now();
    }
}