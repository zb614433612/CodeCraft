> 🌐 English Version：[🇬🇧 DATASOURCE_EN](./datasource_EN.md)

# datasource 域 — 外部数据库连接（连接配置 · SQL 执行 · 结构浏览）

> 版本：v5.1.3 ｜ 更新：2026-12-17
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`datasource` 行）

---

## 1. 一句话

datasource 域管理用户配置的**外部业务数据库连接**（MySQL / PostgreSQL / H2）：AES-GCM 加密存储密码、出参脱敏；提供连接测试、库表结构浏览与 SQL 执行；AI 的 `execute_sql` 工具按名称 / id 解析连接执行 SQL（不指定时仍连 CodeCraft 自身系统库）。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `DbConnectionController` | `/api/db-connections/**`（9 个端点） |
| `service` | `DbConnectionService`（对外门面） | 增删改查、测试、结构、执行 |
| `service/impl` | `DbConnectionServiceImpl` | 脱敏、归属可见性、校验 |
| `mapper` | `DbConnectionMapper` | SQL 在 `resources/mapper/datasource/DbConnectionMapper.xml` |
| `model` | entity：`DbConnection`；dto：`SqlExecuteRequest`；vo：`DbSchemaVO`、`DbTableColumnsVO`、`SqlExecuteResult` | — |
| `support` | `CredentialCipher`（密码加解密）、`DbConnectionManager`（解析 / 建 URL / 建连）、`SqlExecutor`（检查与执行核心） | 基础设施 |

## 3. 对外接口（`/api/db-connections`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `` | 可见连接列表（系统级 + 本人），出参脱敏 |
| POST | `` | 创建连接（密码加密入库） |
| PUT | `/{id}` | 更新连接（`passwordPlain` 非空才重加密，为空保留原密文） |
| DELETE | `/{id}` | 删除连接 |
| POST | `/{id}/test` | 测试已保存连接（服务端解密已存密码） |
| POST | `/test` | 测试未保存的配置（带 `passwordPlain`） |
| GET | `/{id}/schema` | 库 / 表结构 |
| GET | `/{id}/schema/columns` | 某张表的列明细 |
| POST | `/{id}/execute` | 执行 SQL（管理页，宽松模式） |

## 4. 核心链路

### 4.1 可见性与脱敏

- `user_id = null` 表示**系统级共享**（所有用户可见）；非空为本人专属；
- `list(userId)` 返回系统级 + 本人；
- 所有出参脱敏：`passwordEncrypted` / `passwordPlain` 一律置空，只保留 `hasPassword` 布尔标记。

### 4.2 密码加解密（`CredentialCipher`）

- **AES-256-GCM**（复用 P2P 的 `P2pCrypto`），`db_connection.password_encrypted` 存 Base64；
- 密钥：`application.yml → codecraft.db-connection.credential-key`（Base64 32 字节）；未配置时用内置默认密钥并打告警（生产必须配置）；
- 解密失败返回 null 并告警（密钥变更 / 数据损坏）。

### 4.3 连接管理与建连（`DbConnectionManager`）

- `resolve(ref)`：**纯数字 → 按 id**；否则按**名称**（忽略大小写，`enabled=1` 优先）；命中后把解密后的明文密码临时放入 `passwordPlain`（仅内存，不落库不回显）；
- `buildJdbcUrl(c)`：按 `db_type`（mysql / postgresql / h2）拼 JDBC URL，`extraParams` 作为查询参数附加；
- **按需建连、无连接池**：`execute_sql` 属低频调用，避免连接池泄漏管理；调用方负责获取与关闭连接；
- 测试连接：入参可为未保存配置（带明文）或仅 id（服务端解密）。

### 4.4 SQL 检查与执行（`SqlExecutor`）

**两档检查策略**：

