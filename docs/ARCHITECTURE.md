> 🌐 English Version：[🇬🇧 ARCHITECTURE_EN](./ARCHITECTURE_EN.md)

# CodeCraft 架构全景

> 版本：v5.1.8 ｜ 更新：2026-12-19
> 本文是「架构总图 + 核心链路」的唯一入口；域间依赖矩阵的数据源是代码 `ModuleDependencyMatrix`（`src/test/java/.../architecture/`）；每个域的细节文档见 `docs/domains/<域>.md`（13 个域已全部补齐）。
> 构建 / 运行见 [BUILD_AND_RUN.md](../BUILD_AND_RUN.md)；常见问题见 [FAQ.md](./FAQ.md)；发版见 [RELEASE_CHECKLIST.md](./RELEASE_CHECKLIST.md)。

---

## 1. 一句话

CodeCraft 是桌面端 AI 编程 Agent：Electron 壳里跑一个本机 Spring Boot 后端（`127.0.0.1:8084`）和一套 Vue 3 前端（挂在 `/v3/`）。后端把对话交给可插拔的 LLM Provider，并驱动 26 个内置工具读写文件、执行命令、管理 Git、联网检索、操作浏览器与桌面。

## 2. 进程拓扑

```
┌────────────────────── Electron 主进程 (electron/main.js) ──────────────────────┐
│ 单实例锁 · 启动画面 · 启动/等待/守护 java 后端 · BrowserWindow(127.0.0.1:8084)  │
│ pty-manager.js(终端) · browser-bridge.js(CDP 转发) · update-manager.js(自动更新) │
└──────────────┬───────────────────────────────────────────────┬────────────────┘
               │ 子进程：java -jar codecraft.jar                │ CDP 桥
┌──────────────▼───────────────────────────────────────────────▼────────────────┐
│                     后端 Spring Boot 3.4（127.0.0.1:8084）                     │
│  静态 /v3/** → classpath:/v3-static/（Vue 构建产物）· / → 302 /v3/              │
│  接口 /api/**（TokenAuthenticationFilter 鉴权）· /mcp（可选）· /swagger-ui.html │
│  引擎：chat 域（工具循环 / 上下文组装 / 压缩）+ 13 个业务域 + 平台基础包         │
│  存储：H2 文件库 ./data/codecraft · Caffeine 缓存 · schema.sql 每次启动执行      │
└──────────────┬─────────────────────────────────────────────┬──────────────────┘
               │ WebClient（HTTP / SSE）                      │ Netty TLS（TCP 9527）
        ┌──────▼───────────────────┐               ┌─────────▼────────────────┐
        │ LLM Providers（10+ 模板） │               │ 对端 CodeCraft（P2P）      │
        └──────────────────────────┘               └──────────────────────────┘
```

另外两条外部通道：

- **MCP 客户端**：`ops/mcp/client` 连接外部 MCP Server，把它们的工具包装成 `Tool` 注册进工具表；
- **MCP 服务端**：`ops/mcp/server` 在 `/mcp` 把 CodeCraft 工具对外暴露给其它客户端（默认关闭）。
- **ACP 桥进程**：`java -jar <codecraft.jar> --acp-stdio` 拉起一个不启容器的轻量桥进程（JSON-RPC 2.0 over stdio），业务经本机回环 HTTP/SSE 调桌面端后端；`/api/acp/bridge/**` 只接受回环 + 一次性握手令牌（默认关闭，见 §4.6）。

## 3. 代码组织

### 3.1 分层与域

- 平台基础：`common`（enums / exception / response）· `config` · `util` · `filter`
- 13 个业务域：`chat` `conversation` `agent` `llm` `cost` `tool` `workspace` `git` `asset` `datasource` `knowledge` `ops` `p2p`
- 启动类 `AgentDeepseekApplication`
- 域内骨架：`controller/` → `service/`（接口即对外门面）+ `service/impl/` → `mapper/`（SQL 外置在 `resources/mapper/<域>/*.xml`）；`model/{entity,dto,vo}`；`support/`（域内辅助，不对外）
- 跨域只允许经对域 `service/` 接口调用；守卫规则与依赖矩阵见代码 `ModuleDependencyMatrix`（`src/test/java/.../architecture/`）

### 3.2 13 个域

