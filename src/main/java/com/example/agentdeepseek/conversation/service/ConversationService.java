package com.example.agentdeepseek.conversation.service;

import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import com.example.agentdeepseek.conversation.model.entity.Conversation;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.vo.ConversationMessagePageVO;

import java.util.List;
import java.util.Map;

/**
 * 会话服务接口
 */
public interface ConversationService {

    /**
     * 根据用户ID查询会话列表
     * @param userId 用户ID
     * @param agentType 会话类型（可选，为空则查询所有）
     * @return 会话列表
     */
    List<Conversation> getConversationsByUserId(Long userId, String agentType);

    /**
     * 根据用户ID和Agent配置ID查询会话列表（切换 Agent 时用）
     */
    List<Conversation> getConversationsByAgentConfigId(Long userId, Long agentConfigId);

    /**
     * 根据会话ID查询消息列表（不分页）
     * @param conversationId 会话ID
     * @return 消息列表
     */
    List<ConversationMessage> getMessagesByConversationId(Long conversationId);

    /**
     * 按「轮次」游标分页查询会话消息（从最新往前翻，用于聊天记录懒加载）。
     *
     * <p>一轮 = 一条用户提问（非 desktop_inject）+ 其后全部回复；首页不传 beforeId，
     * 返回最近 rounds 轮；继续往前翻时把上一页的 nextBeforeId 作为 beforeId 传入。</p>
     *
     * @param conversationId 会话ID
     * @param beforeId       分页游标（上一页最早消息的 id；首页传 null）
     * @param rounds         本次加载的轮数（&lt;=0 按默认 5 处理，上限 50）
     * @return 分页结果（messages 按 id 升序 + hasMore + nextBeforeId）
     */
    ConversationMessagePageVO getMessagesPage(Long conversationId, Long beforeId, int rounds);

    /**
     * 分页查询会话消息（带上下文模式，2026-11-25）。
     *
     * <p>为什么要带 mode：分页接口要回传「当前上下文大小」，而三种模式的真实请求体差异巨大 ——
     * full 回传整段思考链、balanced 置空占位、compact 再把历史工具结果压成摘要。
     * 不带 mode 就只能拿到「上一次请求所用模式」的旧值，切换模式后界面数字纹丝不动。</p>
     *
     * @param conversationId 会话 ID
     * @param beforeId       分页游标（首页传 null）
     * @param rounds         本次加载轮数
     * @param contextMode    full / balanced / compact；null 时按后端默认解析
     * @return 分页结果（含按 mode 计算的 contextTokens）
     */
    ConversationMessagePageVO getMessagesPage(Long conversationId, Long beforeId, int rounds, String contextMode);

    /**
     * 按上下文模式计算「当前会发给模型的上下文 token 数」（2026-11-25）。
     *
     * <p>口径与真实重建严格对齐：压缩摘要 + 水位线之后的全部消息；
     * full 计入历史 reasoning，balanced 不计入，compact 额外把历史工具结果按摘要长度计入；
     * 最后补上 tools 定义的固定地板。供分页接口与「切换模式即时刷新」接口共用。</p>
     *
     * @param conversationId 会话 ID
     * @param contextMode    full / balanced / compact；null 时按后端默认解析
     * @return 估算 token；无消息返回 0
     */
    int computeContextTokens(Long conversationId, String contextMode);

    /**
     * 只算上下文统计（不返回消息）——聊天页切换上下文模式时的轻量刷新入口（2026-11-25）。
     *
     * <p>返回的 {@code ConversationMessagePageVO} 中 {@code messages} 为 {@code null}，
     * 调用方只读 {@code contextTokens / contextMode / lastPromptTokens}。
     * 相比重新拉一遍消息分页，它不会重置前端的翻页游标与已加载历史。</p>
     *
     * @param conversationId 会话 ID
     * @param contextMode    full / balanced / compact；null 时按后端默认解析
     * @return 仅含上下文统计字段的分页 VO
     */
    ConversationMessagePageVO getContextStats(Long conversationId, String contextMode);

    /**
     * 从指定轮次起删除消息（含该轮自身）——「重新生成」的前置动作。
     *
     * <p>语义：找到该 turnId 对应的最早一条消息（即那轮的 user 提问），
     * 把它及其后所有消息一并删除，让前端可以原样重发同一条提问，
     * 而不会在历史里留下两条并存的回复。</p>
     *
     * <p>只删消息、不动快照：这一轮真实发生过的文件改动仍可从「改动与回滚」面板回退，
     * 删掉快照等于把用户的撤销能力一并清掉。</p>
     *
     * @param conversationId 会话ID
     * @param turnId         轮次ID（前端生成，落在 user 消息的 turn_id 上）
     * @return 删除的消息条数；turnId 找不到对应消息时返回 0
     */
    int deleteMessagesFromTurn(Long conversationId, String turnId);

    /**
     * 删除会话及其关联消息
     * @param conversationId 会话ID
     * @return 删除是否成功
     */
    boolean deleteConversation(Long conversationId);