| 模式 | 入口 | 规则 |
|---|---|---|
| 严格（`checkStrict`） | AI 工具 `execute_sql` | **单语句** + SELECT / 写操作白名单 + **5000** 字符上限 |
| 宽松（`checkUi`） | 管理页「执行 SQL」 | 允许任意语句与**多条语句**（分号分隔）+ **20000** 字符上限 |

- 写操作关键字：`INSERT / UPDATE / DELETE / REPLACE / CREATE / ALTER / DROP / TRUNCATE / MERGE / GRANT / REVOKE`；首关键字分类为 `SELECT` / `WRITE` / `UNKNOWN`（宽松模式不拦 `UNKNOWN`）；
- 检查失败原因枚举：`EMPTY / TOO_LONG / MULTIPLE_STATEMENTS / UNKNOWN_TYPE`；
- **执行方式**：应用层按「非引号内分号」拆句 + 逐条执行——不依赖驱动的多语句能力，H2 / MySQL / PostgreSQL 行为一致，每条语句的结果与错误定位独立；
- 单条 SELECT 且**无显式 LIMIT** 时自动追加 LIMIT（多取一行用于截断探测）；
- 结果集按 `maxRows` 截断（`setMaxRows` 下压 + 读取层兜底）：默认 200、上限 1000；
- 语句执行超时 30 秒（防长查询占住连接）；底层异常包装为 `SqlExecutionException`，保留原始消息供上层转用户提示。

### 4.5 工具侧接入

- `resolveForTool(ref)`：按 id 或名称取连接（**含明文密码，仅供建连使用，不得外泄**）；
- AI 工具 `execute_sql`（在 tool 域）复用 `datasource.support`（`DbConnectionManager` / `SqlExecutor`），走 `checkStrict`；未传 `connection` 参数时连 CodeCraft 自身系统库。

## 5. 数据表

| 表 | 关键字段 |
|---|---|
| `db_connection` | `name`（`execute_sql` 的 connection 参数，如「订单库」）、`db_type`（mysql / postgresql / h2）、`host`、`port`、`database_name`（h2 file 模式为 `.mv.db` 路径）、`username`、`password_encrypted`（AES-GCM，不回显）、`extra_params`、`enabled`、`user_id`（null = 系统级共享）、`created_at` / `updated_at` |

## 6. 配置

| 键 | 说明 |
|---|---|
| `codecraft.db-connection.credential-key` | 密码加密密钥（Base64 32 字节；缺省用内置默认密钥并告警） |

## 7. 依赖与协作

- 允许依赖（`datasource` 行）：`ops`、`platform`。
- 现状例外（守卫豁免基线，只减不增）：`datasource/support/CredentialCipher.java` 引用 `p2p.security.P2pCrypto`（R6，待收口为共享加密工具）；`tool` 的 `execute_sql` 直接复用 `datasource.support`（R2_SUPPORT / R6，待 datasource 门面收口）。
- 被依赖：`tool`（`execute_sql`）、`ops`、`workspace` 等。

## 8. 测试

| 测试 | 关注点 |
|---|---|
| `datasource/mapper/DbConnectionMapperXmlTest` | Mapper XML 与接口一致 |
| `SqlExecutorTest`（位于测试根包 `com.example.agentdeepseek`） | 两档检查、拆句、自动 LIMIT、maxRows 截断 |

## 9. 改动注意

- 密码永不回显（`passwordEncrypted` / `passwordPlain` 必须脱敏），解密失败返回 null；
- 两档检查策略不要合并：严格模式绝不放宽多语句或长度上限；
- 拆句执行是在应用层做的（不是驱动能力），改正则前先看引号处理；
- 自动追加 LIMIT 只针对「单条 SELECT 且无显式 LIMIT」；`maxRows` 上限 1000 别放开太多；
- 无连接池是有意设计；新增调用必须关闭连接，语句 30 秒超时不要调没；
- 任何新增字段的加密/脱敏都要在 `sanitize` 里同步处理。
