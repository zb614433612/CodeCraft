> 🌐 English Version：[🇬🇧 OPS_EN](./ops_EN.md)

# ops 域 — 运维与平台接入（用户 · 配置 · 定时任务 · MCP · 备份 · 日志）

> 版本：v5.1.8 ｜ 更新：2026-12-19
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`ops` 行）

---

## 1. 一句话

ops 是**系统管理与平台接入域**：登录与 Token、用户 / 角色 / 菜单权限、系统配置、外观与头像存储、日志查询、定时任务调度、**MCP 双向接入**（作为 Client 连外部 MCP Server；作为 Server 暴露内置工具）、**ACP 双向接入**（一期：方向 A —— 外部 ACP 客户端通过桥进程接入 CodeCraft；方向 B 仅设计未实现）、数据导出 / 导入 / 重置。它是依赖面最广的域，也是**唯一被允许依赖 p2p 的域**（目前尚未直接引用）。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `UserController`、`RoleController`、`MenuController`、`ConfigController`、`LogController`、`AppearanceController`、`AvatarController`、`ScheduleTaskController`、`McpServerController`、`SystemController`、**`AcpConfigController`、`AcpBridgeController`** | 12 个控制器（其中 `AcpBridgeController` 只给本机桥进程调） |
| `service` | `UserService`、`MenuService`、`RoleService`、`ConfigService`、`LogService`、`ScheduleTaskService`、`McpServerService`、`DataTransferService`（前 7 个 + DataTransfer 共 8 个） | 门面 |
| `service/impl` | 对应实现（`LogService` 是直接 @Service 的无接口类） | — |
| `support` | `ScheduleTaskScheduler`、`UserInitializer`、`AvatarStore`、`BackgroundStore` | 定时调度、启动初始化、头像与背景本地存储 |
| `mcp/client` | `McpClientManager`、`McpConnection`、`McpToolAdapter` | 连外部 MCP Server，把外部工具包装为本项目 `Tool` |
| `mcp/server` | `CodeCraftMcpServer`、`McpAuthFilter`、`McpServerProperties`、`McpToolHandler` | 把内置工具以 Streamable HTTP 暴露给 MCP 客户端 |
| `acp/protocol` | `AcpCodec`、`AcpMethods`、`AcpErrorCodes`、`AcpProtocolVersion`、`AcpRedactor`、`JsonRpcMessage`、`JsonRpcError` | ACP 协议层（JSON-RPC 2.0 换行分帧；**两个进程共用、无容器依赖**，`NoSpringImportTest` 守住） |
| `acp/server` | `AcpBridgeMain`、`AcpAgentEndpoint`、`AcpServerSessionRegistry`、`AcpServerSession`、`AcpServerEventTranslator`、`AcpServerPermissionBridge`、`AcpBridgeClient` | 桥进程侧（`--acp-stdio`）：stdin/stdout 协议循环 + 回环 HTTP 调后端 |
| `acp/bridge` | `AcpBridgeAuthFilter`、`AcpBridgeTokenStore` | `/api/acp/bridge/**` 的回环 + 一次性握手令牌校验；「对外提供」开关关闭时除握手外一律 403 |
| `acp/service` | `AcpServerConfigService`、`AcpSessionRecordService`（+ impl） | 方向 A 配置（`sys_config` 的 `acp.*` 键 + 内置 `agent_config` 行）与会话记录 |
| `acp/support` | `AcpPermissionLevels`、`AcpToolWhitelistResolver`、`AcpStartupMaintenance` | 权限档位映射（仅 manual/readonly）、白名单三态解析、启动维护（RUNNING 修复 + 保留期裁剪） |
| `acp/model` | entity：`AcpSessionRecord`、**`AcpAgentConfig`（二期）**；dto：`AcpServerConfigUpdateRequest`、`AcpBridgeDtos`、**`AcpAgentDtos`**；vo：`AcpServerConfigVO`、`AcpToolVO`、`AcpSessionRecordVO` | — |
| `acp/client`（二期） | `AcpClientManager`（六态状态机 / connect·disconnect·reconnect·试连接 / 任务提交）、`AcpConnection`、`AcpClientHandshake`、`AcpClientSession`、`AcpPendingRequests`、`AcpProcessLauncher`、`AcpProcessGuard`、`AcpPermissionGate`、`AcpFsHandler`、`AcpTerminalHandler`、`AcpEventTranslator`、`AcpClientExecutors`、`AcpConnectionState`、`AcpFailureKind`、`AcpLinkState` | 方向 B：外部 ACP Agent 子进程连接与反向请求处理（**仅后端进程**，不启容器） |
| `mapper` | `UserMapper`、`RoleMapper`、`MenuMapper`、`RoleMenuMapper`、`SysConfigMapper`、`ScheduleTaskMapper`、`McpServerMapper`、`AcpSessionRecordMapper` | SQL 在 `resources/mapper/ops/`（8 个 XML） |
| `model` | entity：`User`、`Role`、`Menu`、`RoleMenu`、`SysConfig`、`ScheduleTask`、`McpServerConfig`；dto：`LoginRequest`、`LoginResponse`、`GetRandomCodeRequest`；vo：`McpServerVO` | — |

