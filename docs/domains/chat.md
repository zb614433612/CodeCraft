> 🌐 English Version：[🇬🇧 CHAT_EN](./chat_EN.md)

# chat 域 — 对话引擎

> 版本：v5.2.3 ｜ 更新：2026-12-21
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`chat` 行）

---

## 1. 一句话

chat 是 CodeCraft 的**对话引擎与编排者**：承载 `/api/deepseek/**`，组装上下文（提示词 / 项目说明书 / 任务台账 / 历史 / 工具定义），经 LLM Provider 流式生成，驱动工具调用循环，必要时压缩上下文，并把消息落库（经 conversation 域门面）。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `DeepSeekController`、`PromptOptimizeController` | SSE 对话、回答审批、补充需求、压缩状态/触发、后台任务、附件上传；提示词优化 `/api/prompt/optimize` |
| `service` | `DeepSeekService`（门面）、`ToolLoopManager`、`AgentEventBus`、`PendingQuestionStore`、`SupplementStore`、`AttachmentStore`、`AttachmentReaderService`、`LatestReminderService`、`PromptOptimizeService` | 对外门面、工具循环辅助、任务事件总线、审批/补充/附件暂存、latest_reminder |
| `service/impl` | `DeepSeekServiceImpl`、`ContextBuilder`、`CompactionService`、`MessagePersister` | 主流程与流式处理、上下文构建与裁剪、上下文压缩、消息落库 |
| `model` | dto：`ChatRequest`、`PendingQuestion`；entity：`AgentTask`；vo：`ChatResponse` | 请求参数（模型 / 思考模式 / 权限 / 迭代预算 / 附件 / 时区等） |
| `support` | `AgentToolSetResolver`、`ChatPromptFragments`、`ChatRequestFields`、`ChatResultParsing`、`CharacterPromptUtil`、`LessonTracker`、`TaskEventEnvelope`、`ToolExecutionScheduler` | 工具集解析、提示词片段、请求字段归一、结果解析、角色设定、经验追踪、任务事件封装、工具执行专用线程池 |

> 说明：chat 域**没有自己的 mapper**——会话 / 消息 / 压缩记录 / 工具原文一律经 conversation 域门面读写；`agent_task` 由 `ToolLoopManager` 用 `JdbcTemplate` 维护（任务状态、事件序号）。

## 3. 对外接口（`/api/deepseek`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/chat/stream`（SSE） | 主对话入口，入参 `ChatRequest`；事件经 `SseBatchUtil.batch` 聚合后以 SSE 推送 |
| POST | `/answer` | 回答 `ask_user` 审批问题：`__ACTION__:action:message` 回填等待中的流，并清理 `agent_task` 待审批记录 |
| POST | `/supplement` | 执行中补充需求：写入 `SupplementStore`，工具循环下一轮消费 |
| GET | `/compaction/status` | 压缩运行状态（compacting / elapsedSec / phase / batch / totalBatches） |
| GET | `/compaction/detail` | 压缩详情（阈值、窗口上限、熔断与最近失败原因） |
| POST | `/compaction/compact` | 手动触发压缩（忽略阈值与冷却，后台执行后前端轮询状态） |
| GET | `/task/{conversationId}` | 活跃任务（含待审批问题、事件 seq、真实开始时间）；无活跃任务时返回「最近一次失败任务」摘要（供「一键继续」） |
| GET | `/task/{conversationId}/stream?cursor=` | 重连事件流：只推 `seq > cursor` 的增量 |
| POST | `/task/{conversationId}/cancel` | 取消运行中的后台任务 |
| POST | `/upload` | 上传聊天附件（暂存，返回 `attachmentId`，由 `chat_attachment` 工具读取） |

## 4. 核心链路

### 4.1 一次对话（streamChat）

1. `DeepSeekController` 从请求属性取 `userId`（由 `TokenAuthenticationFilter` 注入），把 `DeepSeekService.streamChat` 的流经 `SseBatchUtil` 聚合为 `ServerSentEvent`。
2. `DeepSeekServiceImpl.streamChat(ChatRequest)`：
   - 请求字段归一（`ChatRequestFields`：模型 / Provider / 思考模式 / 权限档位 / 迭代预算等）；
   - 工具集解析（`AgentToolSetResolver`：按 `deepseek.tool-groups` 对应提示词组 + Agent 配置）；
   - `ContextBuilder` 组装上下文：系统提示词（`resources/prompts/`）＋ 项目说明书（`AGENTS.md` / `CLAUDE.md`，超 `budget-agents-doc` 降级为章节清单）＋ 任务台账（`.codecraft/tasks`）＋ 历史（经 conversation 门面，按压缩水位线增量）＋ 工具定义（注入 `task_progress` 字段）；
   - `LLMClientManager` 选适配器，WebClient 调 Provider 流式接口；
   - 流式片段 → `MessagePersister` 落库 → SSE 推送；遇到工具调用 → `ToolExecutor`，结果回填后继续循环（见 4.2）；
   - token 用量记入 cost 域。