| 域 | 职责 | 代表类 / 入口 |
|---|---|---|
| chat | 对话引擎：SSE 流式、工具循环、上下文组装、压缩 | `DeepSeekController`（`/api/deepseek/**`）、`DeepSeekServiceImpl`、`ContextBuilder`、`CompactionService`、`ToolLoopManager` |
| conversation | 会话与消息持久化（分页、轮次、工具原文存档） | `ConversationController`、`ConversationServiceImpl`、`ToolResultRawServiceImpl` |
| agent | 智能体配置、子 Agent（fork）、跨智能体委托 | `AgentConfigController`、`SubAgentController`、`AgentInvokeController`、`AgentForkManager` |
| llm | Provider 档案与适配器、模型列表、余额、计价与用量解析 | `LLMProviderController`、`ProviderRegistry`、`LLMClientManager`、`llm/support/*Client` |
| cost | 成本与用量看板 | `TokenUsageController`、`TokenUsageServiceImpl` |
| tool | 工具系统：注册、执行流水线、权限、后处理、桌面与浏览器自动化 | `ToolRegistry`、`ToolExecutor`、`ToolInitializer`、`tool/impl/*`、`tool/desktop`、`tool/browser`、`tool/permission` |
| workspace | 项目工作区：项目/文件树/搜索/代码索引/FIM/格式化/构建/快照 | `ProjectController`、`ProjectFsController`、`SnapshotController`、`CodeFormatService`、`FimService`、`SnapshotServiceImpl` |
| git | Git 统一能力（分支 / 历史 / 远程 / 储藏 / 标签 / 工作区 / 鉴权） | `GitController`、`Git*ServiceImpl`、`GitCommandExecutor` |
| asset | 文件资产：本地上传、云端文件 API、视觉能力 | `FileAssetController`、`FileAssetServiceImpl`、`FileVisionService` |
| datasource | 外部数据库连接与 `execute_sql` | `DbConnectionController`、`DbConnectionManager`、`SqlExecutor` |
| knowledge | 成长体系（lesson / skill）+ 项目上下文（说明书注入 / 任务台账） | `LessonController`、`SkillController`、`AgentsDocService`、`TaskLedgerService` |
| ops | 用户 / 角色 / 菜单、系统配置、日志、定时任务、MCP 管理、**ACP 双向接入（一期：方向 A）**、外观、头像 | `UserController`、`SystemController`、`ScheduleTaskController`、`McpServerController`、`ops/mcp/*`、`AcpConfigController`、`AcpBridgeController`、`ops/acp/*` |
| p2p | 设备互联：连接池、消息路由、认证、信令、文件传输 | `P2pController`、`P2pConnectionManager`、`MessageRouter`、`P2pChatService` |

### 3.3 模块边界守卫（R1~R6）

- R1 controller 禁引 mapper；R2 跨域禁引他域 mapper / service.impl / support / controller；R3 mapper 禁引 service；R4 mapper 禁写 SQL 注解；R5 实现类必须在 `impl` 子包；R6 跨域依赖必须在代码矩阵 `ModuleDependencyMatrix` 中登记（platform 行不得依赖任何业务域）。
- 豁免表 `ModuleBoundaryAllowlist` 只减不增；`module.boundary.strict` 默认 `true`（`mvn test` 有未豁免违规即失败），报告输出到 `target/module-boundary-report.txt`。

## 4. 核心链路

### 4.1 一次对话（SSE）

```
前端 ── POST /api/deepseek/chat/stream ──▶ TokenAuthenticationFilter
    → DeepSeekController
    → DeepSeekServiceImpl.streamChat()
        ├─ ContextBuilder：系统提示词（resources/prompts）
        │                  + 项目说明书（AGENTS.md / CLAUDE.md，超出 budget 降级为章节清单）
        │                  + 任务台账（.codecraft/tasks）
        │                  + 历史消息（必要时先压缩）
        │                  + 工具定义（deepseek.tool-groups 对应词组，注入 task_progress 字段）
        ├─ LLMClientManager 选适配器 → WebClient → Provider（流式）
        ├─ 流式片段 → 落库（MessagePersister）→ SSE 推送给前端
        ├─ 收到 tool_calls → ToolExecutor.execute
        │      → ToolExecutionPipeline（权限 → 参数校验 → 路径检查 → 快照 → 执行 → 后处理）
        │      → ToolResultBudget 截断（原文存 tool_result_raw）
        │      → 结果回填 → 继续工具循环（ToolLoopManager，含重复调用检测）
        └─ token 用量 → cost 域记账（缓存命中 / 未命中 / 峰谷计价）
    ← 上下文用量过阈值 → CompactionService（异步预压缩 / 同步兜底，阈值 0.7 / 0.85 / 0.95）
```