## 3. 对外接口（12 个控制器）

| 前缀 | 主要端点 | 说明 |
|---|---|---|
| `/api/user` | `POST /random-code`、`POST /login`、`POST /logout`、`GET /list`、`POST /create`、`PUT /update`、`DELETE /delete/{id}`、`GET/PUT /profile`、`PUT /password`、`GET /current` | 登录、注销、用户管理、个人信息、改密码 |
| `/api/role` | `GET /list`、`GET /menus/{roleId}`、`POST /assign-menus`、`POST /create`、`PUT /update`、`DELETE /delete/{id}` | 角色与菜单分配 |
| `/api/menu` | `GET /tree`、`POST /create`、`PUT /update`、`DELETE /delete/{id}`、`GET /user-menus` | 菜单树与当前用户可见菜单 |
| `/api/config` | `GET /{key}`、`PUT /{key}` | 系统配置项读写 |
| `/api/logs` | `GET /dates`、`GET /search`、`GET /tail`、`GET /download` | 日志日期列表、搜索、最新 N 行、按日期导出 |
| `/api/appearance` | `POST/DELETE /background`、`GET /file/{name}` | 背景媒体上传 / 删除 / 免登录读取 |
| `/api/avatar` | `POST`（上传）、`GET /file/{name}` | 头像上传 / 免登录读取 |
| `/api/schedule-task` | `GET /list`、`POST /create`、`PUT /update`、`DELETE /delete/{id}`、`POST /enable/{id}`、`POST /disable/{id}`、`POST /run/{id}` | 定时任务管理；`run/{id}` 立即执行一次 |
| `/api/mcp` | `GET /servers`、`GET /servers/{id}`、`POST /servers`、`PUT /servers/{id}`、`DELETE /servers/{id}`、`POST /servers/{id}/connect|disconnect|refresh` | MCP 外部服务器配置与连接控制 |
| `/api/acp` | `GET /server/config`、`PUT /server/config`、`GET /tools`、`GET /server/sessions`、`DELETE /server/sessions` | ACP 管理页（方向 A）：配置、可选工具、会话记录（**全部要求管理员**） |
| `/api/acp/bridge` | `POST /handshake`、`POST /session`、`POST /session/{key}/prompt`、`POST /permission/{uuid}/answer`、`POST /session/{key}/cancel`、`DELETE /session/{key}` | **仅桥进程调**：回环来源 + `X-Acp-Bridge-Token`（过滤器 `AcpBridgeAuthFilter`） |
| `/api/acp/agents`（二期） | `GET`、`GET /{id}`、`POST`、`PUT /{id}`、`DELETE /{id}?confirm=`、`POST /{id}/enable|disable`、`POST /{id}/connect|disconnect|reconnect`、`POST /{id}/test`、`GET /delegatable` | 方向 B：外部 ACP Agent 配置 / 连接控制 / 试连接 / 可委托列表（**全部要求管理员**） |
| `/api/system` | `POST /reset-data`、`GET /version`、`GET /data-stats`、`GET /export-data`、`POST /import-data` | 重置数据（危险）、版本信息、数据统计、备份导出 / 导入 |

