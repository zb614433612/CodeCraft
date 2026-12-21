> 🌐 English Version：[🇬🇧 README_EN](./README_EN.md)

<div align="center">
  <h1>CodeCraft 🛠️</h1>
  <p><strong>多 LLM 驱动的桌面端 AI 编程 Agent</strong></p>
  <p>用自然语言对话驱动：读代码、改文件、跑命令、管 Git、联网检索、操作浏览器与桌面</p>

  <p>
    <img src="https://img.shields.io/badge/version-5.2.8-7C5CFC" alt="v5.2.8">
    <img src="https://img.shields.io/badge/Java-17%2B-blue?logo=openjdk" alt="Java 17+">
    <img src="https://img.shields.io/badge/Spring%20Boot-3.4-brightgreen?logo=springboot" alt="Spring Boot 3.4">
    <img src="https://img.shields.io/badge/Vue-3.5-4FC08D?logo=vuedotjs" alt="Vue 3.5">
    <img src="https://img.shields.io/badge/Electron-33-47848F?logo=electron" alt="Electron 33">
    <img src="https://img.shields.io/badge/license-MIT-green" alt="MIT License">
    <img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux-blue" alt="Platform">
  </p>
</div>

---

## 快速开始

1. 到 [GitHub Releases](https://github.com/zb614433612/CodeCraft/releases) 下载当前平台安装包（安装包自带 JRE，无需另装 Java）：
   - Windows：`CodeCraft Setup x.y.z.exe`
   - macOS：`CodeCraft-x.y.z-arm64.dmg` / `CodeCraft-x.y.z-x64.dmg`
   - Linux：`CodeCraft-x.y.z.AppImage` / `.deb`
2. 首次启动会在本机拉起后端（`127.0.0.1:8084`），按引导完成初始化；
3. 登录后到「配置」页面添加一个 LLM Provider 并填 API Key（密钥存本地 H2，不写配置文件），即可开始对话。

> 首次启动**没有任何默认账号**：会先进入引导页，由你设置本机管理员账号与密码（并顺便配置模型）。
> **重装软件后仍会进入引导页**（已配置好的账号/模型两步会自动跳过）；引导完成态存在本机安装标记，不在后端。

---

## 核心能力

### 🤖 对话式编程 Agent
- 多轮工具调用循环 + SSE 流式输出；支持 DeepSeek 思考模式四档（`non-thinking` / `thinking_low` / `thinking` / `thinking_max`）。
- 上下文自动压缩（异步预压缩）、前缀缓存保护、工具结果统一体积预算（截断原文入库，`read_tool_result` 分页续读）。
- 权限分级：自动模式直接执行；手动模式对写操作 / 越界路径 / 高危操作弹窗授权。

### 🧰 26 个内置工具
文件（`file_explorer`、`file_writer`、`word_edit`、`excel_edit`）、终端（`command`）、Git（`git`）、数据库（`execute_sql`）、联网（`web_search`、`web_fetch`、`http_request`、`check_network`）、项目（`project_info`）、任务（`task_manager`、`schedule_task`）、协作（`agent`、`agent_invoke`、`ask_clarification`）、扩展（`skill`、`lesson`、`mcp_server_manager`、`agent_config_manager`）、桌面与浏览器（`desktop`、`browser`）、历史（`query_tool_history`）、截断续读（`read_tool_result`）与附件（`chat_attachment`）。

### 🧠 多 LLM Provider
内置 Provider 模板：DeepSeek、火山方舟（ark / doubao）、阿里百炼（qwen / dashscope / tongyi）、MiniMax、小米 MiMo、GPT、OpenAI 兼容、Anthropic、Ollama、Mistral，以及自定义端点；支持模型能力声明（推理 / 视觉）与「模型列表探测 / 余额查询」。

### 🕸️ 多智能体协作
- 子 Agent 并行（`agent` fork），独立上下文、文件变更汇总与进度面板；
- 跨智能体委托（`agent_invoke`）：把任务交给另一个已配置的智能体实例，可续跑会话。

### 🌐 P2P 远程协作
两台运行 CodeCraft 的电脑通过加密通道（TLS 自签名 + 认证）互相调用对方 Agent：扫码信令交换、连接认证、远端授权与文件传输。

### 🔌 MCP 双向接入
- 作为 MCP 客户端：连接外部 MCP Server，把其工具注册进模型工具表；
- 作为 MCP 服务端：`/mcp` 端点对外暴露 CodeCraft 工具给其它客户端（默认关闭）。

### 🤝 ACP 接入（一期：CodeCraft 作为 ACP Agent）
- 外部编辑器等 ACP 兼容客户端用 `java -jar <codecraft.jar> --acp-stdio` 拉起一个轻量桥进程（不启容器、不占端口），业务经本机回环回桌面端后端；
- 页面「更多 → 能力 → ACP 管理」（管理员）：对外提供开关、工具白名单三态、允许目录、权限档位（手动 / 只读）、最近会话记录；
- 权限请求**只提供「允许一次 / 拒绝」**（没有会话级「始终允许」）；默认关闭，在「ACP 管理」页打开「对外提供」开关即可（即时生效，无需改配置文件）；
- 反向能力（把外部 ACP Agent 当委托目标）仅完成设计，尚未实现。

### 🌱 成长体系
踩坑经验库（`lesson`：错误码归一、检索排序、弯路通道、反馈闭环）、技能（`skill`）、项目说明书（`AGENTS.md` / `CLAUDE.md` 注入）与任务台账（`.codecraft/tasks/`）。

### 💰 成本看板
按会话 / 轮次统计 token 与缓存命中，支持峰谷分时计价（DeepSeek 官网口径）与多 Provider 单价配置；未配置单价的模型只统计不估算金额。

### 🖥️ 桌面与浏览器自动化
- 桌面：截图 + 元素识别（UIAutomation / OCR）、归一化坐标的键鼠操作；
- 浏览器：基于 Electron CDP 的 DOM 级操作（snapshot / click / fill / wait 等）。

### 🐾 桌面宠物（`/pet`）
- 桌面上常驻一只 Q 版 AI 形象（**内置 5 套**：大肥鱼 / GPT / Claude / 豆包 / Gemini，全部离线内置、无外链）；透明无边框悬浮窗、**点本体才可点（其余区域穿透到桌面）**、不抢焦点、不占任务栏；
- 左键点击互动、右键菜单（换形象 / **跟我说话…** / **结束值守** / 隐藏 / 关闭 / 打开主界面）、按住拖动换位置（位置记忆，重启仍在原位）；尺寸三档（120/160/200）与不透明度 40~100%；
- **第二版新增（动起来 · 五部位互动 · 接 LLM 说话 · 授权值守）**：
  - **待机是真帧动画**（S-9 真动画）：每套形象 **13 段 VP9-alpha webm**（`idle` / `walk` / `drag` + `tap01..tap10`，5 套共 **65 段**、≤13 MB）；**眨眼/摆臂/踢脚全在 `idle` 段的帧里**（不再用 CSS 变换冒充）；**每 60~120 秒自己走一小段**（60px/s、撞边折返不瞬移、**走完精确回原位且不改位置记忆**，被点一下才停在原地记住位置）；
  - **五部位互动**：点头 / 脸 / 身体 / 手 / 脚各有不同动作与台词；**双击本体**或右键「跟我说话…」可在宠物上直接打字说话；
  - **接你自己的模型说话**：`POST /api/pet/chat` 走已配好的 Provider（**不新配 key、不带工具**）；没配 Provider / 超时 / 出错一律**静默回落预设句**（外观无差别，不弹窗）；花销计入 token 用量统计（`conversation_id` 为空，不混进任务侧统计）；
  - **授权值守**：说一句「我暂时离开一下，有「会话名」任务在跑，需要授权请帮我确认一下」（或到「/pet」页手动开）→ 值守期间范围内会话的待授权会被**自动批准**；**先冒泡再提交**（3 秒宽限窗，窗内可点「拒绝这条」）、**每次自动批准都留审计**（本机 `userData/pet-watch-audit.json`，`/pet` 页可看）、**只对值守范围内的待授权生效**（只代答 `askType=permission`，外部 ACP 审批卡一律不代答）、**全屏让位/隐藏立刻停止代答**、**5 分钟超时按现状视为未获批准**（不做「到点替我批」）；
  - 安全边界：待处理授权列表**按登录用户归属过滤**（uuid 只对本人可见）、值守范围必须在服务端返回的运行中会话白名单内、答复动作由桌面主进程统一发起且**固定为单次批准**（没有"全部批准"）。
- 三个入口：侧栏「更多 → 系统配置 → 桌宠」、设置聚合页 → 桌宠、宠物右键菜单「选择形象…」；
- 设置仅保存在**本机**（`userData/pet-settings.json`，11 项 + 1 个只能手改的隐藏项；零后端接口、零数据库表）；**全屏应用时自动隐藏仅 Windows 生效**（macOS / Linux 按「不自动隐藏」等效降级，接口可查）；
- 关闭主窗口即随应用退出（不残留进程）。浏览器访问时 `/pet` 页仍可打开（降级为只读提示，不报错）。
- 素材与授权（**按套**，不统一一个许可）：
  - **大肥鱼** ← PC2005-cloud/dsh-pet · **CC BY-NC-SA 4.0**（署名 · **非商业** · 相同方式共享；商业化前必须替换）
  - **GPT / Claude / 豆包 / Gemini** ← linyucion/dsh-pet-ai-sisters · **MIT**（随包附 LICENSE 全文，含 AI Co-Creator & Ecosystem Attribution Notice 段；可商用但须保留署名与全文）
  - 详见 [`THIRD-PARTY-ASSETS.md`](./THIRD-PARTY-ASSETS.md)；`/pet` 页脚署名行由素材清单的 `credit` 渲染。
  > 本页形象为原创 Q 版二次创作，与各 AI 品牌官方无关，非官方形象，仅供个人使用。

### 📦 其他
代码快照与回滚、Office 文档读写（`.docx` / `.xlsx`）、PDF/Word/Excel 附件解析与图片理解、PTY 终端、代码编辑器（CodeMirror 6 + 格式化 + 代码补全）、定时任务、数据备份导入导出、外观主题与新手引导、多用户与菜单权限。

---

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 17 · Spring Boot 3.4.0 · MyBatis 3.0.3 · H2（MySQL 兼容，文件库）· Caffeine · Spring WebFlux（SSE）· Netty（P2P）· MCP Java SDK 2.0.0 |
| 前端 | Vue 3.5 · TypeScript · Vite 8 · Pinia 3 · vue-router · CodeMirror 6 · xterm |
| 桌面 | Electron 33 · node-pty · electron-builder（NSIS / DMG / AppImage / deb）· 内置 jlink 裁剪 JRE |
| 构建 | Maven（含 `frontend-maven-plugin`）· GitHub Actions（推 `v*` 标签三平台发布） |

---

## 项目结构（简）

```
code-craft/
├── src/main/java/com/example/agentdeepseek/   # 后端（13 个业务域）
├── src/main/resources/                          # 配置 / SQL / 提示词 / 桌面脚本
├── src/test/java/                               # 测试与自检
├── frontend-v3/                                 # Vue 3 前端（产物 → src/main/resources/v3-static/）
├── electron/                                    # 桌面壳与打包配置
├── scripts/                                     # 构建 / 版本同步 / 自检脚本
├── docs/                                        # 架构与子系统文档
└── .github/workflows/release.yml                # 自动发布流水线
```

从源码构建与本地运行见 [`BUILD_AND_RUN.md`](./BUILD_AND_RUN.md)；编码规范与结构契约见 [`AGENTS.md`](./AGENTS.md)。

---

## 文档

- [`BUILD_AND_RUN.md`](./BUILD_AND_RUN.md) — 构建、运行、测试与发布
- [`docs/ARCHITECTURE.md`](./docs/ARCHITECTURE.md) — 架构全景（总图 + 核心链路）
- 模块边界与依赖矩阵 — `src/test/java/.../architecture/ModuleDependencyMatrix.java`（代码内维护，守卫数据源）
- [`docs/FAQ.md`](./docs/FAQ.md) — 常见问题与排障
- [`docs/RELEASE_CHECKLIST.md`](./docs/RELEASE_CHECKLIST.md) — 发布流程
- `docs/domains/<域>.md` — 每域一份细节文档（13 个域已全部补齐，如 [`docs/domains/chat.md`](./docs/domains/chat.md)）

---

## 贡献

欢迎提 Issue / PR，详见 [`CONTRIBUTING.md`](./CONTRIBUTING.md) 与 [`CODE_OF_CONDUCT.md`](./CODE_OF_CONDUCT.md)。

## 许可证

[MIT License](./LICENSE)
