> 🌐 中文版：[🇨🇳 OPS](./ops.md)

# ops domain — operations & platform integration (users · config · scheduling · MCP · backup · logs)

> Version: v5.2.5 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `ops` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

ops is the **system administration and platform integration domain**: login & tokens, user/role/menu permissions, system config, appearance and avatar storage, log queries, scheduled task dispatch, **bidirectional MCP** (as a client to external MCP servers; as a server exposing built-in tools), **ACP two-way integration** (phase 1: direction A — external ACP clients reach CodeCraft through a bridge process; direction B is designed only, not implemented), data export/import/reset. It has the widest dependency surface and is the **only domain allowed to depend on p2p** (not yet referenced directly).

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `UserController`, `RoleController`, `MenuController`, `ConfigController`, `LogController`, `AppearanceController`, `AvatarController`, `ScheduleTaskController`, `McpServerController`, `SystemController`, **`AcpConfigController`, `AcpBridgeController`** | 12 controllers (`AcpBridgeController` is called by the local bridge process only) |
| `service` | `UserService`, `MenuService`, `RoleService`, `ConfigService`, `LogService`, `ScheduleTaskService`, `McpServerService`, `DataTransferService` | facades |
| `service/impl` | corresponding implementations (`LogService` is a plain `@Service` without an interface) | — |
| `support` | `ScheduleTaskScheduler`, `UserInitializer`, `AvatarStore`, `BackgroundStore` | scheduling, startup init, avatar/background storage |
| `mcp/client` | `McpClientManager`, `McpConnection`, `McpToolAdapter` | connect to external MCP servers and wrap their tools as local `Tool`s |
| `mcp/server` | `CodeCraftMcpServer`, `McpAuthFilter`, `McpServerProperties`, `McpToolHandler` | expose built-in tools over Streamable HTTP |
| `acp/protocol` | `AcpCodec`, `AcpMethods`, `AcpErrorCodes`, `AcpProtocolVersion`, `AcpRedactor`, `JsonRpcMessage`, `JsonRpcError` | ACP protocol layer (JSON-RPC 2.0 line framing; **shared by both processes, container-free**; guarded by `NoSpringImportTest`) |
| `acp/server` | `AcpBridgeMain`, `AcpAgentEndpoint`, `AcpServerSessionRegistry`, `AcpServerSession`, `AcpServerEventTranslator`, `AcpServerPermissionBridge`, `AcpBridgeClient` | bridge process side (`--acp-stdio`): stdio protocol loop + loopback HTTP to the backend |
| `acp/bridge` | `AcpBridgeAuthFilter`, `AcpBridgeTokenStore` | loopback + one-time handshake token check for `/api/acp/bridge/**`; when the “对外提供” switch is off everything except the handshake returns 403 |
| `acp/service` | `AcpServerConfigService`, `AcpSessionRecordService` (+ impl) | direction A config (`sys_config` keys under `acp.*` + a built-in `agent_config` row) and session records |
| `acp/support` | `AcpPermissionLevels`, `AcpToolWhitelistResolver`, `AcpStartupMaintenance` | permission-mode mapping (manual/readonly only), three-state whitelist resolution, startup maintenance (RUNNING repair + retention trim) |
| `acp/model` | entity: `AcpSessionRecord`, **`AcpAgentConfig` (phase 2)**; dto: `AcpServerConfigUpdateRequest`, `AcpBridgeDtos`, **`AcpAgentDtos`**; vo: `AcpServerConfigVO`, `AcpToolVO`, `AcpSessionRecordVO` | — |
| `acp/client` (phase 2) | `AcpClientManager` (six-state machine / connect·disconnect·reconnect·test / task submission), `AcpConnection`, `AcpClientHandshake`, `AcpClientSession`, `AcpPendingRequests`, `AcpProcessLauncher`, `AcpProcessGuard`, `AcpPermissionGate`, `AcpFsHandler`, `AcpTerminalHandler`, `AcpEventTranslator`, `AcpClientExecutors`, `AcpConnectionState`, `AcpFailureKind`, `AcpLinkState` | direction B: external ACP agent child-process connections and reverse-request handling (**backend process only**) |
| `mapper` | `UserMapper`, `RoleMapper`, `MenuMapper`, `RoleMenuMapper`, `SysConfigMapper`, `ScheduleTaskMapper`, `McpServerMapper`, `AcpSessionRecordMapper` | SQL in `resources/mapper/ops/` (8 XMLs) |
| `model` | entity: `User`, `Role`, `Menu`, `RoleMenu`, `SysConfig`, `ScheduleTask`, `McpServerConfig`; dto: `LoginRequest`, `LoginResponse`, `GetRandomCodeRequest`; vo: `McpServerVO` | — |

