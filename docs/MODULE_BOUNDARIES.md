# 后端模块边界与域间依赖矩阵

> 版本：草案 v1 | 生成：2026-12-11 | 状态：**待评审，未落地**
> 定位：本文是「允许的域间依赖」的**唯一依据**，依赖守卫（ArchUnit 测试或 CI 脚本）按本文校验。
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
| `platform` | 平台基础 | `<root>/platform` |

`<root>` = `com.example.agentdeepseek`（迁移后保持启动类所在包不变）。

---

## 2. 依赖矩阵

行 = 调用方，列 = 被调用方；`✓` 允许（仅经门面接口），`—` 禁止，`✓*` 允许但需评审（潜在双向依赖）。

| 调用方 ↓ / 被调 → | chat | conv | agent | llm | cost | tool | workspace | git | asset | datasource | knowledge | ops | p2p | platform |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **chat** | — | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ |
| **conversation** | — | — | — | — | — | — | — | — | ✓* | — | — | — | — | ✓ |
| **agent** | — | ✓ | — | ✓ | — | ✓ | ✓ | — | ✓ | — | ✓ | ✓ | — | ✓ |
| **llm** | — | — | — | — | — | — | — | — | — | — | — | ✓* | — | ✓ |
| **cost** | — | ✓ | — | ✓* | — | — | — | — | — | — | — | — | — | ✓ |
| **tool** | — | — | ✓ | — | — | — | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ |
| **workspace** | — | — | — | — | — | ✓* | — | ✓ | — | ✓ | ✓* | ✓ | — | ✓ |
| **git** | — | — | — | — | — | — | ✓ | — | — | — | — | ✓ | — | ✓ |
| **asset** | — | — | — | ✓* | — | — | ✓ | — | — | — | — | ✓ | — | ✓ |
| **datasource** | — | — | — | — | — | — | — | — | — | — | — | ✓ | — | ✓ |
| **knowledge** | — | — | — | ✓* | — | ✓* | ✓ | — | — | — | — | ✓ | — | ✓ |
| **ops** | — | ✓ | ✓ | ✓ | ✓ | — | ✓ | — | — | ✓ | ✓ | — | ✓ | ✓ |
| **p2p** | — | ✓ | ✓ | — | — | — | — | — | — | — | — | ✓ | — | ✓ |
| **platform** | — | — | — | — | — | — | — | — | — | — | — | — | — | — |

要点：

- **`platform` 不依赖任何业务域**（只被依赖）；
- **`chat` 是唯一允许「广泛依赖」的域**（编排者角色），但只能依赖他人的门面接口；
- **`tool` 不依赖 `chat`**，避免引擎与工具互相咬死；
- `✓*` 标记的依赖需在评审时书面说明理由，避免演化成双向耦合。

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

> **已落地说明（2026-12-11）**：实际采用**零依赖**方案 —— `src/test/java/com/example/agentdeepseek/architecture/ModuleBoundaryTest.java` 用 JDK 自带 API 扫源码，**未引入 ArchUnit**（遵循 `AGENTS.md`「不允许引入与现有能力重复的新库」）。默认报告模式，`-Dmodule.boundary.strict=true` 开启拦截；豁免清单在同包 `ModuleBoundaryAllowlist`（结构化常量，每条含规则码 / 路径 / 原因 / 计划移除批次），报告输出 `target/module-boundary-report.txt`。
> 当前覆盖规则：R1 控制器禁引数据访问层、R2 跨域禁引他域 mapper / impl、R3 数据访问层禁引服务层、R4 数据访问接口禁写 SQL 注解、R5 实现类必须在 `impl` 子包。R2 只对「已迁入域包的 mapper / impl」生效，未迁移的顶层包不参与判定（随批次推进自动生效）。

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

## 6. 待评审项

1. 控制器层跨域调用：统一走「本域服务中转」还是「直接调对域门面」（本文件第 3 节规则 1 第 2 条）；
2. `✓*` 六处依赖的书面理由；
3. 守卫选型：ArchUnit vs 脚本；
4. 门面标注方式：注解 `@DomainApi` vs 目录约定 vs 接口命名约定；
5. XML 放置位置：`resources/mapper/<域>/`（推荐） vs 与接口同目录镜像；
6. 注解 SQL 存量迁移节奏：按域分批（推荐） vs 一次性全量。