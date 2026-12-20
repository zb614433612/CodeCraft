> 🌐 中文版：[🇨🇳 CHAT](./chat.md)

# chat domain — conversation engine

> Version: v5.2.3 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `chat` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

chat is CodeCraft's **conversation engine and orchestrator**: it serves `/api/deepseek/**`, assembles the context (prompts / project instructions / task ledger / history / tool definitions), streams from the selected LLM provider, drives the tool-calling loop, compacts the context when needed, and persists messages through the conversation domain facade.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `DeepSeekController`, `PromptOptimizeController` | SSE chat, pending-question answers, supplements, compaction status/trigger, background task APIs, attachment upload; prompt optimisation (`/api/prompt/optimize`) |
| `service` | `DeepSeekService` (facade), `ToolLoopManager`, `AgentEventBus`, `PendingQuestionStore`, `SupplementStore`, `AttachmentStore`, `AttachmentReaderService`, `LatestReminderService`, `PromptOptimizeService` | facade, tool-loop helpers, task event bus, pending answer / supplement / attachment stores, latest_reminder |
| `service/impl` | `DeepSeekServiceImpl`, `ContextBuilder`, `CompactionService`, `MessagePersister` | main flow & streaming, context building & trimming, context compaction, message persistence |
| `model` | dto: `ChatRequest`, `PendingQuestion`; entity: `AgentTask`; vo: `ChatResponse` | request parameters (model / thinking mode / permission / iteration budget / attachments / timezone …) |
| `support` | `AgentToolSetResolver`, `ChatPromptFragments`, `ChatRequestFields`, `ChatResultParsing`, `CharacterPromptUtil`, `LessonTracker`, `TaskEventEnvelope`, `ToolExecutionScheduler` | tool-set resolution, prompt fragments, request-field normalisation, result parsing, character profile, lesson tracking, task event envelope, dedicated tool-execution pool |

> Note: chat has **no mappers of its own** — conversations, messages, compaction records and raw tool results all go through the conversation domain facade; `agent_task` is maintained by `ToolLoopManager` via `JdbcTemplate` (task state, event sequence).

## 3. HTTP API (`/api/deepseek`)

| Method | Path | Notes |
|---|---|---|
| POST | `/chat/stream` (SSE) | Main chat entry, body `ChatRequest`; events are batched by `SseBatchUtil` before being sent as `ServerSentEvent` |
| POST | `/answer` | Answers an `ask_user` question: completes the waiting stream with `__ACTION__:action:message` and clears the pending record on `agent_task` |
| POST | `/supplement` | Mid-run supplement: queued in `SupplementStore`, consumed by the tool loop on the next iteration |
| GET | `/compaction/status` | Runtime status (compacting / elapsedSec / phase / batch / totalBatches) |
| GET | `/compaction/detail` | Compaction details (thresholds, window cap, circuit breaker, last failure) |
| POST | `/compaction/compact` | Manual compaction (ignores thresholds & cooldown; runs in the background, poll status) |
| GET | `/task/{conversationId}` | Active task (pending question, event seq, real start time); when idle returns the last failed-task summary (used by "resume") |
| GET | `/task/{conversationId}/stream?cursor=` | Reconnect event stream: only events with `seq > cursor` |
| POST | `/task/{conversationId}/cancel` | Cancel the running background task |
| POST | `/upload` | Upload a chat attachment (stored temporarily, returns `attachmentId`; read by the `chat_attachment` tool) |

## 4. Key flows

### 4.1 One conversation turn (streamChat)

1. `DeepSeekController` takes `userId` from request attributes (set by `TokenAuthenticationFilter`) and wraps `DeepSeekService.streamChat` with `SseBatchUtil.batch`.
2. `DeepSeekServiceImpl.streamChat(ChatRequest)`:
   - normalises request fields (`ChatRequestFields`: model / provider / thinking mode / permission level / iteration budget …);
   - resolves the tool set (`AgentToolSetResolver`: `deepseek.tool-groups` prompt group + agent config);
   - `ContextBuilder` assembles the context: system prompt (`resources/prompts/`) + project instructions (`AGENTS.md` / `CLAUDE.md`, downgraded to a section list over `budget-agents-doc`) + task ledger (`.codecraft/tasks`) + history (incremental by compaction watermark, via conversation facade) + tool definitions (with the `task_progress` field injected);
   - `LLMClientManager` picks the adapter; WebClient streams from the provider;
   - chunks → `MessagePersister` → SSE; tool calls → `ToolExecutor`, results fed back into the loop (see 4.2);
   - token usage recorded in the cost domain.
3. After the turn, async pre-compaction may run (`CompactionService`).