## 3. HTTP API (12 controllers)

| Prefix | Main endpoints | Notes |
|---|---|---|
| `/api/user` | `POST /random-code`, `POST /login`, `POST /logout`, `GET /list`, `POST /create`, `PUT /update`, `DELETE /delete/{id}`, `GET/PUT /profile`, `PUT /password`, `GET /current` | login, logout, user admin, profile, password |
| `/api/role` | `GET /list`, `GET /menus/{roleId}`, `POST /assign-menus`, `POST /create`, `PUT /update`, `DELETE /delete/{id}` | roles and menu assignment |
| `/api/menu` | `GET /tree`, `POST /create`, `PUT /update`, `DELETE /delete/{id}`, `GET /user-menus` | menu tree and per-user menus |
| `/api/config` | `GET /{key}`, `PUT /{key}` | system config read/write |
| `/api/logs` | `GET /dates`, `GET /search`, `GET /tail`, `GET /download` | log dates, search, tail, per-date download |
| `/api/appearance` | `POST/DELETE /background`, `GET /file/{name}` | background media upload / delete / public read |
| `/api/avatar` | `POST` (upload), `GET /file/{name}` | avatar upload / public read |
| `/api/schedule-task` | `GET /list`, `POST /create`, `PUT /update`, `DELETE /delete/{id}`, `POST /enable/{id}`, `POST /disable/{id}`, `POST /run/{id}` | scheduled task admin; `run/{id}` runs once now |
| `/api/mcp` | `GET /servers`, `GET /servers/{id}`, `POST /servers`, `PUT /servers/{id}`, `DELETE /servers/{id}`, `POST /servers/{id}/connect|disconnect|refresh` | MCP server configs and connection control |
| `/api/acp` | `GET /server/config`, `PUT /server/config`, `GET /tools`, `GET /server/sessions`, `DELETE /server/sessions` | ACP management page (direction A): config, selectable tools, session records (**admin only**) |
| `/api/acp/bridge` | `POST /handshake`, `POST /session`, `POST /session/{key}/prompt`, `POST /permission/{uuid}/answer`, `POST /session/{key}/cancel`, `DELETE /session/{key}` | **bridge process only**: loopback source + `X-Acp-Bridge-Token` (`AcpBridgeAuthFilter`) |
| `/api/acp/agents` (phase 2) | `GET`, `GET /{id}`, `POST`, `PUT /{id}`, `DELETE /{id}?confirm=`, `POST /{id}/enable|disable`, `POST /{id}/connect|disconnect|reconnect`, `POST /{id}/test`, `GET /delegatable` | direction B: external ACP agent config / connection control / test connection / delegatable list (**admin only**) |
| `/api/system` | `POST /reset-data`, `GET /version`, `GET /data-stats`, `GET /export-data`, `POST /import-data` | reset (dangerous), version, stats, backup export/import |

## 4. Key flows

### 4.1 Login, random code and tokens

- `POST /api/user/random-code` issues a **4-character random code** valid for **60 seconds**; login = username + frontend-MD5 password + random code;
- Tokens and codes live in `util.TokenStore` (**Caffeine in-memory cache replacing Redis**; "Redis" in comments is historical naming): token TTL **7200s**, code 60s, token cache cap 10000;
- `UserServiceImpl` also implements `TokenAuthenticator` (used by `TokenAuthenticationFilter` to validate and inject `userId` / role request attributes);
- logout invalidates the token; changing password / disabling a user invalidates all tokens of that user via `userId → token set`;
- on first start `UserInitializer` (`CommandLineRunner`) **only** calls `userService.ensureTable()`; **no default admin is created any more** (`createDefaultAdminIfNotExists` was removed on 2026-12-17) — the initial account is created by the onboarding guide.
- Onboarding (`OnboardingController`, `/api/onboarding`):
  - `GET /api/onboarding/status` — **anonymous** (leaf path in the whitelist), **pure read** (no longer writes `sys_config`); no username / password / apiKey / baseUrl in the response. **Only 6 fields**: `accountReady`, `accountUnavailableReason`, `modelReady`, `loggedIn`, `adminSession`, `sessionSteps` (always `["A2","O3"]`). Removed fields: `needOnboarding`, `onboardingStatus`, `steps`, `firstStep` (entering the guide and the landing step are computed by the front end).
  - `POST /api/onboarding/bootstrap-account` — **anonymous**, `multipart/form-data` (`username` / `password` plaintext / optional `avatar`); returns `userId/username/nickname/role/avatar` (**no token**); business codes `40901` admin already exists, `40902` username taken, `40001` invalid input, `40002` invalid avatar.
