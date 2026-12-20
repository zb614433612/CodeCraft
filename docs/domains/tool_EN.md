> 🌐 中文版：[🇨🇳 TOOL](./tool.md)

# tool domain — AI tools (executor · permissions · post-edit · built-in tools)

> Version: v5.2.1 ｜ Updated: 2026-12-20
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `tool` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The tool domain is the **unified execution and governance layer for AI tools**: the tool contract and registry, the `ToolExecutor` pipeline (argument validation / snapshots / diff / result trimming / raw archiving / failure ledger), three-layer permission protection, post-edit processing (formatter + diagnostics), piggybacked task progress, and the 26 built-in tools (plus 9 deprecated compatibility `InternalTool` classes).

## 2. Package layout

### 2.1 Top level (domain skeleton)

| File | Responsibility |
|---|---|
| `Tool` | Contract: `getName` / `getDescription` / `getParameters` (JSON Schema) / `execute(JsonNode)` |
| `ToolRegistry` | Registry (`ConcurrentHashMap`: register / getTool / getAllTools / removeTool) |
| `ToolInitializer` | `ApplicationRunner`: registers every `Tool` bean at startup |
| `InternalTool` | Marker interface for merged / retired tools (**not registered** into ToolRegistry) |
| `ToolExecutor` | Unified executor (parse, validate, execute, build result, trim, archive; 1766 lines, the largest class in the domain) |
| `ToolException` | Structured failure exception (`INVALID_ARGS` / `NOT_FOUND` / `PERMISSION_DENIED` / `TIMEOUT` / `INTERNAL` / `NOT_EXECUTED`, code capped at 64 chars) |
| `PermissionContext` | ThreadLocal permission context + session-level "approve all" + scheduled-task permission level |
| `ExecutionTokenManager` | Legacy per-session approval token (superseded by `ToolExecutionPipeline`) |
| `ToolSetMerge` | Stable tool-list merging (keep old order, append new at the tail) — the prefix-cache contract |

### 2.2 Sub-packages

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `ToolRegistryController`, `BrowserSessionController` | `/api/tools/registry`, `/api/browser/sessions*` |
| `service` | `ToolDetailService` (facade) + `impl/ToolDetailServiceImpl` | operation-detail markdown, parameter-level `displayMeta`, restricted flag |
| `permission` | `ToolPermission` (annotation), `OperationCategory`, `ToolPermissionLevel`, `ToolPermissionMetadata`, `ToolPermissionRegistry`, `ToolExecutionPipeline`, `PathSecurityChecker`, `DeleteBoundary`, `OutsidePathNotice`, `SideEffectFreePreflight`, `ToolAuditLogger` | three-layer permission + audit |
| `postedit` | `PostEditPipeline`, `Formatter`, `Diagnostic` | post-edit format → diagnose |
| `task` | `TaskProgressStore`, `TaskProgressSupport`, `TaskListJson`, `TaskItem`, `TaskStatus`, `TaskPriority`, `TaskProgressConfig` | piggybacked task progress (`task_progress`) |
| `browser` | `BrowserBridgeClient`, `BrowserConfig`, `PageSnapshotter` | browser bridge (Electron main-process HTTP channel) + page snapshot |
| `desktop` | `DesktopPlatformAdapter` / `DesktopPlatforms`, `UiaElementDetector`, `UiaElementOperator`, `UiaScriptRunner`, `OcrTextDetector`, `DesktopWindowEnumerator` / `Focuser` / `Baseline` / `Registry`, `DesktopElementRegistry`, `DesktopVerifyRegistry` / `Support`, `DesktopBackgroundInput`, `CaptureContext` / `CaptureContextRegistry`, `ClickFeedbackSupport`, `DesktopActionSummary`, etc. | desktop automation base (UIA / OCR / windows / elements / preflight verification) |
| `support` | `CommandEnvironmentService`, `ShellDiscoveryService` | command environment card (probed once at startup, cached, appended to the command tool description) |
| `impl` | 26 registered tools + 9 `InternalTool` + topic sub-packages (see 4.7 / 4.8) | — |

## 3. HTTP API

| Method | Path | Notes |
|---|---|---|
| GET | `/api/tools/registry` | Tool registry (grouped by category with descriptions) |
| GET | `/api/browser/sessions` | Browser tab status (`available=false` means no desktop client bridge) |
| POST | `/api/browser/sessions/show` | Show / hide the AI browser window of a session |
| POST | `/api/browser/sessions/close` | Close one tab, or all with `all=true` |