### 4.1.1 首次启动与新手引导（`/api/onboarding/*`）

**无默认账号**：`UserInitializer` 只做建表探活（已删除 `createDefaultAdminIfNotExists`）；首次启动由引导页创建管理员。

```
前端 main.ts（在 app.use(router) 之前）── GET /api/onboarding/status（匿名）
    → 进不进引导页由**本机安装标记**决定（installCompleted）；落点 = 本机 started + 后端三量
    → 响应 steps 快照（S1..S6 / S4a）+ firstStep；需要会话的步骤恒为 S4/S5/S6
    → S3  POST /api/onboarding/bootstrap-account（匿名 multipart，含可选头像；**不回 token**）
             → 前端立刻用刚输入的用户名/密码走现有两步登录（/api/user/random-code → /api/user/login）
    → S4  复用现有 /api/llm-providers（管理员会话）；S5 背景图复用 /api/appearance/background
    → S6  O4 完成不再调后端：只写**本机** `installCompleted=true`（Electron `onboarding.complete()` / 浏览器 localStorage）→ 跳 `/chat`
```

- `GET /api/onboarding/status` 是**纯读**（不写 `sys_config`），**只返 6 字段**：`accountReady` / `accountUnavailableReason` / `modelReady` / `loggedIn` / `adminSession` / `sessionSteps`；响应不含 username / password / apiKey / baseUrl。
- 匿名白名单只加两条**叶子路径**：`/api/onboarding/status`、`/api/onboarding/bootstrap-account`；**禁止加 `/api/onboarding` 前缀**（路径段前缀规则会连已下线的 `complete` 一起放行）。**`POST /api/onboarding/complete` 已删除**（只有两个端点）。
- 引导完成/落点状态在**本机安装标记**（Electron `onboarding-pending` 存在性+内容、浏览器 `cc-onboarding-seen` / `cc-onboarding-started`），**零 DDL**；`sys_config` 旧两键**已废弃不读不写**；重置全部数据时 `sys_config` 整表清空 + `TokenStore.invalidateAll()`（旧 token 立即失效）+ 前端清本机两个标记（Electron `onboarding.reset()`）。

### 4.2 工具调用流水线

```
ToolExecutor
  ├─ 权限：@ToolPermission（category / affectsData / isPathSensitive / highRisk / modifiesFiles）
  │      手动模式：affectsData 或越界路径 → 弹窗；自动模式：highRisk 也弹窗
  ├─ 前置校验：必填参数 / action 白名单（ToolExecutor 的元数据表）
  ├─ 路径安全：PathSecurityChecker（项目内 / 项目外 / 受保护目录）
  ├─ 快照：modifiesFiles=true → SnapshotService（可回滚；配额 500MB → 300MB）
  ├─ 执行：Tool.execute(arguments)
  ├─ 后处理：PostEditPipeline（格式化 + 诊断，如 file_writer）
  ├─ 结果：ToolResultBudget（按工具分预算，去尾保留头部 + read_tool_result 续读）
  └─ 审计：ToolAuditLogger
```

### 4.3 多智能体

- `agent`（fork）：在独立子会话里并行执行子任务，事件经 `SubAgentStreamHub` 推给前端，结果汇总并抽取文件变更；
- `agent_invoke`：把任务委托给另一个已保存的智能体配置（独立提示词与工具集），可续跑其会话；
- 辅助组件：`SubAgentCompletionJudge`（完成判定）、`hasRepeatedCalls`（重复调用检测）。

### 4.4 P2P 远程调用

- `P2pServer`（Netty，默认端口 9527）↔ `P2pClient`，由 `P2pConnectionManager` / `ConnectionPool` 管理；
- 安全链路：`P2pTlsManager`（自签名证书）→ 连接认证（`P2pConnectionAuthService`，挑战-签名 + 待确认队列）→ AES 消息加密；
- 信令：二维码或连接串 `p2p://<地址>:9527?peerId=…&fp=…`（`ConnectionStringUtil`）；
- 收到远端调用 → `AgentInvokeHandler` → chat 域门面（需本端授权）。

