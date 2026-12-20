> 🌐 中文版：[🇨🇳 CONVERSATION](./conversation.md)

# conversation domain — conversations & messages

> Version: v5.2.3 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `conversation` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

conversation is the **persistence domain for conversations, messages and compaction records**: it exposes conversation/message CRUD (including turn-based paging), context token statistics, compaction records and the raw tool-result archive, and is the only write path chat and other domains use to persist messages.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `ConversationController` | `/api/conversation/**`: conversation list, message list/paging, context stats, rename, delete-from-turn, delete conversation |
| `service` | `ConversationService` (facade), `ToolResultRawService` (facade) | conversation & message operations, per-turn cleanup, compaction records; raw tool-result archive |
| `service/impl` | `ConversationServiceImpl`, `ToolResultRawServiceImpl` | implementations and cascade cleanup |
| `mapper` | `ConversationMapper`, `ConversationMessageMapper`, `CompactionMapper`, `ToolResultRawMapper` | data access interfaces (SQL lives in XML) |
| `model/entity` | `Conversation`, `ConversationMessage`, `MessageRole`, `CompactionRecord`, `ToolResultRaw` | entities and the role enum (SYSTEM / USER / ASSISTANT / TOOL) |
| `model/vo` | `ConversationMessagePageVO`, `TurnPromptVO` | paging result (messages + hasMore + nextBeforeId + context stats), per-turn prompt text |

SQL mappings: four XML files under `src/main/resources/mapper/conversation/` (one per mapper).

## 3. HTTP API (`/api/conversation`)

| Method | Path | Notes |
|---|---|---|
| GET | `/list` | Current user's conversations; `agentType` filter, `agentConfigId` takes precedence |
| GET | `/{conversationId}/messages` | All messages (unpaged legacy endpoint) |
| GET | `/{conversationId}/messages/page?beforeId=&rounds=5` | **Turn-cursor paging** (latest 5 turns by default, `rounds` up to 50); returns `messages` (ascending id) + `hasMore` + `nextBeforeId` |
| GET | `/{conversationId}/context-stats` | Token statistics only (`messages` is null); does not reset the frontend's paging cursor |
| PUT | `/{conversationId}?name=` | Rename (`renameConversation`) |
| DELETE | `/{conversationId}/messages?turnId=` | Delete from that turn onward (inclusive) — used by "regenerate"; 0 deleted is idempotent success |
| DELETE | `/{conversationId}` | Delete the conversation and related data (see 4.3) |

Every endpoint first calls `getOwnedConversation(conversationId, userId)`; "not found" and "not yours" both return 404 so existence is not leaked.

## 4. Key flows

### 4.1 Turns and paging (lazy loading)

- A **turn** = one user prompt (`message_type != desktop_inject`) plus all subsequent replies;
- The first page omits `beforeId` and returns the latest `rounds` turns; scrolling up passes `nextBeforeId` as the cursor;
- The page start is located with `ConversationService.getNthUserMessageIdFromTail(conversationId, beforeId, offset)` (Nth user message from the tail).

### 4.2 Context token statistics

- `computeContextTokens(conversationId)` builds API-shaped messages with the same rules as the request side (skips `interrupted_partial`, restores assistant/tool messages through `OutboundMessageNormalizer`, strips the tool-result display wrapper, wraps the summary via `HistorySummaryFormat`) and then runs `TokenEstimator.estimateMessagesRaw` plus the remembered tools raw;
- The value is computed through `TokenEstimator.measureDisplayContextTokens`: anchor `prompt_tokens` + (current base raw − anchor `prompt_base_raw`), where the base surface excludes transient content (`latest_reminder` rows, image/file blocks) that the DB cannot rebuild; a smaller raw after compaction gives a negative delta and the number drops immediately;
- `getContextStats` reuses the same formula for the lightweight "context xx" refresh on the chat page.

### 4.3 Deleting and cascading

`deleteConversation` cleans related data in one transaction; all cascade targets go through the owning domains' facades (never their mappers):