### 4.2 Tool loop (`ToolLoopManager`)

- **Iteration budget**: `maxIterations` defaults to 50, hard cap 200 (settable by `agent_invoke` continuations); at the cap a judge (`judge_prompt.txt`) returns `extend` or `reject`.
- **Repeat detection**: `hasRepeatedCalls` (same tool + same arguments across consecutive rounds ends the loop).
- **Cancel**: set a cancel flag + unregister `TaskContext`; **never dispose the subscription** (keeps the completion cleanup chain intact).
- **Event stream**: `AgentEventBus` publishes task events with a monotonically increasing `seq`; reconnects pass `cursor` to get increments only.
- **Interactive bits**: `PendingQuestionStore` (approval wait, uuid → CompletableFuture), `SupplementStore` (supplement queue).
- **Thread isolation (v5.1.3)**: tool execution (auto mode and the post-approval path) runs on a dedicated pool — `ToolExecutionScheduler` (thread prefix `agent-tool-`, max(8, 2 × cores), queue cap 2000); sub-agent auto-collection and the main-task tail also dispatch there; the `agent_task.event_count` write is now asynchronous on its own thread. The streaming path keeps its own threads (iteration entry subscription / Netty LLM stream reader / Spring SSE writer pool), so long-blocking tools (delegation waits, sub-agent collection, command wait) no longer stall streaming in other conversations.

### 4.3 Context compaction (`CompactionService`)

- **One cumulative summary per conversation**, only a single watermark (`end_message_id`); the previous summary is fed into the next compaction (monotonic growth);
- LLM calls are **batched** by character budget and **persisted once after all batches succeed** (one transaction changes the prefix once → only one cache miss);
- thresholds (`deepseek.compaction`): warn 0.7 / compact 0.85 (**compaction only — no sliding-window trimming**); `protect-rounds` defaults to 2; **async pre-compaction** after a turn plus manual trigger;
- cooldown and failure circuit breaker; runtime status/detail exposed for polling (`/compaction/status`, `/compaction/detail`).

### 4.4 Context building (`ContextBuilder`)

- History assembly (compaction-only model, no sliding-window trimming);
- Context size is measured through one entry point — session anchor plus a same-scale signed raw delta (`TokenEstimator.measureContextTokens`): the anchor is the latest real usage `prompt_tokens` paired with that same request's raw count (persisted in `llm_token_usage.prompt_raw_tokens`) and an envelope fingerprint (`prompt_envelope_digest`, SHA-256 of provider|model|tools), both restored from the latest usage row after a restart; with no anchor, a provider switch or a fingerprint mismatch it falls back to the fixed heuristic absolute (raw itself, marked estimated, no learned ratio, zero delta — mirroring deepseek-harness `baseline.kind='estimated'`). A second "persisted surface" raw (`prompt_base_raw`, excluding latest_reminder rows and image blocks) is stored in the same row so the display side (`measureDisplayContextTokens`) can rebuild the DB-visible surface through the same function and take the delta;
- SSE stream parsing/cleaning (`ReasoningPassback`, `OutboundMessageNormalizer`, `ToolCallSequenceSanitizer`);
- language instruction injection and skill tool-name formatting;
- prefix-cache sensitive: **the tool list may only be appended at the end**; truncation happens once, before persistence (`ToolResultBudget`).

## 5. Dependencies and collaboration

- Allowed dependencies (`chat` row): `conversation` `agent` `llm` `cost` `tool` `workspace` `git` `asset` `datasource` `knowledge` `ops` `platform`; **no `p2p`**.
- Facade `DeepSeekService`: `streamChat(ChatRequest)`, `streamChat(sessionId, message, agentConfigId, executionMode)`, `streamAgentDelegation(AgentDelegationCommand)`, `getActiveTask` / `getLastTaskSummary` / `subscribeToTask` / `getLatestEventSeq` / `clearPendingQuestion` / `cancelTask` / `processConversationAsync`.
- Callers: `agent` (cross-agent delegation), `ops` (scheduled task triggers), `p2p` (remote agent invocation).

## 6. Configuration (`application.yml` → `deepseek.*`)

| Key | Notes |
|---|---|
| `base-url` / `default-model` / `thinking-mode` | default endpoint, default model, four thinking levels |
| `max-context-tokens` / `provider-max-context-tokens` | global 1M window and per-provider overrides |
| `compaction.*` | enable switch, 0.7 / 0.85 / 0.95 thresholds, protected rounds, batch size, async pre-compaction |
| `tool-groups` | prompt file → allowed tool names (miss one and the model neither sees nor may call it) |
| `upload.*` | attachment size and extension whitelist |