### 4.5 MCP

- 客户端：`ops/mcp/client`（`McpClientManager` / `McpToolAdapter`）——连接外部 MCP Server 并把工具注册进 `ToolRegistry`；
- 服务端：`ops/mcp/server`（`CodeCraftMcpServer`，端点 `/mcp`）——按白名单暴露本机工具，可配 `X-API-Key`。

### 4.6 ACP（一期：方向 A；二期：方向 B —— 2026-12-17 均已实现）

- **形态**：外部 ACP 客户端以 `java -jar <codecraft.jar> --acp-stdio [--port=8084]` 拉起一个**桥进程**（不启容器、不建 Tomcat、不碰 H2 文件锁）；桥进程只做协议翻译，业务经本机回环 HTTP/SSE 调桌面端后端（`/api/acp/bridge/**`）。启动分支在 `AgentDeepseekApplication.main` 最前面（命中 `--acp-stdio` 即 `System.exit(AcpBridgeMain.run(args))`）；
- **协议层（两个进程共用、无容器依赖）**：`ops/acp/protocol`（`AcpCodec` / `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion` / `AcpRedactor`）—— 方法名、错误码、协议版本的**唯一登记处**（`NoSpringImportTest` 守住「桥进程侧不许引容器框架」）；
- **桥进程侧**：`ops/acp/server`（`AcpBridgeMain` / `AcpAgentEndpoint` / `AcpServerSessionRegistry` / `AcpServerSession` / `AcpServerEventTranslator` / `AcpServerPermissionBridge` / `AcpBridgeClient`）；活跃会话上限 `codecraft.acp.max-active-sessions`（默认 3，由 handshake 响应下发，桥进程不读 yml）；
- **后端侧**：`AcpConfigController`（`/api/acp/server/**` + `/api/acp/tools`，管理员）、`AcpBridgeController`（`/api/acp/bridge/**`，仅桥进程，回环 + `X-Acp-Bridge-Token`）、`AcpServerConfigService`（`sys_config` 的 `acp.*` 键 + 内置 `agent_config` 行 + `launchCommand`）、`AcpSessionRecordService`（`acp_session_record`，启动修复 RUNNING + 保留期裁剪 `AcpStartupMaintenance`）、`AcpBridgeAuthFilter`、`AcpBridgeTokenStore`；
- **权限**：复用既有 `PendingQuestion` 机制（`PendingQuestionService` 是 `/api/deepseek/answer` 与 `POST /api/acp/bridge/permission/{uuid}/answer` 的**同一实现**）；`session/request_permission` **只提供 `allow_once` / `reject_once`**，`approve_all` 被桥端点白名单拒绝（会话级放行会拆掉「越界必确认」）；权限档位只有 `manual`（默认）/ `readonly`（无 auto）；
- **工具白名单** = 内置 `agent_config` 行的 `tool_names`（该行 `is_builtin=1`，在智能体列表 / 设为默认候选 / 定时任务目标 / 技能作用域 / `agent_invoke` 委托目标五处选择器均按 `sys_config.acp.server.agent-config-id` 排除）；
- **开关（单一闸门）**：`sys_config.acp.server.enabled`（默认 `false`，ACP 管理页「对外提供」开关，即时生效）；关闭时握手发回可读原因（桥进程退出码 1），除握手外的桥端点一律 403；
- **方向 B**（CodeCraft 作为 ACP Client 调外部 ACP Agent，**二期已实现**）：`ops/acp/client/**`（`AcpClientManager` 六态状态机 / `AcpConnection` / `AcpClientHandshake` / `AcpClientSession` / `AcpPermissionGate` / `AcpFsHandler` / `AcpTerminalHandler` / `AcpProcessGuard` / `AcpClientExecutors` 专用有界池）+ `AcpAgentConfigService` / `AcpAgentController`（`/api/acp/agents/**`，管理员）+ 表 `acp_agent_config`；子进程永不经 shell，读循环**永不阻塞等审批**，每任务同配置串行（FB13）；反向请求：目录内只读两档自动通过、其余一律人工确认（写文件与 terminal 无「始终允许」）；委托入口复用 `agent_invoke`（`agent_invoke_log` 加 `target_kind` / `target_acp_config_id`），进度只走 `delegate_progress`（`SubAgentProgressService` 为唯一发射点）。