| Cascade target | Facade |
|---|---|
| Sub-agent logs (`sub_agent_log`) | `SubAgentQueryService` |
| Cross-agent delegation records (`agent_invoke_log`) | `AgentInvokeService` |
| File asset references (cleanup when refs hit zero) | `FileAssetService` |
| Token usage rows | `TokenUsageService` |
| Raw tool results | `ToolResultRawService` |
| Compaction records, messages | local mappers (FK `ON DELETE CASCADE`) |

### 4.4 Message writes and incremental queries (facade for the engine)

| Method | Purpose |
|---|---|
| `insertMessage` / `updateUserContent` (only `role='USER'`) | persist and keep in-memory copies aligned |
| `existsByTurnIdAndMessageType` | idempotent dedupe for injected blocks (same turn + type written once) |
| `getMessagesForContext(conversationId, afterId)` | **incremental** fetch by compaction watermark (a conversation once hit 30k messages; never fall back to full scans) |
| `sumTextLengthAfterId` | text length after the watermark, used for compaction cooldown |
| `getMessageRange` | range query for compaction batches |
| `countRealSystemMessages` / `getLatestMessageByType` | real system-prompt count, latest message of a type |
| `getUserPromptMapByTurnIds` | per-turn user prompt text for the snapshot panel |
| `getById` (internal) vs `getOwnedConversation` (ownership-checked) | the two ways to fetch a conversation |

### 4.5 Compaction records and raw tool results

- Compaction: `insertCompaction`, `markCompactionSupersededExcept(conversationId, keepId)` (only one active summary per conversation), `getActiveCompactions`;
- Raw tool results: `ToolResultRawService.saveRaw(conversationId, toolCallId, toolName, content)` / `findByToolCallId(conversationId, toolCallId)` / `deleteByConversationId`;
  lookup key `(conversation_id, tool_call_id)`, where `tool_call_id` is the `result_id` in the truncation marker.

## 5. Tables

| Table | Key columns |
|---|---|
| `conversation` | `name`, `user_id`, `agent_type`, `agent_config_id`, `work_dir`, `created_at` / `updated_at` |
| `conversation_message` | `conversation_id`, `role`, `content`, `reasoning`, `tool_calls`, `turn_id`, `message_type` (NULL = normal; `desktop_inject` = screenshot injection, not rendered as a user bubble), `latest_reminder`, `tool_status` (success/error/cancelled), `tool_error_code` |
| `conversation_compaction` | `summary`, `start_message_id`, `end_message_id`, `token_savings`, `superseded` |
| `tool_result_raw` | `conversation_id`, `tool_call_id`, `tool_name`, `content`, `total_chars`, `created_at` |

- `conversation_message` and `tool_result_raw` carry `conversation_id` FKs with `ON DELETE CASCADE`;
- Indexes: `conversation_message(conversation_id, turn_id)` and `tool_result_raw(conversation_id, tool_call_id)`, guarded by `SchemaIndexTest`.

## 6. Dependencies and collaboration

- Allowed dependencies (`conversation` row): `agent`, `cost`, `asset`, `platform` (facade calls for cascade cleanup).
- Consumers: chat (context/message IO), tool (`ToolResultRawService` archive, `getMessageById`), workspace (per-turn prompts for the snapshot panel), agent (`ConversationService` facade), etc.; cross-domain access goes through `ConversationService` / `ToolResultRawService` only.

## 7. Tests

| Test | Focus |
|---|---|
| `conversation/mapper/ConversationMapperXmlTest` | mapper XML vs interface consistency |
| `service/impl/ConversationPagingTest` | turn-based paging logic |

## 8. Change notes

- New queries must go through the facade — **never import conversation mappers from chat / tool** (guard R2);
- large-table queries need indexes/cursors (turn paging; no full scan into memory);
- when adding tables related to a conversation, add them to the cascade cleanup (via facades, no cross-domain mapper);
- `updateUserContent` only touches `role='USER'`; injected blocks need a `message_type` and idempotent dedupe;
- schema changes go into `schema.sql`, and new critical indexes need an assertion in `SchemaIndexTest`.
