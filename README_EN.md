> 🌐 中文版：[🇨🇳 README](./README.md)

<div align="center">
  <h1>CodeCraft 🛠️</h1>
  <p><strong>A multi-LLM desktop AI coding agent</strong></p>
  <p>Drive it with natural language: it reads and writes files, searches code, runs commands, manages Git, and splits complex tasks into parallel sub-agents</p>

  <p>
    <img src="https://img.shields.io/badge/version-4.7.0-7C5CFC" alt="v4.7.0">
    <img src="https://img.shields.io/badge/Java-17%2B-blue?logo=openjdk" alt="Java 17+">
    <img src="https://img.shields.io/badge/Spring%20Boot-3.4-brightgreen?logo=springboot" alt="Spring Boot 3.4">
    <img src="https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vuedotjs" alt="Vue 3.5">
    <img src="https://img.shields.io/badge/Electron-33-47848F?logo=electron" alt="Electron 33">
    <img src="https://img.shields.io/badge/Multi--LLM-9%20Providers-4B7BF5" alt="Multi-LLM">
    <img src="https://img.shields.io/badge/tools-24-8A2BE2" alt="24 tools">
    <img src="https://img.shields.io/badge/license-MIT-green" alt="MIT License">
    <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-blue" alt="Platform">
  </p>
</div>

---

## 📖 What is it

CodeCraft is a **desktop AI coding agent** for Windows / macOS / Linux. You talk to it in natural language; it reads and writes files, searches the codebase, runs shell commands, manages Git, and decomposes complex work into parallel sub-agents.

Unlike a chat assistant, it has **full tool-calling capability** — 24 built-in tools covering files, commands, networking, databases, Git, desktop automation and browser automation. It behaves like an engineer that can actually get the job done.

**Four core traits**:

- **Multi-LLM** — 9 provider templates (DeepSeek / GPT / OpenAI-compatible / Anthropic / Qwen / Volcengine Ark / Ollama / MiMo / MiniMax), hot-switchable at runtime; each Agent can bind its own provider and model
- **Multi-agent** — role-based agents, automatic task decomposition, up to 20 concurrent sub-agents; agents can delegate to each other (`agent_invoke`)
- **Safe by design** — manual mode asks for approval per action; auto mode still confirms high-risk operations; every file change is snapshotted and can be rolled back per message / file / session
- **Zero config** — the installer bundles JRE, frontend build and the embedded H2 database; upgrades back up automatically and never touch your data

## ✨ Core capabilities

| Capability | What it does |
|---|---|
| **Multi-agent parallelism** | Role-based config (system prompt / toolset / model); decomposed tasks run in isolated sub-agent sessions |
| **Agent-to-agent invocation** | `agent_invoke` lets A delegate to B; trust chain propagation, cycle detection, depth ≤ 3 |
| **9 LLM providers** | One abstraction layer hides API differences; OpenAI / Anthropic act as public-contract templates (Azure, OpenRouter, vLLM, …) |
| **24 built-in tools** | File read/write/search, command execution, HTTP, database, Git, desktop and browser automation, project knowledge base |
| **Snapshot rollback** | Automatic backup before every edit; roll back per message / file / session; 500 MB quota with auto cleanup |
| **Skills & lesson base** | Progressive skill disclosure (lightweight index + on-demand load); pitfalls captured, retrieved and confirmed via feedback |
| **Context compaction** | Three-stage progressive compaction (warn → compress → drop), LLM summarization with a protection band |
| **P2P collaboration** | Netty + TLS peer-to-peer, QR pairing, grant an Agent to a remote partner |
| **MCP both ways** | Act as an MCP client for external servers; act as a server exposing built-in tools |
| **Scheduled tasks** | Cron / one-shot tasks bound to an Agent, each run traceable in its own session |
| **In-app updates** | Auto-check Releases on startup, download with progress, one-click install, database backed up first |

## 🏗️ Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 17 + Spring Boot 3.4 (WebFlux + SSE streaming) |
| Frontend | Vue 3.5 + TypeScript + Vite 8 (`frontend-v3/`, served at `/v3/`) |
| Desktop shell | Electron 33 (bundled JRE) |
| Storage | H2 embedded + Caffeine cache |
| Build | Maven 3.8+ + npm |

## 🚀 Quick start

### For users

Grab an installer from **[GitHub Releases](https://github.com/zb614433612/CodeCraft/releases)**:

- Windows → `CodeCraft-Setup-x.x.x.exe`
- macOS → `CodeCraft-x.x.x.dmg`
- Linux → `CodeCraft-x.x.x.AppImage`

Install and run — **no Java required** (JRE is bundled). On first launch, add an LLM provider on the "Model Config" page.

### Development

```bash
# Requirements: JDK 17+ / Maven 3.8+ / Node.js 20+ (CI pins v22.14.0)
mvn clean package -DskipTests    # build backend + auto-build frontend
mvn spring-boot:run              # start, then open http://localhost:8084
```

### Frontend only (hot reload)

```bash
cd frontend-v3
npm install
npm run dev        # http://localhost:5173, /api proxied to 8084 (override with CC_BACKEND)
```

### Electron shell

```bash
mvn clean package -DskipTests    # build the jar first
cd electron && npm install       # first time only
npm start                        # production: launches the jar and opens the window
npm run dev                      # development: start the backend manually first
```

### Tests

```bash
mvn test -DskipFrontend=true -B  # 70 self-check programs (isolated subprocesses), ~60s
```

## 📚 Documentation

| Doc | Contents |
|---|---|
| [BUILD_AND_RUN_EN.md](./BUILD_AND_RUN_EN.md) | Build, test, three-platform packaging |
| [ARCHITECTURE_EN.md](./docs/ARCHITECTURE_EN.md) | Layered architecture, module boundaries |
| [DEEPSEEK_SERVICE_IMPL_EN.md](./docs/DEEPSEEK_SERVICE_IMPL_EN.md) | Streaming orchestration and tool loop |
| [LLM_PROVIDER_SYSTEM_EN.md](./docs/LLM_PROVIDER_SYSTEM_EN.md) | Provider abstraction and platform capabilities |
| [TOOL_SYSTEM_EN.md](./docs/TOOL_SYSTEM_EN.md) | Tool registration, execution, permissions |
| [P2P_SYSTEM_EN.md](./docs/P2P_SYSTEM_EN.md) | P2P protocol, connection auth, remote agent calls |
| [MCP_SYSTEM.md](./docs/MCP_SYSTEM.md) | Two-way MCP integration |
| [SNAPSHOT_SYSTEM_EN.md](./docs/SNAPSHOT_SYSTEM_EN.md) | Snapshot storage and rollback |
| [FAQ_EN.md](./docs/FAQ_EN.md) | Troubleshooting (the Chinese FAQ is more complete) |
| [CHANGELOG_EN.md](./CHANGELOG_EN.md) | Release history |

## 🏷️ Topics

`ai-coding-assistant` `coding-agent` `ai-agent` `deepseek` `openai` `gpt` `anthropic` `qwen` `volcengine` `ollama` `mimo` `minimax` `multi-llm` `vibe-coding` `developer-tools` `ai-pair-programming` `autonomous-agents` `multi-agent` `task-decomposition` `code-generation` `agentic-ai` `open-source` `git-automation` `self-hosted` `natural-language-programming`

## 📄 License

[MIT](./LICENSE)