## 4. 核心链路

### 4.1 登录、随机码与 Token

- `POST /api/user/random-code` 生成 **4 位随机码**，有效期 **60 秒**；登录请求 = 用户名 + 前端 MD5 后的密码 + 随机码；
- Token 与随机码都存 `util.TokenStore`（**Caffeine 内嵌缓存，替代 Redis**；注释里的「Redis」是历史叫法）：token 有效期 **7200 秒**、验证码 60 秒、token 缓存上限 10000；
- `UserServiceImpl` 同时实现 `TokenAuthenticator`（给 `TokenAuthenticationFilter` 校验并往请求属性写 `userId` / 角色）；
- 注销使 token 失效；修改密码 / 禁用用户时按 `userId → token 集合` 批量失效；
- 首次启动由 `UserInitializer`（`CommandLineRunner`）**只调** `userService.ensureTable()`；**不再创建默认管理员**（`createDefaultAdminIfNotExists` 已于 2026-12-17 删除），初始账号由引导页创建。
- 新手引导（`OnboardingController`，`/api/onboarding`）：
  - `GET /api/onboarding/status` —— **匿名**（白名单叶子路径）、**纯读**（不再写 `sys_config`）；响应不含 username / password / apiKey / baseUrl。**只返 6 字段**：`accountReady`、`accountUnavailableReason`、`modelReady`、`loggedIn`、`adminSession`、`sessionSteps`（恒 `["A2","O3"]`）。已删除的字段：`needOnboarding` / `onboardingStatus` / `steps` / `firstStep`（进不进引导页与落点改前端算）。
  - `POST /api/onboarding/bootstrap-account` —— **匿名**、`multipart/form-data`（`username` / `password` 明文入参 / `avatar` 可选）；响应 `userId/username/nickname/role/avatar`（**不含 token**）；业务码 `40901` 已存在管理员、`40902` 用户名被占用、`40001` 规则不符、`40002` 头像不合规。
- 引导完成态**不再存后端**（返工轮 v5 / 04 §16.2）：`POST /api/onboarding/complete` **已下线**；完成/落点状态在**本机安装标记** —— Electron `onboarding-pending` 标记文件（存在性=installCompleted，内容含 `started=1`=onboardingStarted）、浏览器 `cc-onboarding-seen` / `cc-onboarding-started`。旧键 `sys_config['onboarding.status']` 与 `onboarding.completed-at` **已废弃：不读不写**（旧库残留无副作用，`reset-data` 整表清空后自然消失；可选运维 SQL、**不自动执行**：`DELETE FROM sys_config WHERE config_key IN ('onboarding.status','onboarding.completed-at');`）。`reset-data` 第 3 段仍调 `TokenStore.invalidateAll()` 让旧 token 立即失效；前端重置时同时清本机两个标记（Electron `onboarding.reset()`）。

### 4.2 权限模型

`sys_user` / `sys_role` / `sys_role_menu` / `sys_menu` 四张表；`/api/menu/user-menus` 按角色返回前端可见菜单；`/api/role/assign-menus` 分配菜单权限。

### 4.3 系统配置

`sys_config` 键值对：`GET/PUT /api/config/{key}`；`ConfigService` 被其他域用作配置兜底（例如 Provider API Key 的 `sys_config` 兜底来源）。

### 4.4 外观与头像（`AvatarStore` / `BackgroundStore`）

- 背景媒体：图片 ≤ 10MB（png/jpg/jpeg/gif/webp/bmp）、视频 ≤ 500MB（mp4/webm），上传返回相对 URL；删除按 URL 且仅限本前缀；
- 头像：≤ 5MB（同图片扩展名），返回图片相对 URL；
- `GET /api/appearance/file/{name}` 与 `GET /api/avatar/file/{name}` **免登录**流式返回（供样式 / `img` / `video` 引用）。

### 4.5 日志（`LogService`）

- 读 `LOG_PATH`（默认 `./logs`）下的当前文件 `app.log` 与归档 `app.YYYY-MM-dd.N.log`；
- 能力：日期列表（新→旧）、按级别 / 关键词搜索、`tail` 最新 N 行（虚拟滚动）、`download` 按日期拼接该日全部归档与活跃文件。

