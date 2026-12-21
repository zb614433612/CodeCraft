> 🌐 中文版：[🇨🇳 ARCHITECTURE](./ARCHITECTURE.md)

# CodeCraft Architecture Panorama

> Version: v5.2.8 ｜ Updated: 2026-12-21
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
  - `src/utils/pet-avatars/` is the single source of truth for the avatar manifest (`types.ts` contract + `index.ts` aggregation + one `sources/*.ts` per avatar + `media/<id>/{idle,walk,drag,tap01..tap10}.webm`); `AVATAR_IDS` / `getAvatar()` / `nextAvatarId()` / `getTapPool()` / `resolveState()` / `preloadAssets()` live here;
    **S-9 real animation (video form)**: **13 segments per avatar** (`idle` 1 + `walk` 1 + `drag` 1 + `tap01..tap10`) → **65 VP9-alpha webm segments** across 5 sets (24 fps; 4 sets 480×480 / 大肥鱼 360×360; **≤13 MB total**, **no poster**); the `tap[]` pool has 10 segments (≥2 candidates per body part, distinct main segments; shuffle-bag without back-to-back repeats); `st2` is a compatibility alias of `tap[0]`; **view-state names `st1/st3` are kept** (data-layer keys are `idle/drag`; the mapping lives only in `resolveState()`); preload: pet window = 13 segments of the current avatar, `/pet` = idle + tap01 (**double buffering**: the new `src` is swapped in only after `readyState≥2`);
  - `components/pet/`: `PetAvatar` (form dispatch) / **`PetAvatarMedia` (video lifecycle: one persistent `<video>` never rebuilt / hidden·fullscreen → `pause()+currentTime=0` → `videos:0` / missing segment keeps the previous frame + warn / `reduced-motion` does not play, shows the first frame)** / `PetAvatarCard` / `PetStatusBar` / `PetMenu` / `PetWindowApp`;
  - `composables/usePetWindow.ts` (state machine / gestures / hit-rect reporting) and `usePetMenu.ts` (overlay context menu) **never import each other**; `PetWindowApp` injects getters and late-binds the menu via `bindMenu()`; `usePetPage.ts` drives the `/pet` page; **since S-9 the idle engine no longer schedules micro-moves** (`usePetBehavior` only schedules walks every 60–120 s; blinking / arm swing / foot tap come from the frames inside the `idle` segment);
  - `utils/pet.ts` wraps **IPC, not HTTP**;
  - Styles: `assets/pet-avatar.css` keeps only interaction feedback (`av-turn`/`av-settle` + the 7 `av-tap-*` classes; **E-01′/E-20~23 were deleted in S-9**) + **§59** of `assets/app.css` (`.cc-pet-*`, `/pet` page only);
  - Static guard: `npm run check:pet` (`scripts/check-pet-assets.cjs`, **14 checks**; since S-9 the ⑨ block was rewritten as ⑨-a′~⑨-f: 65 segments / parsable webm / three-tier size / per-set credit / no poster / 25 hit rects; ⑬ now fails if the retired keyframes are still present).
  - Avatar asset license (**per set**): **大肥鱼** = `PC2005-cloud/dsh-pet` · **CC BY-NC-SA 4.0** (non-commercial); **GPT / Claude / 豆包 / Gemini** = `linyucion/dsh-pet-ai-sisters` · **MIT** (+ full LICENSE text + Co-Creator section). All 5 are **unofficial** fan art, unrelated to any AI brand. Full attribution and redistribution terms live in `THIRD-PARTY-ASSETS_EN.md` (Chinese: `THIRD-PARTY-ASSETS.md`); the `/pet` footer has **3 lines** (unofficial notice / 大肥鱼 CC line / 4-set MIT line) rendered from the manifest `credit` fields.

## 7. Desktop shell (electron/)

