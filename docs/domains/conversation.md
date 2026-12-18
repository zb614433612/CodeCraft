> 🌐 English Version：[🇬🇧 CONVERSATION_EN](./conversation_EN.md)

# conversation 域 — 会话与消息

> 版本：v5.1.6 ｜ 更新：2026-12-18
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`conversation` 行）

---

## 1. 一句话

conversation 是**会话、消息与上下文压缩记录的持久化域**：对外提供会话/消息的增删改查（含按轮次分页）、上下文 token 统计、压缩记录与「工具结果原文」访问，是 chat 等域落库的唯一入口。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `ConversationController` | `/api/conversation/**`：会话列表、消息列表/分页、上下文大小、改名、按轮删除、删会话 |
| `service` | `ConversationService`（门面）、`ToolResultRawService`（门面） | 会话与消息操作、按轮清理、压缩记录读写；工具结果原文存档 |
| `service/impl` | `ConversationServiceImpl`、`ToolResultRawServiceImpl` | 实现与级联清理 |
| `mapper` | `ConversationMapper`、`ConversationMessageMapper`、`CompactionMapper`、`ToolResultRawMapper` | 数据访问接口（SQL 全在 XML） |
| `model/entity` | `Conversation`、`ConversationMessage`、`MessageRole`、`CompactionRecord`、`ToolResultRaw` | 实体与角色枚举（SYSTEM / USER / ASSISTANT / TOOL） |
| `model/vo` | `ConversationMessagePageVO`、`TurnPromptVO` | 分页结果（messages + hasMore + nextBeforeId + 上下文统计）、轮次提问原文 |

SQL 映射：`src/main/resources/mapper/conversation/` 下 4 个 XML（与 4 个 mapper 同名）。

## 3. 对外接口（`/api/conversation`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/list` | 当前用户会话列表；支持 `agentType` 筛选，`agentConfigId` 优先 |
| GET | `/{conversationId}/messages` | 全部消息（不分页，历史兼容入口） |
| GET | `/{conversationId}/messages/page?beforeId=&rounds=5` | **按轮次游标分页**（默认最近 5 轮，`rounds` 上限 50）；返回 `messages`（id 升序）+ `hasMore` + `nextBeforeId` |
| GET | `/{conversationId}/context-stats` | 只算上下文 token 统计（`messages` 为 null），不重置前端翻页游标 |
| PUT | `/{conversationId}?name=` | 改名（`renameConversation`） |
| DELETE | `/{conversationId}/messages?turnId=` | 从该轮起删除消息（含该轮）——「重新生成」的前置动作；0 条按幂等成功 |
| DELETE | `/{conversationId}` | 删除会话及关联数据（见 4.3 级联） |

所有接口都先经 `getOwnedConversation(conversationId, userId)` 校验归属（不存在与无权限统一返回 404，不泄露是否存在）。

## 4. 核心链路

### 4.1 轮次与分页（懒加载）

- **一轮** = 一条用户提问（`message_type != desktop_inject`）+ 其后全部回复；
- 首页不传 `beforeId`，返回最近 `rounds` 轮；向上翻页时用返回的 `nextBeforeId` 作游标；
- 页起点用 `ConversationService.getNthUserMessageIdFromTail(conversationId, beforeId, offset)` 定位（用户消息倒序取第 N 条）。

### 4.2 上下文 token 统计

- `computeContextTokens(conversationId)` 按「与请求侧重建同口径」构造 API 形态消息（跳过 `interrupted_partial`、按 `OutboundMessageNormalizer` 还原 assistant/tool、剥掉工具结果展示包装、摘要按 `HistorySummaryFormat` 包装），再统一走 `TokenEstimator.estimateMessagesRaw` + 记住的 tools raw；
- 估值走展示口径 `TokenEstimator.measureDisplayContextTokens`：锥点真实 `prompt_tokens` +（当前 base raw − 锥点 `prompt_base_raw`）；base 口径 = 剔除 `latest_reminder` 合成行与图片/文件块（展示端从 DB 只能重建这部分），拉平两端差值；压缩后 raw 变小→增量为负→显示立即回落；
- `getContextStats` 复用同一口径，供聊天页「上下文 xx」轻量刷新。

### 4.3 删除与级联

`deleteConversation` 在一个事务内清理关联数据，级联目标全走对域门面（不直连他域 mapper）：