## 5. 数据与持久化

- 引擎：H2 文件库 `jdbc:h2:file:./data/codecraft`（MySQL 兼容模式）；`schema.sql` 每次启动执行（`mode: always`），全部 DDL 集中于此；
- 访问层：MyBatis，XML 全部外置 `src/main/resources/mapper/<域>/`，接口禁止 SQL 注解；
- 缓存：Caffeine（Token 缓存、配置缓存等）；
- 主要数据表（按域划分）：会话（`conversation`、`conversation_message`、`compaction_record`、`tool_result_raw`）、智能体（`agent_config`、`sub_agent_log`、`agent_invoke_log`）、模型（`provider_config`、`llm_token_usage`）、成长（`lesson`、`lesson_rule`、`skill`）、运维（`sys_config`、`sys_user`、`sys_role`、`sys_menu`、`schedule_task`、`mcp_server_config`、`acp_session_record`）、资产（`file_asset`、`file_reference`）、P2P（`p2p_*`）、数据源（`db_connection`）等；
- 运行期目录：`data/`（DB、证书）、`logs/`、`snapshots/`、`runtime/`——随 java 进程 cwd（开发为项目根，打包后为 `<userData>/runtime`）。

## 6. 前端（frontend-v3）

- 栈：Vue 3.5 + TypeScript + Vite 8 + Pinia 3 + vue-router（hash 路由）+ CodeMirror 6 + xterm；
- 结构：`api/`（按域一文件，统一走 `utils/http-client.ts`）、`components/`（PascalCase）、`composables/`（`useXxx` 有状态逻辑）、`views/`、`store/`、`utils/`、`router/`、`layouts/AppShell.vue`；
- 流式：`utils/sse-client.ts`；
- 样式：`frontend-v3/assets/`（`tokens.css` 等，真相源，`main.ts` 直接 import）；
- 构建产物 → `src/main/resources/v3-static/`，后端 `SpaConfig` 挂 `/v3/`（`base` 必须保持 `'./'`）。
- **第二入口 `pet-window.html`**（桌宠悬浮窗，`vite.config.ts` 的 `rollupOptions.input = { main, pet }`）：产物同样落 `v3-static/` 根，由 `/v3/pet-window.html` 服务（零 Java 改动）；入口脚本 `src/pet-window.ts`（与 `main.ts` 平行的单文件入口，不进新顶层目录）；它**不加载 `tokens.css` / `app.css`**，只引 `assets/pet-avatar.css` + `assets/pet-window.css`（后者自带 `--pw-*` 局部令牌，所以不吃主题 / 皮肤）。
- **桌宠前端**（`/pet` 页 + 悬浮窗共用一套）：
  - `src/utils/pet-avatars/` 是**素材清单单一真源**（`types.ts` 契约 + `index.ts` 聚合 + `sources/*.ts` 每套一个 + `media/<id>/{st1,st3,tapN}.webp` 位图）；`AVATAR_IDS` / `getAvatar()` / `nextAvatarId()` / `getTapPool()` / `resolveState()` / `preloadAssets()` 都在这里；
    **480/360 档 + 点击动作池**：31 张 webp（大肥鱼 7 = st1+st3+tap1..5 / 其余 4 套各 6，合计 1.45MB）；状态 = `st1` 待机 + `st3` 拖动 + **`tap[]` 点击池**（shuffle-bag：洗完一轮再洗、相邻不重复、换形象重置、连点抽下一个，E-04a~g/x~z；`st2` 是 `tap[0]` 的兼容别名、不算文件）；预加载：宠物窗 = 当前形象全量（6/7 张）、`/pet` 页 = 5×st1 + 5×tap[0] = 10 张（`decode()` 双缓冲）；
  - `components/pet/`：`PetAvatar`（形态分派 + 双缓冲切帧）/ `PetAvatarMedia`（`image`/`video`/`sprite`）/ `PetAvatarCard` / `PetStatusBar` / `PetMenu` / `PetWindowApp`；
  - `composables/usePetWindow.ts`（状态机 / 手势 / 命中上报）与 `usePetMenu.ts`（右键菜单覆盖层）**互不 import**，由 `PetWindowApp` 注入 + `bindMenu()` 晚绑定；`usePetPage.ts` 是 `/pet` 页；
  - `utils/pet.ts` 是 **IPC 封装（不是 HTTP 封装）**：本需求零 REST 接口、零数据库表；
  - 样式：`assets/pet-avatar.css`（动效**单一真源**：`is-st1` 呼吸 + `is-st3` 摇摆 + **7 个 tap 类 `av-tap-*`**，`main.ts` 与 `pet-window.ts` 两个入口都引）+ `assets/app.css` 的 §58（`.cc-pet-*`，仅 `/pet` 页）；
  - 静态守卫：`npm run check:pet`（`scripts/check-pet-assets.cjs`，12 项：ps1 纯 ASCII、5×3 素材齐全、体积/像素、无外链、宠物窗不引 tokens/app、`--pw-*` 外无 hex、`build.files` 含新文件、共享常量同源…）。
  - 形象素材授权：5 套均为 **CC BY-NC-SA 4.0** 的 **非官方** Q 版二创（**不适用仓库根 MIT**，file-level carve-out），与各 AI 品牌官方无关、仅供个人使用——完整署名、是否修改与再分发要求见仓库根 `THIRD-PARTY-ASSETS.md`（英文：`THIRD-PARTY-ASSETS_EN.md`）；
    `/pet` 页脚第 1 行就是逐字声明句（并由素材清单的 `credit` 渲染每套署名）。

