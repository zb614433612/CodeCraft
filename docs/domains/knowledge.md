> 🌐 English Version：[🇬🇧 KNOWLEDGE_EN](./knowledge_EN.md)

# knowledge 域 — 经验库 · 技能库 · 项目上下文

> 版本：v5.1.8 ｜ 更新：2026-12-19
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`knowledge` 行）

---

## 1. 一句话

knowledge 域负责三块「记忆与知识」：

1. **踩坑经验库（lesson）**——自动捕获 / 对话复盘 / 弯路提炼 / 语义归一化 → 入库 → 三级确定性检索 + 加权排序 → 反馈闭环；
2. **技能库（skill）**——技能 CRUD、按 Agent 下发、Agent Skills 标准（`SKILL.md`）的导入导出与附件资源；
3. **项目上下文注入**——把 `AGENTS.md` / `CLAUDE.md` 项目说明书与 `.codecraft/tasks/` 任务台账压成紧凑文本，供对话引擎按轮落库注入。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `LessonController`、`SkillController` | `/api/lessons`、`/api/skills` |
| `mapper` | `LessonMapper`、`LessonRuleMapper`、`LessonNormCacheMapper`、`SkillMapper` | SQL 在 `resources/mapper/knowledge/` |
| `model/entity` | `Lesson`、`LessonRule`、`LessonNormCache`、`Skill` | 经验、规则、归一化缓存、技能 |
| `service/lesson` | `LessonRecorder`、`LessonRecordService`(+impl)、`LessonSearchService`(+impl)、`LessonAdminService`(+impl)、`LessonReviewService`、`LessonDetourService`、`LessonNormalizerService`、`LessonRanker`、`DetourSignalDetector`、`DetourBlockParser`、`ErrorCodeDictionary`、`FailureNormalizer`、`QueryAliasExpander` | 捕获 → 复盘 / 弯路 → 归一化 → 检索排序 → 管理 |
| `service/projectcontext` | `ProjectContextProvider`、`ProjectContextConfig`、`AgentsDocService`、`TaskLedgerService` | 项目说明书 + 任务台账注入 |
| `service/skill` | `SkillService`(+impl)、`SkillImportService`(+impl)、`SkillExportService`(+impl)、`SkillAssetService`(+impl) | 技能 CRUD、导入导出、附件 |
| `support` | `SkillCatalogBuilder`、`KeywordSplitter`、`LessonMergeSelector`、`LessonParams`、`OsDetector`、`DetourHintCacheStore` | 技能目录文本、分词、聚类归并、参数比较、环境识别、弯路提示缓存 |

## 3. 对外接口

### 3.1 `/api/lessons`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `` | 分页查询踩坑经验 |
| GET | `/{id}` | 经验详情 |
| GET | `/stats` | 经验库统计（成长看板） |
| GET | `/clusters` | 重复经验组（聚类归并） |
| POST | `/merge` | 归并重复经验组 |
| PUT | `/{id}` | 编辑 / 补全经验 |
| POST | `/{id}/feedback` | 反馈验证结果（有效 / 无效） |
| DELETE | `/{id}` | 删除经验 |

### 3.2 `/api/skills`

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `` | 技能列表 |
| POST | `` | 创建技能 |
| PUT | `/{id}` | 更新技能 |
| GET | `/{id}/assets` | 技能附件目录（scripts / references / assets 文件清单） |
| POST | `/{id}/export` | 导出为标准 `SKILL.md` 目录 |
| POST | `/import` | 从 `SKILL.md` 目录导入 |
| DELETE | `/{id}` | 删除技能 |

## 4. 核心链路

### 4.1 经验实体（`Lesson`）

- 状态：`STATUS_DRAFT=0` / `ACTIVE=1` / `HIDDEN=2`；来源：`auto`（自动捕获）/ `llm` / `manual` / `review`；类型：`FAILURE` / `DETOUR`；
- 字段：`projectKey`（`GLOBAL_PROJECT_KEY = "__global__"` 为全局共享）、`toolName`、`errorCategory`、`errorCode`、`errorSignature`、`symptom`、`rootCause`、`solution`、`paramsJson`、`applicableCond`、`keywords`、`status`、`source`、`hitCount` / `successCount` / `failCount`、`type`、`goal`、`envParams`、`createdAt` / `updatedAt`；
- 自动捕获的草稿解法写 `PLACEHOLDER_SOLUTION`（「自动捕获，解法待 LLM 或人工补充」）。

### 4.2 四条沉淀通道

