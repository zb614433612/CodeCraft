> 🌐 中文版：[🇨🇳 OPS](./ops.md)

# ops domain — operations & platform integration (users · config · scheduling · MCP · backup · logs)

> Version: v5.1.0 ｜ Updated: 2026-12-16
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `ops` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

ops is the **system administration and platform integration domain**: login & tokens, user/role/menu permissions, system config, appearance and avatar storage, log queries, scheduled task dispatch, **bidirectional MCP** (as a client to external MCP servers; as a server exposing built-in tools), data export/import/reset. It has the widest dependency surface and is the **only domain allowed to depend on p2p** (not yet referenced directly).

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `UserController`, `RoleController`, `MenuController`, `ConfigController`, `LogController`, `AppearanceController`, `AvatarController`, `ScheduleTaskController`, `McpServerController`, `SystemController` | 10 controllers, 53 endpoints |
| `service` | `UserService`, `MenuService`, `RoleService`, `ConfigService`, `LogService`, `ScheduleTaskService`, `McpServerService`, `DataTransferService` | facades |
| `service/impl` | corresponding implementations (`LogService` is a plain `@Service` without an interface) | — |
| `support` | `ScheduleTaskScheduler`, `UserInitializer`, `AvatarStore`, `BackgroundStore` | scheduling, startup init, avatar/background storage |
| `mcp/client` | `McpClientManager`, `McpConnection`, `McpToolAdapter` | connect to external MCP servers and wrap their tools as local `Tool`s |
| `mcp/server` | `CodeCraftMcpServer`, `McpAuthFilter`, `McpServerProperties`, `McpToolHandler` | expose built-in tools over Streamable HTTP |
| `mapper` | `UserMapper`, `RoleMapper`, `MenuMapper`, `RoleMenuMapper`, `SysConfigMapper`, `ScheduleTaskMapper`, `McpServerMapper` | SQL in `resources/mapper/ops/` (7 XMLs) |
| `model` | entity: `User`, `Role`, `Menu`, `RoleMenu`, `SysConfig`, `ScheduleTask`, `McpServerConfig`; dto: `LoginRequest`, `LoginResponse`, `GetRandomCodeRequest`; vo: `McpServerVO` | — |

## 3. HTTP API (10 controllers)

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
| `/api/system` | `POST /reset-data`, `GET /version`, `GET /data-stats`, `GET /export-data`, `POST /import-data` | reset (dangerous), version, stats, backup export/import |

## 4. Key flows

### 4.1 Login, random code and tokens

- `POST /api/user/random-code` issues a **4-character random code** valid for **60 seconds**; login = username + frontend-MD5 password + random code;
- Tokens and codes live in `util.TokenStore` (**Caffeine in-memory cache replacing Redis**; "Redis" in comments is historical naming): token TTL **7200s**, code 60s, token cache cap 10000;
- `UserServiceImpl` also implements `TokenAuthenticator` (used by `TokenAuthenticationFilter` to validate and inject `userId` / role request attributes);
- logout invalidates the token; changing password / disabling a user invalidates all tokens of that user via `userId → token set`;
- on first start `UserInitializer` (`CommandLineRunner`) calls `userService.ensureTable()` and `createDefaultAdminIfNotExists()` (default admin `admin` / `123456`).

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
- `SERVER_VERSION = "5.1.0"` must be kept in sync manually at release time (see `docs/RELEASE_CHECKLIST.md`).

### 4.9 Data backup and reset (`DataTransferService` / `SystemController`)

- 7 exportable categories, **order = export order = import order** (parents first): `llmProvider` (llm_provider), `agent` (agent_config), `skill` (skill), `chat` (conversation + conversation_message + conversation_compaction), `lesson` (lesson + lesson_rule), `mcp` (mcp_server), `dbConnection` (db_connection);
- import: per category, row-level upsert (same id overwrites, new id appends, nothing cleared), then reset auto-increment sequences; **the LLM provider cache is refreshed afterwards**;
- `/api/system/export-data` (files may contain secrets), `/import-data`, `/data-stats` (row counts for the 7 categories), `/version` (version and runtime, readable by any logged-in user);
- `/api/system/reset-data`: clears all business data and restores factory defaults, plus deletes snapshots, logs, P2P received files and attachment temp dirs — **dangerous, admin only**.

## 5. Tables

| Table | Notes |
|---|---|
| `sys_user` | users (MD5 32-char password, role, status, avatar …) |
| `sys_role` / `sys_menu` / `sys_role_menu` | roles, menus, role-menu mapping |
| `sys_config` | key-value config |
| `schedule_task` | scheduled tasks (cron, target, stats, next run time) |
| `mcp_server` | external MCP server config (type / url / command / headers / tool_prefix / permission level / enabled / auto-register) |

## 6. Configuration

| Key | Notes |
|---|---|
| `codecraft.mcp.server.enabled` | Expose the MCP Server (default `false`) |
| `codecraft.mcp.server.path` | Endpoint path (default `/mcp`) |
| `codecraft.mcp.server.auth-token` | When set, requires `X-API-Key`; empty = loopback only |
| `codecraft.mcp.server.exposed-tools` | Tool whitelist (empty = default read-only set, `"*"` = all) |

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