### 4.6 定时任务（`ScheduleTaskScheduler`）

- 表 `schedule_task` 存 cron、目标 Agent / 指令、复用会话、执行次数与下次时间等；
- `@Scheduled(fixedRate = 30000)` 扫描到期任务，逐条执行；
- **显式 `TransactionTemplate`**（不能用 `@Transactional`：`scanAndExecute` 同类自调用 → Spring AOP 代理不生效，注解会静默失效）：**建会话 + 更新统计 + 推进下次执行时间（或禁用）同一事务**，任一步失败整体回滚，避免「会话已建、任务没推进 → 下一轮又触发一次」；**LLM 调用放在事务之外**（不可回滚且耗时长）；
- `POST /api/schedule-task/run/{id}` 立即执行一次：新建会话并异步跑任务指令，不改任务状态与下次执行时间，仅累加统计。

### 4.7 MCP Client（连外部 MCP Server）

- `McpClientManager`（`ApplicationRunner`，`@Order(LOWEST_PRECEDENCE)` 晚于 `ToolInitializer`）：启动时自动连接 `enabled=1` 的服务器并注册工具；**连接失败不阻塞启动**，记录失败状态供前端展示；请求超时 60 秒；支持 stdio 与 Streamable HTTP 两种传输；
- 外部工具包装为 `McpToolAdapter`（实现本项目 `Tool`）注册进 `ToolRegistry`，**工具名强制加前缀**（`tool_prefix` 或服务器名小写 + `_`，如 `github_create_issue`），避免与内置工具冲突；
- 权限元数据通过 `ToolPermissionRegistry.register(...)` **动态注册**（同名覆盖，平台档位来自配置）；
- `McpServerService`：增删改查 + `connect / disconnect / refresh`；`headers` 等敏感字段为 null 时保持原值；列表 VO 只回 `hasHeaders`，内部局部更新用 `findConfigById` 读回原值（含密钥，不得回显 / 打日志）。

### 4.8 MCP Server（对外暴露内置工具）

- `CodeCraftMcpServer` 实现 `ServletContextInitializer`：在 `ServletContext` 初始化阶段把 `HttpServletStreamableServerTransportProvider` 注册进内嵌 Tomcat，**复用现有端口**（端点默认 `/mcp`，默认关闭）；
- 必须 `registration.setAsyncSupported(true)`——Streamable HTTP 依赖 SSE 异步流，否则 `tools/list` 报 "A filter or servlet of the current chain does not support asynchronous operations"；
- 工具白名单 `exposed-tools`：空 = 默认只读工具集，`"*"` = 暴露全部（危险）；`McpAuthFilter` 校验 `X-API-Key`，未配置 `auth-token` 时仅允许回环地址访问（并打告警）；
- `SERVER_VERSION = "5.1.8"` 需随发版手工同步（见 `docs/RELEASE_CHECKLIST.md`）。

### 4.9 数据备份与重置（`DataTransferService` / `SystemController`）

- 7 个可导出类别（**2026-12-17 起 8 个**：新增 `acp` = `acp_session_record`，方向 A 的会话记录；二期再加 `acp_agent_config`），**顺序 = 导出顺序 = 导入顺序**（父表在前）：`llmProvider`（llm_provider）、`agent`（agent_config）、`skill`（skill）、`chat`（conversation + conversation_message + conversation_compaction）、`lesson`（lesson + lesson_rule）、`mcp`（mcp_server）、`dbConnection`（db_connection）、`acp`（acp_session_record）；
- 导入：按类别顺序、行级 upsert（同 id 覆盖、新 id 追加，不清空现有数据），最后重置自增序列；**导入后刷新 LLM Provider 缓存**；
- `/api/system/export-data`（文件含敏感凭证，需妥善保管）、`/import-data`、`/data-stats`（8 类行数统计）、`/version`（版本与运行环境，登录用户可读）；
- `/api/system/reset-data`：清空全部业务数据并恢复出厂基础数据，同时删快照、日志、P2P 接收文件、附件暂存目录——**危险操作，需管理员权限**。2026-12-17 起清理范围含 `acp_session_record`；`sys_config` 清空后 `acp.server.*` 自动回到默认（**方向 A 开关回关**）。

