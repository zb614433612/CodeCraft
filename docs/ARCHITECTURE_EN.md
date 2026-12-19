> 🌐 中文版：[🇨🇳 ARCHITECTURE](./ARCHITECTURE.md)

# CodeCraft Architecture Panorama

> Version: v5.1.8 ｜ Updated: 2026-12-19
> This is the single entry point for the architecture overview and key flows; the cross-domain dependency matrix's source of truth is code (`ModuleDependencyMatrix` under `src/test/java/.../architecture/`); per-domain documents go to `docs/domains/<domain>.md` (all 13 domains complete).
> Build / run: [BUILD_AND_RUN_EN.md](../BUILD_AND_RUN_EN.md); FAQ: [FAQ_EN.md](./FAQ_EN.md); release: [RELEASE_CHECKLIST_EN.md](./RELEASE_CHECKLIST_EN.md).

---

## 1. In one sentence

CodeCraft is a desktop AI coding agent: an Electron shell hosts a local Spring Boot backend (`127.0.0.1:8084`) and a Vue 3 frontend served at `/v3/`. The backend routes conversations through pluggable LLM providers and drives 26 built-in tools to read and write files, run commands, manage Git, search the web, and operate browsers and the desktop.

## 2. Process topology

```
┌────────────────────── Electron main process (electron/main.js) ────────────────┐
│ single-instance lock · splash · spawn/watch java backend · BrowserWindow(8084) │
│ pty-manager.js (terminal) · browser-bridge.js (CDP) · update-manager.js (update)│
└──────────────┬───────────────────────────────────────────────┬────────────────┘
               │ child process: java -jar codecraft.jar        │ CDP bridge
┌──────────────▼───────────────────────────────────────────────▼────────────────┐
│                    Backend Spring Boot 3.4 (127.0.0.1:8084)                   │
│  static /v3/** → classpath:/v3-static/ (Vue build) · / → 302 /v3/             │
│  API /api/** (TokenAuthenticationFilter) · /mcp (optional) · /swagger-ui.html │
│  engine: chat domain (tool loop / context assembly / compaction)              │
│          + 13 business domains + platform packages                            │
│  storage: H2 file DB ./data/codecraft · Caffeine cache · schema.sql on startup│
└──────────────┬─────────────────────────────────────────────┬──────────────────┘
               │ WebClient (HTTP / SSE)                      │ Netty TLS (TCP 9527)
        ┌──────▼───────────────────┐               ┌─────────▼────────────────┐
        │ LLM providers (10+ kinds)│               │ peer CodeCraft (P2P)      │
        └──────────────────────────┘               └──────────────────────────┘
```

Two more external channels:

- **MCP client**: `ops/mcp/client` connects external MCP servers and wraps their tools as `Tool` beans in the registry;
- **MCP server**: `ops/mcp/server` exposes CodeCraft tools on `/mcp` to other clients (off by default).
- **ACP bridge process**: `java -jar <codecraft.jar> --acp-stdio` starts a lightweight, container-free bridge process (JSON-RPC 2.0 over stdio); all business goes through loopback HTTP/SSE to the desktop backend. `/api/acp/bridge/**` accepts loopback + one-time handshake token only (off by default — see §4.6).

## 3. Code organisation

### 3.1 Layers and domains

- Platform: `common` (enums / exception / response) · `config` · `util` · `filter`
- 13 business domains: `chat` `conversation` `agent` `llm` `cost` `tool` `workspace` `git` `asset` `datasource` `knowledge` `ops` `p2p`
- Bootstrap class: `AgentDeepseekApplication`
- Per-domain skeleton: `controller/` → `service/` (interfaces are the facade) + `service/impl/` → `mapper/` (SQL externalised in `resources/mapper/<domain>/*.xml`); `model/{entity,dto,vo}`; `support/` (domain-internal helpers)
- Cross-domain calls must go through the target domain's `service/` interfaces; guard rules and the matrix live in code (`ModuleDependencyMatrix`, under `src/test/java/.../architecture/`)

### 3.2 The 13 domains

