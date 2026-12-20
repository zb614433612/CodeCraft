> 🌐 English Version：[🇬🇧 AGENT_EN](./agent_EN.md)

# agent 域 — 智能体（配置 · 跨智能体委托 · fork 子 Agent）

> 版本：v5.2.1 ｜ 更新：2026-12-20
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`agent` 行）

---

## 1. 一句话

agent 域管三件事：**Agent 配置**（`agent_config` 的增删改查 / 默认 / 运行时字段）、**跨智能体委托**（A 调 B，`AgentInvokeService`）、**fork 子 Agent**（主 Agent 派生并行子 Agent，`AgentForkManager`）。

> ⚠️ 两条多智能体机制**完全无关**，各有各的接口、表和存储：委托落 `agent_invoke_log`，fork 落 `sub_agent_log`，代码互不引用。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `AgentConfigController`、`AgentInvokeController`、`SubAgentController`、`AgentActivityController` | `/api/agent-configs`、`/api/agent-invokes`、`/api/sub-agents`、`/api/agent-activity` |
| `service` | `AgentConfigService`、`AgentInvokeService`、`SubAgentQueryService`、`AgentActivityService` | 四个对外门面 |
| `service/impl` | `AgentConfigServiceImpl`、`AgentInvokeServiceImpl`、`SubAgentQueryServiceImpl`、`AgentActivityServiceImpl`；辅助类 `InvokeRecordRegistry`（callId 注册表）、`InvokeMessageQuery`（进度查询）、`InvokeResultPacker`（结果打包）、`InvokeRecord` | 实现与委托链路拆出的三个可测组件 |
| `service/subagent` | `AgentForkManager`、`SubAgentContext`、`SubAgentPromptBuilder`、`SubAgentToolRunner`、`SubAgentApprovalWaiter`、`SubAgentCompletionJudge`、`SubAgentStreamAggregator`、`SubAgentStreamHub`、`SubAgentFileChangeExtractor`、`SubAgentEventType` | fork 子 Agent 的调度 / 上下文 / 提示词 / 工具执行 / 审批等待 / 完成判定 / 流式聚合 / 实时推流 / 文件变更提取 |
| `mapper` | `AgentConfigMapper`、`AgentInvokeLogMapper`、`SubAgentLogMapper` | SQL 在 `resources/mapper/agent/` 三个 XML |
| `model` | entity：`AgentConfig`、`AgentInvokeLog`、`SubAgentLog`；dto：`AgentInvokeRequest`、`AgentInvokeResult`、`AgentDelegationCommand`、`DelegationSnapshot`、`ForkAgentRequest`、`SubAgentResult`；vo：`AgentActivityVO`、`AgentActivitySnapshotVO`、`AgentInvokeVO`、`SubAgentVO`、`SubAgentMessageVO`、`SubAgentMessagesVO` | 实体、请求、视图对象 |

## 3. 对外接口

### 3.1 `/api/agent-configs`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/list?userId=` | 列出 Agent 配置 |
| POST | `/create` | 新建 |
| PUT | `/{id}` | 更新 |
| DELETE | `/{id}` | 删除（**内置 Agent 拒绝删除**：`IllegalArgumentException("内置Agent不允许删除")`） |
| PUT | `/{id}/default?userId=` | 设为默认（会取消该用户其他 Agent 的 `is_default`，含系统级） |
| PUT | `/{id}/runtime` | 只改运行时字段（模型 / 思考模式 / 执行模式 / 工作目录） |

### 3.2 `/api/agent-invokes`（只读，历史回看）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `?conversationId=&turnId=` | 按发起方 A 的会话（可选轮次）查委托历史；归属校验失败返回空列表 |
| GET | `/{callId}` | 单条委托详情；不存在 / 无权返回 404 |

### 3.3 `/api/sub-agents`（只读，fork 子 Agent 记录）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `?conversationId=&turnId=` | 该会话下创建过的全部子 Agent（按创建时间升序） |
| GET | `/{agentId}/detail` | 元信息（运行中读内存快照，结束后读库） |
| GET | `/{agentId}/messages` | 消息列表（运行中读内存最近 40 条，结束后读库；单次最多 200 条，尾部优先 + `hasMore`） |
| GET | `/{agentId}/stream`（SSE） | 运行中实时增量（`{channel, text}`）；结束后流自动完成，晚订阅先收 replay 缓冲（最多 200 条） |

### 3.4 `/api/agent-activity`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `?includeRecent=false` | 全局「谁在跑」快照：聚合 `agent_task` running + 委托内存注册表，按 `conversationId` 去重，状态以 `agent_task.status` 为准；**不含 fork 子 Agent**；`userId` 为空返回空快照（fail-closed）；`includeRecent=true` 附带最近 60 秒已终态的委托 |

## 4. 核心链路

### 4.1 Agent 配置（`agent_config`）