### 4.10 ACP 双向接入（**一期：方向 A 已实现；方向 B 仅设计、未实现**）

**方向 A = CodeCraft 作为 ACP Agent，被外部编辑器（等 ACP 兼容客户端）调用。**

- **形态**：外部客户端以 `java -jar <codecraft.jar> --acp-stdio [--port=8084]` 拉起**桥进程**（`AcpBridgeMain`；`AgentDeepseekApplication.main` 最前面命中 `--acp-stdio` 即使 `System.exit`，**不启容器 / 不建 Tomcat / 不碰 H2 文件锁**）；桥进程只做协议翻译，业务经本机回环 HTTP/SSE 调 `POST /api/acp/bridge/**`。
- **协议层**：`acp/protocol`（换行分帧，一行一个 JSON-RPC 2.0 报文；方法名 / 错误码 / 版本常量集中在 `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion`，**业务代码不写字面量**）。
- **会话与名额**：`AcpServerSessionRegistry` 用 `Semaphore(N)` 限流（`codecraft.acp.max-active-sessions`，默认 **3**，值由 `POST /api/acp/bridge/handshake` 下发）；超限 → `-32002`「当前 ACP 会话数已达上限（3）」，已有会话不受影响；单会话 `IDLE/RUNNING/CLOSED` 状态机，忙时再 `session/prompt` → `-32001`。
- **会话归属**：内部会话 `conversation.agent_type='acp_session'`（对话历史 SQL 已排除，不进侧栏）；归属用户 = `admin`（`UserMapper.selectByUsername("admin")`）；`AcpBridgeController` 建会话时先预检名额，**记录写失败会回滚刚建的内部会话行**（`ConversationService.deleteConversation` 门面）。
- **工具白名单**：`AcpServerConfigService` 维护一条内置 `agent_config` 行（名称 `ACP 会话（内置）`、`is_builtin=1`），`tool_names` 就是白名单；`agent` 域在 `listByUser` / `listAllEnabled` / `AgentInvokeServiceImpl#resolveAgent` 按 `sys_config['acp.server.agent-config-id']` **按 id 排除**（它不得出现在智能体列表 / 默认候选 / 定时任务 / 技能作用域 / 委托目标五处选择器）。
- **权限（零改造复用）**：复用既有 `PendingQuestion` 机制 —— `chat/service/PendingQuestionService` 是 `/api/deepseek/answer` 与 `POST /api/acp/bridge/permission/{uuid}/answer` 的**同一实现**；`session/request_permission` **只提供 `allow_once` / `reject_once`**，桥端点的 `action` 白名单只接受 `approve` / `reject`，`approve_all` 直接 400（会话级放行会拆掉「越界必确认」）；权限档位只有 `manual`（默认）/ `readonly`（无 auto），映射函数 `AcpPermissionLevels.toChatPermissionLevel`（`readonly → "read"`，未知档位抛异常）；`executionMode` 固定 `manual`。
- **启动维护**：`AcpStartupMaintenance`（`ApplicationRunner`，`LOWEST_PRECEDENCE`）启动时把遗留 `RUNNING` 记录置 `FAILED`（「应用已重启，会话未正常结束」）并按 `acp.session.retention-max`（200）/ `retention-days`（30）裁剪。
- **闸门（唯一）**：`sys_config.acp.server.enabled`（默认 `false`，ACP 管理页「对外提供」开关，即时生效）——关闭时握手不发令牌并返回可读原因，除握手外的桥端点一律 403（已发出的旧令牌也不作数）；三个桥相关 bean 常驻注册，不再由配置开关决定是否创建。
- **方向 B（CodeCraft 作为 ACP Client 调外部 ACP Agent）**：**已实现（二期，2026-12-17）**。
  - 配置表 `acp_agent_config`（启动命令 / 参数 / 环境变量（密钥永不回显）/ 工作目录 / 权限档位 MANUAL·AUTO / 连接与单任务超时 / 启停 / 自动连接 / `last_child_pid`）；
  - 连接：`AcpClientManager`（六态 `AcpConnectionState`：DISABLED / IDLE / CONNECTING / CONNECTED / FAILED / DISCONNECTING，状态机唯一判定）+ 6 类失败 `AcpFailureKind`（`AcpClientHandshake.classify` 是唯一产出方）；子进程 `ProcessBuilder(List)` 永不经 shell；**专用有界线程池** `AcpClientExecutors`（`acp-client-io` 定长 / `acp-client-writer` 1 + 队列 256 / `acp-client-timer` 1，**惰性创建**）；读循环**永不阻塞等审批**（反向请求挂起，回调线程再写回）；孤儿进程三段兜底（PID 落库 + `AcpProcessGuard.sweep()` 启动扫描 + 关闭回收）；
  - 反向请求：`AcpPermissionGate`（判定表唯一实现 —— 工作目录内且非受保护目录的**读**两档位均自动通过并留痕；目录外读 / 受保护目录读 / 写 / 终端 / 权限请求一律人工确认；**写文件与 terminal 不提供「本次任务内始终允许」**，该选项只给 permission 类、按 callId 生效、任务终态清除）；`AcpFsHandler`（写文件 2MB 上限）、`AcpTerminalHandler`（命令永不经 shell、每次确认、随任务回收）；审批走 `SubAgentApprovalService` 薄门面（复用 `PendingQuestionStore` + `ask_user` SSE，**不阻塞**）；
  - 委托：`agent` 域 `AgentInvokeServiceImpl#resolveAgent` 未命中内部智能体 → `ops.AcpAgentConfigService.findDelegatable` → 落 `agent_invoke_log`（`target_kind='ACP_AGENT'` + `target_acp_config_id`，`target_agent_config_id` 为 NULL ⇒ **不享受「委托即授权」豁免**）→ `ops.AcpAgentInvokeService` 提交；终态由 `AgentInvokeService.completeExternalInvoke` 回写；
  - 进度：`agent` 域 `SubAgentProgressService`（**`delegate_progress` 唯一发射点**，既有内部心跳也下沉到它）；外部任务带可选 `phase` / `textDelta`，事件名与旧字段不变（**不用** `SubAgentStreamHub`）。