- Onboarding completion is **no longer stored on the server** (rework round v5 / 04 §16.2): `POST /api/onboarding/complete` is **removed**; completion and landing state live in **local install markers** — Electron `onboarding-pending` marker file (existence = installCompleted, content contains `started=1` = onboardingStarted), browser `cc-onboarding-seen` / `cc-onboarding-started`. The old keys `sys_config['onboarding.status']` and `onboarding.completed-at` are **deprecated: never read, never written** (leftovers are harmless; `reset-data` clears the table so they disappear; optional ops SQL, **not executed automatically**: `DELETE FROM sys_config WHERE config_key IN ('onboarding.status','onboarding.completed-at');`). `reset-data` stage 3 still calls `TokenStore.invalidateAll()`; the front end resets both local markers on reset (Electron `onboarding.reset()`).

### 4.2 Permission model

Tables `sys_user` / `sys_role` / `sys_role_menu` / `sys_menu`; `/api/menu/user-menus` returns the menus visible to the current role; `/api/role/assign-menus` assigns menu permissions.

### 4.3 System config

`sys_config` key-value pairs via `GET/PUT /api/config/{key}`; `ConfigService` is used as a config fallback by other domains (e.g. the `sys_config` fallback source for provider API keys).

### 4.4 Appearance and avatars (`AvatarStore` / `BackgroundStore`)

- Background media: images ≤ 10MB (png/jpg/jpeg/gif/webp/bmp), videos ≤ 500MB (mp4/webm), returns a relative URL; delete by URL restricted to the prefix;
- Avatars: ≤ 5MB (same image extensions), returns a relative URL;
- `GET /api/appearance/file/{name}` and `GET /api/avatar/file/{name}` are **login-free** streaming reads (for CSS / `img` / `video`).

### 4.5 Logs (`LogService`)

- Reads the active `app.log` and rolled `app.YYYY-MM-dd.N.log` under `LOG_PATH` (default `./logs`);
- Date list (newest first), search by level / keyword, `tail` last N lines (virtual scroll), `download` concatenating all archives of a date plus the active file.

### 4.6 Scheduled tasks (`ScheduleTaskScheduler`)

- Table `schedule_task` holds cron, target agent / instruction, reused conversation, run counts, next run time, etc.;
- `@Scheduled(fixedRate = 30000)` scans due tasks and executes them one by one;
- uses an **explicit `TransactionTemplate`** (not `@Transactional`: same-class self-invocation from `scanAndExecute` bypasses the Spring AOP proxy and the annotation fails silently): **create conversation + update stats + advance next run (or disable) in one transaction**, so any failure rolls back and prevents "conversation created, task not advanced → fired again next round"; **LLM calls stay outside the transaction** (non-rollbackable and slow);
- `POST /api/schedule-task/run/{id}` runs once immediately: creates a new conversation and runs the instruction asynchronously, without changing task status / next run time, only bumping stats.

### 4.7 MCP Client (to external MCP servers)

- `McpClientManager` (`ApplicationRunner`, `@Order(LOWEST_PRECEDENCE)` after `ToolInitializer`): connects `enabled=1` servers at startup and registers their tools; **connection failures never block startup** and are recorded for the UI; request timeout 60s; supports stdio and Streamable HTTP;
- external tools are wrapped by `McpToolAdapter` (implements local `Tool`) and registered in `ToolRegistry` with a **mandatory name prefix** (`tool_prefix` or lowercase server name + `_`, e.g. `github_create_issue`) to avoid clashing with built-ins;
- permission metadata is **dynamically registered** via `ToolPermissionRegistry.register(...)` (same-name override, platform level from config);
- `McpServerService`: CRUD + `connect / disconnect / refresh`; null `headers` keep the original value; list VOs expose only `hasHeaders`, while internal partial updates read the entity via `findConfigById` (contains secrets — never echo or log).