## 7. 桌面壳（electron/）

- `main.js`：单实例锁 → 启动画面 → `findJava()`（内置 JRE > `JAVA_HOME` > PATH）→ 预检 `java -version` → `spawn java -jar` → 轮询 8084（上限 300s，有输出则续期）→ 建窗加载 `http://127.0.0.1:8084`；
- 后端端口由 `getBackendPort()` 决定（`SERVER_PORT` > `application.yml` 的 `server.port` > 8084）；
- `pty-manager.js`：xterm 终端的 PTY 后端（node-pty）；
- `browser-bridge.js`：把 `webContents.debugger` 的 CDP 暴露给后端（把端口与令牌写入 `runtime/browser-bridge.json`）；
- `update-manager.js` + `update-utils.js`：GitHub Releases 检查更新、下载、备份与安装；
- 打包：electron-builder（NSIS / DMG / AppImage / deb）；`build.npmRebuild=false` 必须保留。
- **桌宠**（`pet-manager.js`，状态真值**只在主进程**）：
  - 1 个额外 `BrowserWindow`（`frame:false / transparent:true / hasShadow:false / skipTaskbar:true / focusable:false / show:false`，只用 `showInactive()`，**任何路径不调 `focus()`**）；窗口尺寸 `w = max(scale,148)`、`h = scale + 56`（顶部 56 给气泡预留）；
  - 鼠标穿透 `setIgnoreMouseEvents(true,{forward:true})` + **命中判定在主进程**（渲染进程只上报命中矩形；主进程 100ms 轮询光标，拖动期 `ignore` 恒 false）；拖动用主进程 16ms 光标轮询 + `setPosition`（不用 `-webkit-app-region`）；
  - 右键菜单是**覆盖层**：菜单打开时同一窗口临时扩成整块 workArea（`ignore=false`）；关闭后同 tick 恢复 bounds 与穿透。**5s 是租约而不是固定超时**：菜单可见期间前端每 2s 发 `pet:menuAlive` 续期，连续 5s 无续期才判「渲染进程卡死」并强制关闭（BUG-05）；
  - 全屏让位：`pet-fullscreen-probe.ps1`（**纯 ASCII / 无 BOM** 的常驻 PowerShell worker，500ms 采样）**仅 Windows**；macOS / Linux 不启探针 → `fullscreenDetect.supported=false`（可按接口断言，不静默失效）；
    探针判据：前台窗口是 **shell 类**（`Progman`/`WorkerW`/`Shell_TrayWnd`/`Shell_SecondaryTrayWnd`/`Windows.UI.Core.CoreWindow`…）→ **不算全屏**（桌面/任务栏天然满屏，否则点一下桌面桌宠就消失，BUG-03）；再排除 `showCmd==SW_SHOWMAXIMIZED`；剩下的才看矩形是否覆盖整块 `Screen.Bounds`。
    **隐藏态仍继续采样**（`needsProbe()` 包含 `hiddenByFullscreen`），否则等不到「退出全屏」；另配 `FS_POLL_FALLBACK_MS`（500ms）周期的看门狗：该有探针却没在跑时重启（最小间隔 2s）→ 退出全屏 ≤3s 自动恢复（BUG-04）；
  - 持久化：`userData/pet-settings.json`（8 项，原子写；写盘失败返回 `{ok:false}` 但内存值生效）；
  - IPC：`pet:*` **21** 个通道（10 invoke + 9 send + 2 事件（`pet:state` / `pet:navigate`），见 `preload.js` 的 `pet` 命名空间）；
  - **生命周期硬约束**：主窗口 `closed` 里**同步** `destroyPetWindow()`（否则窗口数不归 0 → `window-all-closed` 永不触发，应用退不出去），`before-quit` 里 `dispose()` 兜底（清定时器 + kill 探针），上限 **≤3 秒**；`handleActivate` 的窗口候选过滤排除了 `__ccPet`；
  - **打包白名单**：`electron/package.json` 的 `build.files` 必须含 `pet-manager.js` 与 `pet-fullscreen-probe.ps1`（漏一个就是「开发态能跑、打包后崩」）。

