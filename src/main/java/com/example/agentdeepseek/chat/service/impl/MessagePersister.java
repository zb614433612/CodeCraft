package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.tool.ToolException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 消息持久化组件
 * <p>
 * 从 DeepSeekServiceImpl 拆分出来，负责会话消息的数据库写入。
 * 包含用户消息、助手消息、工具消息、注入块等保存方法。
 * </p>
 */
@Slf4j
@Component
public class MessagePersister {

    /**
     * 消息类型：桌面截图自动注入（screen_capture 的 user 消息）。
     * <p>role 仍为 USER（DeepSeek API 要求图片只能进 user 消息），但前端历史渲染时
     * 按此类型跳过用户气泡、不打断 AI 消息聚合，将其截图资产归并到宿主 AI 消息回显。</p>
     */
    public static final String TYPE_DESKTOP_INJECT = "desktop_inject";

    /**
     * 消息类型：用户中途补充需求（走 {@code /deepseek/supplement} 通道注入）。
     * <p>role 仍为 USER —— DeepSeek API 要求补充需求以 user 消息参与上下文还原；
     * 但前端历史渲染时跳过该条、<b>不生成用户气泡</b>，
     * 避免把系统拼装的「【用户中途补充需求】…」文案当成用户发言再展示一遍。</p>
     * <p><b>必须落库</b>：它占用消息序列中的一个槽位。若只进内存不落库，
     * 下一轮 {@code buildMessagesFromHistory} 从 DB 重建时该条消失，
     * 其后所有消息整体前移一位 —— 从该位置起全部按未命中重新 prefill
     * （实测 TTFB 10.3~10.7s，而同轮内 iteration≥1 仅 226~412ms）。</p>
     */
    public static final String TYPE_SUPPLEMENT_INJECT = "supplement_inject";

    /**
     * 消息类型：子 Agent 全部完成后的汇总指令（role=USER，系统拼装）。
     *
     * <p><b>为什么需要独立类型</b>：这条消息的内容是「所有子Agent任务已执行完毕，请综合以下结果输出最终汇总报告」，
     * 不是用户真实发言。若按普通 user 落库（message_type=null），前端历史渲染会把它显示成一条用户气泡，
     * 用户会以为自己在会话里说过这句话。
     * 打上 {@code inject_} 前缀后，前端 {@code processMessageGroups} 的「inject_ 一律跳过」分支
     * 会自然处理它，无需前端为它单独加判断。</p>
     */
    public static final String TYPE_INJECT_SUMMARY = "inject_summary";

    /**
     * 消息类型：真实系统提示词（项目固定文本 + 智能体定义的系统提示词 + 角色设定）。
     * <p>首次会话写入数据库，永不压缩。用于与「以 system 角色注入的上下文」区分。</p>
     */
    public static final String TYPE_BASE_SYSTEM = "base_system";

    /** 消息类型：弯路预警注入块（每轮用户消息只注入一次）。 */
    public static final String TYPE_INJECT_DETOUR = "inject_detour";

    /** 消息类型：技能目录注入块（简介 + 使用规则，每轮用户消息只注入一次）。 */
    public static final String TYPE_INJECT_SKILL_CATALOG = "inject_skill_catalog";

    /** 消息类型：执行模式注入块（当前模式，每轮用户消息只注入一次）。 */
    public static final String TYPE_INJECT_EXEC_MODE = "inject_exec_mode";

    /**
     * 消息类型：项目说明书注入块（{@code AGENTS.md} / {@code CLAUDE.md}，每轮用户消息只注入一次）。
     *
     * <p>刻意排在 {@link #TYPE_INJECT_KB} 之前落库：项目说明书是「人写的通用约定」，优先级高于
     * AI 自动维护的目录索引；两者在历史里的相对位置固定，才谈得上模型对它们的稳定理解。</p>
     */
    public static final String TYPE_INJECT_AGENTS = "inject_agents";