### 4.8 MCP Server (exposing built-in tools)

- `CodeCraftMcpServer` implements `ServletContextInitializer`: registers `HttpServletStreamableServerTransportProvider` into embedded Tomcat during context init, **reusing the existing port** (endpoint `/mcp`, disabled by default);
- `registration.setAsyncSupported(true)` is mandatory — Streamable HTTP depends on async SSE streams, otherwise `tools/list` fails with "A filter or servlet of the current chain does not support asynchronous operations";
- tool whitelist `exposed-tools`: empty = default read-only set, `"*"` = everything (dangerous); `McpAuthFilter` checks `X-API-Key`; without `auth-token` only loopback requests are accepted (with a warning);
- `SERVER_VERSION = "5.2.5"` must be kept in sync manually at release time (see `docs/RELEASE_CHECKLIST.md`).

### 4.9 Data backup and reset (`DataTransferService` / `SystemController`)

- 7 exportable categories (**8 since 2026-12-17**: `acp` = `acp_session_record`, direction A session records; phase 2 will add `acp_agent_config`), **order = export order = import order** (parents first): `llmProvider` (llm_provider), `agent` (agent_config), `skill` (skill), `chat` (conversation + conversation_message + conversation_compaction), `lesson` (lesson + lesson_rule), `mcp` (mcp_server), `dbConnection` (db_connection), `acp` (acp_session_record);
- import: per category, row-level upsert (same id overwrites, new id appends, nothing cleared), then reset auto-increment sequences; **the LLM provider cache is refreshed afterwards**;
- `/api/system/export-data` (files may contain secrets), `/import-data`, `/data-stats` (row counts for the 8 categories), `/version` (version and runtime, readable by any logged-in user);
- `/api/system/reset-data`: clears all business data and restores factory defaults, plus deletes snapshots, logs, P2P received files and attachment temp dirs — **dangerous, admin only**. Since 2026-12-17 the cleared set includes `acp_session_record`; clearing `sys_config` resets `acp.server.*` to defaults (**direction A switch turns off**).

### 4.10 ACP two-way integration (**phase 1: direction A implemented; direction B designed only, not implemented**)

**Direction A = CodeCraft acts as an ACP agent, driven by an external editor (any ACP-compatible client).**

