# 后端模块边界与域间依赖矩阵

> 版本：v1.1（已落地） | 更新：2026-12-15 | 状态：**生效中（守卫按本文矩阵校验）**
> 定位：本文是「允许的域间依赖」的**唯一依据**：`ModuleBoundaryTest` 直接解析本文第 2 节矩阵校验源码 import，**文档即守卫数据源**（不再另存 Java 矩阵，避免双份漂移）。
> 配套：[ARCHITECTURE_REVIEW.md](./ARCHITECTURE_REVIEW.md)（模块划分与迁移路线）

---

## 1. 域标识

| 代码 | 域 | 所在包（目标） |
|---|---|---|
| `chat` | 对话引擎 | `<root>/chat` |
| `conversation` | 会话消息 | `<root>/conversation` |
| `agent` | 智能体与协作 | `<root>/agent` |
| `llm` | 模型接入 | `<root>/llm` |
| `cost` | 成本用量 | `<root>/cost` |
| `tool` | 工具系统 | `<root>/tool` |
| `workspace` | 项目工作区 | `<root>/workspace` |
| `git` | Git | `<root>/git` |
| `asset` | 文件资产 | `<root>/asset` |
| `datasource` | 外部数据源 | `<root>/datasource` |
| `knowledge` | 知识与成长 | `<root>/knowledge` |
| `ops` | 运维与接入 | `<root>/ops` |
| `p2p` | 设备互联 | `<root>/p2p` |
| `platform` | 平台基础（`common` / `config` / `util` / `filter`） | `<root>/common` 等 |

`<root>` = `com.example.agentdeepseek`（迁移后保持启动类所在包不变）。

---

## 2. 依赖矩阵

行 = 调用方，列 = 被调用方；`✓` 允许（仅经门面接口），`—` 禁止，`✓*` 允许但需评审（潜在双向依赖）。

| 调用方 ↓ / 被调 → | chat | conv | agent | llm | cost | tool | workspace | git | asset | datasource | knowledge | ops | p2p | platform |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **chat** | — | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ |
| **conversation** | — | — | ✓* | — | ✓* | — | — | — | ✓* | — | — | — | — | ✓ |
| **agent** | ✓* | ✓ | — | ✓ | — | ✓ | ✓ | — | ✓ | — | ✓ | ✓ | — | ✓ |
| **llm** | — | — | — | — | — | — | — | — | — | — | — | ✓* | — | ✓ |
| **cost** | — | ✓ | — | ✓* | — | — | — | — | — | — | — | — | — | ✓ |
| **tool** | — | ✓ | ✓ | — | — | — | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ |
| **workspace** | — | ✓* | — | ✓* | — | ✓* | — | ✓ | — | ✓ | ✓* | ✓ | — | ✓ |
| **git** | — | — | — | — | — | — | ✓ | — | — | — | — | ✓ | — | ✓ |
| **asset** | — | — | — | ✓* | — | — | ✓ | — | — | — | — | ✓ | — | ✓ |
| **datasource** | — | — | — | — | — | — | — | — | — | — | — | ✓ | — | ✓ |
| **knowledge** | — | — | — | ✓* | — | ✓* | ✓ | — | — | — | — | ✓ | — | ✓ |
| **ops** | ✓* | ✓ | ✓ | ✓ | ✓ | ✓* | ✓ | — | — | ✓ | ✓ | — | ✓ | ✓ |
| **p2p** | ✓* | ✓ | ✓ | — | — | — | — | — | — | — | — | ✓ | — | ✓ |
| **platform** | — | — | — | — | — | — | — | — | — | — | — | — | — | — |

要点：

- **`platform` 不依赖任何业务域**（只被依赖）—— 守卫把 `common` / `config` / `util` / `filter` 统一映射为 `platform` 行校验，越界即失败；
- **`chat` 是唯一允许「广泛依赖」的域**（编排者角色），但只能依赖他人的门面接口；
- **`tool` 不依赖 `chat`**，避免引擎与工具互相咬死（现存少量跨域引用已列入守卫基线白名单，只减不增）；
- `✓*` 标记的依赖需书面说明理由，避免演化成双向耦合。

### 2.1 `✓*` 依赖的书面理由（批次 19 评审）

