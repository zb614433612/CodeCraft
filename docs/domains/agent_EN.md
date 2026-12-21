> 🌐 中文版：[🇨🇳 AGENT](./agent.md)

# agent domain — agents (config · cross-agent delegation · forked sub-agents)

> Version: v5.2.7 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `agent` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The agent domain covers three things: **agent configuration** (`agent_config` CRUD / default / runtime fields), **cross-agent delegation** (A calls B, `AgentInvokeService`), and **forked sub-agents** (the main agent spawns parallel sub-agents, `AgentForkManager`).

> ⚠️ The two multi-agent mechanisms are **completely unrelated** — separate APIs, separate tables: delegation writes `agent_invoke_log`, forking writes `sub_agent_log`; neither references the other's code.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `AgentConfigController`, `AgentInvokeController`, `SubAgentController`, `AgentActivityController` | `/api/agent-configs`, `/api/agent-invokes`, `/api/sub-agents`, `/api/agent-activity` |
| `service` | `AgentConfigService`, `AgentInvokeService`, `SubAgentQueryService`, `AgentActivityService` | the four facades |
| `service/impl` | `AgentConfigServiceImpl`, `AgentInvokeServiceImpl`, `SubAgentQueryServiceImpl`, `AgentActivityServiceImpl`; helpers `InvokeRecordRegistry` (callId registry), `InvokeMessageQuery` (progress queries), `InvokeResultPacker` (result packing), `InvokeRecord` | implementations plus three testable components split out of the delegation flow |
| `service/subagent` | `AgentForkManager`, `SubAgentContext`, `SubAgentPromptBuilder`, `SubAgentToolRunner`, `SubAgentApprovalWaiter`, `SubAgentCompletionJudge`, `SubAgentStreamAggregator`, `SubAgentStreamHub`, `SubAgentFileChangeExtractor`, `SubAgentEventType` | fork scheduling / context / prompts / tool execution / approval wait / completion judging / stream aggregation / live stream hub / file-change extraction |
| `mapper` | `AgentConfigMapper`, `AgentInvokeLogMapper`, `SubAgentLogMapper` | SQL lives in three XMLs under `resources/mapper/agent/` |
| `model` | entity: `AgentConfig`, `AgentInvokeLog`, `SubAgentLog`; dto: `AgentInvokeRequest`, `AgentInvokeResult`, `AgentDelegationCommand`, `DelegationSnapshot`, `ForkAgentRequest`, `SubAgentResult`; vo: `AgentActivityVO`, `AgentActivitySnapshotVO`, `AgentInvokeVO`, `SubAgentVO`, `SubAgentMessageVO`, `SubAgentMessagesVO` | entities, requests, views |

## 3. HTTP API

### 3.1 `/api/agent-configs`