- **Shape**: the external client launches a **bridge process** with `java -jar <codecraft.jar> --acp-stdio [--port=8084]` (`AcpBridgeMain`; the very first lines of `AgentDeepseekApplication.main` detect `--acp-stdio` and `System.exit` — **no container, no Tomcat, no H2 file lock**). The bridge only translates protocol; all business goes through loopback HTTP/SSE to `POST /api/acp/bridge/**`.
- **Protocol layer**: `acp/protocol` (line framing, one JSON-RPC 2.0 message per line; method names / error codes / version constants live in `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion` — **no literals in business code**).
- **Sessions and quota**: `AcpServerSessionRegistry` uses `Semaphore(N)` (`codecraft.acp.max-active-sessions`, default **3**, delivered via `POST /api/acp/bridge/handshake`); over the limit ⇒ `-32002` “当前 ACP 会话数已达上限（3）”, existing sessions unaffected; per-session `IDLE/RUNNING/CLOSED` state machine, `session/prompt` while busy ⇒ `-32001`.
- **Ownership**: internal conversations use `conversation.agent_type='acp_session'` (excluded from the history query, never shown in the sidebar); owner = `admin` (`UserMapper.selectByUsername("admin")`); `AcpBridgeController` pre-checks the quota before creating the conversation and **rolls back the freshly created conversation row** when writing the record fails (`ConversationService.deleteConversation` facade).
- **Tool whitelist**: `AcpServerConfigService` maintains one built-in `agent_config` row (name `ACP 会话（内置）`, `is_builtin=1`); its `tool_names` is the whitelist. The `agent` domain excludes it **by id** (`sys_config['acp.server.agent-config-id']`) in `listByUser` / `listAllEnabled` / `AgentInvokeServiceImpl#resolveAgent` — it must never appear in the five pickers (agent list, default candidates, scheduled tasks, skill scope, delegation target).
- **Permissions (zero-change reuse)**: reuses the existing `PendingQuestion` mechanism — `chat/service/PendingQuestionService` is the **single implementation** behind both `/api/deepseek/answer` and `POST /api/acp/bridge/permission/{uuid}/answer`. `session/request_permission` offers **only `allow_once` / `reject_once`**; the bridge endpoint's allow-list accepts only `approve` / `reject` and rejects `approve_all` with 400 (a session-wide grant would remove the “out-of-boundary must confirm” rule). Permission modes are `manual` (default) / `readonly` only (no `auto`), mapped by `AcpPermissionLevels.toChatPermissionLevel` (`readonly → "read"`; unknown values throw); `executionMode` is fixed to `manual`.
- **Startup maintenance**: `AcpStartupMaintenance` (`ApplicationRunner`, `LOWEST_PRECEDENCE`) flips leftover `RUNNING` records to `FAILED` (“应用已重启，会话未正常结束”) and trims by `acp.session.retention-max` (200) / `retention-days` (30).
- **Switch (single gate)**: `sys_config.acp.server.enabled` (default `false`, the “对外提供” switch on the ACP management page, effective immediately) — when off the handshake issues no token and returns a readable reason, and every bridge endpoint except the handshake returns 403 (previously issued tokens stop working too); the three bridge beans are always registered and no longer depend on a config switch.
- **Direction B** (CodeCraft as an ACP client calling external ACP agents): **implemented (phase 2, 2026-12-17)**.
  - config table `acp_agent_config` (command / args / env (secrets never echoed) / work dir / permission level MANUAL·AUTO / connect & task timeouts / enabled / auto-connect / `last_child_pid`);
  - connections: `AcpClientManager` (six states `AcpConnectionState`: DISABLED / IDLE / CONNECTING / CONNECTED / FAILED / DISCONNECTING — one state machine) + 6 failure kinds `AcpFailureKind` (`AcpClientHandshake.classify` is the single producer); children via `ProcessBuilder(List)` never through a shell; **dedicated bounded pools** `AcpClientExecutors` (`acp-client-io` fixed / `acp-client-writer` 1 + queue 256 / `acp-client-timer` 1, created **lazily**); the reader loop **never blocks waiting for approval**; orphan processes handled in three layers (PID persisted + `AcpProcessGuard.sweep()` on startup + cleanup on shutdown);
  - reverse requests: `AcpPermissionGate` (single decision table — reading inside the work dir (non-protected) is auto-approved for both levels with an audit line; outside / protected read, writes, terminals and permission requests need manual confirmation; **file writes and terminals never offer "always allow in this task"**; that option is permission-only, scoped to the callId and cleared at task end); `AcpFsHandler` (2 MB write cap), `AcpTerminalHandler` (never through a shell, confirm every time, reclaimed with the task); approvals go through the `SubAgentApprovalService` facade (reuses `PendingQuestionStore` + `ask_user` SSE, **non-blocking**);
  - delegation: `AgentInvokeServiceImpl#resolveAgent` misses internal agents → `ops.AcpAgentConfigService.findDelegatable` → row in `agent_invoke_log` (`target_kind='ACP_AGENT'` + `target_acp_config_id`, `target_agent_config_id` NULL ⇒ **no "delegation grants permission" exemption**) → `ops.AcpAgentInvokeService`; terminal state written back via `AgentInvokeService.completeExternalInvoke`;
  - progress: `SubAgentProgressService` in the `agent` domain (**the single emitter** of `delegate_progress`; the existing internal heartbeat also goes through it); external tasks add optional `phase` / `textDelta`, event name and old fields unchanged (**no** `SubAgentStreamHub`).

## 5. Tables