## 5. 数据表

| 表 | 说明 |
|---|---|
| `sys_user` | 用户（密码 MD5 32 位、角色、状态、头像等） |
| `sys_role` / `sys_menu` / `sys_role_menu` | 角色、菜单、角色-菜单关联 |
| `sys_config` | 键值配置 |
| `schedule_task` | 定时任务（cron、目标、统计、下次执行时间） |
| `mcp_server` | MCP 外部服务器配置（type / url / command / headers / tool_prefix / 权限档位 / 启用与自动注册） |
| `acp_session_record` | ACP 会话记录（方向 A）：`session_key`（唯一）/ 客户端名与版本 / `work_dir` / `message_count` / `tool_call_count` / `result_status`（RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED）/ `result_reason` / `conversation_id` / `started_at` / `ended_at`；**只留计数与原因，不落提示词与工具输出原文**；`conversation_id` 故意不建外键（会话清理后记录要保留） |
| `acp_agent_config`（二期） | 外部 ACP Agent 配置（方向 B）：`name`（唯一）/ `command` / `args` / `env`（JSON；**密钥永不回显**）/ `work_dir` / `permission_level`（MANUAL / AUTO）/ `connect_timeout_sec` / `task_timeout_sec` / `enabled` / `auto_connect` / `last_status` / `last_child_pid`；`agent_invoke_log` 同期新增 `target_kind` 与 `target_acp_config_id` 两列（外部委托复用同一张调用记录表） |

## 6. 配置