| Method | Path | Notes |
|---|---|---|
| GET | `/list?userId=` | List agent configs |
| POST | `/create` | Create |
| PUT | `/{id}` | Update |
| DELETE | `/{id}` | Delete (**built-in agents cannot be deleted**: `IllegalArgumentException("内置Agent不允许删除")`) |
| PUT | `/{id}/default?userId=` | Set default (clears `is_default` on the user's other agents, including system-level ones) |
| PUT | `/{id}/runtime` | Runtime fields only (model / thinking mode / execution mode / work dir) |

### 3.2 `/api/agent-invokes` (read-only history)

| Method | Path | Notes |
|---|---|---|
| GET | `?conversationId=&turnId=` | Delegation history by caller A's conversation (optional turn); failed ownership check returns an empty list |
| GET | `/{callId}` | Single delegation detail; 404 when missing or not yours |

### 3.3 `/api/sub-agents` (read-only, forked sub-agent records)

| Method | Path | Notes |
|---|---|---|
| GET | `?conversationId=&turnId=` | All sub-agents created in the conversation (ascending by creation time) |
| GET | `/{agentId}/detail` | Metadata (in-memory snapshot while running, DB after finish) |
| GET | `/{agentId}/messages` | Messages (latest 40 in memory while running, DB after finish; up to 200 per call, tail first + `hasMore`) |
| GET | `/{agentId}/stream` (SSE) | Live deltas (`{channel, text}`) while running; completes automatically when finished; late subscribers first get the replay buffer (up to 200) |

### 3.4 `/api/agent-activity`

| Method | Path | Notes |
|---|---|---|
| GET | `?includeRecent=false` | Global "who is running" snapshot: aggregates running `agent_task` rows + the in-memory delegation registry, deduped by `conversationId`, truth from `agent_task.status`; **forked sub-agents are not included**; empty `userId` → empty snapshot (fail-closed); `includeRecent=true` includes delegations that finished in the last 60 seconds |

## 4. Key flows

### 4.1 Agent configuration (`agent_config`)

Fields: `name` / `description` / `avatar` / `system_prompt` (falls back to `code_agent_prompt.txt`) / `tool_names` (JSON array, null = all tools) / `model_name` / `thinking_mode` (non-thinking / thinking / thinking_max) / `execution_mode` (auto / manual) / `temperature` / `work_dir` / `sort_order` / `enabled` / `is_default` / `is_builtin` / `provider_id` / `provider_code` / `character_profile` / `user_id` (null = system-level).

### 4.2 Cross-agent delegation (`AgentInvokeService` / `agent_invoke` tool)

Flow: **resolveAgent (validate B) → trust-chain check (loop / depth) → session setup (`create_session` or `continue_session`) → record baseline message id → register `callId` → build `AgentDelegationCommand` and call `DeepSeekService.streamAgentDelegation` in the background → when `await=true` wait for the terminal state (`TaskDoneSignals` wakeup plus a database fallback poll) → `InvokeResultPacker` packs status / final answer / tool trace**.

| Rule | Value |
|---|---|
| Trust depth | `MAX_TRUST_DEPTH = 3` (A→B→C allowed; no further callee once 3 are on the chain) |
| Sync await | `await` default 300s, max 600s |
| Short wait | `poll(waitSec)` max 120s; `waitBatch` max 300s (all/any modes) |
| Delegation is authorization | non-null `callerAgentConfigId` → internal trust context; B's tool loop skips approval prompts; HTTP only exposes `streamChat`, so externals cannot forge trust |
| Ownership | when `callerConversationId` is passed to `poll` / `cancel`, only delegations started by that conversation can be read/cancelled |
| Heartbeat | while awaiting, a `delegate_progress` event goes to A every 5s (`AgentEventBus`) |
| Wait wakeup | `await` / `waitBatch` check the database first and, if not terminal, wait on a `util/TaskDoneSignals` signal (completed / failed / cancelled wakes immediately; a lost notification costs at most one fallback period) |
| Registry | `InvokeRecordRegistry`: 30-minute TTL, 5000-entry cap (in-memory, runtime only) |
| Result scope | `scope = summary / full / final`; trace summary is 300 chars per line × 20 lines, full text capped at 20000 chars |
| Provenance | in-memory registry + B's first user message annotated "delegated by agent A" + audit log |
| Cascade cancel | `cancelByCallerConversation(callerConversationId, cancelledTaskIds)` cancels only delegations started by the cancelled tasks of this round (never kills `await=false` background delegations) |
| Cascade delete | `deleteByCallerTurnId` (regenerate / delete turn), `deleteByCallerConversationId` (delete conversation) |

### 4.3 Forked sub-agents (`AgentForkManager` / `agent` tool)

- **20 concurrent max**: dedicated executor (`SynchronousQueue` + `AbortPolicy`; rejects explicitly when full, never borrows the caller thread); default 30 iterations; the judge may extend up to a cumulative 100.
- **Collect timeout no longer ends a sub-agent** (2026-12-17): when `collect` / `batch_collect` hits its wait timeout (`timeout` param, default 120 / 300s) it only returns `SubAgentResult.stillRunning` (status=`running`, with "keep waiting / inspect / cancel" guidance); it does **not** `future.cancel`, dispose the stream, interrupt the worker, or clean the registry — the task keeps running in the background with its progress intact. Ending it is the main agent's own call via `agent action=cancel` (same chain as `cancelByConversation`: `future.cancel(true)` + stream dispose + `worker.interrupt()` + registry cleanup).
- **Streaming model calls**: `SubAgentStreamAggregator` collects frames / merges / times out; live deltas go through `SubAgentStreamHub` (`replay().limit(200)`) to `/api/sub-agents/{agentId}/stream`; on finish it `complete`s and records the id as terminated (later subscribers get an immediately-completed empty stream — no sink rebuild).
- **Risky-tool approval**: `SubAgentApprovalWaiter` (120s timeout). Five invariants: ① restore the interrupt flag on `InterruptedException`; ② after approval re-run the rejected tool with the **original arguments** and **replace** the "needs authorization" tool message in history; ③ set a session-level approval after approving; ④ timeout / exception means "skip approval and continue", never fail the sub-agent; ⑤ no SSE channel (scheduled tasks) → skip.
- **Completion signal**: the final report must start with `【任务完成】` to count as explicit delivery; otherwise the completion judge ( `SubAgentCompletionJudge`) decides and `completionSuspicious` is set.
- **Context inheritance**: `context_mode = inherit_summary / inherit_full / none` (default `inherit_summary`); inherits project instructions (`ProjectContextProvider` reads `AGENTS.md` / `CLAUDE.md`); `tools` / `skills` can be specified.
- **File changes**: `SubAgentFileChangeExtractor` → `file_changes` JSON (created / modified / deleted); `compile_result = passed / failed / not_run`.
- **Live snapshot**: `SubAgentContext.liveMessages` keeps the latest 40 entries (tool output truncated at 4000 chars each), `liveIteration` shows the current round; writes replace the whole list reference with a copy so readers never see a half-written list.
- **Result**: `SubAgentResult` = `status` / `summary` / `createdFiles` / `modifiedFiles` / `deletedFiles` / `compileResult` / `keyDecisions` / `iterationsUsed` / `errorMessage` / `completionSuspicious` / `trialRecords` / `unexpectedFindings` / `techDebts` / `fullMessagesJson` / `fullDiff` / `toolCallLog`.
- **⚠️ Emits no SSE events**: forked output is plain text written into the main agent's thinking stream; the detail page always reads `sub_agent_log` plus polls / subscribes to `/stream` — there is no `agent_event` type.

## 5. Tables

| Table | Key columns |
|---|---|
| `agent_config` | see 4.1; indexes `idx_agent_config_user / _enabled / _sort` |
| `agent_invoke_log` | `call_id` (unique), `caller_conversation_id`, `caller_turn_id`, `caller_agent_config_id`, `target_agent_config_id`, `target_agent_name`, `target_session_id`, `baseline_message_id`, `mode` (create_session / continue_session), `status` (INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT), `error_message`, `elapsed_sec`; indexes `uk_agent_invoke_log_call`, `idx_agent_invoke_log_conv`, `idx_agent_invoke_log_turn` |
| `sub_agent_log` | `agent_id`, `parent_conversation_id` (FK → conversation, `ON DELETE CASCADE`), `parent_turn_id`, `name`, `status` (running / completed / failed / timeout), `instructions`, `context_mode`, `tools`, `skills`, `summary`, `full_messages`, `file_changes`, `compile_result`, `iterations_used`, `max_iterations`, `error_message`, `created_at` / `completed_at` / `updated_at` |

## 6. Dependencies and collaboration

- Allowed dependencies (`agent` row): `chat`, `conversation`, `llm`, `tool`, `workspace`, `asset`, `knowledge`, `ops`, `platform`.
- Key external facades: `DeepSeekService` (delegation execution), `AgentEventBus` / `PendingQuestionStore` (approvals & events), `ToolRegistry` / `ToolExecutor` (sub-agent tools), `ConversationService` (session IO), `LLMClientManager` (sub-agent model calls).
- Consumers: chat (`agent_invoke` and `agent` tools), tool (agent facades), p2p (remote invocation), ops (scheduled tasks / activity snapshot), conversation (cascade delete calls `SubAgentQueryService` and `AgentInvokeService`).

## 7. Tests

| Test | Focus |
|---|---|
| `agent/mapper/AgentMapperXmlTest` | the three mapper XMLs vs interfaces |
| `agent/service/impl/AgentConfigServiceImplTest` | config CRUD / default / built-in protection |
| `agent/service/impl/AgentInvokeServiceImplTest`, `InvokeRecordRegistryTest`, `InvokeMessageQueryTest`, `InvokeResultPackerTest` | delegation flow, registry TTL/cap, progress queries, result packing |
| `agent/service/impl/AgentActivityServiceImplTest`, `SubAgentQueryServiceImplTest` | activity snapshot aggregation, sub-agent queries |
| `agent/service/subagent/AgentExecutorPolicyTest` | sub-agent executor / concurrency policy |
| `agent/service/subagent/SubAgentApprovalWaiterTest`, `SubAgentCompletionJudgeTest`, `SubAgentStreamAggregatorSelfCheck`, `SubAgentStreamHubTest`, `SubAgentToolRunnerTest` | approval-wait invariants, completion judging, stream aggregation, live stream lifecycle, tool execution |

## 8. Change notes

- Never cross-reference the two mechanisms: delegation uses `AgentInvokeService` + `agent_invoke_log`; forking uses `AgentForkManager` + `sub_agent_log`.
- Before touching `SubAgentApprovalWaiter`, read the five invariants in its class header (each maps to a real incident).
- Do not recreate a stream for a finished sub-agent: `SubAgentStreamHub` uses the `terminated` set so the map cannot grow unbounded.
- Delegation queries/cancels must go through ownership checks (`callerConversationId`); cascade cancel is per taskId, never "all delegations under the conversation".
- Blocking waits (delegation `await`, `waitBatch`, `collectPendingAgents`) must never run on boundedElastic or the Netty event loop: tool execution goes to `chat/support/ToolExecutionScheduler`, and sub-agent auto-collection as well as the main-task tail must dispatch to that pool too (the basis of the v5.1.3 fix).
- The fork limits (20 concurrent, 30 default iterations, 100 cumulative judge grants) are hard boundaries; update `AgentExecutorPolicyTest` alongside changes.
- Controllers must not depend on mappers directly (`SubAgentController`'s queries were moved into `SubAgentQueryService`).