| Table | Notes |
|---|---|
| `sys_user` | users (MD5 32-char password, role, status, avatar …) |
| `sys_role` / `sys_menu` / `sys_role_menu` | roles, menus, role-menu mapping |
| `sys_config` | key-value config |
| `schedule_task` | scheduled tasks (cron, target, stats, next run time) |
| `mcp_server` | external MCP server config (type / url / command / headers / tool_prefix / permission level / enabled / auto-register) |
| `acp_session_record` | ACP session records (direction A): `session_key` (unique) / client name & version / `work_dir` / `message_count` / `tool_call_count` / `result_status` (RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED) / `result_reason` / `conversation_id` / `started_at` / `ended_at`; **counts and reasons only — no prompts, no raw tool output**; `conversation_id` intentionally has no FK (records must survive conversation cleanup) |
| `acp_agent_config` (phase 2) | external ACP agent config (direction B): `name` (unique) / `command` / `args` / `env` (JSON; **secrets never echoed**) / `work_dir` / `permission_level` (MANUAL / AUTO) / `connect_timeout_sec` / `task_timeout_sec` / `enabled` / `auto_connect` / `last_status` / `last_child_pid`; `agent_invoke_log` also gains `target_kind` and `target_acp_config_id` (external delegations reuse the same invocation record table) |

## 6. Configuration

| Key | Notes |
|---|---|
| `codecraft.mcp.server.enabled` | Expose the MCP Server (default `false`) |
| `codecraft.mcp.server.path` | Endpoint path (default `/mcp`) |
| `codecraft.mcp.server.auth-token` | When set, requires `X-API-Key`; empty = loopback only |
| `codecraft.mcp.server.exposed-tools` | Tool whitelist (empty = default read-only set, `"*"` = all) |
| `codecraft.acp.max-active-sessions` | Direction A concurrent session cap (default **3**; delivered to the bridge via handshake) |
| `codecraft.acp.permission-timeout-sec` | How long to wait for the external client's permission answer (default 120) |
| `codecraft.acp.heartbeat-timeout-sec` | Bridge ↔ backend SSE disconnect detection (default 30) |
| (direction B, **used in phase 2**) `codecraft.acp.max-connections` / `client-io-threads` (default 8) / `client-write-queue` (default 256) / `reverse-request-timeout-sec` (default 120, reverse-request approval timeout) | direction B connection & thread-pool parameters |

`sys_config` runtime keys (editable in the UI, effective immediately): `acp.server.enabled` (default false — the “对外提供” switch on the ACP management page, the single gate for direction A), `acp.server.tool-whitelist-mode` (`READONLY_SET` / `SPECIFIED` / `ALL`), `acp.server.tool-whitelist` (JSON array), `acp.server.allowed-dirs` (JSON array), `acp.server.permission-mode` (`manual` / `readonly`), `acp.server.agent-config-id` (built-in ACP agent id), `acp.session.retention-max` (200), `acp.session.retention-days` (30).

## 7. Dependencies and collaboration

- Allowed dependencies (`ops` row): `chat` (scheduled tasks call `DeepSeekService`), `conversation`, `agent`, `llm`, `cost`, `tool`, `workspace`, `datasource`, `knowledge`, `p2p`, `platform` (widest surface; p2p currently unreferenced).
- Consumers: `chat` / `agent` / `llm` / `conversation` / `tool` / `workspace` / `asset` / `datasource` / `knowledge` / `p2p`, etc. (`ConfigService`, `McpServerService` and other facades).

## 8. Tests

| Test | Focus |
|---|---|
| `ops/mapper/OpsMapperXmlTest` | 7 mapper XMLs vs interfaces |
| `ops/controller/AppearanceControllerTest` | background upload / delete / read |
| `ops/service/LogServiceSearchTest` | log dates / search / tail |
| `ops/support/BackgroundStoreTest` | background storage boundaries |

## 9. Change notes

- **Same-class self-invocation cannot use `@Transactional`** (`ScheduleTaskScheduler` uses `TransactionTemplate`); LLM calls always stay outside transactions;
- tokens and random codes live in the local Caffeine cache (not real Redis); TTLs 7200s / 60s — change them only in `TokenStore`;
- keep `setAsyncSupported(true)` on the MCP server side; without `auth-token`, loopback only;
- MCP `headers` must never appear in VOs or logs; null keeps the existing value on update;
- external MCP tool names must be prefixed (avoid built-in clashes); permission metadata uses dynamic registration and is unregistered on disconnect;
- `reset-data` is dangerous: add new business tables to its cleanup and keep the admin check;
- synchronise `CodeCraftMcpServer.SERVER_VERSION` manually at release time.