## 7. Tests

| Test | Focus |
|---|---|
| `chat/service/impl/CompactionEstimateTest`, `CompactionTransactionTest`, `CompactionResumeTest`, `CompactionReplaceInMemoryTest` | estimation, single-transaction persistence, resume, in-memory replacement |
| `chat/service/impl/ContextBuilderTrimTest` | tool-loop trimming and idempotent marks |
| `chat/service/impl/AssistantPersistDecisionTest`, `DeepSeekServiceImplBehaviorTest` | persistence decisions and main-flow behaviour |
| `chat/service/LatestReminderServiceCheck` | latest_reminder assembly |
| `chat/support/AgentToolSetResolverTest`, `ChatPromptFragmentsTest`, `ChatRequestFieldsTest`, `ChatResultParsingTest`, `LessonTrackerTest` | tool set, prompt fragments, request normalisation, result parsing, lesson tracking |

## 8. Change notes

- **Append tool names only at the tail** of the tool list — never reorder or insert (prefix-cache hits cost tens of times less);
- hand large results to `ToolResultBudget`; tools must not truncate by themselves;
- compaction must stay "cumulative summary + single watermark + one transaction"; do not split the persistence;
- do not dispose the subscription when cancelling; reconnects rely on `cursor` — never replay everything;
- read/write conversations, messages, compaction records and raw tool results through the conversation facade, never its mappers.

## 9. Desktop pet capability (v2, REQ-20261219-001)

> All three endpoints live in the chat domain; **no new tables, no SQL, no mapper changes**; cross-domain calls go through facades only (`llm.service` / `cost.service` / `conversation.service` / `agent.service`).

| Method | Path | Notes |
|---|---|---|
| POST | `/api/pet/chat` | Pet speech: one-shot short-text completion (no tools, no task/code context). **Degraded responses still return HTTP 200**; the failure is expressed in `degraded / reason` (`NO_PROVIDER｜TIMEOUT｜EMPTY_REPLY｜UPSTREAM_ERROR`). Empty `text` or >200 chars → `ApiResponse.error(400)` |
| GET | `/api/pet/approvals/pending` | All pending approvals of the current user (**no SSE, no conversation page needed**); `userId == null` → empty list |
| GET | `/api/pet/watch-scopes` | Watch-scope candidates (running sessions from `AgentActivityService.snapshot`), and at the same time the **ownership allowlist** for `pet:watchStart.scope` |

Must-know points before touching this domain:

- **Ownership filtering (security invariant)**: `PetApprovalQueryServiceImpl.pending(userId)` calls `ConversationService.getOwnedConversation(cid, userId)` for every item and **drops** the ones that return `null` (nonexistent and not-yours are merged into the same answer); `cid == null` / `userId == null` are dropped too; **never use `getById`** (it does no ownership check). ⇒ **a uuid is only visible to its owner**; "global" means global for a single user.
- **Side table for metadata**: `PendingQuestion` is all-final and holds the `future`, so rebuilding it would break the approval chain — tool name / ask type / summary live in a side `ConcurrentHashMap` inside `PendingQuestionStore`. Registration happens in `ToolLoopManager.createAskUserEvent` (the single `ask_user` factory; the 3-arg overload shares the implementation, so `permission` / `clarification` / `iteration_confirm` are all covered at once) plus the two sub-agent approval classes that already hold the store. **`DeepSeekServiceImpl` is untouched.**
- **Summary normalisation exists in exactly one place**: `PendingQuestionStore.annotate(...)` strips leading markers (`#`/`>`/`-`/`•`/`**`), collapses whitespace, truncates to 120 chars and falls back to `"(no summary)"`. All four cleanup paths (`remove` / `removeByConversation` / `cleanup` / the TTL branch of `get`) prune the side table too.
- **Only `askType=permission` may be answered automatically**: `answerable = "permission".equals(askType)`. The sub-agent external approvals **`acp_permission` / `acp_file` / `acp_terminal`** still show up in the list but stay `answerable=false` (fail-closed) — the watch engine never answers them.
- **Single answer endpoint**: still the existing `POST /api/deepseek/answer`; `action` is hard-coded to `approve` by the caller (Electron main process `electron/pet-api.js`); `approve_all` is forbidden.
- **Token accounting**: a successful call writes one `llm_token_usage` row with `conversationId=null` and `turnId='pet:chat'｜'pet:proactive'` (source distinguishable, never mixed into per-conversation numbers); if the provider returns no usage, nothing is written.
- **Tests**: `PetChatServiceImplTest`, `PetApprovalQueryServiceImplTest`, `PetControllerTest`, `PendingQuestionStoreListTest`.