字段摘要：`name` / `description` / `avatar` / `system_prompt`（空则用默认 `code_agent_prompt.txt`）/ `tool_names`（JSON 数组，null=全部工具）/ `model_name` / `thinking_mode`（non-thinking / thinking / thinking_max）/ `execution_mode`（auto / manual）/ `temperature` / `work_dir` / `sort_order` / `enabled` / `is_default` / `is_builtin` / `provider_id` / `provider_code` / `character_profile` / `user_id`（null=系统级）。

### 4.2 跨智能体委托（`AgentInvokeService` / `agent_invoke` 工具）

链路：**resolveAgent（B 校验）→ 信任链校验（环 / 深度）→ 会话准备（`create_session` 新建 / `continue_session` 续跑）→ 记录基线消息 id → 注册 `callId` → 构造 `AgentDelegationCommand` 调 `DeepSeekService.streamAgentDelegation` 后台执行 → `await=true` 等终态（`TaskDoneSignals` 终态唤醒 + 数据库兜底轮询） → `InvokeResultPacker` 打包（状态 / 最终答复 / 工具轨迹摘要）**。

| 约定 | 值 |
|---|---|
| 信任链深度 | `MAX_TRUST_DEPTH = 3`（A→B→C 合法，链上已有 3 个不再放行） |
| 同步等待 | `await` 默认 300s、上限 600s |
| 短暂等待 | `poll(waitSec)` 上限 120s；`waitBatch` 上限 300s（all/any 模式） |
| 委托即授权 | `callerAgentConfigId` 非空 → 内部信任上下文，B 会话的工具循环按「委托即授权」跳过审批弹窗；HTTP 层只暴露 `streamChat`，外部无法伪造 |
| 归属校验 | `poll` / `cancel` 传 `callerConversationId` 时，只能查询/取消本会话发起的委托 |
| 进度心跳 | 等 `await` 期间每 5s 向 A 会话发 `delegate_progress` 事件（`AgentEventBus`） |
| 等待唤醒 | `await` / `waitBatch` 先查库，未到终态则等 `util/TaskDoneSignals` 的终态信号（任务完成 / 失败 / 取消立刻唤醒，通知缺失时最多多等一个兜底周期） |
| 注册表 | `InvokeRecordRegistry`：TTL 30 分钟、容量上限 5000（内存只管运行时） |
| 结果粒度 | `scope = summary / full / final`；轨迹摘要单行 300 字符 × 20 行、全文 20000 字符封顶 |
| 溯源三件套 | 内存注册表 + B 会话首条 user 消息注记「由智能体 A 委托」+ 审计日志 |
| 级联取消 | `cancelByCallerConversation(callerConversationId, cancelledTaskIds)` 只取消「本轮被取消任务」发起的未终态委托（防止误杀 `await=false` 的后台委托） |
| 级联清理 | `deleteByCallerTurnId`（重新生成 / 删该轮）、`deleteByCallerConversationId`（删会话） |

### 4.3 fork 子 Agent（`AgentForkManager` / `agent` 工具）

- **并发上限 20**：独立线程池（`SynchronousQueue` + `AbortPolicy`），池满明确拒绝、不占用调用者线程；默认迭代 30 轮；评委可续轮（累计上限 100）。
- **收集等待超时不再结束子Agent**（2026-12-17）：`collect` / `batch_collect` 等待超时（参数 `timeout`，默认 120 / 300s）只返回 `SubAgentResult.stillRunning`（status=`running`，附「继续等 / inspect 看进度 / cancel」指引），**不** `future.cancel`、不断流、不 interrupt、不清理注册表 —— 任务继续在后台跑、进度保留；是否结束由主 Agent 自己用 `agent action=cancel` 决定（链路：`future.cancel(true)` + 断流 + `worker.interrupt()` + 清理注册表，与 `cancelByConversation` 一致）。
- **流式模型调用**：由 `SubAgentStreamAggregator` 收帧 / 合并 / 超时；实时增量经 `SubAgentStreamHub`（`replay().limit(200)`）推给 `/api/sub-agents/{agentId}/stream`，结束时 `complete` 并记入已结束集合（之后再订阅给一条「订阅即完成」空流，不重建 sink）。
- **高危工具审批**：`SubAgentApprovalWaiter`（等待上限 120s）。五条不变式：① `InterruptedException` 必须复位中断标志；② 批准后按**原始参数重执行**被拒工具，并**替换**历史里那条「需要授权」的 tool 消息；③ 批准后设置会话级批准；④ 超时 / 异常按「跳过授权继续执行」处理；⑤ 无 SSE 通道（定时任务）直接跳过。
- **完成判定**：最终报告以 `【任务完成】` 开头才算显式交差；否则交给完成评委（`SubAgentCompletionJudge`），并置 `completionSuspicious`。
- **上下文继承**：`context_mode = inherit_summary / inherit_full / none`（默认 `inherit_summary`）；继承项目说明书（`ProjectContextProvider` 读 `AGENTS.md` / `CLAUDE.md`）；可指定 `tools` / `skills`。
- **文件变更**：`SubAgentFileChangeExtractor` → `file_changes` JSON（created / modified / deleted）；`compile_result = passed / failed / not_run`。
- **运行中快照**：`SubAgentContext.liveMessages` 保留最近 40 条（工具输出单条截断 4000 字符），`liveIteration` 展示当前轮次；写入用「构造副本后整体替换引用」。
- **结果**：`SubAgentResult` = `status`（completed / failed / timeout / running）/ `summary` / `createdFiles` / `modifiedFiles` / `deletedFiles` / `compileResult` / `keyDecisions` / `iterationsUsed` / `errorMessage` / `completionSuspicious` / `trialRecords` / `unexpectedFindings` / `techDebts` / `fullMessagesJson` / `fullDiff` / `toolCallLog`。
- **⚠️ 不发任何 SSE 事件**：fork 子 Agent 的产出是写进主 Agent 思考流的纯文本，详情页一律「读 `sub_agent_log` + 轮询 / 订阅 `/stream`」，不存在 `agent_event` 事件类型。