- `main.js`: single-instance lock → splash → `findJava()` (bundled JRE > `JAVA_HOME` > PATH) → `java -version` preflight → `spawn java -jar` → poll 8084 (up to 300 s, extended while output flows) → create window loading `http://127.0.0.1:8084`;
- Backend port from `getBackendPort()` (`SERVER_PORT` > `application.yml` `server.port` > 8084);
- `pty-manager.js`: PTY backend for the xterm terminal (node-pty);
- `browser-bridge.js`: exposes `webContents.debugger` (CDP) to the backend and writes the port/token to `runtime/browser-bridge.json`;
- `update-manager.js` + `update-utils.js`: GitHub Releases update check, download, backup and install;
- Packaging: electron-builder (NSIS / DMG / AppImage / deb); `build.npmRebuild=false` must be preserved.
- **Desktop pet** (`pet-manager.js`; the state truth lives **only** in the main process):
  - one extra `BrowserWindow` (`frame:false / transparent:true / hasShadow:false / skipTaskbar:true / focusable:false / show:false`; only ever `showInactive()`, **never `focus()`**); size `w = max(scale,228)` (= wrapping bubble max width 220 + 8), `h = scale + 100` (top 100 px reserved for the bubble, up to four wrapped lines; positions saved under the old 148/56 geometry are migrated once when `pet-settings.json version<2` is read);
  - click-through via `setIgnoreMouseEvents(true,{forward:true})` with **hit testing in the main process** (the renderer only reports hit rects; the main process polls the cursor every 100 ms, and `ignore` stays false while dragging); dragging uses main-process 16 ms cursor polling + `setPosition` (not `-webkit-app-region`);
  - the context menu is an **overlay**: while open the same window temporarily covers the whole workArea (`ignore=false`); on close the bounds and click-through are restored in the same tick. **The 5 s timer is a lease, not a fixed timeout**: while the menu is visible the renderer sends `pet:menuAlive` every 2 s; only 5 s without a renewal counts as "renderer hung" and force-closes it (BUG-05);
  - fullscreen yielding: `pet-fullscreen-probe.ps1` (an **ASCII-only, BOM-less** long-running PowerShell worker sampling every 500 ms) on **Windows only**; macOS / Linux never start the probe → `fullscreenDetect.supported=false` (queryable through the state API, no silent failure);
    Probe rule: a foreground window whose class is a **shell class** (`Progman` / `WorkerW` / `Shell_TrayWnd` / `Shell_SecondaryTrayWnd` / `Windows.UI.Core.CoreWindow`, …) is **never fullscreen** (the desktop and taskbar are full-screen by nature; otherwise clicking the desktop would hide the pet — BUG-03); `showCmd == SW_SHOWMAXIMIZED` is excluded next; only the remaining windows are checked against the full `Screen.Bounds`.
    **Sampling continues while hidden** (`needsProbe()` includes `hiddenByFullscreen`) — otherwise "fullscreen exited" is never observed — plus a `FS_POLL_FALLBACK_MS` (500 ms) watchdog that restarts a missing probe (min gap 2 s) → auto-restore within 3 s after exiting fullscreen (BUG-04);
  - persistence: `userData/pet-settings.json` (**11 fields since v2**: the 8 v1 fields unchanged + `petLlmEnabled` / `petProactiveEnabled` / `watchDefaultDurationMin`; plus a **hidden field** `watchGraceMs` editable only via JSON or env var, **not in the UI allowlist**; atomic write; a failed write returns `{ok:false}` while the in-memory value still applies);
  - IPC: **44** members on `pet:*` (all 21 v1 members kept + **23** new in v2 = 19 `invoke` + 4 `on*` events); new `invoke` handlers never throw and are idempotent, every `on*` returns an unsubscriber;
  - **lifecycle hard constraint**: `mainWindow.on('closed')` synchronously calls `destroyPetWindow()` (otherwise the window count never drops to 0 → `window-all-closed` never fires and the app cannot exit); `before-quit` calls `dispose()` as a second safety net (clear timers, kill the probe); budget **≤3 s**; `handleActivate`'s window filter excludes `__ccPet`;
  - **packaging allowlist**: `electron/package.json` `build.files` must contain **5** entries: `pet-manager.js` / `pet-fullscreen-probe.ps1` / **`pet-api.js` / `pet-watch.js` / `pet-talk.js`** (miss one and it works in dev but breaks in the packaged app; guarded by `check:pet` ⑪).

### 7.1 Desktop pet v2 (REQ-20261219-001): animate · five body parts · talk · approval watch

Three more main-process modules: `pet-api.js` (**the only HTTP exit**, built-in `fetch`; the token is pushed by the renderer and kept in memory only; `answer(uuid)` **takes no `action` parameter** and hard-codes `approve`), `pet-watch.js` (**watch engine, single source of truth**), `pet-talk.js` (conversation context / global in-flight lock / cooldown / proactive throttling). Resident main-process timers **≤2** (cursor 100 ms only when visible + watch 2 s only while watching and visible); resident renderer timers **1** (1 s behaviour heartbeat, stopped when hidden).

| Capability | Implementation notes |
|---|---|
| **Idle is real frame animation (S-9)** | **13 webm segments per avatar** (`idle`/`walk`/`drag` + `tap01..tap10`, 65 segments ≤13 MB); blinking / arm swing / foot tap all live inside the `idle` frames (PA2-30/32); **CSS keyframes are gone** (E-01′/E-20~23 deleted; only E-24/25 kept); the 1 s heartbeat only schedules walks |
| **Walking** | main process moves the window with a 16 ms transient timer (`setPosition`) — the window is 160 px wide while a trip is 80–320 px, so a CSS translate would be clipped; 60 px/s, bounces off edges without teleporting, **returns to the origin without writing `position`; only an interruption persists it**; walking has a single exit `finishWalk()` |
| **Five body parts** | hit testing happens in the **renderer** (priority hand > foot > face > head > body, falling back to body); the denominator is the first frame of the **`idle` segment's `bboxBase`** (measured in S-9); the main-process `hitRects` is untouched |
| **LLM talk** | `POST /api/pet/chat` (chat domain) → `llm` facade `LlmQuickAskService` (one-shot, tool-free, **8000 ms hard cap**, PM ruling); every failure degrades to a preset line (visually identical); accounting uses `conversationId=null` + `turnId='pet:chat'|'pet:proactive'` |
| **Input box (entry A)** | `setBounds(320×h)` keeps the **window height unchanged** (it reuses the top `bubbleReserve` strip) and keeps the **pet screen-centre fixed**; `hitRects` is snapshotted on open and rolled back on close (never relying on the renderer to re-report); a 3 s watchdog uses the same single exit `finishInput()`; within ≤100 ms after close `focusable:false` and hit-testing are both restored |
| **Approval watch** | the engine runs in the main process; `pollTimer !== null ⟺ active && visible && !paused` (they move in lockstep, not a “skip logic” pause); grace window `watchGraceMs` (default 3000 ms, injectable in three tiers — env / hidden JSON field / default — **never surfaced in the UI**); audit stays local in `userData/pet-watch-audit.json` (`watches≤5` / `records≤50`, `result ∈ approved|failed|rejected_by_user`) |