| 依赖 | 理由 |
|---|---|
| `conversation → agent` | 删除会话时级联清理子 Agent 委托日志，只经 `AgentInvokeService` / `SubAgentQueryService` 门面（构造器 `@Lazy` 注入，不碰实现与 mapper） |
| `conversation → cost` | 删除会话时级联清理该会话的成本明细，只经 `TokenUsageService` 门面 |
| `conversation → asset` | 删除会话时清理文件引用/资产（`FileAssetService` 门面） |
| `agent → chat` | 跨智能体委托/子 Agent 调用对话引擎流式入口（`streamAgentDelegation(AgentDelegationCommand)` 门面）；与 `chat → agent` 构成已知编排双向依赖，批 15 已将 req 对象换成 agent 域命令 DTO |
| `workspace → conversation` | 快照接口读取每轮提问原文，只经 `ConversationService.getUserPromptMapByTurnIds` 门面（返回 `Map`，不暴露 conversation 的 VO） |
| `workspace → llm` | FIM 补全读取 Provider 配置（`ProviderConfigService` 门面）；与 `llm` 无反向依赖 |
| `workspace → tool` / `workspace → knowledge` | 构建命令查找 Shell 依赖 tool 域支撑；项目上下文/知识联动走门面（历史已批准的 `✓*`） |
| `cost → llm` | 用量解析/定价配置属 llm 域能力（`TokenUsageParser`、`TokenPricingConfig`），cost 通过 llm 域类计算成本 |
| `llm → ops` | 模型接入读取运维侧配置/状态的门面（历史已批准的 `✓*`） |
| `asset → llm` | 文件视觉/摘要调用 llm 域客户端能力（llm 门面/支撑） |
| `knowledge → llm` | 经验总结/归一化调用 llm 域客户端能力 |
| `knowledge → tool` | 技能工具清单校验依赖 tool 域元数据 |
| `ops → chat` | 定时任务到点触发对话引擎执行（`DeepSeekService` 门面） |
| `ops → tool` | MCP 接入向 `ToolRegistry` / `ToolPermissionRegistry` 注册/注销工具（tool 域对外契约） |
| `p2p → chat` | P2P 收到远端 Agent 调用时走 chat 对话门面（`DeepSeekService.streamChat` + `PendingQuestionStore` 审批门面） |
| `tool → conversation` | 2026-12-17 新增（矩阵里为 `✓`）：统一截断的原文存档（`ToolResultRawService` 门面）与历史工具调用查询（`ConversationService` 门面）；conversation 不依赖 tool，无双向依赖 |

### 2.2 域内结构特例（评审记录）

- **`tool` 域根 = 扩展 SPI 公开契约区**：`Tool` / `InternalTool` / `ToolException` / `PermissionContext` / `ToolRegistry` / `ToolExecutor` / `ToolInitializer` / `ExecutionTokenManager` 被 agent / chat / ops 直接引用；若下沉 `support/` 会与「跨域禁引 support」冲突，故保留在域根并视作 tool 域公开 API；工具实现一律在 `tool/impl/`。
- **`p2p` 按技术链路细分**：`address` / `auth` / `connection` / `message` / `protocol` / `security` / `signaling` / `service` 等；其余域统一 `controller/service/impl/model/mapper/support`。
- **特例：无 mapper 的域**：`chat`（会话持久化全走 conversation 域门面）、`tool` / `git` / `workspace`（无本域数据表）。
- **`llm` 子包**：`profile`（平台档案/能力规格）、`support/pricing`（峰谷计价与节假日表，由原 `config/pricing` 归位）。

---

## 3. 三条硬规则

### 规则 1：分层单向

```
controller → service → mapper
```

- `**/controller/**` 禁止 import `**/mapper/**`；
- `**/controller/**` 禁止 import 其他域的 `**/service/**`（跨域必须经本域服务中转，或在控制器层直接调对域门面 —— 二选一，评审确定后统一，不并存）；
- `**/mapper/**` 禁止 import 任何 `**/service/**`；
- `**/service/**` 下只允许「接口 + `impl` 子包」：实现类不得与接口同包，且类名必须 `XxxServiceImpl`；
- `**/mapper/**` 下的接口**禁止出现 SQL 注解**（`@Select` / `@Insert` / `@Update` / `@Delete` / `@*Provider`），SQL 必须落在 `src/main/resources/mapper/**/*.xml`（守卫需检查注解存在性，而不只是 import）。

### 规则 2：跨域只走门面

- 允许：`B.service` 中被标注为门面的接口（约定：接口 Javadoc 标注 `@DomainApi`，或统一放在 `B/service/` 下且不以 `Impl` 结尾）；
- 禁止：`B.service.impl.**`（实现类一律在 `impl` 子包）、`B.mapper.**`、`B.support.**`、`B.controller.**`；
- `B.model.**` 仅允许引用被显式标注为「跨域契约」的出参类型。

### 规则 3：核心依赖倒置

