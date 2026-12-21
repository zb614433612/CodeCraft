> 🌐 中文版：[🇨🇳 README](./README.md)

<div align="center">
  <h1>CodeCraft 🛠️</h1>
  <p><strong>Multi-LLM desktop AI coding agent</strong></p>
  <p>Drive it in natural language: read code, edit files, run commands, manage Git, search the web, operate browsers and the desktop</p>

  <p>
    <img src="https://img.shields.io/badge/version-5.2.4-7C5CFC" alt="v5.2.4">
    <img src="https://img.shields.io/badge/Java-17%2B-blue?logo=openjdk" alt="Java 17+">
    <img src="https://img.shields.io/badge/Spring%20Boot-3.4-brightgreen?logo=springboot" alt="Spring Boot 3.4">
    <img src="https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vuedotjs" alt="Vue 3.5">
    <img src="https://img.shields.io/badge/Electron-33-47848F?logo=electron" alt="Electron 33">
    <img src="https://img.shields.io/badge/license-MIT-green" alt="MIT License">
    <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-blue" alt="Platform">
  </p>
</div>

---

## Quick start

1. Download the installer for your platform from [GitHub Releases](https://github.com/zb614433612/CodeCraft/releases) (a JRE is bundled, no Java install needed):
   - Windows: `CodeCraft Setup x.y.z.exe`
   - macOS: `CodeCraft-x.y.z-arm64.dmg` / `CodeCraft-x.y.z-x64.dmg`
   - Linux: `CodeCraft-x.y.z.AppImage` / `.deb`
2. On first launch it starts the local backend (`127.0.0.1:8084`) and walks you through setup;
3. After signing in, open the "Providers" page and add an LLM provider with its API key (stored in local H2, never in config files) — then start chatting.

> There is **no pre-seeded account**: the first launch opens an onboarding guide where you create the local admin account (and configure a model).
> **Reinstalling still shows the guide** (the account/model steps are skipped automatically when already configured); the completion state lives in a local install marker, not on the server.

---

## Core capabilities

### 🤖 Conversational coding agent
- Multi-round tool-calling loop with SSE streaming; DeepSeek thinking modes (`non-thinking` / `thinking_low` / `thinking` / `thinking_max`).
- Automatic context compaction (async pre-compaction), prefix-cache protection, and a unified tool-result budget (truncated raw text is persisted and paged back via `read_tool_result`).
- Permission tiers: auto mode executes directly; manual mode prompts for writes / out-of-project paths / high-risk operations.

### 🧰 26 built-in tools
Files (`file_explorer`, `file_writer`, `word_edit`, `excel_edit`), terminal (`command`), Git (`git`), databases (`execute_sql`), web (`web_search`, `web_fetch`, `http_request`, `check_network`), project (`project_info`), tasks (`task_manager`, `schedule_task`), collaboration (`agent`, `agent_invoke`, `ask_clarification`), extensions (`skill`, `lesson`, `mcp_server_manager`, `agent_config_manager`), desktop & browser (`desktop`, `browser`), history (`query_tool_history`), paged truncation recovery (`read_tool_result`) and attachments (`chat_attachment`).

### 🧠 Multiple LLM providers
Built-in profiles: DeepSeek, Volcengine Ark (ark / doubao), Alibaba Bailian (qwen / dashscope / tongyi), MiniMax, Xiaomi MiMo, GPT, OpenAI-compatible, Anthropic, Ollama, Mistral, plus custom endpoints. Model capability declarations (reasoning / vision), model-list probing and balance queries are included.

### 🕸️ Multi-agent collaboration
- Sub-agents in parallel (`agent` fork) with isolated context, file-change summaries and a progress panel;
- Cross-agent delegation (`agent_invoke`): hand a task to another configured agent instance and resume its session later.

### 🌐 P2P remote collaboration
Two CodeCraft machines call each other's agents over an encrypted channel (self-signed TLS + connection auth): QR-code signalling, connection approval, remote authorization and file transfer.

### 🔌 MCP both ways
- As an MCP client: connect external MCP servers and register their tools for the model;
- As an MCP server: expose CodeCraft tools on `/mcp` for other clients (off by default).

### 🤝 ACP integration (phase 1: CodeCraft as an ACP agent)
- External editors and other ACP-compatible clients launch a lightweight bridge process with `java -jar <codecraft.jar> --acp-stdio` (no container, no extra port); all business goes back to the desktop backend over loopback;
- Page “More → Capability → ACP 管理” (admin only): master switch, three-state tool whitelist, allowed directories, permission mode (manual / readonly), recent session records;
- Permission requests offer **only “allow once” / “reject”** (no session-wide “always allow”); off by default — turn on the “对外提供” switch on the ACP management page (effective immediately, no config file edit);
- The reverse direction (delegating to external ACP agents) is designed only, not implemented yet.

### 🌱 Growth system
Pitfall-lesson library (`lesson`: error-code normalization, ranked retrieval, detour channel, feedback loop), skills (`skill`), project instruction files (`AGENTS.md` / `CLAUDE.md` injection) and the task ledger (`.codecraft/tasks/`).

### 💰 Cost dashboard
Token and cache-hit usage per conversation / per turn, peak/off-peak pricing (DeepSeek's official scheme) and per-provider price configuration; models without a configured price show tokens only, never a guessed amount.

### 🖥️ Desktop and browser automation
- Desktop: screenshot + element detection (UIAutomation / OCR), normalized-coordinate mouse & keyboard actions;
- Browser: DOM-level control through the Electron CDP bridge (snapshot / click / fill / wait, …).

### 🐾 Desktop pet (`/pet`)
- A chibi AI avatar living on your desktop (**5 built-in sets**: 大肥鱼 / GPT / Claude / 豆包 / Gemini — all bundled offline, no external links); frameless transparent floating window, **click-through everywhere except the body**, no focus stealing, hidden from the taskbar;
- Left click to interact, right click for the menu (switch avatar / **Talk to me…** / **Stop watching** / hide / close / open main window), drag to move (position remembered across restarts); three sizes (120/160/200) and opacity 40–100%;
- **New in v2 (animate · five body parts · LLM talk · approval watch)**:
  - **Real frame animation while idle** (S-9 real animation): **13 VP9-alpha webm segments per avatar** (`idle` / `walk` / `drag` + `tap01..tap10` → **65 segments** across 5 sets, ≤13 MB); **blinking / arm swing / foot tap all live inside the `idle` frames** (no more CSS transforms faking it); **every 60–120 s it walks a short trip** (60 px/s, bounces off screen edges without teleporting, **returns exactly to its origin without touching the saved position**; an interaction stops it where it is and saves that position);
  - **Five body parts**: head / face / body / hand / foot each react with their own move and line; **double-click the pet** or use the context menu to type directly on it;
  - **Talk with your own model**: `POST /api/pet/chat` reuses your configured provider (**no new key, no tools**); missing provider / timeout / errors **silently fall back to preset lines** (visually identical, no dialogs); cost goes into the token usage stats (`conversation_id` stays empty, so task-side stats are untouched);
  - **Approval watch**: say “我离开一下，有「session」任务在跑，需要授权请帮我确认一下” (or start it on the `/pet` page) → pending approvals of in-scope sessions get **auto-approved**; **bubble first, submit later** (a 3-second grace window with a “reject this one” button), **every auto-approval is audited** (locally in `userData/pet-watch-audit.json`, visible on `/pet`), **only in-scope approvals are answered** (`askType=permission` only — external ACP approval cards are never answered), **hiding / fullscreen yielding stops it immediately**, and **a 5-minute timeout still counts as not approved** (there is no “approve when the timer fires” path);
  - Safety boundaries: the pending list is **filtered by the logged-in user's ownership** (a uuid is visible to its owner only), the watch scope must be inside the server-side allowlist of running sessions, and answering is issued by the Electron main process with **a single approve** (there is no “approve all”).
- Three entry points: sidebar “More → System config → Pet”, the Settings hub → Pet, and the pet context menu “Choose avatar…”;
- Settings are stored **locally only** (`userData/pet-settings.json`, no backend API, no database tables); **auto-hide while a fullscreen app is active works on Windows only** (macOS / Linux degrade to “never auto-hide”, queryable through the state API);
- Closing the main window exits the app with no leftover processes. In a browser the `/pet` page still opens (read-only notice, no errors).
- Assets & license (**per set**, not one uniform license):
  - **大肥鱼** ← PC2005-cloud/dsh-pet · **CC BY-NC-SA 4.0** (Attribution · **NonCommercial** · ShareAlike — must be replaced before any commercial release)
  - **GPT / Claude / 豆包 / Gemini** ← linyucion/dsh-pet-ai-sisters · **MIT** (full LICENSE text ships with the app, including the AI Co-Creator & Ecosystem Attribution Notice section; commercial use OK while keeping attribution + the full text)
  - See [`THIRD-PARTY-ASSETS_EN.md`](./THIRD-PARTY-ASSETS_EN.md); the `/pet` footer lines are rendered from each avatar's `credit` field.
  > These avatars are original Q-style fan art, unrelated to any AI brand; they are unofficial and for personal use only.

### 📦 More
Code snapshots and rollback, Office document editing (`.docx` / `.xlsx`), PDF/Word/Excel attachment parsing and image understanding, PTY terminal, code editor (CodeMirror 6 + formatter + completion), scheduled tasks, backup import/export, themes & onboarding guide, multi-user and menu permissions.

---

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 17 · Spring Boot 3.4.0 · MyBatis 3.0.3 · H2 (MySQL mode, file DB) · Caffeine · Spring WebFlux (SSE) · Netty (P2P) · MCP Java SDK 2.0.0 |
| Frontend | Vue 3.5 · TypeScript · Vite 8 · Pinia 3 · vue-router · CodeMirror 6 · xterm |
| Desktop | Electron 33 · node-pty · electron-builder (NSIS / DMG / AppImage / deb) · bundled jlink-trimmed JRE |
| Build | Maven (with `frontend-maven-plugin`) · GitHub Actions (three-platform release on `v*` tags) |

---

## Project layout

```
code-craft/
├── src/main/java/com/example/agentdeepseek/   # backend (13 business domains)
├── src/main/resources/                          # config / SQL / prompts / desktop scripts
├── src/test/java/                               # tests and self-checks
├── frontend-v3/                                 # Vue 3 frontend (builds into src/main/resources/v3-static/)
├── electron/                                    # desktop shell and packaging config
├── scripts/                                     # build / version-sync / self-check scripts
├── docs/                                        # architecture and subsystem docs
└── .github/workflows/release.yml                # automated release pipeline
```

See [`BUILD_AND_RUN_EN.md`](./BUILD_AND_RUN_EN.md) for building and running from source.

---

## Documentation

- [`BUILD_AND_RUN_EN.md`](./BUILD_AND_RUN_EN.md) — build, run, test and release
- [`docs/ARCHITECTURE_EN.md`](./docs/ARCHITECTURE_EN.md) — architecture panorama (topology + key flows)
- Module boundaries & dependency matrix — `src/test/java/.../architecture/ModuleDependencyMatrix.java` (in code; guard data source)
- [`docs/FAQ_EN.md`](./docs/FAQ_EN.md) — FAQ and troubleshooting
- [`docs/RELEASE_CHECKLIST_EN.md`](./docs/RELEASE_CHECKLIST_EN.md) — release process
- `docs/domains/<domain>.md` — per-domain detail docs (all 13 domains complete; e.g. [`docs/domains/chat_EN.md`](./docs/domains/chat_EN.md))

---

## Contributing

Issues and PRs are welcome — see [`CONTRIBUTING_EN.md`](./CONTRIBUTING_EN.md) and [`CODE_OF_CONDUCT_EN.md`](./CODE_OF_CONDUCT_EN.md).

## License

[MIT License](./LICENSE)