**Six hard boundaries of watching (H1–H6, all greppable)**

- `H1 watch window only` — valid only inside the watch window: scope + expiry + one-click exit + invalidation; hiding ends it, nothing is persisted, restart starts from W0
- `H2 every auto-approval is audited` — each auto-approval is written to `userData/pet-watch-audit.json` and is visible later on the `/pet` page
- `H3 every auto-approval is visible in a bubble` — **bubble first, submit later**: the card and countdown appear when the approval shows up; submission happens only when the window expires
- `H4 only in-scope approvals are answered` — `conversationId ∈ scope` and `askType === 'permission'` (`acp_*` / `clarification` are never answered); `scope` must also be a subset of the server-side `/api/pet/watch-scopes` ownership allowlist
- `H5 manual intervention stays possible while watching` — “reject this one” inside the grace window; pause/stop at any time; answering on the conversation page makes the engine give up on the next poll
- `H6 timeouts count as not approved` — the watch engine has no “approve when the timer fires” path (after the 5-minute timeout the uuid leaves the list, so nothing is submitted)

> Two **ownership** gates (BLK-1): `GET /api/pet/approvals/pending` filters each item through `getOwnedConversation` (a uuid is visible to its owner only) + `pet:watchStart.scope` is intersected with the server-side `watch-scopes` (otherwise `SCOPE_INVALID`).

### 7.2 Pet S-9 real animation (image → video; REQ-20261219-001 round 9)

The asset form moved from `image` (single-frame webp + CSS transforms) to **`video` (VP9-alpha webm frame animation)** — this is **the 5th registered change to the v1 frozen contract** (the first 4 were registered in v1/v2):

| Item | S-9 scope |
|---|---|
| Form | `PetAvatarForm = video｜frames｜image` (**video primary / frames backup (not enabled this round) / image fallback**; the 5 sets may differ) |
| Segments & naming | `media/<id>/<state>.webm`, `state ∈ {idle, walk, drag, tap01..tap10}` (**13 per set → 65**), regex `^(idle\|walk\|drag\|tap\d{2})\.webm$` |
| Size | **≤200 KB/segment · ≤2.6 MB/set · ≤13 MB total** (measured 3.57 MiB, max 137.4 KiB); PM-preapproved R12 tier **≤300 KB / 3.9 MB / 19.5 MB** (>300 KB back to PM); **no poster** (the `<video>` first frame is used) |
| Canvas | 4 sets **480×480** / 大肥鱼 **360×360** (**no upscaling**); 24 fps; VP9 + alpha |
| Video lifecycle | one persistent `<video>`, **never rebuilt**; segment/avatar switches are **double-buffered** (`readyState≥2`); **hidden / fullscreen / leaving `/pet` → `pause()+currentTime=0` → `videos:0`**; missing or failed segment → **keep the previous frame + warn** (PM ruling, no poster); `prefers-reduced-motion` does not play and shows the first frame |
| Hit denominator | **the first frame of the `idle` segment's `bboxBase`** (measured: 大肥鱼 124.9×156.4 / gpt 129.0×158.7 / claude 116.3×159.7 / doubao 94.7×158.3 / gemini 113.3×156.7); the 25 normalised rects are unchanged |
| Performance | visible idle on **1 video: CPU ≤2.0% / GPU ≤15%**; **`/pet` 5 cards playing together ≤8.0%** (if exceeded → D-C still frame + hover); hidden **`videos:0`** |
| License (**per set**) | 大肥鱼 = dsh-pet · **CC BY-NC-SA 4.0**; GPT/Claude/豆包/Gemini = `linyucion/dsh-pet-ai-sisters` · **MIT** (+ full LICENSE text + Co-Creator section); the old CrossPet attribution is removed (historical thanks only) |
| Guard | `check:pet` ⑨ → **⑨-a′~⑨-f**; ⑬ re-scoped (old keyframes present ⇒ FAIL, E-24/25 kept); **⑩⑪⑫⑭ kept, total stays 14** |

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