## 8. 横切机制

| 机制 | 位置 | 要点 |
|---|---|---|
| 鉴权 | `filter/TokenAuthenticationFilter` | 白名单外 `/api/**` 需登录 Token（内存 Caffeine，7200 秒） |
| 统一响应 / 异常 | `common/response`、`GlobalExceptionHandler` | `ApiResponse` / `PageResult` |
| 上下文压缩 | chat / `CompactionService` | 阈值 0.7 / 0.85 / 0.95，保护最近 2 轮，支持异步预压缩 |
| 前缀缓存稳定 | `ContextFingerprint`、工具排序 | 工具清单只在尾部追加，截断只在写入前做一次 |
| 工具结果预算 | `util/ToolResultBudget` | `application.yml` 按工具设额度，截断指引含 `read_tool_result` |
| 提示词 | `resources/prompts/` + 工具组映射 | `code_agent_prompt.txt`、`judge_prompt.txt`、`prompt_optimize.txt` |
| 成本 | cost 域 + `llm/support/pricing` | 峰谷计价、节假日表、缓存命中 / 未命中分别计价 |
| 经验成长 | `knowledge/service/lesson` | 错误码归一、检索排序、弯路通道、反馈闭环 |
| 配置来源 | `application.yml` + 数据库（`sys_config` 等） | API Key 不入配置文件 |

## 9. 质量守卫与测试

| 守卫 | 作用 |
|---|---|
| `architecture/ModuleBoundaryTest` | 分层 / 跨域名面 / SQL 外置 / 依赖矩阵（R1~R6，默认严格） |
| `SelfCheckSuiteTest` | 扫描全部 `main()` 自检，子进程隔离执行（每类 180 秒） |
| `SchemaIndexTest` | 关键索引存在性 |
| `ResourceAssetContractTest` | 内嵌脚本与资源契约 |
| `tool/DefaultToolGroupTest` | 默认工具组必须包含关键工具 |
| 各域 `*MapperXmlTest` | XML 映射与接口一致性 |

## 10. 文档地图

| 文档 | 内容 |
|---|---|
| `docs/ARCHITECTURE.md`（本文） | 架构全景与核心链路 |
| `src/test/java/.../architecture/ModuleDependencyMatrix.java` | 域间依赖矩阵（守卫数据源） |
| [docs/FAQ.md](./FAQ.md) / [docs/FAQ_EN.md](./FAQ_EN.md) | 常见问题与排障 |
| [docs/RELEASE_CHECKLIST.md](./RELEASE_CHECKLIST.md) / [docs/RELEASE_CHECKLIST_EN.md](./RELEASE_CHECKLIST_EN.md) | 发布流程 |
| [BUILD_AND_RUN.md](../BUILD_AND_RUN.md) / [BUILD_AND_RUN_EN.md](../BUILD_AND_RUN_EN.md) | 构建、运行、测试、打包 |
| `docs/domains/<域>.md`（+ `_EN`） | 每域一份细节文档（13 个域已全部补齐） |