| 通道 | 类 | 触发 | 要点 |
|---|---|---|---|
| 自动捕获 | `LessonRecorder` | `ToolExecutor` 失败钩子 → `recordAsync` | **ThreadLocal 的 projectKey 必须在调用线程提取**；单线程 + 有界队列（500）+ 丢弃策略，绝不阻塞主流程；`errorCode=UNKNOWN` 或 `category=OTHER` 时再异步触发 LLM 语义归一化兜底 |
| 对话复盘（C2） | `LessonReviewService` | 轮末扫描工具结果失败信号（含「友好提示」类失败） | 异步调 LLM 一次复盘出根因 / 解法 / 适用条件 / 关键词；幂等 `conversationId:turnId`（TTL 2 小时、上限 2000）；与自动捕获草稿同指纹自动合并补全 |
| 弯路通道（C3） | `LessonDetourService` | 轮末与 C2 并列 | `DetourSignalDetector` 扫三类信号（A 用户否定 / B LLM 自述换方案 / C 工具序列辅助）→ 幂等 → 异步 LLM 判定 `worthRecord` 并提炼 `goal / abandonedApproach / abandonReason / adoptedApproach / solution / keywords` → 入库 `DETOUR`（按 goal 维度指纹去重，与 FAILURE 分叉）；配置 `lesson.detour.*` |
| 语义归一化（P0） | `LessonNormalizerService` | 规则通道落空时异步增强草稿 | 缓存 `lesson_norm_cache`（key = md5(toolName\|errorText 前 512)，TTL 7 天）；回写**只补空不覆盖**；规则自学习 `lesson_rule`（同 pattern ≥2 次转正）；产出短码需符合 `SHORT_CODE_RULE`（10 类 category + 「工具域_现象」短码） |

规则通道 `FailureNormalizer` + `ErrorCodeDictionary` 用 `lesson.error-dictionary` 的正则字典（工具 + pattern → 稳定短码 + 类别）把失败文本归一化；`QueryAliasExpander` 做同义词扩展。

### 4.3 检索与排序（`LessonSearchService` + `LessonRanker`）

- **三级确定性漏斗**：硬过滤（工具名 / 错误码归一化对齐 / 类型）→ 参数等值比对 → LIKE 模糊兜底（多词 OR，取 20 条候选按词命中数精排）；
- **不引入向量语义**：经验库前提是「参数差一个值就是两条不同的坑」，字段加权 + 候选集 IDF 足够，零额外依赖；
- 常量：`SEARCH_LIMIT=10`、`RESULT_TOP_K=3`、`FUZZY_SEARCH_LIMIT=20`；
- **排序总分** = 强信号（错误码精确命中 `w-exact-code=3.0`、参数一致 `w-param=2.0`）+ 主信号（相关度 = 字段权重 × 候选集 IDF × 覆盖率，`w-relevance=2.5`；字段权重 现象 3.0 / 标签 2.5 / 目标 2.0 / 根因 1.5 / 解法 1.0）+ 轻量修正（环境兼容 `w-env=0.8`——异环境只降权不淘汰、历史有效率 0.5、新鲜度 0.3、命中量 0.2、本项目加成 0.4）；全部可用 `lesson.ranker.*` 覆盖，`enabled=false` 一键回退旧排序；
- **双通道被动提示**：`SOLUTION`（第一条有解法的经验）与 `HINT`（第一条无解法草稿），两条的 lessonId 必然不同；
- **命中追踪**：检索命中带 `baselineSuccess / baselineFail`（防双重计数），由主循环 `drainSearchHits` 领取后并入反馈闭环。

### 4.4 技能库（`SkillService`）

- 字段：`name`、`description`、`toolNames`、`instructions`、`triggerWords`、`confidence`、`usageCount` / `successCount` / `failCount`、`userId`、`agentType`、`agentConfigId`、Agent Skills 标准字段 `license` / `compatibility` / `metadata`；
- 置信度贝叶斯平滑 `confidence = (success + 1) / (usage + 3)`，低于 0.1 自动淘汰；
- `updateSkill(Long, Skill patch, Long)` 是**补丁语义**：只覆盖非 null 字段（UI 只改许可证不会冲掉执行步骤）；
- `listActiveSkills(userId, agentType)` / `listActiveByAgentConfigId(agentConfigId)` 供对话引擎下发技能；`SkillCatalogBuilder` 生成注入提示词的技能目录文本。

### 4.5 技能导入 / 导出（Agent Skills 标准）

- **导出**（`SkillExportServiceImpl`）：标准 6 个 frontmatter 键 + 项目特有字段全部塞 `metadata`（值必须全是字符串，否则严格校验器会拒）；**frontmatter 用 Jackson YAML 序列化，绝不手拼**（description 里的冒号 / 引号 / 换行会把 YAML 写坏）；导出 `SKILL.md` + `scripts/` `references/` `assets/`；
- **导入**（`SkillImportServiceImpl`）四个已定策略：① 技能名优先 `metadata.codecraft.original_name`，否则 frontmatter `name`；② 重名自动加 `(2)`、`(3)` 后缀；③ 触发词 `metadata.codecraft.trigger_words` 优先，否则从 description 的 `Use when 用户提到：…` 反向解析；④ 置信度 `metadata.codecraft.confidence` 有值原样还原，缺省 0.5；
- **两个安全边界**：只复制 `scripts / references / assets` + 根目录普通文件（**不递归其他子目录**，防误选项目目录把 `node_modules` 抄进来）；跳过隐藏文件（`.env`、`.npmrc`、私钥）；
- 附件资源由 `SkillAssetService` 管理（查看目录清单一类）。

### 4.6 项目上下文注入（`projectcontext`）