3. 轮次结束后按 token 水位触发异步预压缩（`CompactionService`）。

### 4.2 工具循环（`ToolLoopManager`）

- **迭代预算**：`maxIterations` 默认 50、硬上限 200（`agent_invoke` 续跑可指定）；到上限时由「评委」（`judge_prompt.txt`）判 `extend` / `reject`。
- **重复调用检测**：`hasRepeatedCalls`（连续多轮同工具同参即终止循环）。
- **取消**：置取消标志 + 注销 `TaskContext`，**不 dispose 订阅**（保证 complete 回调的清理链完整）。
- **事件流**：`AgentEventBus` 发布任务事件（递增 seq），重连时按 `cursor` 只推增量。
- **中途交互**：`PendingQuestionStore`（审批等待，uuid → CompletableFuture）、`SupplementStore`（补充需求队列）。
- **线程隔离（v5.1.3）**：工具执行（自动模式 + 审批通过后）统一跑工具专用线程池 `ToolExecutionScheduler`（线程前缀 `agent-tool-`，max(8, 2×核数)、排队上限 2000）；子 Agent 自动收集与主任务收尾段也投到该池；`agent_task.event_count` 改单线程异步落库。流式链路只占各自线程（每轮入口订阅 / Netty 读 LLM 流 / Spring SSE 写出池）——长阻塞工具（委托等待、子 Agent 收集、命令 wait）不再把其它会话的流式输出卡住。

### 4.3 上下文压缩（`CompactionService`）

- **每会话一条累进摘要**：只用一个水位线 `end_message_id`，旧摘要作为输入参与本次压缩（只增不减）；
- 按字符预算**分批**调 LLM，**全部批次成功后一次性落库**（一次事务只改一次前缀 → 只产生一次缓存未命中）；
- 阈值（`deepseek.compaction`）：warning 0.7 / compact 0.85（**纯压缩，无滑动窗口裁剪**）；`protect-rounds` 默认 2（最近 2 轮不压）；支持**异步预压缩**（请求完成后后台跑，下次请求零延迟）与手动触发；
- 带冷却与失败熔断；运行状态 / 详情供前端轮询（`/compaction/status`、`/compaction/detail`）。

### 4.4 上下文构建（`ContextBuilder`）

- 历史消息构建（纯压缩模型，无滑动窗口裁剪）；
- 上下文大小估算统一走「会话锚点 + 同口径 raw 有符号增量」（`TokenEstimator.measureContextTokens`）：锚点 = 最近一次真实 usage 的 `prompt_tokens` 与同一次请求的 raw（落库在 `llm_token_usage.prompt_raw_tokens`）以及 envelope 指纹（`prompt_envelope_digest` = provider|model|tools 的 SHA-256，重启后从最新一条用量重建一并接回），无锚点 / 换 Provider / 指纹不一致 → 回退固定启发式绝对值（raw 本身，标为 estimated，不乘学得比率、增量归零；对齐 deepseek-harness 的 baseline.kind='estimated'）；同时额外存一份「可持久化表面」raw（`prompt_base_raw`，剔除 latest_reminder 行/图片块），供展示端（`measureDisplayContextTokens`）用同一函数重建 DB 可见表面后算差值；
- SSE 流解析与清洗（`ReasoningPassback`、`OutboundMessageNormalizer`、`ToolCallSequenceSanitizer`）；
- 语言指令注入、技能工具名格式化；
- 前缀缓存敏感：**工具清单只能在尾部追加**；截断只在写入前做一次（`ToolResultBudget`）。

## 5. 依赖与协作

- 允许依赖（`chat` 行）：`conversation` `agent` `llm` `cost` `tool` `workspace` `git` `asset` `datasource` `knowledge` `ops` `platform`；**不依赖 `p2p`**。
- 对外门面 `DeepSeekService`：`streamChat(ChatRequest)`、`streamChat(sessionId, message, agentConfigId, executionMode)`、`streamAgentDelegation(AgentDelegationCommand)`、`getActiveTask` / `getLastTaskSummary` / `subscribeToTask` / `getLatestEventSeq` / `clearPendingQuestion` / `cancelTask` / `processConversationAsync`。
- 调用方：`agent`（跨智能体委托）、`ops`（定时任务到点触发）、`p2p`（远端 Agent 调用）。

## 6. 配置（`application.yml` → `deepseek.*`）