| Domain | Responsibility | Key classes / entry points |
|---|---|---|
| chat | Conversation engine: SSE streaming, tool loop, context assembly, compaction | `DeepSeekController` (`/api/deepseek/**`), `DeepSeekServiceImpl`, `ContextBuilder`, `CompactionService`, `ToolLoopManager` |
| conversation | Conversation & message persistence (paging, turns, raw tool result archive) | `ConversationController`, `ConversationServiceImpl`, `ToolResultRawServiceImpl` |
| agent | Agent configs, sub-agents (fork), cross-agent delegation | `AgentConfigController`, `SubAgentController`, `AgentInvokeController`, `AgentForkManager` |
| llm | Provider profiles & adapters, model lists, balances, pricing & usage parsing | `LLMProviderController`, `ProviderRegistry`, `LLMClientManager`, `llm/support/*Client` |
| cost | Cost & usage dashboard | `TokenUsageController`, `TokenUsageServiceImpl` |
| tool | Tool system: registry, execution pipeline, permissions, post-edit, desktop/browser automation | `ToolRegistry`, `ToolExecutor`, `ToolInitializer`, `tool/impl/*`, `tool/desktop`, `tool/browser`, `tool/permission` |
| workspace | Project workspace: files, search, code index, FIM, formatting, build, snapshots | `ProjectController`, `ProjectFsController`, `SnapshotController`, `CodeFormatService`, `FimService`, `SnapshotServiceImpl` |
| git | Unified Git capabilities (branch / history / remote / stash / tag / workspace / auth) | `GitController`, `Git*ServiceImpl`, `GitCommandExecutor` |
| asset | File assets: local upload, cloud file APIs, vision capabilities | `FileAssetController`, `FileAssetServiceImpl`, `FileVisionService` |
| datasource | External DB connections and `execute_sql` | `DbConnectionController`, `DbConnectionManager`, `SqlExecutor` |
| knowledge | Growth system (lesson / skill) + project context (instruction doc injection / task ledger) | `LessonController`, `SkillController`, `AgentsDocService`, `TaskLedgerService` |
| ops | Users / roles / menus, system config, logs, scheduled tasks, MCP management, **ACP two-way integration (phase 1: direction A only)**, appearance, avatars | `UserController`, `SystemController`, `ScheduleTaskController`, `McpServerController`, `ops/mcp/*`, `AcpConfigController`, `AcpBridgeController`, `ops/acp/*` |
| p2p | Peer-to-peer: connection pool, message router, auth, signalling, file transfer | `P2pController`, `P2pConnectionManager`, `MessageRouter`, `P2pChatService` |

### 3.3 Module boundary guard (R1~R6)

- R1 controllers must not import mappers; R2 no cross-domain import of another domain's mapper / service.impl / support / controller; R3 mappers must not import services; R4 no SQL annotations in mappers; R5 impl classes must live in `impl`; R6 cross-domain dependencies must be registered in the code matrix `ModuleDependencyMatrix` (the platform row depends on no domain).
- `ModuleBoundaryAllowlist` only shrinks; `module.boundary.strict` defaults to `true` (`mvn test` fails on unexempted violations); report at `target/module-boundary-report.txt`.

## 4. Key flows

### 4.1 One conversation turn (SSE)

```
UI ── POST /api/deepseek/chat/stream ──▶ TokenAuthenticationFilter
   → DeepSeekController
   → DeepSeekServiceImpl.streamChat()
       ├─ ContextBuilder: system prompt (resources/prompts)
       │                  + project instructions (AGENTS.md / CLAUDE.md; over budget → outline only)
       │                  + task ledger (.codecraft/tasks)
       │                  + history (compacted first when needed)
       │                  + tool definitions (deepseek.tool-groups; task_progress field injected)
       ├─ LLMClientManager picks an adapter → WebClient → provider (streaming)
       ├─ chunks → persisted (MessagePersister) → SSE to the UI
       ├─ tool_calls → ToolExecutor.execute
       │      → ToolExecutionPipeline (permission → params → path check → snapshot → run → post-edit)
       │      → ToolResultBudget truncation (raw text saved to tool_result_raw)
       │      → feed result back → continue the tool loop (ToolLoopManager + repeat detection)
       └─ token usage → cost domain (cache hit / miss / peak pricing)
   ← over thresholds → CompactionService (async pre-compaction / sync fallback; 0.7 / 0.85 / 0.95)
```

### 4.2 Tool execution pipeline