    /**
     * 按 ID 取会话并校验归属（控制器不再直连数据访问层）。
     *
     * <p>「不存在」与「不属于当前用户」合并为同一个返回值，避免对外泄露
     * 「该会话存在但不归你」这种信息。</p>
     *
     * @param conversationId 会话 ID
     * @param userId         当前登录用户 ID
     * @return 会话；不存在或不属于该用户时返回 {@code null}
     */
    Conversation getOwnedConversation(Long conversationId, Long userId);

    /**
     * 修改会话名称。
     *
     * @param conversationId 会话 ID
     * @param name           新名称
     * @return 会话不存在时返回 {@code false}
     */
    boolean renameConversation(Long conversationId, String name);

    /**
     * 批量取若干轮次的用户提问原文（快照面板展示用）。
     *
     * <p>只要用户提问、不要 AI 回复：快照列表按轮次展示「这一轮问了什么」，
     * 取全文会包含代码块，响应体过大；超长由调用方截断。</p>
     *
     * @param conversationId 会话 ID
     * @param turnIds        轮次 ID 集合
     * @return turnId → 用户提问原文（同一 turnId 只保留第一条；无匹配返回空 Map）
     */
    Map<String, String> getUserPromptMapByTurnIds(Long conversationId, List<String> turnIds);

    /**
     * 按 ID 取会话（内部调用，不做归属校验）。
     *
     * <p><b>与 {@link #getOwnedConversation} 的区别</b>：那个是对外入口，
     * 把「不存在」与「不属于当前用户」合并成 null 避免泄露；这个给内部链路用，
     * 调用方已经在自己的语境里确认过归属（如工具只能操作本会话、
     * 定时任务只能操作创建它的会话）。</p>
     *
     * @param conversationId 会话 ID
     * @return 会话；不存在或入参为空时返回 {@code null}
     */
    Conversation getById(Long conversationId);

    /**
     * 新建会话。
     *
     * <p>存在的意义：多个调用方（P2P 会话桥接、定时任务、跨智能体委托）需要「建一个会话再往里写消息」，
     * 而不应该自己持有数据访问层。</p>
     *
     * @param conversation 会话实体（createdAt / updatedAt 由调用方填）
     * @return 回填后的会话 ID
     */
    Long createConversation(Conversation conversation);

    /**
     * 按 ID 取单条消息（历史工具调用查询用）。
     *
     * @param messageId 消息 ID
     * @return 消息；不存在返回 {@code null}
     */
    ConversationMessage getMessageById(Long messageId);

    // ==================== 对话引擎门面（批次 12b 新增） ====================
    // 对话引擎（chat 域）原来直接调用本域三个 Mapper，属跨域引用数据访问层。
    // 下列方法把它们收进会话域门面，语义与底层查询保持一致。

    /**
     * 确保会话相关表存在（conversation / conversation_message / compaction 三张表）。
     *
     * <p>这三张表由 schema.sql 创建，这里的 createTable 只是启动时的连接探测。</p>
     */
    void ensureTables();

    /**
     * 写入一条消息。
     */
    void insertMessage(ConversationMessage message);

    /**
     * 内存改写后同步落库（限定 role='USER'，防止误改其它角色）。
     */
    void updateUserContent(Long messageId, String content);

    /**
     * 某轮某类型消息是否已存在（注入块幂等去重用）。
     */
    boolean existsByTurnIdAndMessageType(Long conversationId, String turnId, String messageType);

    /**
     * 按压缩水位线增量拉取构建上下文所需的消息。
     *
     * <p><b>为什么保留这个窄查询</b>：消息表实测单会话曾达 3 万条 / 4400 万字符，
     * 有水位线时必须增量拉，不能回退到全量列表。</p>
     *
     * @param afterId 压缩水位线（某条消息 id）
     */
    List<ConversationMessage> getMessagesForContext(Long conversationId, long afterId);

    /**
     * 某条消息之后累计的文本字符量（content + reasoning），用于压缩冷却判断。
     */
    long sumTextLengthAfterId(Long conversationId, Long afterId);

    /**
     * 倒数第 offset+1 个正常用户消息的 id（按轮分页的页起点）。
     *
     * @param beforeId 分页游标，首页传 null
     * @param offset   倒数偏移量，限定 0~49
     */
    Long getNthUserMessageIdFromTail(Long conversationId, Long beforeId, int offset);

    /**
     * 区间消息查询（压缩批量处理用）。
     */
    List<ConversationMessage> getMessageRange(Long conversationId, Long startId, Long beforeId);

    /**
     * 真实系统提示词数量（排除各类注入块）。
     */
    long countRealSystemMessages(Long conversationId);

    /**
     * 某类型最新一条消息（对话引擎按类型取上下文用）。
     */
    ConversationMessage getLatestMessageByType(Long conversationId, String messageType);

    /**
     * 更新会话（只更新名称与更新时间，其余绑定字段不允许被改名链路改掉）。
     */
    void updateConversation(Conversation conversation);

    /**
     * 写入一条上下文压缩记录。
     */
    void insertCompaction(CompactionRecord record);

    /**
     * 新压缩记录产出后，废弃同会话其余有效记录（写法B：每会话只保留一条有效摘要）。
     */
    void markCompactionSupersededExcept(Long conversationId, Long keepId);

    /**
     * 查询会话的有效压缩记录。
     */
    List<CompactionRecord> getActiveCompactions(Long conversationId);
}