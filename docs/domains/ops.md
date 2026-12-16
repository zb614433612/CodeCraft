> 🌐 English Version：[🇬🇧 OPS_EN](./ops_EN.md)

# ops 域 — 运维与平台接入（用户 · 配置 · 定时任务 · MCP · 备份 · 日志）

> 版本：v5.1.1 ｜ 更新：2026-12-17
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`ops` 行）

---

## 1. 一句话

ops 是**系统管理与平台接入域**：登录与 Token、用户 / 角色 / 菜单权限、系统配置、外观与头像存储、日志查询、定时任务调度、**MCP 双向接入**（作为 Client 连外部 MCP Server；作为 Server 暴露内置工具）、数据导出 / 导入 / 重置。它是依赖面最广的域，也是**唯一被允许依赖 p2p 的域**（目前尚未直接引用）。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `UserController`、`RoleController`、`MenuController`、`ConfigController`、`LogController`、`AppearanceController`、`AvatarController`、`ScheduleTaskController`、`McpServerController`、`SystemController` | 10 个控制器共 53 个端点 |
| `service` | `UserService`、`MenuService`、`RoleService`、`ConfigService`、`LogService`、`ScheduleTaskService`、`McpServerService`、`DataTransferService`（前 7 个 + DataTransfer 共 8 个） | 门面 |
| `service/impl` | 对应实现（`LogService` 是直接 @Service 的无接口类） | — |
| `support` | `ScheduleTaskScheduler`、`UserInitializer`、`AvatarStore`、`BackgroundStore` | 定时调度、启动初始化、头像与背景本地存储 |
| `mcp/client` | `McpClientManager`、`McpConnection`、`McpToolAdapter` | 连外部 MCP Server，把外部工具包装为本项目 `Tool` |
| `mcp/server` | `CodeCraftMcpServer`、`McpAuthFilter`、`McpServerProperties`、`McpToolHandler` | 把内置工具以 Streamable HTTP 暴露给 MCP 客户端 |
| `mapper` | `UserMapper`、`RoleMapper`、`MenuMapper`、`RoleMenuMapper`、`SysConfigMapper`、`ScheduleTaskMapper`、`McpServerMapper` | SQL 在 `resources/mapper/ops/`（7 个 XML） |
| `model` | entity：`User`、`Role`、`Menu`、`RoleMenu`、`SysConfig`、`ScheduleTask`、`McpServerConfig`；dto：`LoginRequest`、`LoginResponse`、`GetRandomCodeRequest`；vo：`McpServerVO` | — |

## 3. 对外接口（10 个控制器）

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
| `/api/system` | `POST /reset-data`、`GET /version`、`GET /data-stats`、`GET /export-data`、`POST /import-data` | 重置数据（危险）、版本信息、数据统计、备份导出 / 导入 |

## 4. 核心链路

### 4.1 登录、随机码与 Token

- `POST /api/user/random-code` 生成 **4 位随机码**，有效期 **60 秒**；登录请求 = 用户名 + 前端 MD5 后的密码 + 随机码；
- Token 与随机码都存 `util.TokenStore`（**Caffeine 内嵌缓存，替代 Redis**；注释里的「Redis」是历史叫法）：token 有效期 **7200 秒**、验证码 60 秒、token 缓存上限 10000；
- `UserServiceImpl` 同时实现 `TokenAuthenticator`（给 `TokenAuthenticationFilter` 校验并往请求属性写 `userId` / 角色）；
- 注销使 token 失效；修改密码 / 禁用用户时按 `userId → token 集合` 批量失效；
- 首次启动由 `UserInitializer`（`CommandLineRunner`）调 `userService.ensureTable()` + `createDefaultAdminIfNotExists()`（默认管理员 `admin` / `123456`）。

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
- `SERVER_VERSION = "5.1.1"` 需随发版手工同步（见 `docs/RELEASE_CHECKLIST.md`）。

### 4.9 数据备份与重置（`DataTransferService` / `SystemController`）

- 7 个可导出类别，**顺序 = 导出顺序 = 导入顺序**（父表在前）：`llmProvider`（llm_provider）、`agent`（agent_config）、`skill`（skill）、`chat`（conversation + conversation_message + conversation_compaction）、`lesson`（lesson + lesson_rule）、`mcp`（mcp_server）、`dbConnection`（db_connection）；
- 导入：按类别顺序、行级 upsert（同 id 覆盖、新 id 追加，不清空现有数据），最后重置自增序列；**导入后刷新 LLM Provider 缓存**；
- `/api/system/export-data`（文件含敏感凭证，需妥善保管）、`/import-data`、`/data-stats`（7 类行数统计）、`/version`（版本与运行环境，登录用户可读）；
- `/api/system/reset-data`：清空全部业务数据并恢复出厂基础数据，同时删快照、日志、P2P 接收文件、附件暂存目录——**危险操作，需管理员权限**。

## 5. 数据表

| 表 | 说明 |
|---|---|
| `sys_user` | 用户（密码 MD5 32 位、角色、状态、头像等） |
| `sys_role` / `sys_menu` / `sys_role_menu` | 角色、菜单、角色-菜单关联 |
| `sys_config` | 键值配置 |
| `schedule_task` | 定时任务（cron、目标、统计、下次执行时间） |
| `mcp_server` | MCP 外部服务器配置（type / url / command / headers / tool_prefix / 权限档位 / 启用与自动注册） |

## 6. 配置

| 键 | 说明 |
|---|---|
| `codecraft.mcp.server.enabled` | 是否暴露 MCP Server（默认 `false`） |
| `codecraft.mcp.server.path` | 端点路径（默认 `/mcp`） |
| `codecraft.mcp.server.auth-token` | 非空时校验 `X-API-Key`；空 = 仅回环可访问 |
| `codecraft.mcp.server.exposed-tools` | 工具白名单（空 = 默认只读集，`"*"` = 全部） |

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
- `CodeCraftMcpServer.SERVER_VERSION` 发版时手工同步。