```
ToolExecutor
  ├─ Permission: @ToolPermission(category / affectsData / isPathSensitive / highRisk / modifiesFiles)
  │      manual: affectsData or out-of-project path → prompt; auto: highRisk still prompts
  ├─ Pre-checks: required params / action whitelist (metadata tables in ToolExecutor)
  ├─ Path safety: PathSecurityChecker (inside / outside project, protected dirs)
  ├─ Snapshot: modifiesFiles=true → SnapshotService (rollback-able; quota 500MB → 300MB)
  ├─ Execute: Tool.execute(arguments)
  ├─ Post-edit: PostEditPipeline (formatting + diagnostics, e.g. file_writer)
  ├─ Result: ToolResultBudget (per-tool budget; keep head, drop tail + read_tool_result)
  └─ Audit: ToolAuditLogger
```

### 4.3 Multi-agent

- `agent` (fork): parallel sub-tasks in isolated child sessions; events flow through `SubAgentStreamHub`; results are aggregated with file-change extraction;
- `agent_invoke`: delegates to another saved agent config (own prompt and tool set) and can resume its session;
- helpers: `SubAgentCompletionJudge` (completion check), `hasRepeatedCalls` (repeat detection).

### 4.4 P2P remote invocation

- `P2pServer` (Netty, default port 9527) ↔ `P2pClient`, managed by `P2pConnectionManager` / `ConnectionPool`;
- security chain: `P2pTlsManager` (self-signed certs) → connection authentication (`P2pConnectionAuthService`, challenge-signature + pending-confirmation queue) → AES message encryption;
- signalling: QR code or connection string `p2p://<address>:9527?peerId=…&fp=…` (`ConnectionStringUtil`);
- inbound remote call → `AgentInvokeHandler` → chat domain facade (requires local authorization).

### 4.5 MCP

- Client: `ops/mcp/client` (`McpClientManager` / `McpToolAdapter`) connects external servers and registers their tools in `ToolRegistry`;
- Server: `ops/mcp/server` (`CodeCraftMcpServer`, endpoint `/mcp`) exposes whitelisted tools, optionally guarded by `X-API-Key`.

### 4.6 ACP (phase 1: direction A; phase 2: direction B — both implemented, 2026-12-17)

- **Shape**: an external ACP client launches a **bridge process** with `java -jar <codecraft.jar> --acp-stdio [--port=8084]` (no Spring context, no Tomcat, no H2 file lock). The bridge only translates protocol; all business goes through loopback HTTP/SSE to the desktop backend (`/api/acp/bridge/**`). The branch sits at the very top of `AgentDeepseekApplication.main` (`--acp-stdio` ⇒ `System.exit(AcpBridgeMain.run(args))`);
- **Protocol layer (shared by both processes, container-free)**: `ops/acp/protocol` (`AcpCodec` / `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion` / `AcpRedactor`) — the single registry for method names, error codes and protocol version (`NoSpringImportTest` guards that the bridge side never imports a container framework);
- **Bridge side**: `ops/acp/server` (`AcpBridgeMain` / `AcpAgentEndpoint` / `AcpServerSessionRegistry` / `AcpServerSession` / `AcpServerEventTranslator` / `AcpServerPermissionBridge` / `AcpBridgeClient`); active-session cap `codecraft.acp.max-active-sessions` (default 3, delivered by the handshake response — the bridge never reads yml);
- **Backend side**: `AcpConfigController` (`/api/acp/server/**` + `/api/acp/tools`, admin only), `AcpBridgeController` (`/api/acp/bridge/**`, bridge process only, loopback + `X-Acp-Bridge-Token`), `AcpServerConfigService` (`sys_config` keys under `acp.*` + a built-in `agent_config` row + `launchCommand`), `AcpSessionRecordService` (`acp_session_record`, RUNNING repair on startup + retention trim via `AcpStartupMaintenance`), `AcpBridgeAuthFilter`, `AcpBridgeTokenStore`;
- **Permissions**: reuses the existing `PendingQuestion` mechanism (`PendingQuestionService` is the single implementation behind both `/api/deepseek/answer` and `POST /api/acp/bridge/permission/{uuid}/answer`). `session/request_permission` offers **only `allow_once` / `reject_once`**; `approve_all` is rejected by the bridge endpoint's allow-list (a session-wide grant would remove the "out-of-boundary must confirm" rule). Permission modes are `manual` (default) / `readonly` only — no `auto`;
- **Tool whitelist** = the `tool_names` of the built-in `agent_config` row (`is_builtin=1`, excluded by `sys_config.acp.server.agent-config-id` in all five pickers: agent list, default-agent candidates, scheduled-task targets, skill scope, `agent_invoke` targets);
- **Switch (single gate)**: `sys_config.acp.server.enabled` (default `false`, the “对外提供” switch on the ACP management page, effective immediately); when off the handshake returns a readable reason (bridge process exits with code 1) and every bridge endpoint except the handshake returns 403;
- **Direction B** (CodeCraft as an ACP client calling external ACP agents, **implemented in phase 2**): `ops/acp/client/**` (`AcpClientManager` six-state machine / `AcpConnection` / `AcpClientHandshake` / `AcpClientSession` / `AcpPermissionGate` / `AcpFsHandler` / `AcpTerminalHandler` / `AcpProcessGuard` / `AcpClientExecutors` dedicated bounded pools) + `AcpAgentConfigService` / `AcpAgentController` (`/api/acp/agents/**`, admin only) + table `acp_agent_config`; child processes never go through a shell, the reader loop **never blocks waiting for approval**, one task per config at a time (FB13); reverse requests: in-work-dir reads are auto-approved for both levels, everything else needs manual confirmation (file writes and terminals have no "always allow"); delegation reuses `agent_invoke` (`agent_invoke_log` gains `target_kind` / `target_acp_config_id`), progress goes only through `delegate_progress` (`SubAgentProgressService` is the single emitter).