    /**
     * 消息类型：目录知识库注入块（{@code inject_kb}）。
     *
     * <p><b>v4 起不再产生新数据</b>：代码地图注入已被任务台账取代（见 {@link #TYPE_INJECT_TASK}）。
     * 常量保留是因为<b>历史会话里仍存有这类消息</b>——删掉常量会让那些记录变成无法识别的类型。</p>
     */
    public static final String TYPE_INJECT_KB = "inject_kb";

    /**
     * 消息类型：任务台账注入块（每轮用户消息只注入一次）。
     *
     * <p>内容与 {@link #TYPE_INJECT_KB} 完全不同：记录「这件事做到哪一步了」，
     * 而不是「项目里有哪些文件」。后者模型用 {@code tree} 自己查得到，前者查不到——
     * 这正是它值得每轮占预算的原因。</p>
     */
    public static final String TYPE_INJECT_TASK = "inject_task";

    /** 消息类型：工具失败经验提示注入块（失败后写入，只消费一次）。 */
    public static final String TYPE_INJECT_LESSON = "inject_lesson";

    /**
     * 消息类型：中断残留的助手消息（2026-12-08 引入，2026-12-30 补写归属判据）。
     *
     * <p><b>归属判据是「模型有没有收到过这条」，不是「给人看还是给模型看」。</b>
     * 顶级约束：凡经 API 发给模型的消息必须落库，且当轮内存态与跨轮重建态逐条一致；
     * 由此消息只有两种归宿——<b>进上下文</b>（内存与库同源、同锚点）或<b>纯展示</b>
     * （内存与重建<u>两侧都不出现</u>）。本类型属后者：残片是流被掐断后客户端合成的，
     * 模型从未收到它，因此既不进内存也不参与重建，两侧一致，不会造成前缀错位。</p>
     *
     * <p>内容形态是「中断前已生成的部分 + ⚠️ [回答被中断]」，只用于前端展示与刷新回看。
     * <b>后端重建上下文时必须跳过它</b>：余额不足 / 超窗口导致的连续中断
     * 会把每次中断的残片都当成历史带进下一轮，上下文自我放大到远超模型窗口
     * （实测一次会话堆 12+ 条，上下文被顶到 560K），形成「越断越多、越多越断」的死循环。</p>
     *
     * <p>⚠️ 反面案例（2026-12-30 修）：「工具参数不完整」那条 ⚠️ 提示曾按<b>普通 assistant</b>
     * 落库却不写回内存——那是第三种状态。本次请求的序列里没有它、下一轮从库重建却多出它，
     * 从该条起整体错位（断裂档案实测：index 419 由 user(135 字符) 变成 assistant(32 字符)，
     * 419 条之前逐字一致）。该提示需要发给模型（告知上一发工具未执行），故改走
     * {@code appendAndPersist} 归入「进上下文」。</p>
     */
    public static final String TYPE_INTERRUPTED_PARTIAL = "interrupted_partial";

    /** 会话域门面（批次 12b：原来直连会话域数据访问层，现收口为门面调用） */
    private final ConversationService conversationService;