## 5. 数据表

| 表 | 关键字段 |
|---|---|
| `agent_config` | 见 4.1；索引 `idx_agent_config_user / _enabled / _sort` |
| `agent_invoke_log` | `call_id`（唯一）、`caller_conversation_id`、`caller_turn_id`、`caller_agent_config_id`、`target_agent_config_id`、`target_agent_name`、`target_session_id`、`baseline_message_id`、`mode`（create_session / continue_session）、`status`（INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT）、`error_message`、`elapsed_sec`；索引 `uk_agent_invoke_log_call`、`idx_agent_invoke_log_conv`、`idx_agent_invoke_log_turn` |
| `sub_agent_log` | `agent_id`、`parent_conversation_id`（FK → conversation，`ON DELETE CASCADE`）、`parent_turn_id`、`name`、`status`（running / completed / failed / timeout）、`instructions`、`context_mode`、`tools`、`skills`、`summary`、`full_messages`、`file_changes`、`compile_result`、`iterations_used`、`max_iterations`、`error_message`、`created_at` / `completed_at` / `updated_at` |

## 6. 依赖与协作

- 允许依赖（`agent` 行）：`chat`、`conversation`、`llm`、`tool`、`workspace`、`asset`、`knowledge`、`ops`、`platform`。
- 关键外部门面：`DeepSeekService`（委托执行）、`AgentEventBus` / `PendingQuestionStore`（审批与事件）、`ToolRegistry` / `ToolExecutor`（子 Agent 工具）、`ConversationService`（会话读写）、`LLMClientManager`（子 Agent 模型调用）。
- 被依赖：chat（`agent_invoke` 与 `agent` 工具）、tool（agent 域门面）、p2p（远端调用）、ops（定时任务 / 活动快照）、conversation（删除级联调 `SubAgentQueryService`、`AgentInvokeService`）。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `agent/mapper/AgentMapperXmlTest` | 三个 mapper XML 与接口一致性 |
| `agent/service/impl/AgentConfigServiceImplTest` | 配置 CRUD / 默认 / 内置保护 |
| `agent/service/impl/AgentInvokeServiceImplTest`、`InvokeRecordRegistryTest`、`InvokeMessageQueryTest`、`InvokeResultPackerTest` | 委托链路、注册表 TTL/容量、进度查询、结果打包 |
| `agent/service/impl/AgentActivityServiceImplTest`、`SubAgentQueryServiceImplTest` | 活动快照聚合、子 Agent 查询 |
| `agent/service/subagent/AgentExecutorPolicyTest` | 子 Agent 线程池 / 并发策略 |
| `agent/service/subagent/SubAgentApprovalWaiterTest`、`SubAgentCompletionJudgeTest`、`SubAgentStreamAggregatorSelfCheck`、`SubAgentStreamHubTest`、`SubAgentToolRunnerTest` | 审批等待不变式、完成判定、流式聚合、实时流生命周期、工具执行 |

## 8. 改动注意

- 两种多智能体机制不得互相引用：委托走 `AgentInvokeService` + `agent_invoke_log`，fork 走 `AgentForkManager` + `sub_agent_log`。
- 改 `SubAgentApprovalWaiter` 前先读它类头的五条不变式（每条都对应过一次真实故障）。
- 子 Agent 结束后不要再为它建流：`SubAgentStreamHub` 用 `terminated` 集合兜底，避免 map 只增不减。
- 委托的查询 / 取消必须走归属校验（`callerConversationId`）；级联取消按 taskId 精确，不能用「会话下所有委托」一刀切。
- 委托 / 子 Agent 的阻塞等待（`await`、`waitBatch`、`collectPendingAgents`）不得回到 boundedElastic 或 Netty event loop 上执行：工具执行走 `chat/support/ToolExecutionScheduler`，子 Agent 自动收集与任务收尾段也必须投到该池（v5.1.3 修复的依据）。
- fork 的并发 20、默认 30 轮、评委累计 100 轮是硬边界，改动要同步 `AgentExecutorPolicyTest`。
- 控制器不得直接依赖 mapper（`SubAgentController` 的查询已下沉到 `SubAgentQueryService`）。