## 5. Data and persistence

- Engine: H2 file DB `jdbc:h2:file:./data/codecraft` (MySQL compatibility mode); `schema.sql` runs on every startup (`mode: always`) and holds all DDL;
- Access: MyBatis with all SQL externalised to `src/main/resources/mapper/<domain>/`; no SQL annotations on mapper interfaces;
- Cache: Caffeine (token cache, config caches, …);
- Main tables (by domain): conversations (`conversation`, `conversation_message`, `compaction_record`, `tool_result_raw`), agents (`agent_config`, `sub_agent_log`, `agent_invoke_log`), models (`provider_config`, `llm_token_usage`), growth (`lesson`, `lesson_rule`, `skill`), ops (`sys_config`, `sys_user`, `sys_role`, `sys_menu`, `schedule_task`, `mcp_server_config`, `acp_session_record`), assets (`file_asset`, `file_reference`), P2P (`p2p_*`), datasources (`db_connection`), etc.;
- Runtime dirs: `data/` (DB, certs), `logs/`, `snapshots/`, `runtime/` — relative to the java process cwd (project root in dev, `<userData>/runtime` when packaged).

## 6. Frontend (frontend-v3)

- Stack: Vue 3.5 + TypeScript + Vite 8 + Pinia 3 + vue-router (hash routing) + CodeMirror 6 + xterm;
- Layout: `api/` (one file per domain, all through `utils/http-client.ts`), `components/` (PascalCase), `composables/` (`useXxx` stateful logic), `views/`, `store/`, `utils/`, `router/`, `layouts/AppShell.vue`;
- Streaming: `utils/sse-client.ts`;
- Styles: `frontend-v3/assets/` (`tokens.css`, …) is the source of truth, imported by `main.ts`;
- Build output → `src/main/resources/v3-static/`, served at `/v3/` by `SpaConfig` (`base` must stay `'./'`).
- **Second entry `pet-window.html`** (desktop pet floating window; `vite.config.ts` uses `rollupOptions.input = { main, pet }`): emitted to the same `v3-static/` root and served at `/v3/pet-window.html` (no Java change). Its entry script is `src/pet-window.ts` (a single-file entry parallel to `main.ts`, not a new top-level directory). It does **not** load `tokens.css` / `app.css` — only `assets/pet-avatar.css` + `assets/pet-window.css` (the latter carries its own `--pw-*` local tokens, so it ignores theme/skins).
- **Desktop pet frontend** (`/pet` page and the floating window share one implementation):
  - `src/utils/pet-avatars/` is the single source of truth for the avatar manifest (`types.ts` contract + `index.ts` aggregation + one `sources/*.ts` per avatar + `media/<id>/{st1,st3,tapN}.webp` bitmaps); `AVATAR_IDS` / `getAvatar()` / `nextAvatarId()` / `getTapPool()` / `resolveState()` / `preloadAssets()` live here;
    **480/360 tier + click action pool**: 31 webp files (大肥鱼 7 = st1+st3+tap1..5 / the other 4 sets 6 each, 1.45MB total); states = `st1` idle + `st3` drag + **`tap[]` click pool** (shuffle-bag: reshuffle per round, no back-to-back repeats, reset on avatar switch, rapid clicks draw the next one — E-04a~g/x~z; `st2` is a compatibility alias of `tap[0]` and not a file); preload: pet window = whole current avatar (6/7 images), `/pet` = 5×st1 + 5×tap[0] = 10 images (`decode()` double buffer);
  - `components/pet/`: `PetAvatar` (form dispatch + double-buffered frame swap) / `PetAvatarMedia` (`image`/`video`/`sprite`) / `PetAvatarCard` / `PetStatusBar` / `PetMenu` / `PetWindowApp`;
  - `composables/usePetWindow.ts` (state machine / gestures / hit-rect reporting) and `usePetMenu.ts` (overlay context menu) **never import each other**; `PetWindowApp` injects getters and late-binds the menu via `bindMenu()`; `usePetPage.ts` drives the `/pet` page;
  - `utils/pet.ts` wraps **IPC, not HTTP**: this feature has zero REST endpoints and zero database tables;
  - Styles: `assets/pet-avatar.css` (single source for the animations: `is-st1` breathing + `is-st3` swaying + **7 tap classes `av-tap-*`**, imported by both `main.ts` and `pet-window.ts`) + section §58 of `assets/app.css` (`.cc-pet-*`, `/pet` page only);
  - Static guard: `npm run check:pet` (`scripts/check-pet-assets.cjs`, 12 checks: ASCII-only ps1, 5×3 assets present, size/pixel budgets, no external links, pet window must not load tokens/app, no hex outside `--pw-*`, `build.files` contains the new files, shared constants identical, …).
  - Avatar asset license: all 5 sets are **unofficial** Q-style fan art under **CC BY-NC-SA 4.0** (**not** covered by the repository MIT license — file-level carve-out), unrelated to any AI brand and for personal use only; full attribution, modification notes and redistribution terms live in `THIRD-PARTY-ASSETS_EN.md` (Chinese: `THIRD-PARTY-ASSETS.md`);
    line 1 of the `/pet` footer is the verbatim notice, and each avatar's credit line is rendered from the manifest `credit` field.