    public MessagePersister(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    /**
     * 保存用户消息
     * @param conversationId 会话ID
     * @param content 消息内容
     * @param turnId 前端生成的 turnId（用于匹配回滚快照）
     * @return 消息ID（自增回填；M2 用于建立 file_reference 关联）
     */
    public Long saveUserMessage(Long conversationId, String content, String turnId) {
        return saveUserMessage(conversationId, content, turnId, null);
    }

    /**
     * 保存用户消息（带 DeepSeek latest_reminder 元信息）。
     *
     * @param latestReminder 本轮 latest_reminder 内容；null 表示不注入（其他 Provider 或生成失败）
     * @return 消息ID
     */
    public Long saveUserMessage(Long conversationId, String content, String turnId, String latestReminder) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.USER, content, null, null);
        msg.setTurnId(turnId);
        msg.setLatestReminder(latestReminder);
        conversationService.insertMessage(msg);
        return msg.getId();
    }

    /**
     * 覆盖更新用户消息的 content（「内存改写后同步落库」专用）。
     *
     * <p><b>为什么需要</b>：部分路径会在用户消息<b>落库之后</b>把提示文本追加到内存消息上
     * （如 {@code FileVisionService#appendVisionWarnings} 的图片处理警告）。
     * 只改内存不更新 DB，下一轮 {@code buildMessagesFromHistory} 重建时该条 content 会短一段，
     * 前缀缓存从该条起整段失效 —— 必须「改了哪条，就把哪条同步回 DB」。</p>
     *
     * @param messageId 消息ID（{@link #saveUserMessage} 的返回值）
     * @param content   更新后的完整 content
     */
    public void updateUserMessageContent(Long messageId, String content) {
        if (messageId == null || content == null) {
            return;
        }
        conversationService.updateUserContent(messageId, content);
    }

    /**
     * 保存桌面截图自动注入的 user 消息（M5 历史显示修复）。
     * <p>与 {@link #saveUserMessage} 同构，但打上 {@link #TYPE_DESKTOP_INJECT} 标记：
     * 后台 API 消息还原保持不变（role=user），仅前端历史渲染跳过该气泡。</p>
     *
     * @param conversationId 会话ID
     * @param content 注入通知文本（纯文本存库）
     * @return 消息ID（用于建立 file_reference 关联，供历史回显）
     */
    public Long saveInjectedUserMessage(Long conversationId, String content) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.USER, content, null, null);
        msg.setMessageType(TYPE_DESKTOP_INJECT);
        conversationService.insertMessage(msg);
        return msg.getId();
    }

    /**
     * 保存「用户中途补充需求」消息（落库但前端不渲染气泡）。
     * <p>与 {@link #saveUserMessage} 同构，仅多打一个 {@link #TYPE_SUPPLEMENT_INJECT} 标记：
     * 后端重建上下文时照常按 {@code role=user} 还原（保证前缀连续），
     * 前端历史渲染时跳过该条（不生成用户气泡）。</p>
     *
     * @param conversationId 会话ID
     * @param content        补充需求正文（已含「【用户中途补充需求】」前缀与说明）
     * @param turnId         前端生成的 turnId（用于匹配回滚快照，可为 null）
     * @return 消息ID
     */
    public Long saveSupplementUserMessage(Long conversationId, String content, String turnId) {
        return saveSupplementUserMessage(conversationId, content, turnId, null);
    }

    /**
     * 保存「用户中途补充需求」消息（带 latest_reminder 元信息）。
     *
     * @param latestReminder 本条补充需求对应的 latest_reminder；null 表示不注入
     * @return 消息ID
     */
    public Long saveSupplementUserMessage(Long conversationId, String content, String turnId, String latestReminder) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.USER, content, null, null);
        msg.setTurnId(turnId);
        msg.setMessageType(TYPE_SUPPLEMENT_INJECT);
        msg.setLatestReminder(latestReminder);
        conversationService.insertMessage(msg);
        return msg.getId();
    }

    /**
     * 保存「系统拼装的 user 指令」（子 Agent 全部完成后的汇总指令）。
     *
     * <p>与 {@link #saveUserMessage} 同构，但打上 {@link #TYPE_INJECT_SUMMARY} 标记：
     * 后端重建上下文时照常按 {@code role=user} 还原（保证前缀连续），
     * 前端历史渲染按 {@code inject_} 前缀跳过该条，不生成用户气泡。</p>
     *
     * @param conversationId 会话ID
     * @param content        汇总指令正文（已含「所有子Agent任务已执行完毕」前缀与输出要求）
     * @param turnId         前端生成的 turnId（用于匹配回滚快照，可为 null）
     * @return 消息ID
     */
    public Long saveInjectedUserInstruction(Long conversationId, String content, String turnId) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.USER, content, null, null);
        msg.setTurnId(turnId);
        msg.setMessageType(TYPE_INJECT_SUMMARY);
        conversationService.insertMessage(msg);
        return msg.getId();
    }

    /**
     * 保存 SYSTEM 注入块（弯路预警、技能目录、执行模式、目录知识库、工具失败经验提示）。
     *
     * <p>与真实系统提示词（{@link #TYPE_BASE_SYSTEM}）区分：注入块带 message_type，
     * 压缩时可被水位线覆盖；真实系统提示词永不压缩。</p>
     *
     * @param conversationId 会话ID
     * @param messageType    注入类型（{@link #TYPE_INJECT_DETOUR} 等）
     * @param content        注入内容
     * @param turnId         所属轮次编号（工具失败提示等非轮次级注入可为 null）
     * @return 消息ID
     */
    public Long saveSystemInjection(Long conversationId, String messageType, String content, String turnId) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.SYSTEM, content, null, null);
        msg.setMessageType(messageType);
        msg.setTurnId(turnId);
        conversationService.insertMessage(msg);
        log.debug("保存SYSTEM注入块: conversationId={}, type={}, turnId={}, contentLength={}",
                conversationId, messageType, turnId, content != null ? content.length() : 0);
        return msg.getId();
    }

    /**
     * 判断某轮某类型的注入块是否已存在（重连/重试幂等）。
     *
     * @param conversationId 会话ID
     * @param messageType    注入类型
     * @param turnId         轮次编号
     * @return 已存在返回 true；参数缺失返回 false
     */
    public boolean existsSystemInjection(Long conversationId, String messageType, String turnId) {
        if (conversationId == null || messageType == null || turnId == null) {
            return false;
        }
        return conversationService.existsByTurnIdAndMessageType(conversationId, turnId, messageType);
    }

    // existsSystemInjectionByContent 已移除：无 turnId 时改为每轮落库并记录告警，不再按内容跳过。

    /**
     * 保存助手消息（包含思考过程和内容）
     * @param conversationId 会话ID
     * @param content 消息内容（将作为content字段存储）
     * @param reasoning 思考过程
     */
    public void saveAssistantMessage(Long conversationId, String content, String reasoning) {
        saveConversationMessage(conversationId, MessageRole.ASSISTANT, content, reasoning, null);
    }

    /**
     * 保存「中断残留」的助手消息（带 {@link #TYPE_INTERRUPTED_PARTIAL} 标记）。
     *
     * <p>与 {@link #saveAssistantMessage} 的区别只有类型标记：前端照常展示（刷新后仍能看到
     * 中断前已生成的内容），但后端 {@code ContextBuilder} 重建上下文时跳过它，
     * 避免中断残片被当成历史反复带入、把上下文撑到远超模型窗口。</p>
     *
     * @param conversationId 会话ID
     * @param content        已生成的部分 + 中断提示
     */
    public void saveInterruptedAssistantMessage(Long conversationId, String content) {
        ConversationMessage msg = new ConversationMessage(conversationId, MessageRole.ASSISTANT, content, null, null);
        msg.setMessageType(TYPE_INTERRUPTED_PARTIAL);
        conversationService.insertMessage(msg);
        log.info("保存中断残留消息（不参与上下文重建）: conversationId={}, len={}",
                conversationId, content != null ? content.length() : 0);
    }

    /**
     * 保存工具调用消息
     * @param conversationId 会话ID
     * @param content 工具调用结果内容（将存储到reasoning字段）
     */
    public void saveToolMessage(Long conversationId, String content) {
        saveToolMessage(conversationId, content, null, null);
    }

    /**
     * 保存工具调用消息（带结构化状态）。
     *
     * <p><b>为什么状态要跟着消息一起落库</b>：前端历史回放过去只能拿正文前缀「猜」成败，
     * 工具一改措辞就误判（已有「正常完成显示失败」与「真的失败显示成功」两类事故）。
     * 状态落库后，历史卡片与实时卡片读同一份事实，不再依赖文本判据。</p>
     *
     * <p>存量消息该字段为 {@code NULL}，前端自动回退旧前缀表，<b>不需要回填迁移</b>。</p>
     *
     * @param conversationId 会话ID
     * @param content        工具调用结果内容（仍存储到 reasoning 字段，与旧行为一致——
     *                       正文是模型上下文与前端展示的唯一来源，本次改造<b>一个字都不改它</b>）
     * @param toolStatus     结构化状态（success / error / cancelled；null=未知 / 旧调用方）
     * @param toolErrorCode  结构化错误码（仅失败时有值；null 表示非失败或未声明）
     */
    public void saveToolMessage(Long conversationId, String content, String toolStatus, String toolErrorCode) {
        ConversationMessage message = new ConversationMessage(conversationId, MessageRole.TOOL, null, content, null);
        message.setToolStatus(clipToColumn(toolStatus, TOOL_STATUS_MAX));
        message.setToolErrorCode(clipToColumn(toolErrorCode, TOOL_ERROR_CODE_MAX));
        conversationService.insertMessage(message);
        log.debug("保存TOOL消息: conversationId={}, status={}, errorCode={}, contentLength={}",
                conversationId, toolStatus, toolErrorCode, content != null ? content.length() : 0);
    }

    /** tool_status 列宽（VARCHAR(16)，实际取值 success/error/cancelled） */
    private static final int TOOL_STATUS_MAX = 16;

    /** tool_error_code 列宽（VARCHAR(64)），与 {@link ToolException#MAX_CODE_LENGTH} 保持一致 */
    private static final int TOOL_ERROR_CODE_MAX = ToolException.MAX_CODE_LENGTH;

    /**
     * 列宽保护（<b>落库前的最后一道防线</b>）。
     *
     * <p>为什么必须截断而不能依赖数据库报错：工具消息落库失败会让
     * {@code assistant.tool_calls} 与 tool 消息出现配对缺口，接口直接 400，
     * 且会永久污染该会话上下文（表现为「中断后继续聊，整个会话再也发不出消息」）。
     * 相比之下「错误码被截断」只是一个诊断信息短一点，代价完全不成比例。</p>
     *
     * <p>源头（{@link ToolException#normalizeCode}）已有一道截断，这里是第二道，
     * 用于拦住未来其它路径直接传入超长值。</p>
     */
    private static String clipToColumn(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 保存助手思考过程消息（只保存reasoning，content为null）
     * @param conversationId 会话ID
     * @param reasoning 思考过程
     * @param toolCalls 工具调用数据块（JSON格式），可选
     */
    public void saveAssistantReasoning(Long conversationId, String reasoning, String toolCalls) {
        saveConversationMessage(conversationId, MessageRole.ASSISTANT, null, reasoning, toolCalls);
    }

    /**
     * 保存会话消息到数据库（通用方法）
     *
     * @param conversationId 会话ID
     * @param role 消息角色
     * @param content 消息内容（存储到content字段），可以为null
     * @param reasoning 思考过程（存储到reasoning字段），可以为null
     * @param toolCalls 工具调用数据块（JSON格式，存储到tool_calls字段），可以为null
     */
    public void saveConversationMessage(Long conversationId, MessageRole role, String content, String reasoning, String toolCalls) {
        ConversationMessage message = new ConversationMessage(conversationId, role, content, reasoning, toolCalls);
        conversationService.insertMessage(message);
        log.debug("保存{}消息: conversationId={}, contentLength={}, reasoningLength={}, toolCallsLength={}",
                role, conversationId,
                content != null ? content.length() : 0,
                reasoning != null ? reasoning.length() : 0,
                toolCalls != null ? toolCalls.length() : 0);
    }
}
