> 🌐 English Version：[🇬🇧 README_EN](./README_EN.md)

<div align="center">
  <h1>CodeCraft 🛠️</h1>
  <p><strong>多 LLM 驱动的桌面端 AI 编程 Agent</strong></p>
  <p>自然语言对话驱动：自动读写文件、搜索代码、执行命令、管理 Git，复杂任务自动拆解并行执行</p>

  <p>
    <img src="https://img.shields.io/badge/version-4.8.1-7C5CFC" alt="v4.8.1">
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

## 📖 这是什么

CodeCraft 是一个**桌面端 AI 编程 Agent**（Windows / macOS / Linux）：用自然语言对话驱动它读写文件、搜索代码、执行命令、管理 Git，复杂任务自动拆解为多个子 Agent 并行执行。

与聊天型 AI 不同，它具备**完整工具调用能力**——24 个内置工具覆盖文件、命令、网络、数据库、Git、桌面自动化、浏览器自动化等场景，像一位能独立干活的工程师。

**四个核心特点**：

- **多 LLM**：9 类 Provider 模板（DeepSeek / GPT / OpenAI 兼容 / Anthropic / 通义千问 / 火山方舟 / Ollama / MiMo / MiniMax），运行时热切换，每个 Agent 可绑定不同 Provider 与模型
- **多 Agent**：角色化 Agent + 任务自动拆解 + 最多 20 个并发；Agent 之间可互相委托（`agent_invoke`）
- **安全可控**：手动模式逐次授权、自动模式高危操作仍需确认；AI 改文件前自动快照，支持按消息 / 文件 / 会话三种粒度回滚
- **开箱即用**：安装包内置 JRE + 前端产物 + H2 数据库，零配置；升级自动备份、不丢数据

## ✨ 核心能力

| 能力 | 一句话说明 |
|---|---|
| **多 Agent 并行** | 角色化配置（系统提示词 / 工具集 / 模型），任务拆解后子 Agent 独立会话并行执行 |
| **Agent 互调** | `agent_invoke` 让 A 委托 B 独立执行；信任链传递、环检测、深度 ≤3 |
| **9 类 LLM Provider** | 统一抽象层屏蔽 API 差异；OpenAI / Anthropic 为公共契约模板，兼容 Azure / OpenRouter / vLLM 等 |
| **24 个内置工具** | 文件读写/搜索、命令执行、网络请求、数据库、Git、桌面与浏览器自动化、项目知识库 |
| **代码快照回滚** | 改文件前自动备份，按消息 / 文件 / 会话三种粒度回滚，500MB 配额自动清理 |
| **技能与经验库** | 技能渐进式披露（目录注入 + 按需加载）；踩坑经验自动沉淀、检索注入、反馈转正 |
| **上下文压缩** | 三级渐进（预警 → 压缩 → 丢弃），LLM 摘要 + 保护带，超长对话不崩 |
| **P2P 远程协作** | Netty + TLS 点对点，二维码配对，可把 Agent 授权给远程伙伴调用 |
| **MCP 双向支持** | 作为 Client 接入外部 MCP Server；作为 Server 对外暴露内置工具 |
| **定时任务** | Cron / 一次性任务绑定 Agent 自动执行，每次执行独立会话追溯 |
| **应用内更新** | 启动自动检查 Releases，带进度下载 + 一键安装，升级前自动备份数据库 |

## 🏗️ 技术栈

| 层级 | 技术 |
|---|---|
| 后端 | Java 17 + Spring Boot 3.4（WebFlux + SSE 流式） |
| 前端 | Vue 3.5 + TypeScript + Vite 8（`frontend-v3/`，服务在 `/v3/`） |
| 桌面壳 | Electron 33（安装包内置 JRE） |
| 存储 | H2 嵌入式 + Caffeine 缓存 |
| 构建 | Maven 3.8+ + npm |

## 🚀 快速开始

### 直接用（普通用户）

到 **[GitHub Releases](https://github.com/zb614433612/CodeCraft/releases)** 下载安装包：

- Windows → `CodeCraft-Setup-x.x.x.exe`
- macOS → `CodeCraft-x.x.x.dmg`
- Linux → `CodeCraft-x.x.x.AppImage`

双击安装，**无需安装 Java**（JRE 已内置）。首次使用到「模型配置」页添加一个 LLM Provider 即可开始。

### 开发模式

```bash
# 环境：JDK 17+ / Maven 3.8+ / Node.js 20+（CI 固定 v22.14.0）
mvn clean package -DskipTests    # 构建后端 + 自动编译前端
mvn spring-boot:run              # 启动，访问 http://localhost:8084
```

### 单独跑前端（热更新）

```bash
cd frontend-v3
npm install
npm run dev        # http://localhost:5173，/api 代理到 8084（可用 CC_BACKEND 覆盖）
```

### 启动 Electron 桌面壳

```bash
mvn clean package -DskipTests    # 先构建 jar
cd electron && npm install       # 仅首次
npm start                        # 生产模式：自动拉起 jar + 打开窗口
npm run dev                      # 开发模式：需先手动启动后端
```

### 测试

```bash
mvn test -DskipFrontend=true -B  # 70 个自检程序（子进程隔离），约 60 秒
```

## 📚 文档

| 文档 | 内容 |
|---|---|
| [BUILD_AND_RUN.md](./BUILD_AND_RUN.md) | 构建、测试、三平台安装包打包 |
| [ARCHITECTURE.md](./docs/ARCHITECTURE.md) | 分层架构、模块边界、关键设计 |
| [CONTEXT_SYSTEM.md](./docs/CONTEXT_SYSTEM.md) | 上下文拼装与三级压缩 |
| [LLM_PROVIDER_SYSTEM.md](./docs/LLM_PROVIDER_SYSTEM.md) | Provider 抽象层与平台增强能力 |
| [TOOL_SYSTEM.md](./docs/TOOL_SYSTEM.md) | 工具注册、执行与权限模型 |
| [P2P_SYSTEM.md](./docs/P2P_SYSTEM.md) | P2P 协议、连接认证与 Agent 远程调用 |
| [MCP_SYSTEM.md](./docs/MCP_SYSTEM.md) | MCP 双向接入 |
| [SNAPSHOT_SYSTEM.md](./docs/SNAPSHOT_SYSTEM.md) | 快照存储与回滚 |
| [FAQ.md](./docs/FAQ.md) | 常见问题排查 |
| [CHANGELOG.md](./CHANGELOG.md) | 版本变更记录 |

## 🏷️ Topics

`ai-coding-assistant` `coding-agent` `ai-agent` `deepseek` `openai` `gpt` `anthropic` `qwen` `volcengine` `ollama` `mimo` `minimax` `multi-llm` `vibe-coding` `developer-tools` `ai-pair-programming` `autonomous-agents` `multi-agent` `task-decomposition` `code-generation` `agentic-ai` `open-source` `git-automation` `self-hosted` `natural-language-programming`

## 📄 License

[MIT](./LICENSE)