## 7. Desktop shell (electron/)

- `main.js`: single-instance lock → splash → `findJava()` (bundled JRE > `JAVA_HOME` > PATH) → `java -version` preflight → `spawn java -jar` → poll 8084 (up to 300 s, extended while output flows) → create window loading `http://127.0.0.1:8084`;
- Backend port from `getBackendPort()` (`SERVER_PORT` > `application.yml` `server.port` > 8084);
- `pty-manager.js`: PTY backend for the xterm terminal (node-pty);
- `browser-bridge.js`: exposes `webContents.debugger` (CDP) to the backend and writes the port/token to `runtime/browser-bridge.json`;
- `update-manager.js` + `update-utils.js`: GitHub Releases update check, download, backup and install;
- Packaging: electron-builder (NSIS / DMG / AppImage / deb); `build.npmRebuild=false` must be preserved.
- **Desktop pet** (`pet-manager.js`; the state truth lives **only** in the main process):
  - one extra `BrowserWindow` (`frame:false / transparent:true / hasShadow:false / skipTaskbar:true / focusable:false / show:false`; only ever `showInactive()`, **never `focus()`**); size `w = max(scale,148)`, `h = scale + 56` (top 56 px reserved for the bubble);
  - click-through via `setIgnoreMouseEvents(true,{forward:true})` with **hit testing in the main process** (the renderer only reports hit rects; the main process polls the cursor every 100 ms, and `ignore` stays false while dragging); dragging uses main-process 16 ms cursor polling + `setPosition` (not `-webkit-app-region`);
  - the context menu is an **overlay**: while open the same window temporarily covers the whole workArea (`ignore=false`); on close the bounds and click-through are restored in the same tick. **The 5 s timer is a lease, not a fixed timeout**: while the menu is visible the renderer sends `pet:menuAlive` every 2 s; only 5 s without a renewal counts as "renderer hung" and force-closes it (BUG-05);
  - fullscreen yielding: `pet-fullscreen-probe.ps1` (an **ASCII-only, BOM-less** long-running PowerShell worker sampling every 500 ms) on **Windows only**; macOS / Linux never start the probe → `fullscreenDetect.supported=false` (queryable through the state API, no silent failure);
    Probe rule: a foreground window whose class is a **shell class** (`Progman` / `WorkerW` / `Shell_TrayWnd` / `Shell_SecondaryTrayWnd` / `Windows.UI.Core.CoreWindow`, …) is **never fullscreen** (the desktop and taskbar are full-screen by nature; otherwise clicking the desktop would hide the pet — BUG-03); `showCmd == SW_SHOWMAXIMIZED` is excluded next; only the remaining windows are checked against the full `Screen.Bounds`.
    **Sampling continues while hidden** (`needsProbe()` includes `hiddenByFullscreen`) — otherwise "fullscreen exited" is never observed — plus a `FS_POLL_FALLBACK_MS` (500 ms) watchdog that restarts a missing probe (min gap 2 s) → auto-restore within 3 s after exiting fullscreen (BUG-04);
  - persistence: `userData/pet-settings.json` (8 fields, atomic write; a failed write returns `{ok:false}` while the in-memory value still applies);
  - IPC: **21** `pet:*` channels (10 invoke + 9 send + 2 events (`pet:state` / `pet:navigate`); see the `pet` namespace in `preload.js`);
  - **lifecycle hard constraint**: `mainWindow.on('closed')` synchronously calls `destroyPetWindow()` (otherwise the window count never drops to 0 → `window-all-closed` never fires and the app cannot exit); `before-quit` calls `dispose()` as a second safety net (clear timers, kill the probe); budget **≤3 s**; `handleActivate`'s window filter excludes `__ccPet`;
  - **packaging allowlist**: `electron/package.json` `build.files` must contain `pet-manager.js` and `pet-fullscreen-probe.ps1` (miss one and it works in dev but breaks in the packaged app).