- `chat` 依赖 `tool` / `llm` / `knowledge` 的**接口**；
- `chat` 不得 import 上述域的实现类或支持类；
- 各域不得为「方便」直接 new 引擎内部对象。

---

## 4. 守卫落地方式（P0 产出）

### 4.1 ArchUnit 方案（推荐）

> **已落地说明（2026-12-11，2026-12-15 批次 19 更新）**：实际采用**零依赖**方案 —— `src/test/java/com/example/agentdeepseek/architecture/ModuleBoundaryTest.java` 用 JDK 自带 API 扫源码，**未引入 ArchUnit**（遵循 `AGENTS.md`「不允许引入与现有能力重复的新库」）。批次 13 收官后**默认严格**（已挂进构建：pom property `module.boundary.strict=true` + surefire `systemPropertyVariables`，`mvn test` 有未豁免违规即失败；排查时可 `-Dmodule.boundary.strict=false` 回报告模式）；豁免清单在同包 `ModuleBoundaryAllowlist`（结构化常量，每条含规则码 / 路径 / 原因 / 计划移除批次），报告输出 `target/module-boundary-report.txt`。
> 当前覆盖规则：
> - **R1** 控制器禁引数据访问层；
> - **R2** 跨域禁引他域 `mapper` / `service.impl` / `support` / `controller`；
> - **R3** 数据访问层禁引服务层；
> - **R4** 数据访问接口禁写 SQL 注解；
> - **R5** 实现类必须在 `impl` 子包；
> - **R6** 跨域依赖必须在本文第 2 节矩阵登记（含 `platform` 行 —— 平台基础依赖任何业务域直接失败）。
> 矩阵解析失败/缺行/缺列时测试直接抛错失败，不静默放过。存量债务（矩阵未登记的互引、跨域 support 引用）已列入 `ModuleBoundaryAllowlist` 基线，**只减不增**。

在 `src/test/java` 下新增 `ModuleBoundaryTest`，用 3 个规则类对应上面三条规则 + 一张允许依赖矩阵表；测试失败信息需打印「违规源包 → 违规目标包 + 类名」，便于直接修。

注意：`AGENTS.md` 已记录「`mvn test` 曾出现显示成功但执行 0 个测试」，因此必须：

- 启用 surefire 报告并在构建日志中确认测试数量非 0；
- 或改为在 CI 里单独执行该测试类并断言「执行数 ≥ 1」。

### 4.2 轻量脚本方案（备选，零依赖）

扫描所有 `*.java` 的 `import` 语句，提取包名，按本文件第 2 节矩阵比对；命中禁止项即打印并退出码 1。适合不想引入新依赖的场景。

### 4.3 守卫的「白名单」原则

- 只允许**逐步收紧**：迁移期间对尚未搬迁的旧包按目录白名单豁免，并在白名单条目上写明「待 P2/P3 移除」；
- 禁止永久性豁免；每阶段结束时清理已完成域的白名单条目，否则守卫会退化成摆设。

---

## 5. 新增功能的落位判定顺序

新功能来了，按以下顺序决定放哪里（**禁止**再往 `service/` 根目录加类）：

1. 它是否只是某个已有域的新能力 → 放进该域对应子包；
2. 它是否跨两个域 → 放进**编排者**域（通常是 `chat`），通过门面调用两侧；
3. 它是全新业务领域且有自己的数据表 → 新建域（需先更新本文件第 1、2 节并过评审）；
4. 它是纯技术能力（无业务语义） → `platform/util`；
5. 它涉及表 → 接口放本域 `mapper/`、SQL 放 `resources/mapper/<域>/XxxMapper.xml`，**不许写注解 SQL**；
6. 都套不上 → 停下来先评审，**不要**为了"先跑通"临时塞进根目录。

---

## 6. 评审决议（批次 19 更新）

1. ~~控制器层跨域调用~~：统一走「直接调对域门面」—— 控制器只通过各域 `service/` 接口调用，不跨域直连 mapper/impl/support；
2. ~~`✓*` 依赖书面理由~~：已在上方 2.1 逐项登记（新增 `✓*` 必须同步写理由）；
3. ~~守卫选型~~：零依赖源码扫描（`ModuleBoundaryTest`），矩阵从本文解析；
4. ~~门面标注方式~~：目录约定（`B/service/` 下接口即门面）+ 守卫规则兜底；不再引入 `@DomainApi` 注解；
5. ~~XML 放置位置~~：`resources/mapper/<域>/`（已落地，批次 13 完成 P2P 外置）；
6. ~~注解 SQL 迁移节奏~~：按域分批，已全部外置（白名单清零）。