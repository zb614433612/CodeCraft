package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.agent.model.dto.AgentDelegationCommand;
import com.example.agentdeepseek.chat.model.dto.ChatRequest;
import com.example.agentdeepseek.chat.model.entity.AgentTask;
import reactor.core.publisher.Flux;

import java.util.Map;

/**
 * DeepSeek API服务接口
 * 定义与DeepSeek API通信的方法
 */
public interface DeepSeekService {

    /**
     * 流式调用DeepSeek API
     *
     * @param request 聊天请求，包含消息和可选会话ID
     * @return 原始响应流（字符串）
     */
    Flux<String> streamChat(ChatRequest request);

    /**
     * 跨域对话门面（原子参数版）：其他域发起一次对话时使用，避免跨域引用 chat 域的请求模型。
     *
     * @param sessionId     会话 ID（空则新建会话）
     * @param message       用户消息
     * @param agentConfigId 智能体配置 ID（可空）
     * @param executionMode 执行模式：auto / manual（可空，沿用默认）
     * @return 原始响应流（字符串）
     */
    Flux<String> streamChat(Long sessionId, String message, Long agentConfigId, String executionMode);

    /**
     * 智能体委托执行入口（Phase 19 智能体互调专用）：以指定 Agent 配置执行/续跑任务。
     * 信任链校验由 AgentInvokeService 完成；callerAgentConfigId 非 null 即视为内部委托，
     * 目标会话工具循环按「委托即授权」跳过审批弹窗（B 工具集内全部放行）。
     * 本方法只允许服务层内部调用——HTTP Controller 仅暴露 streamChat，外部无法伪造信任。
     *
     * @param command 委托命令（目标/会话/消息 + 调用方与信任链上下文）
     * @return 原始响应流（字符串）
     */
    Flux<String> streamAgentDelegation(AgentDelegationCommand command);

    /**
     * 获取会话的活跃任务状态
     */
    AgentTask getActiveTask(Long conversationId);

    /**
     * 查询会话「最近一次任务」的失败摘要（任务异常停止 → 前端展示错误 + 一键继续 的刷新恢复）
     *
     * @return {id, status, errorMessage}；无匹配返回 null
     */
    Map<String, Object> getLastTaskSummary(Long conversationId);

    /**
     * 订阅活跃任务的事件流（用于页面刷新后重连）
     * @param cursor 已消费的事件序号游标，后端跳过 seq &lt;= cursor 的历史事件，只推增量
     */
    Flux<String> subscribeToTask(Long conversationId, long cursor);

    /**
     * 获取会话最新事件序号（重连游标：前端携带此值，后端跳过 seq &lt;= cursor 的历史事件）
     */
    long getLatestEventSeq(Long conversationId);

    /**
     * 清除会话的待审批问题记录（answer 接口授权成功后同步调用，防止重连重复弹窗）
     */
    void clearPendingQuestion(Long conversationId);

    /**
     * 取消正在运行的后台任务
     */
    void cancelTask(Long conversationId);

    /**
     * 异步处理会话（用于定时任务等后台场景）
     * 创建 ChatRequest 并调用 streamChat 处理，AI 回复自动保存到数据库
     * @param conversationId 会话ID
     * @param message 用户消息（任务指令）
     * @param agentType agent类型（用于选择提示词文件）
     */
     /**
     * 定时任务异步执行入口（无人值守）。
     *
     * @param permissionLevel 权限档位：read=只读 / workspace=工作区可写 / full=允许高危；为空按 workspace
     * @param maxIterations   工具轮次预算；为空按默认 100
     */
    void processConversationAsync(Long conversationId, String message, String agentType, Long agentConfigId,
                                  String permissionLevel, Integer maxIterations);
}