## 8. Cross-cutting mechanisms

| Mechanism | Location | Notes |
|---|---|---|
| Auth | `filter/TokenAuthenticationFilter` | `/api/**` needs a login token outside the whitelist (Caffeine, 7200 s) |
| Uniform responses / errors | `common/response`, `GlobalExceptionHandler` | `ApiResponse` / `PageResult` |
| Context compaction | chat / `CompactionService` | thresholds 0.7 / 0.85 / 0.95, protect last 2 turns, async pre-compaction |
| Prefix-cache stability | `ContextFingerprint`, tool ordering | tool list only appended at the end; truncation happens once before persistence |
| Tool result budget | `util/ToolResultBudget` | per-tool budgets in `application.yml`; truncation hints point to `read_tool_result` |
| Prompts | `resources/prompts/` + tool-group mapping | `code_agent_prompt.txt`, `judge_prompt.txt`, `prompt_optimize.txt` |
| Cost | cost domain + `llm/support/pricing` | peak/off-peak pricing, holiday table, hit/miss counted separately |
| Growth | `knowledge/service/lesson` | error-code normalisation, ranked retrieval, detour channel, feedback loop |
| Configuration | `application.yml` + DB (`sys_config`, …) | API keys never in config files |

## 9. Quality guards and tests

| Guard | Purpose |
|---|---|
| `architecture/ModuleBoundaryTest` | layering / cross-domain facades / external SQL / dependency matrix (R1~R6, strict by default) |
| `SelfCheckSuiteTest` | discovers all `main()` self-checks and runs them in subprocesses (180 s each) |
| `SchemaIndexTest` | presence of critical indexes |
| `ResourceAssetContractTest` | embedded script / resource contracts |
| `tool/DefaultToolGroupTest` | the default tool group must include key tools |
| per-domain `*MapperXmlTest` | XML mapping vs. interface consistency |

## 10. Documentation map

| Document | Content |
|---|---|
| `docs/ARCHITECTURE_EN.md` (this file) | Architecture panorama and key flows |
| `src/test/java/.../architecture/ModuleDependencyMatrix.java` | Cross-domain dependency matrix (guard data source) |
| [docs/FAQ_EN.md](./FAQ_EN.md) / [docs/FAQ.md](./FAQ.md) | FAQ and troubleshooting |
| [docs/RELEASE_CHECKLIST_EN.md](./RELEASE_CHECKLIST_EN.md) / [docs/RELEASE_CHECKLIST.md](./RELEASE_CHECKLIST.md) | Release process |
| [BUILD_AND_RUN_EN.md](../BUILD_AND_RUN_EN.md) / [BUILD_AND_RUN.md](../BUILD_AND_RUN.md) | Build, run, test, package |
| `docs/domains/<domain>.md` (+ `_EN`) | Per-domain detail docs (all 13 domains complete) |