| 键 | 说明 |
|---|---|
| `base-url` / `default-model` / `thinking-mode` | 默认 Provider 端点、默认模型、思考模式四档 |
| `max-context-tokens` / `provider-max-context-tokens` | 全局 1M 窗口与按 Provider 覆盖 |
| `compaction.*` | 压缩开关与 0.7 / 0.85 / 0.95 阈值、保护轮数、批大小、异步预压缩 |
| `tool-groups` | 提示词文件 → 可用工具名清单（漏登记 → 模型看不到且被白名单拒绝） |
| `upload.*` | 附件大小与扩展名白名单 |

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `chat/service/impl/CompactionEstimateTest`、`CompactionTransactionTest`、`CompactionResumeTest`、`CompactionReplaceInMemoryTest` | 压缩估算、事务一次性落库、断点续压、内存替换 |
| `chat/service/impl/ContextBuilderTrimTest` | 工具循环裁剪与幂等标记 |
| `chat/service/impl/AssistantPersistDecisionTest`、`DeepSeekServiceImplBehaviorTest` | 落库判定与主流程行为 |
| `chat/service/LatestReminderServiceCheck` | latest_reminder 组装 |
| `chat/support/AgentToolSetResolverTest`、`ChatPromptFragmentsTest`、`ChatRequestFieldsTest`、`ChatResultParsingTest`、`LessonTrackerTest` | 工具集、提示词片段、请求归一、结果解析、经验追踪 |

## 8. 改动注意

- 工具清单**只追加尾部**，不要重排或插队（前缀缓存命中价差数十倍）；
- 大结果一律交给 `ToolResultBudget` 截断，工具内不要自带截断；
- 压缩必须「累计摘要 + 单水位线 + 一次事务落库」；不要拆成多次落库；
- 取消任务不要 dispose 订阅；重连靠 `cursor`，不要重放全量事件；
- 会话/消息/压缩记录/工具原文的读写走 conversation 门面，禁止直连其 mapper。

## 9. 桌宠能力（第二版，REQ-20261219-001）

> 3 个新端点全部落在 chat 域；**不加表、不写 SQL、不改 Mapper**；跨域只走门面（`llm.service` / `cost.service` / `conversation.service` / `agent.service`）。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/pet/chat` | 桌宠说话：一次性短文本补全（无工具、不带任务/代码上下文）。**降级一律 HTTP 200**，失败写在 `degraded / reason`（`NO_PROVIDER｜TIMEOUT｜EMPTY_REPLY｜UPSTREAM_ERROR`）；`text` 空或超 200 字返回 `ApiResponse.error(400)` |
| GET | `/api/pet/approvals/pending` | 当前用户的全部待处理授权（**不依赖 SSE、不依赖会话页**）；`userId == null` 返回空列表 |
| GET | `/api/pet/watch-scopes` | 值守范围候选（`AgentActivityService.snapshot` 里 `kind=SESSION && status=RUNNING`），同时是 `pet:watchStart.scope` 的**归属白名单** |

要点（改这个域前先看）：

- **归属过滤（安全不变式）**：`PetApprovalQueryServiceImpl.pending(userId)` 逐条 `ConversationService.getOwnedConversation(cid, userId)`，返回 `null` 直接丢弃（「不存在」与「不属本人」合并判）；`cid == null` / `userId == null` 一律丢弃；**不得改用 `getById`**（它不做归属校验）。⇒ **uuid 只对本人可见**；所谓「全局」仅指对单个用户全局。
- **元数据侧表**：`PendingQuestion` 全字段 final 且持有 `future`，重建对象会换掉 future 把审批链路打挂 → 工具名 / 类型 / 摘要旁挂在 `PendingQuestionStore` 的 `ConcurrentHashMap` 里。登记点 = `ToolLoopManager.createAskUserEvent`（全仓 `ask_user` 的唯一工厂，3 参重载走同一实现，一次覆盖 `permission` / `clarification` / `iteration_confirm`）+ 2 个已持有 store 的子 Agent 审批类。**`DeepSeekServiceImpl` 零改动**。
- **摘要归一只有一处**：`PendingQuestionStore.annotate(...)` 内做去行首标记（`#`/`>`/`-`/`•`/`**`）、折叠空白、截 120 字、空则 `"(无摘要)"`。四处清理（`remove` / `removeByConversation` / `cleanup` / `get` 的 TTL 分支）都同步清侧表。
- **只代答 `askType=permission`**：对外口径 `answerable = "permission".equals(askType)`。子 Agent 外部审批的 **`acp_permission` / `acp_file` / `acp_terminal`** 照常出现在列表里，但 `answerable=false`（fail-closed），值守不会代答。
- **答复口唯一**：仍走既有 `POST /api/deepseek/answer`，本域不新造答复口；`action` 由调用方（Electron 主进程 `electron/pet-api.js`）硬编码 `approve`，禁 `approve_all`。
- **记账**：成功调用写一条 `llm_token_usage`，`conversationId=null` + `turnId='pet:chat'｜'pet:proactive'`（来源可区分，且不污染会话级/轮次统计）；provider 未返回 usage 就不落记录（不造 0 值脏数据）。
- **测试**：`PetChatServiceImplTest`、`PetApprovalQueryServiceImplTest`、`PetControllerTest`、`PendingQuestionStoreListTest`（`PendingQuestion` 侧表与 `listPending` 的 TTL/清理语义）。