| 级联对象 | 门面 |
|---|---|
| 子 Agent 日志（`sub_agent_log`） | `SubAgentQueryService` |
| 跨智能体委托记录（`agent_invoke_log`） | `AgentInvokeService` |
| 文件资产引用（引用归零清理） | `FileAssetService` |
| 成本用量明细 | `TokenUsageService` |
| 工具结果原文 | `ToolResultRawService` |
| 压缩记录、消息 | 本域 mapper（表上有 `ON DELETE CASCADE`） |

### 4.4 消息写入与增量查询（给对话引擎的门面）

| 方法 | 用途 |
|---|---|
| `insertMessage` / `updateUserContent`（限 `role='USER'`） | 落库与内存改写同步 |
| `existsByTurnIdAndMessageType` | 注入块幂等去重（同 turn 同类型只写一次） |
| `getMessagesForContext(conversationId, afterId)` | 按压缩水位线**增量**拉取上下文消息（单会话曾达 3 万条，禁止回退全量） |
| `sumTextLengthAfterId` | 水位线之后累计文本长度，用于压缩冷却判断 |
| `getMessageRange` | 压缩批次的区间消息 |
| `countRealSystemMessages` / `getLatestMessageByType` | 真实系统提示词计数、按类型取最新消息 |
| `getUserPromptMapByTurnIds` | 快照面板按轮取用户提问原文 |
| `getById`（内部） vs `getOwnedConversation`（对外带归属校验） | 两种取会话的口径 |

### 4.5 压缩记录与工具原文

- 压缩记录：`insertCompaction`、`markCompactionSupersededExcept(conversationId, keepId)`（每会话只保留一条有效摘要）、`getActiveCompactions`；
- 工具原文：`ToolResultRawService.saveRaw(conversationId, toolCallId, toolName, content)` / `findByToolCallId(conversationId, toolCallId)` / `deleteByConversationId`；
  查询键 `(conversation_id, tool_call_id)`，`tool_call_id` 即截断标记里的 `result_id`。

## 5. 数据表

| 表 | 关键字段 |
|---|---|
| `conversation` | `name`、`user_id`、`agent_type`、`agent_config_id`、`work_dir`、`created_at` / `updated_at` |
| `conversation_message` | `conversation_id`、`role`、`content`、`reasoning`、`tool_calls`、`turn_id`、`message_type`（NULL=普通，`desktop_inject`=桌面截图注入，前端不渲染为用户气泡）、`latest_reminder`、`tool_status`（success/error/cancelled）、`tool_error_code` |
| `conversation_compaction` | `summary`、`start_message_id`、`end_message_id`、`token_savings`、`superseded` |
| `tool_result_raw` | `conversation_id`、`tool_call_id`、`tool_name`、`content`、`total_chars`、`created_at` |

- 消息表与 `tool_result_raw` 有 `conversation_id` 外键 `ON DELETE CASCADE`；
- 索引：`conversation_message(conversation_id, turn_id)`、`tool_result_raw(conversation_id, tool_call_id)`，由 `SchemaIndexTest` 守着。

## 6. 依赖与协作

- 允许依赖（`conversation` 行）：`agent`、`cost`、`asset`、`platform`（均为删除级联清理时的门面调用）。
- 被依赖：chat（上下文/消息读写）、tool（`ToolResultRawService` 存档、`getMessageById`）、workspace（快照面板按轮取提问）、agent（`ConversationService` 门面）等；跨域只走 `ConversationService` / `ToolResultRawService` 接口。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `conversation/mapper/ConversationMapperXmlTest` | Mapper XML 与接口一致性 |
| `service/impl/ConversationPagingTest` | 按轮次分页逻辑 |

## 8. 改动注意

- 新查询一律走门面方法，**不要在 chat / tool 域直接引 conversation 的 mapper**（守卫 R2）；
- 大表查询必须带索引/游标（按轮分页，不要全表取回内存再筛）；
- 删除会话时任何新增的关联表都要补进级联清理（并注意禁止跨域直连 mapper）；
- `updateUserContent` 只允许改 `role='USER'`；注入块要有 `message_type` 并做幂等去重；
- 改表结构时同步 `schema.sql`，并给关键索引在 `SchemaIndexTest` 补断言。