`ProjectContextProvider` 是**纯文本生成器**：不碰消息列表、不落库、只产出字符串；注入位置由调用方按数据库 id 顺序固定——同一内容跨轮重建必须落在同一相对位置（位置漂移会让前缀缓存从断点起整段失效）。注入文本带指纹 `<!--pc v=1`。

| 注入源 | 实现 | 要点 |
|---|---|---|
| 项目说明书 `AGENTS.md` / `CLAUDE.md` | `AgentsDocService` | **只读不写**；可预期优先（不语义合并、按配置顺序取第一个，另一个存在时如实告知）；超预算降级为章节清单（最多 20 条，跳过代码围栏内的 `#`）；缓存 50 条；半年未改提示可能过时；读失败一律返回 null 静默跳过 |
| 任务台账 `.codecraft/tasks/` | `TaskLedgerService` | 三个文件：`task_plan.md`（改写）、`progress.md` / `findings.md`（**只追加**）；按域分目录 `.codecraft/tasks/<domain>/`，`_archive/` 归档；`.session` 文件把两次操作对到同一域；三态标记 `- [ ]` / `- [-]` / `- [x]`（长度相同便于前缀截取）；**所有写失败只记日志不抛异常** |

`agentsDocWriteNotice(filePath)` 在 AI 写到说明书文件时返回一句留痕提醒（提醒而不是拦截——无法区分用户指令与擅自修改，选择让它可见）。配置见 `codecraft.project-context.*`（`enabled`、`inject-agents-doc`、`agents-doc-files`、`budget-agents-doc=4000`、`agents-doc-outline-fallback`、`max-file-size`、`inject-task-ledger`、`budget-task-ledger=1200`、`task-archive-days=30`）。

## 5. 数据表

| 表 | 说明 |
|---|---|
| `lesson` | 经验条目（见 4.1 字段） |
| `lesson_rule` | 归一化规则（`text_pattern` → `error_category` + `error_code`；`status` 0 候选 / 1 生效；`hit_count` / `match_hit_count`；`source` llm / manual） |
| `lesson_norm_cache` | 语义归一化结果缓存（`cache_key` → 类别 / 短码 / 根因 / 解法） |
| `skill` | 技能（见 4.4 字段） |

## 6. 配置

| 键 | 说明 |
|---|---|
| `lesson.error-dictionary.*` | 报错文本特征 → 稳定短码 + 类别（含同义词扩展表） |
| `lesson.ranker.*` | 检索排序权重（`enabled`、`w-exact-code`、`w-param`、`w-relevance`、`w-env`、`w-effective`、`w-fresh`、`w-hit`、`w-project`、`fresh-scale-days=240`） |
| `lesson.detour.*` | 弯路通道开关与信号开关（`enabled`、`signal-a` 等） |
| `codecraft.project-context.*` | 项目上下文注入（说明书 + 台账） |

## 7. 依赖与协作

- 允许依赖（`knowledge` 行）：`llm`（经验归一化 / 复盘 / 弯路提炼的 LLM 调用）、`tool`（工具元数据）、`workspace`（项目根 / 文件读取）、`ops`、`platform`。
- 被依赖：`chat`（经验检索注入、项目上下文注入、技能目录）、`tool`（`lesson` 工具）、`agent`（子 Agent 继承项目说明书 / 技能）、`ops`（数据导出类别）、`workspace`、`p2p` 等。

## 8. 测试

| 测试 | 关注点 |
|---|---|
| `knowledge/mapper/KnowledgeMapperXmlTest` | 四个 Mapper XML 与接口一致 |
| `knowledge/service/lesson/impl/LessonRecordServiceImplTest`、`LessonSearchServiceImplTest`、`LessonAdminServiceImplTest` | 记录 / 检索 / 管理 |
| `knowledge/service/projectcontext/AgentsDocServiceTest`、`AgentsDocDedupeTest`、`TaskLedgerServiceTest` | 说明书读取、去重、任务台账 |
| `knowledge/service/skill/SkillImportServiceTest`、`SkillExportServiceTest`、`SkillAssetServiceTest`、`impl/SkillServiceImplTest` | 技能导入导出、附件、CRUD |

## 9. 改动注意

- 自动捕获 / 复盘 / 弯路三条通道都是**异步 + 有界队列 + 丢弃策略**，绝不能改成同步阻塞主流程；`projectKey` 必须在调用线程提取；
- 经验检索不要引入向量或降级成「只按环境兼容排序」（`LessonRanker` 的权重项各对应一次历史缺陷）；
- 归一化回写是「只补空不覆盖」；短码必须守 `SHORT_CODE_RULE`（否则跨通道指纹对不上，同一条坑会出现两条）；
- 技能导出：顶层键只准标准 6 个、项目字段进 `metadata`（且全字符串）；导入只复制标准目录、跳过隐藏文件；
- `AgentsDocService` 只读不写；任务台账所有写失败只记日志；注入文本的 `<!--pc v=1` 指纹与「跨轮同相对位置」不能破坏；
- `LessonDetourService` / `LessonNormalizerService` 类头仍引用已删除的 `docs/LESSON_GROWTH_OPTIMIZATION.md`（§5 / §4.3），改这两个文件时可顺手清掉。