| 键 | 说明 |
|---|---|
| `codecraft.mcp.server.enabled` | 是否暴露 MCP Server（默认 `false`） |
| `codecraft.mcp.server.path` | 端点路径（默认 `/mcp`） |
| `codecraft.mcp.server.auth-token` | 非空时校验 `X-API-Key`；空 = 仅回环可访问 |
| `codecraft.mcp.server.exposed-tools` | 工具白名单（空 = 默认只读集，`"*"` = 全部） |
| `codecraft.acp.max-active-sessions` | 方向 A 同时活跃会话上限（默认 **3**；handshake 下发给桥进程） |
| `codecraft.acp.permission-timeout-sec` | 等外部客户端回答权限请求的超时（默认 120） |
| `codecraft.acp.heartbeat-timeout-sec` | 桥进程与后端 SSE 断连判定（默认 30） |
| （方向 B，二期已使用）`codecraft.acp.max-connections` / `client-io-threads`（默认 8）/ `client-write-queue`（默认 256）/ `reverse-request-timeout-sec`（默认 120，反向请求等审批超时） | 方向 B 的连接与线程池参数 |

`sys_config` 运行时键（页面可改、即时生效）：`acp.server.enabled`（默认 false，即 ACP 管理页「对外提供」开关 —— 方向 A 的唯一闸门）、`acp.server.tool-whitelist-mode`（`READONLY_SET` / `SPECIFIED` / `ALL`）、`acp.server.tool-whitelist`（JSON 数组）、`acp.server.allowed-dirs`（JSON 数组）、`acp.server.permission-mode`（`manual` / `readonly`）、`acp.server.agent-config-id`（内置 ACP 智能体 id）、`acp.session.retention-max`（200）、`acp.session.retention-days`（30）。外部 ACP Agent 的配置则全部落在 `acp_agent_config` 表（不走 sys_config）。

## 7. 依赖与协作

- 允许依赖（`ops` 行）：`chat`（定时任务调 `DeepSeekService`）、`conversation`、`agent`、`llm`、`cost`、`tool`、`workspace`、`datasource`、`knowledge`、`p2p`、`platform`（依赖面最广；p2p 目前无直接引用）。
- 被依赖：`chat` / `agent` / `llm` / `conversation` / `tool` / `workspace` / `asset` / `datasource` / `knowledge` / `p2p` 等（`ConfigService`、`McpServerService` 等门面）。

## 8. 测试

| 测试 | 关注点 |
|---|---|
| `ops/mapper/OpsMapperXmlTest` | 7 个 Mapper XML 与接口一致 |
| `ops/controller/AppearanceControllerTest` | 背景上传 / 删除 / 读取 |
| `ops/service/LogServiceSearchTest` | 日志日期 / 搜索 / 尾部读取 |
| `ops/support/BackgroundStoreTest` | 背景存储边界 |

## 9. 改动注意

- **同类自调用不能用 `@Transactional`**（`ScheduleTaskScheduler` 已改用 `TransactionTemplate`），LLM 调用永远放事务外；
- Token 与随机码是本地 Caffeine 缓存（不是真 Redis）；有效期 7200s / 60s，改缓存要在 `TokenStore` 统一改；
- MCP Server 侧 `setAsyncSupported(true)` 必须保留；未配置 `auth-token` 仅限回环访问；
- MCP 配置的 `headers` 绝不出现在 VO / 日志中，更新时 null 保持原值；
- 外部 MCP 工具名必须带前缀（防与内置工具冲突）；权限元数据走动态注册，注销时同步 `unregister`；
- `reset-data` 是危险操作：新增业务表时要同步补进清理范围，并保持管理员权限校验；
- ACP 桥进程侧（`acp/protocol`、`acp/server`）**不得引容器框架**（`NoSpringImportTest` 扫描 `org.springframework.` 字面量）；桥进程所需限额 / 超时全由 handshake 下发，**不要在那里读 yml**；
- ACP 权限请求的 options **只能是 `allow_once` / `reject_once`**，`approve_all` 在桥端点被白名单拒 —— 不要为了「好用」把「始终允许」加回来（会拆掉越界必确认）；
- 内置 ACP 智能体（`is_builtin=1`）的隐藏靠 `sys_config['acp.server.agent-config-id']` **按 id 排除**，不要改用 `is_builtin`（既有可见的内置「AI 助手」也是 1）；
- `acp_session_record.updateResult` 的每个字段都是 `COALESCE(#{x}, x)`：同一句既被「只更计数」也被「只落终态」用到，去掉 COALESCE 会把另一列刷成 NULL。
- `CodeCraftMcpServer.SERVER_VERSION` 发版时手工同步。