## 4. Key flows

### 4.1 Registration and dispatch

- Startup: `ToolInitializer` (`ApplicationRunner`) registers every `Tool` bean (`@Component`) into `ToolRegistry`;
- Dispatch: `DeepSeekServiceImpl` resolves tool names from `deepseek.tool-groups` (prompt → tool names) and agent config, handing them to `ToolExecutor.buildToolDefinitions(...)`;
- **Order is a contract**: tool definitions sit at the head of the request body and the context cache matches by prefix. `ToolSetMerge.stableMerge(previous, latest)` keeps the relative order of surviving tools and appends only new ones at the tail — the DB order equals the in-flight order; otherwise one tool change breaks the cache prefix twice.

### 4.2 Execution pipeline (`ToolExecutor.executeSingleToolCall`)

In order:

1. clear the "inject user message" channel (M5 defense);
2. validate `toolCallId` / `function.name`: **return an explicit error result, never null** (generate a `call_xxxxxxxx` fallback id so pairing survives);
3. parse `arguments` JSON; unknown tool → record a lesson and return a clear error;
4. **piggyback progress** `TaskProgressSupport.consume(...)`: extract `task_progress` → update store & ledger → **strip it from arguments** (before whitelist / action fix / required-param checks);
5. **allowed-tool whitelist**: when `ToolContext.getAllowedTools()` is non-null, reject tools outside it;
6. **action auto-fix** `fixMissingAction`: infer the missing `action` per tool semantics, otherwise return precise remediation guidance;
7. **required-parameter pre-check** `validateRequiredParams`: block "must fail" omissions before snapshot / execution;
8. **code snapshot**: `isFileModifyingTool` (reads `@ToolPermission.modifiesFiles()`, **no longer by tool name**) → `snapshotService.createSnapshot(...)` before execution;
9. **execute**: `ToolExecutionPipeline.execute(...)` (three-layer permission + audit, see 4.3);
10. **diff & empty snapshot discard**: on failure call `discardSnapshotIfUnchanged` first, else `computeDiffStats`;
11. **progress ack**: append `progress.ack()` to the result tail (the model is guaranteed to see it next turn);
12. **display metadata**: `ToolDetailService.generateMeta(...)` (failures degrade to empty, never fail the call);
13. **status derivation** `deriveStatus` → `success / error / cancelled` (`null` is error; empty string is a legitimate success; `未获批准` / `⛔ 任务已取消` are cancelled; do **not** use "已取消" as a keyword — `git_submit`'s "✅ 已取消全部暂存" is a success);
14. **error codes**: text-derived error → always `BUSINESS_ERROR` (no per-tool error-code table); thrown exceptions go through `describeFailure` (`ToolException` keeps its code, others → `INTERNAL`);
15. **growth system**: `LessonRecorder.recordAsync(...)` records failures asynchronously;
16. **task ledger**: `recordFailuresToLedger(...)` writes this round's failures into `.codecraft/tasks/<domain>/findings.md`.

> Single exception exit: every exception becomes a structured failure result; `ToolCallResult` carries `status` / `errorCode` / `statusSource` (`text` or `exception`).

### 4.3 Three-layer permission (`ToolExecutionPipeline`)

`@ToolPermission` (on `Tool` implementations) fields: `category`, `affectsData`, `isPathSensitive`, `highRisk`, `modifiesFiles`, `description`.

Semantics:

- Layer 1 (data impact): `manual` + `affectsData=true` → ask the user;
- Layer 2 (path breach): `manual` + `isPathSensitive=true` + path outside the project root → ask the user;
- Layer 3 (high risk): `auto` + `highRisk=true` → **still asks** the user.

Stage order (`ToolExecutionPipeline.execute`):

| Stage | Content |
|---|---|
| 0 | Session-level "approve all" → skip every check (**scheduled-task level wins**: when `taskPermissionLevel` is set, session approval is ignored so a previously approved session cannot erode read/workspace boundaries) |
| 0.5 | `SideEffectFreePreflight`: the tool declares this call side-effect free (e.g. desktop coordinate preflight) → execute without approval, avoiding two prompts |
| 1.0 | Scheduled-task level: `read` → reject data-modifying / high-risk tools; `workspace` → path-sensitive tools with out-of-workspace paths rejected (unattended, no prompt to wait for); `full` → context already `setApproved` |
| 1.1 | Layer 1: `manual + affectsData` → `PermissionContext.requestPermission` |
| 1.2 | Layer 2: `manual + isPathSensitive` → `PathSecurityChecker.checkAndRequest` |
| 1.3 | Layer 3: `auto + highRisk` → `requestHighRiskPermission` |
| 2 | Audit log `ToolAuditLogger.log(...)` |
| 3 | `tool.execute(arguments)` |

Supporting pieces:
- `ToolPermissionRegistry` scans `List<Tool>` annotations in `afterPropertiesSet` (before `ToolRegistry`'s runner phase) and supports **dynamic** `register/unregister` (MCP external tools, same-name override);
- `PermissionContext`: ThreadLocal carrying the `PendingQuestionStore` channel; `sessionApprovedConversations` holds "approve all" sessions; rejection text always contains「未获批准」(so `deriveStatus` maps it to cancelled);
- `DeleteBoundary` / `OutsidePathNotice`: deletion boundary and outside-project notices (out-of-project deletion goes to the recycle bin, see `delete-file.*`).

### 4.4 Result trimming and raw archiving (`buildToolMessages`)

- Truncation happens **once, before persistence** (`ToolResultBudget.apply(tool, raw, toolCallId if archivable)`); history assembly only has an idempotent fallback — never rewrite retroactively (drifting truncation points destroy the prefix cache);
- Shape: **keep head, drop tail** + remaining char count + `result_id` (= `tool_call_id`, the same value in three places: the hint, the archived row, the `read_tool_result` lookup);
- The display side matches (2026-12-17): the structured `tool_result` event clip (8000 chars, `ToolLoopManager#clipForEvent`) and the frontend tool-card clip (4000 chars, `clipToolDetail`) are head-only as well (no more "middle omitted"), preserving only the trailing `[TOOL_RESULT]` diff block and the `---TASK_JSON---` task block;
- Truncated originals are stored via `ToolResultRawService.saveRaw(...)` into `tool_result_raw` (never entering context); the model pages through them with `read_tool_result(result_id, offset/limit)`;
- Without a conversation id pass a null reference (the hint must not promise an archive that does not exist);
- Budgets: `tool.result-budget.default-chars=12000`, per-tool overrides (`file_explorer: 120000`, `web_fetch: 24000`, `read_tool_result: 30000`, `task_manager: 30000`, `lesson: 20000`, `command: 20000`, ...); `enabled=false` is the emergency rollback switch.

### 4.5 Post-edit pipeline (`postedit`)

- `PostEditPipeline.execute(path)`: **format first, then diagnose** (diagnostics on formatted code are more accurate); each stage is isolated, failure never blocks;
- `Formatter`: Java → Maven Spotless / JavaFormat; frontend & config files (ts/tsx/js/jsx/vue/css/scss/less/json/html/md/yml/yaml) → Prettier; Python → autopep8 / Black;
- `Diagnostic`: `.java` → javac single file (fast) / `mvn compile` (full); `.ts/.tsx` → `tsc --noEmit`; `.js/.jsx` → `node --check`; `.py` → `py_compile`; `.json` → json.tool / node;
- Config: `edit-file.formatter.*` / `edit-file.diagnostic.*` (`level: fast|full`, each with its own timeout).

### 4.6 Piggybacked task progress (`task`)

- Field name `task_progress` (same as Cline); any tool call may carry it; `TaskProgressSupport.EXCLUDED_TOOLS = {task_manager, ask_clarification}` (shared by schema dispatch and execution);
- Flow: extract → update `TaskProgressStore` (per conversation, read-write lock, 30-minute TTL) → strip the field → append `ack` to the result;
- **Merge rules (never lose tasks)**: the new list is authoritative; gone and completed → removed; gone but still open → **kept** and warned; new → appended with continuing numbering; empty list → rejected (prevents accidental wipe);
- Failures only log and never block the main tool.

### 4.7 Built-in tools

**26 registered tools** (matching the `code_agent_prompt.txt` group in `deepseek.tool-groups`, order = dispatch order):

| Group | Tools (class) |
|---|---|
| Files & project | `file_explorer` (`FileExplorerTool`), `file_writer` (`FileWriterTool`), `word_edit`, `excel_edit`, `project_info` |
| Command | `command` (`CommandTool`) |
| Network | `web_search` (`SearchTool`), `web_fetch` (`WebFetchTool`), `check_network` (`NetworkCheckTool`), `http_request` (`HttpRequestTool`) |
| Data | `execute_sql` (`ExecuteSqlTool`) |
| Collaboration & process | `agent`, `agent_invoke`, `agent_config_manager` (6 actions: `list` / `get` / `update_tools` / `update_prompt` / `create` / `delete`), `task_manager`, `ask_clarification`, `schedule_task`, `skill`, `lesson`, `mcp_server_manager`, `query_tool_history`, `chat_attachment` |
| Git | `git` (`GitTool`, six-in-one) |
| Desktop / browser | `desktop` (`DesktopTool`), `browser` (`BrowserTool`) |
| Truncation paging | `read_tool_result` (`ReadToolResultTool`) |

**9 `InternalTool` classes (no longer registered, compatibility layer)**: `GitQueryTool`, `GitSubmitTool`, `GitBranchTool`, `GitStashTool`, `GitTagTool`, `GitRemoteTool` (merged into `git`), `ScreenCaptureTool`, `DesktopControlTool` (also `VerifyPreviewRenderer`), `DesktopWindowTool` (merged into `desktop`).

**Safety constraints of `agent_config_manager`**: `delete` uses two-step confirmation — call once without `confirm` to get the "what will be deleted" preview, restate it to the user and obtain explicit consent, then call again with `confirm=true` (only boolean `true` counts); the **seven gates** (five of them hard rejections) are checked in the order "missing `agent_config_id` → config not found → built-in → system-level → owned by someone else → in use by the current session → `confirm`", and **built-in must be checked before system-level**; `create` can only create an agent owned by the current user, non-default and non-built-in, where omitted or empty `tools` means "all tools" (never `"[]"`), and the current session is not switched.

### 4.8 Package deep dives

- **browser**: `BrowserBridgeClient` reads the handshake file written by the Electron main process (`<userData>/runtime/browser-bridge.json`, `{port, token, pid}`, OS-assigned free port, zero config) and **hard-bypasses the system proxy** (sending to 127.0.0.1 through a global proxy is a classic trap); `PageSnapshotter` runs `resources/tool/browser/snapshot.js` to collect visible interactive elements and renders compact text (not outerHTML: tens of tokens instead of tens of thousands).
- **desktop**: `DesktopPlatformAdapter` abstraction (Windows UIA + default fallback), UIA element detection / operation / script runner, OCR fallback, window enumeration / focus / baseline / registry, element registry, preflight verification (`DesktopVerifyRegistry`, `VerifyPreviewRenderer`), background input, click frame-diff feedback, capture context.
- **webfetch**: `WebFetchTool` is only an orchestrator (validation, channel dispatch, extraction, formatting). Channels by cost: `OfficialApiChannel` → `JinaChannel` (third-party rendering, proxy/quota preconditions, 429 cooldown) → `LocalHttpChannel` (local fetch with UA retry and anti-bot detection, always available). First success wins; failures report "what was tried and why" to the model; `QualityGate` is the single quality gate (bad content returns diagnosis and upgrade advice); `UrlSafety` handles safety (private targets skip every third-party channel); `EmbeddedDataExtractor` supplements content from embedded data.
- **websearch**: `QueryRouter` orders channels by network mode and query language (proxy allows global sources; direct only lists China-reachable ones; Chinese prefers `bing-cn`, others `bing-global`); providers `BingRssProvider` / `DuckDuckGoProvider` / `BaiduProvider`; `ResultFuser` fuses results; `RedirectUnwrapper` unwraps redirect links.
- **readfile**: `FileReadEngine` streams with `Files.lines` (no OOM on large files): line ranges / paging / per-line truncation (8000 chars); **total output is not truncated here** (that is `ToolResultBudget`'s job); `CodeOutline`, `FileNotFoundHandler` (nearby-file suggestions), `FileOutputFormatter` (line numbers).
- **document / office**: `ParserFactory` → `PdfParser` / `WordParser` / `ExcelParser` / `TextParser`; `WordDocService` / `ExcelDocService` (POI, anchor-based editing: paragraph ids / cell coordinates from the read are the edit inputs).
- **support**: `ShellDiscoveryService` detects the local shell; `CommandEnvironmentService` builds a stable "command environment card" once at startup and appends it to the command description (stable text preserves the prefix cache).

## 5. Configuration (`application.yml`)

| Key | Notes |
|---|---|
| `tool.result-budget.*` | unified truncation (`enabled`, `default-chars=12000`, `include-guide`, per-tool budgets) |
| `delete-file.*` | protected directories, directory deletion warning threshold, `use-trash` (out-of-project goes to recycling bin; never permanent delete; three catastrophic no-go zones) |
| `edit-file.*` | post-edit enable / timeouts / `level: fast|full` |
| `network-tool.*` | search engine order (proxy / no-proxy), caching, UA pool, retries, anti-bot keywords, Jina policy, `proxy.*` (auto-detected ports) |
| `desktop.*` | master switch, capture normalization (long edge 1280), element detection, max actions per call, action delay, `verify-before-click`, click feedback |
| `codecraft.browser.*` | browser switch, default visibility, viewport, `allowed-hosts` / `blocked-hosts`, bridge timeout, snapshot element cap |
| `codecraft.task-progress.*` | piggyback progress switch, `max-lines=20`, `max-line-length=120` |
| `command.*` | `exec.background-after-seconds=20` / `background-after-build-seconds=10` (foreground timeout → background task) |

## 6. Dependencies and collaboration

- Allowed dependencies (`tool` row): `conversation`, `agent`, `workspace`, `git`, `asset`, `datasource`, `knowledge`, `ops`, `platform`; **no `chat`** (the engine and tools must not lock each other), and **no `llm`**.
- Existing exceptions: `WebFetchTool` / `OfficialApiChannel` / `SearchTool` / `DeepSeekAnalyzer` reference llm platform clients or other domains' support classes under the `ModuleBoundaryAllowlist` **R6 / R2_SUPPORT baseline** (only shrinks).
- Facades: `ToolDetailService` (details and metadata); `ToolRegistry` / `ToolExecutor` / `ToolPermissionRegistry` are used by the chat engine, agent forking, p2p, etc.

## 7. Tests

| Test | Focus |
|---|---|
| `tool/controller/ToolRegistryControllerTest` | registry endpoint |
| `tool/impl/ReadToolResultToolTest`, `CommandNeverEndingTest`, `DeleteFlowTest`, `GrepMergeTest`, `OutsideNoticeTest` | paging raw results, long commands, deletion boundary & recycle bin, grep merging, outside-project notice |
| `tool/impl/AgentConfigManagerToolTest`, `DesktopWindowToolTest`, `ScreenCaptureTextTest` | config-manager tool (create / delete parameter validation + the seven delete gates), window tool, screenshot coordinate text |
| `tool/impl/office/OfficeDocServiceTest`, `tool/impl/readfile/ReadFileEnhancementTest` | Office editing, file reading enhancements |
| `tool/impl/webfetch/WebFetchCoreLogicTest`, `tool/impl/websearch/SearchCoreLogicTest` | fetch channels & quality gate, search routing & fusion |
| `tool/permission/DeleteBoundaryTest` | deletion boundary |
| `tool/task/TaskProgressStoreTest`, `TaskProgressSupportTest` | merge rules, piggyback extraction & stripping |
| `tool/desktop/*Test` | automation base (element observation, window baseline, UIA scripts) |

Also a metadata consistency self-check: `node scripts/run-selfchecks.cjs ToolMetadataConsistency` (run after adding/changing a tool with `action`).

## 8. Change notes

- New tool: `@Component implements Tool` under `impl` + `@ToolPermission` (`modifiesFiles = true` mandatory for file-writing tools) → register the name in `application.yml → deepseek.tool-groups` → for action-based tools sync the `ToolExecutor` metadata table and run `ToolMetadataConsistency` → add `@Test`;
- **Append tool names only at the tail** (`ToolSetMerge`), never reorder;
- do not truncate results yourself — hand them to `ToolResultBudget`;
- never reintroduce name-hardcoded permission checks; changes to the three layers or stage order must update the `ToolExecutionPipeline` header and tests;
- for precise tool failures `throw new ToolException(code, plain message)` (no「【参数错误】」prefix in the message);
- before adding a field/config into `ToolExecutor`, decide whether it should be stripped/validated before every tool runs, so business arguments stay clean.
