# CodeCraft 后端模块结构评审与重构方案

> 版本：草案 v1.1 | 生成：2026-12-11 | 状态：**待评审，未落地**
> 关联文档：[ARCHITECTURE.md](./ARCHITECTURE.md)（现状全景，数字已滞后，见第 2 节）
> 本文只做结构设计与迁移规划，**不包含任何已执行的代码改动**。

## 变更记录

| 版本 | 变更 |
|---|---|
| v1.1 | 按项目负责人口径确定两条硬规范：①业务接口与实现**分包**——`service/` 放接口、`service/impl/` 放实现、类名统一 `Impl` 后缀（**与 `AGENTS.md` 原句口径一致**，仅需把表述写明确，避免被读成「同包相邻」）；②数据访问层**强制 XML 映射**、禁止代码内写 SQL（26 个注解式 Mapper 列为存量欠账，新增 P2.5 外置阶段）。同时补充 `mapper-locations` 未配置的事实与 XML 放置约定 |
| v1.2 | 把「依赖注入只用构造器注入」写入强制规范（`final` + Lombok `@RequiredArgsConstructor`，禁止字段注入、多实现用 `@Qualifier`）；同步修改 `AGENTS.md` 第 1 节注入写法、第 2 节「实现放 `impl` 子包」；记录存量 65 处与巨型类改造顺序风险 |
| v1.55 | 批次 20（字段注入清零）：21 个生产文件改为构造器注入——`DeepSeekServiceImpl`（8 个字段入构造器）、`SystemController`（8）、`P2pController`（6）、`UserServiceImpl`（3）、`MenuServiceImpl`（3）、`ScheduleTaskController`（2）、`RoleServiceImpl`（2）、`ScheduleTaskScheduler`（4）、`P2pAgentService`（`@Lazy` 字段改 `@Lazy` 构造器参数）、`ContextFingerprint`（改构造器注入，测试同步）、`ConfigController`/`MenuController`/`RoleController`/`ConfigServiceImpl`/`ScheduleTaskServiceImpl`/`P2pChatService`（各 1），并清掉 `FileAssetController`/`ConversationController`/`UserController`/`LLMClientManager`/`CompactionService` 单构造器上的冗余 `@Autowired`；`DeepSeekServiceImplBehaviorTest` / `PrefixBreakArchiveTest` 同步。保留 2 处 `@Autowired`（`TokenUsageParser` / `DesktopVerifyRegistry` 为多构造器选主，属合法用法）。字段注入归零；416 用例全绿 + 严格守卫 0 违规 + 实际启动验证通过 |
| v1.54 | 批次 19（边界守卫接入矩阵 + 平台反向依赖清零 + 目录小清理）：① 拆平台反向依赖：`config/ModelCapabilityConfig`、`config/TokenPricingConfig`、`config/pricing/*` → `llm/support/`（资源 `cn-holidays.json` 同包名路径），`util/OperationDetailGenerator` → `tool/service/impl/ToolDetailServiceImpl` + 新门面 `tool/service/ToolDetailService`（chat / ToolExecutor 只依赖接口），`filter/TokenAuthenticationFilter` 改注入 `filter/TokenAuthenticator` 端口（ops `UserServiceImpl` 实现）；② 守卫升级：`ModuleBoundaryTest` 直接解析 `docs/MODULE_BOUNDARIES.md` 矩阵作 R6（含 platform 行）、R2 补齐跨域 `support` / `controller` 检查，基线白名单 40 条（29 跨域 support + 11 矩阵债务）；③ 小清理：删 `p2p/{codec,discovery,transport}` 与空 `resources/config` 目录，`workspace/model/CodeIndex` → `workspace/model/entity`，`tool` 域根 SPI 与 p2p 技术子包写入文档特例（不硬搬，否则与跨域禁引 support 冲突）；④ 文档对齐：`MODULE_BOUNDARIES.md` v1.1 填实矩阵 + `✓*` 理由 + 待评审决议，`ARCHITECTURE.md`/`ARCHITECTURE_EN.md` 包树换为域优先现状，`AGENTS.md` 去 `initializer` 并同步 R1~R6。416 用例全绿 + 严格守卫 0 未豁免违规 |
| v1.53 | 批次 18（启动期 SQL 初始化统一归并 `schema.sql`）：删除 Java 代码与 P2P Mapper XML 里的启动期 DDL/补列/种子——`AgentConfigServiceImpl.initTable/initLLMProviderTable`、`LLMClientManager.initTable`（去 JdbcTemplate 依赖）、`DeepSeekServiceImpl.afterPropertiesSet`（约 338 行，含 30+ 条 ALTER/UPDATE/INSERT）、`ConversationServiceImpl.init`、`SkillServiceImpl.migrateStandardFields`（去 JdbcTemplate 依赖）、`ScheduleTaskScheduler.init` 的 DDL、`P2pAgentService.init/migrateAuthTable/widenAvatarColumn`、`P2pChatService.initTable/migrateTable`、`P2pConnectionAuthService.ensureAuthColumns`、`HandshakeHandler` 建表调用；4 个 P2P Mapper 移除 15 个 DDL 方法 + XML 对应 update；`schema.sql` 补全 `agent_task` / `schedule_task` / `p2p_known_peer` 等表结构与老库迁移段（约 +180 行），统一「CREATE 定义 + 文末 ALTER 迁移」约定；`P2pMapperXmlTest` 改为用 schema.sql 建表，`SchemaIndexTest` 增加 30 项列/表断言（合计 34 项）。416 用例全绿 + 严格守卫 0 违规 |
| v1.52 | 批次 17 资源资产工程化：① 资源目录按域归位：`browser/snapshot.js` → `tool/browser/`、`scripts/*.ps1` → `tool/desktop/`、`holidays/cn-holidays.json` → `config/pricing/`（与 Java 包路径一一对应，顶层不再有零散资源目录）；② 三份重复的 `ensureScriptFile` 收口为 `tool/desktop/EmbeddedScript`（按资源路径缓存临时脚本）；③ 修 `ocr-screen.ps1` 注释里违反「纯 ASCII」约束的中文（12 字节）；④ 新增 `ResourceAssetContractTest` 3 用例：五份资源存在且非空、3 个 ps1 纯 ASCII、节假日 JSON 合法。416 用例全绿 + 严格守卫 0 违规 |
| v1.51 | 批次 16 补漏（`initializer` 归位）：`UserInitializer`（CommandLineRunner，只依赖 ops 域 `UserService`）从顶层 `initializer/` 迁入 `ops/support/`，顶层 `initializer/` 包删除；它依赖业务域，不符合平台基础「不依赖业务域」的定位。顶层只剩 13 个业务域 + 4 个平台基础包（`common` / `config` / `util` / `filter`）+ 启动类。413 用例全绿 + 严格守卫 0 违规 |
| v1.50 | 批次 15 契约清零（拆除跨域 model 引用）：① `ChatRequest` / `PendingQuestion` → `chat/model/dto`，`TurnPromptVO` → `conversation/model/vo`，全局 `model/` 目录删除；② 跨域调用改为门面原子参数/域内命令：`DeepSeekService` 新增 `streamChat(sessionId, message, agentConfigId, executionMode)` 与 `streamAgentDelegation(AgentDelegationCommand)`（agent 域 DTO），`P2pAgentService` / `AgentInvokeServiceImpl` 不再构造 chat 请求对象；`PendingQuestionStore` 新增 `open` / `answer` / `awaitAnswer`（不暴露 `PendingQuestion` 类型），`SubAgentApprovalWaiter` / `P2pAgentService` 改调用；`ConversationService.getUserPromptsByTurnIds` 改 `getUserPromptMapByTurnIds` 返回 `Map`（`SnapshotController` 不再引用 `TurnPromptVO`，XML resultMap type 同步）。413 用例全绿 + 严格守卫 0 违规 |
| v1.49 | 批次 14 完成（收尾，顶层清理）：① P2P 4 个 Mapper → `p2p/mapper`、4 个实体 → `p2p/model/entity`（XML namespace/type 同步）；② `projectcontext` 4 类 → `knowledge/service/projectcontext`，`DetourHintCacheStore` → `knowledge/support`；③ `CommandEnvironmentService` / `ShellDiscoveryService` → `tool/support`；④ `TrashService` / `RunningProcessManager` → `workspace/support`；⑤ 单域 model 下沉：AgentTask/ChatResponse→chat、DelegationSnapshot/ForkAgentRequest/SubAgentResult→agent、ModelListProbeRequest/ProviderBalanceVO/ProviderCapabilityVO→llm、FileInspectDto/FileStatDto/DefinitionVO/DirectoryEntry/ProjectTreeNode/TextMatchVO→workspace、ConversationMessagePageVO→conversation。顶层 `mapper/`、`service/`、`projectcontext/`、`scheduler/` 已删除；全局 `model/` 只留 3 个跨域契约（ChatRequest / PendingQuestion / TurnPromptVO）。413 用例全绿 + 严格守卫 0 违规 |
| v1.48 | 守卫默认严格（挂进构建）：`ModuleBoundaryTest` 的 `module.boundary.strict` 默认值 false→true，pom 新增 property `module.boundary.strict=true` 并经 surefire `systemPropertyVariables` 传入；`mvn test` 有未豁免违规直接失败（`-Dmodule.boundary.strict=false` 可临时回报告模式）。白名单 0 条、违规 0 处，413 用例全绿 |
| v1.47 | 批次 13 完成（p2p 最小对齐，重构收官）：① 4 个 `P2p*Mapper` 的 41 条注解 SQL 外置到 `resources/mapper/p2p/`（4 个 XML + resultMap），接口只留 `@Mapper`/`@Param`；新增 `P2pMapperXmlTest` 4 用例在 H2 上真跑（MERGE 授权/节点、取消、信任吊销、transferId 取两列）。② 命名对齐：`CryptoHelper`→`P2pCrypto`、`TlsHelper`→`P2pTlsManager`（`getTlsHelper`→`getTlsManager`）、`ConnectionStringHelper`→`ConnectionStringUtil`；同步 P2P 文档 4 份。③ `ModuleBoundaryAllowlist` 清零（R1~R5 无任何豁免）。413 用例全绿 + 守卫严格模式 0 违规 |
| v1.46 | 批次 12d-2 完成（拆中枢第二步）：新建 `ChatRequestFields`（6 个请求字段读取方法：token 三件套 / resolveProviderCode / extractImageBlocks / extractToolsJsonForFingerprint）+ `ChatResultParsing`（5 个结果解析方法：parseAskResult / normalizeToolNames / parseIterationExtendCount / judgeFallbackHasProgress / extractFinalAssistantContent）；DeepSeekServiceImpl 删 11 个方法定义、23 处调用改静态调用，6242 行（-178）。护栏拆成 3 个测试类（DeepSeekServiceImplBehaviorTest 3 + ChatRequestFieldsTest 4 + ChatResultParsingTest 5） |
| v1.45 | 批次 12d-1 完成（拆中枢第一步）：新建 `ChatPromptFragments`（`chat/support/`）—— 从 DeepSeekServiceImpl 搬出 4 个纯逻辑方法（browserInjectNotice / imageRefMark / appendToFirstSystem / formatFileSize）；清掉 4 个死方法（buildCharacterSection、appendCharField 已被 CharacterPromptUtil 取代；isDetourHintInjected、markDetourHintInjected 是弯路预警旧去重实现）；修正 javadoc 坏链接。6553 → 6421 行（-132）。护栏随迁移改到 `ChatPromptFragmentsTest`（5 个）+ 补 CharacterPromptUtil 正确版判空断言 |
| v1.44 | 批次 12c 完成（对话引擎行为护栏）：新增 `DeepSeekServiceImplBehaviorTest`，15 个 @Test 锁住 15 个纯逻辑方法（formatFileSize / buildImageRefMark / parseAskResult / normalizeToolNames / resolveMaxIterations / appendToFirstSystem / createCompactionStatusEvent / buildCharacterSection 等）；反射调用（项目已有先例），34 个依赖全传 null 构造实例。发现 `buildCharacterSection` 空 JSON 判空条件写错（永不返回 null）—— 护栏按现状锁住 |
| v1.43 | 批次 12b 完成（对话引擎跨域收口）：`ConversationService` 新增 14 个门面方法（`ensureTables` / `insertMessage` / `existsByTurnIdAndMessageType` / `getMessagesForContext` / `insertCompaction` 等）；对话引擎 4 个文件（CompactionService / ContextBuilder / DeepSeekServiceImpl / MessagePersister）的 38 处 mapper 调用改走门面，`agentConfigMapper` 字段注入改 `AgentConfigService` 构造器注入。白名单 8→4 条（R2 豁免清零，剩 p2p 的 R4 41 处）。382 用例全绿 + 严格守卫 0 违规 + 启动成功 |
| v1.42 | 批次 12a 完成（`chat` 对话引擎域归位）：对话引擎 15 个类进 `chat/`（`chat/service` 8、`chat/service/impl` 5、`chat/support` 2）；7 个测试类跟随；`service/impl/` 目录清空删除。掉坑两处：① 原来同包的类被拆到不同包后缺 import（编译器报出 4 处，已补）；② 白名单 4 条 R2 豁免路径还写着旧路径（`service/impl/...`）→ 改到 `chat/service/impl/...`；顺手删除 11b 已外置的 7 条 R4 豁免（白名单 15→8 条）。382 用例全绿 + 守卫严格模式 0 违规 + 启动成功 |
| v1.41 | 清零 11a 遗留的 2 处未豁免 R2 违规：`UserInitializer` 改走 `UserService.ensureTable()`（并改构造器注入）；`McpServerManagerTool` 去直连改用新增的 `McpServerService.findConfigById()`（VO 无 headers，回填需要实体）。**发现方式**：守卫默认报告模式只记录不失败，`mvn test` 全绿不等于 0 违规，需读报告或用 `-Dmodule.boundary.strict=true`。批次 12 摸底：旧 `service/` 剩 19 文件 / 786KB / 13554 行，中枢 `DeepSeekServiceImpl` 437KB / 6552 行 |
| v1.40 | 批次 11d 首批：4 个 main 自检转 JUnit（`FormatSmokeTest` 2 用例、`ToolStatusTest` 20、`FimServiceBaseUrlTest` 12、`OutsideNoticeTest` 6），总数 346→382；`ToolStatusCheck` 改名 `ToolStatusTest`（surefire 默认只跑 `*Test` 结尾，`Check` 结尾会被静默跳过）。摸底：78 个纯 main 自检共 19567 行、**0 个**使用统一 helper 框架（此前估的「同一套 test() 框架」不存在），只能逐个转 |
| v1.39 | 批次 11c-3 完成（批次 11 收尾）：`LogServiceSearchTest` 从 main 自检改为标准 JUnit，**8 个用例**（原 5 个方法 6 个断言，拆细为 8 个独立 `@Test`，新增「页码越界仍保留真实 total」与「关键词过滤后 total 准确」）。关键发现：那 78 个 main 自检并非不进 CI——`SelfCheckSuiteTest` 用 `@TestFactory` + 子进程统一执行，78 个类各生成 1 个动态用例；转 JUnit 后该类自动从 Suite 排除（按 `hasMainMethod` 过滤），Suite 78→77、总数 339→346。批次 11 全部完成 |
| v1.38 | 批次 11c-2 完成（mcp 包归位）：独立 `mcp/` 包下 7 个类（client 3 + server 4）迁入 `ops/mcp/`，`git mv` 保留历史；11 个文件共 13 处包名引用同步改写；白名单无 mcp 条目，无失效豁免。339 用例全绿 + 启动成功（日志可见 `c.e.a.o.mcp.client.McpClientManager`） |
| v1.37 | 批次 11c-1 完成（ops 域接口分包收口）：`McpServerService`（8 方法）与 `DataTransferService`（3 方法）拆为接口 + `impl` 实现；`McpServerVO` 从内部类提为 `ops/model/vo` 顶层 VO（`toVO` 的 20 处字段直赋值改 setter）；`CategoryDef` 与 `CATEGORIES` 随接口上移，调用方写法不变。339 用例全绿 + 启动成功 |
| v1.36 | 批次 11b 完成（ops 域 SQL 全部外置）：46 条注解 SQL 迁入 `resources/mapper/ops/` 下 7 个 XML（User 10、ScheduleTask 9、Menu 8、Mcp 6、Role 6、RoleMenu 4、SysConfig 3），接口只留 `@Mapper` 与 `@Param`。新增 `OpsMapperXmlTest` 6 个用例在 H2 上逐条真跑，并专门断言两条易错契约：McpServer 动态更新必须保留未传字段（headers 是密钥）、ScheduleTask 到期判定三条件。339 用例全绿 + 启动成功 |
| v1.35 | 批次 11a 完成（ops 域归位）：33 个文件迁入（七 mapper 到 ops/mapper，七 entity 与三 dto 到 ops/model，五对服务接口与实现到 ops/service 与 impl，两存储辅助与调度器到 ops/support，LogService 到 ops/service），同时收口 p2p 直连用户表的跨域引用；空包 log 已删。验证教训：跨包搬家必须清 target 产物重编译，增量编译通过会掩盖同包访问失效。333 用例全绿 + 启动成功 |
| v1.34 | 批次 10d-3c 完成（10d 系列收束）：结果打包抽为 `InvokeResultPacker`（221 行，15 用例）。`AgentInvokeServiceImpl` 1169 → 1021 行（1419 → 1021，累计减 398）；同时清理 10d-3b 留下的 24 行孤立 javadoc。333 用例全绿 |
| v1.33 | 批次 10d-3b 完成：消息/任务查询抽为 `InvokeMessageQuery`（272 行，11 个查询 + 3 个整形工具，12 用例）。`AgentInvokeServiceImpl` 1342 → 1169 行。317 用例全绿 |
| v1.32 | 批次 10d-3a 完成（`AgentInvokeServiceImpl` 拆出注册表）：1419 → 1342 行。`InvokeRecord` 提为独立文件，新增 `InvokeRecordRegistry`（容量淘汰 + TTL 清理 + 按会话查找，9 用例）。开放包级构造器（可注入 TTL/ 容量）使清理逻辑首次可测。305 用例全绿；启动成功 |
| v1.31 | 批次 10d-2 完成（`executeSubAgentCycle` 拆解 3/3）：460 → 约 291 行。③ 高危授权等待抽为 `SubAgentApprovalWaiter`（255 行，10 用例，四条返回路径 + 中断标志必须复位）。`AgentForkManager` 1579 → 1483 行。新增 28 个测试（19 + 10 中前两步 19、第三步 10）；296 用例全绿；启动成功 |
| v1.30 | 批次 10d-2 进展（`executeSubAgentCycle` 按变化点隔离拆解）：460 → 约 387 行。① 完成判定抽为纯函数 `SubAgentCompletionJudge`（9 用例）；② 工具执行抽为 `SubAgentToolRunner`（10 用例，含授权工具集校验与高危判定两条安全规则）。`AgentForkManager` 1628 → 1579 行。286 用例全绿。未做：高危授权等待（122 行，三返回路径） |
| v1.29 | 批次 10d-1 完成（`AgentForkManager` 抽辅助类）：1797 → 1636 行，抽出 `SubAgentPromptBuilder`（185 行，提示词与初始消息构建）+ `SubAgentFileChangeExtractor`（93 行，file_writer 结果文本解析）。267 用例全绿。踩坑：大括号配对脚本未跳过字符串字面量，`log.warn("{}…")` 的占位符被当成括号，一个方法吃掉 1453 行，已用 `git checkout` 恢复并改为字符状态机 |
| v1.28 | 批次 10c 完成（`agent` 补护栏）：5 个零测试类全部建立行为护栏共 56 用例 —— `SubAgentStreamHub`（9）/ `AgentConfigServiceImpl`（15）/ `SubAgentQueryServiceImpl`（14）/ `AgentActivityServiceImpl`（7）/ `AgentInvokeServiceImpl`（11）。重点是 fail-closed 与降级语义：userId 为 null 一律拒绝、越权返回空/null 不泄露存在性、查库异常降级、任务心跳超时转 STALE；Hub 的「complete 后不重建 sink」约束固化。267 用例全绿 |
| v1.27 | 批次 10b 完成（`agent` SQL 外置 + R2 收口）：3 个 Mapper 共 24 条注解 SQL 外置到 `resources/mapper/agent/`，接口净减 146 行；`P2pAgentService` / `AgentInvokeTool` 改走 `AgentConfigService`（新增 `getById` / `listAllEnabled`）。新增 `AgentMapperXmlTest` 3 用例（H2 真实执行 24 条语句，含轻量版不查 `full_messages` 的断言）。白名单 20→15 条，豁免 121→95 处；211 用例全绿 |
| v1.26 | 批次 10a 完成（`agent` 智能体域归位）：13 个 service 类 + 3 个 mapper + 11 个 model + 3 个测试进 `agent/`；实现全部移入 `agent/service/impl/`（R5 三条豁免清空，白名单 21→20）；`SubAgentContext` 由包级私有改 public（跨包读运行中快照）；`P2pAgentService` 通配符 import 失效补充显式 import。208 用例全绿 + 守卫 0 违规 |
| v1.25 | 批次 9b 完成（`workspace` 接口化）：`CodeFormatService`（3 方法）、`CodeIndexService`（5）、`FimService`（1 + `Completion` 内部类）、`ProjectBuildService`（6 + 6 个 result record）、`SnapshotService`（11 + 9 个数据类）全部抽为接口，实现进 `workspace/service/impl`。内部类随接口暴露（调用方 `SnapshotService.SnapshotMetadata` 这类写法零改动）；`FimServiceImpl.fimBaseUrl` 由包级私有改为 public（测试跨包访问）。208 用例全绿 + 启动成功 |
| v1.24 | 批次 9a 完成（`workspace` 域归位）：9 个文件进 `workspace/`（`ProjectService` 及实现、`SnapshotService`、`CodeIndexService`、`CodeFormatService`、`FimService`、`ProjectBuildService` + `CodeIndex` 数据类与 `JavaSourceIndexer`）；5 个测试类跟随被测类搬家。该域无独立数据表，不涉 SQL 外置。R2 零新增（服务间无反向引用）；208 用例全绿 + 启动成功 |
| v1.23 | `ConversationServiceImpl` 注入方式收敛：9 处字段注入（`@Autowired`）→ 构造器注入（`final` 字段 + 显式构造器），符合 AGENTS.md 硬边界。关键发现：字段注入能容忍的循环依赖，改成构造器注入后全部暴露 —— 三个反向依赖（`AgentInvokeService` / `SubAgentQueryService` / `TokenUsageService`）必须在构造器参数上加 `@Lazy`；字段上的 `@Lazy` 对构造器注入无效。208 用例全绿 + 启动成功 |
| v1.22 | 批次 8b 完成（会话查询门面）：`ConversationService` 新增 `getById` / `createConversation` / `getMessageById`；8 个周边调用方（用量统计 / P2P / 定时任务 / 智能体活跃度 / 跨智能体委托 / 子Agent 查询 / 两个工具）改走门面，不再直连会话域数据访问层。R2 跨域违规 16→7（仅剩对话引擎四个文件，计划批次 12）；白名单 29→21 条；启动时暴露两处循环依赖（工具链、委托服务）用 `@Lazy` 打破；208 用例全绿 + 启动成功 |
| v1.21 | 批次 8a 完成（会话域数据层归位）：`ConversationMapper` / `ConversationMessageMapper` / `CompactionMapper` + 对应实体与 `MessageRole` 枚举进 `conversation/`；38 条注解 SQL 外置 XML（含 `<script>` / `<foreach>` / 枚举 typeHandler / `${offset}` 字面量）；`ConversationService` 及其实现同批归位；补 5 个数据访问用例。R4 150→111，白名单 17→29（新增 12 条 R2，均为域化后暴露的既有跨域耦合，计划 8b 收口）；208 用例全绿 + 启动成功 |
| v1.20 | 批次 7b 完成（模型接入域接口化）：`ModelListService`（1 方法）/ `ProviderBalanceService`（1）/ `ProviderCapabilityService`（3）抽为接口，实现改名为 `XxxServiceImpl` 进 `llm/service/impl`；接口沿用原类名，调用方零改动；`ProviderRateLimiter` 作为基础设施（信号量限流器，无多实现需求）归 `llm/support` 不抽接口；补 4 个失败路径用例。203 用例全绿 + 启动成功 |
| v1.19 | 批次 7a 完成（模型接入域归位）：`ProviderConfigMapper` + `ProviderConfig` 进 `llm/`；6 条注解 SQL 外置 XML；`service/llm/` 下 33 个文件（5 业务服务 + 1 实现 + 25 客户端与工具 + 2 profile）按职责归入 `llm/service`、`llm/support`、`llm/profile`；14 个测试类跟随被测类进对应子包；2 处跨域直连数据访问层收口到 `ProviderConfigService` 门面；补 4 个数据访问用例。R4 156→150，白名单 21→20；199 用例全绿 + 启动成功 |
| v1.18 | 批次 6c-3 完成，**批次 6（knowledge 域）全部结束**：从 `LessonService` 拆出 `LessonRecordService`（写入与反馈闭环，6 个方法 + RecordResult），原类删除；1160→531→0。记录组三条硬规则（同坑不重复入库 / 只补空不覆盖 / 转正靠验证）已写入接口注释；补 5 个用例（新增/去重/并发降级/只补空/反馈容错）。195 个用例全绿 + 启动成功 |
| v1.17 | 批次 6c-2 完成（lesson 子域第二步）：从 `LessonService` 拆出 `LessonSearchService`（三级检索漏斗 + 相关度排序 + 双通道被动提示，共 25 个方法）；`LessonService` 1160→531 行；分词与操作系统识别提到 support（`KeywordSplitter` / `OsDetector`），参数解析与归一化提到 `LessonParams`；补 4 个用例（类型过滤、命中队列只领一次、多会话隔离、空值不抛）。186 个用例全绿 + 启动成功 |
| v1.16 | 批次 6c-1 完成（lesson 子域第一步）：从 1357 行的 `LessonService` 拆出 `LessonAdminService`（列表/分页/看板/删除/聚类/归并 7 个方法）；归并选主规则提到 `support/LessonMergeSelector` 供两个入口共用；补 9 个用例（查全部口径、分页夹取、成功率计算、异常降级、选主规则）。186 个用例全绿 + 启动成功 |
| v1.15 | 批次 6b 完成（skill 子域规范收敛）：SkillAssetService / SkillExportService / SkillImportService 三个无接口类全部拆为「接口 + impl」；SkillCatalogBuilder 无多实现需求，归入 `knowledge/support/`；接口承接常量、静态方法与 record，调用方引用形式不变；新增 SkillServiceImplTest 6 个用例（字段兜底、补丁语义、越权保护、计数路由、相似度对称）。177 个用例全绿 + 启动成功 |
| v1.14 | 批次 6a 完成（knowledge 域整体归位）：4 Mapper + 4 Entity + 18 Service（含 5 个同包依赖类）全部迁入 `knowledge/`，43 条注解 SQL 外置为 4 个 XML；补 `KnowledgeMapperXmlTest` 7 个用例（项目内优先排序、反馈状态机阈值、归一化只补空、规则淘汰边界、技能置信度公式）。R4 从 199 降至 156，白名单 21 条；171 个用例全绿 + 启动成功 |
| v1.13 | 批次 5b 完成（git 控制器全部抽 service）：新增 6 个领域服务（凭据 / 储备 / 分支与同步 / 标签 / 远程配置 / 历史与还原）+ 对应实现与 6 个测试类（40 用例）；控制器整体重写为纯协议转换，978 → 353 行；抽前先补护栏、每组独立验证。验证：164 个用例全绿 + 启动成功。**行为变更声明**：分支/标签的 switch/create/delete/merge 新增「名字不能以 '-' 开头」拦截（原仅在 checkout-remote 有），属安全加固 |
| v1.12 | 批次 5b-1：从 `GitController` 抽出 `GitWorkspaceService`（状态/差异/暂存/提交/历史），新增 `GitResults` 统一结果封装；控制器 978 → 779 行（-199），新增 `GitWorkspaceServiceImplTest` 10 个用例（非仓库提前返回、构建产物过滤、空提交防护、分支/远程字段聚合）；全量 124 个用例全绿 + 启动成功 |
| v1.11 | 批次 5 完成（git 域结构归位）：`GitCommandExecutor` / `GitAuthStore` 从 `tool.impl` 移入 `git/support`（修正业务域反向依赖工具域的层次倒置），7 个 Git 工具与控制器改 import；核实历史规划中的 `GitCommitCacheMapper` / `GitCommitCache` **不存在**（死代码已不在仓库）；确认 git 域无 service 层，控制器抽 service 单列为批次 5b。验证：114 个用例全绿 + 启动成功 |
| v1.10 | 批次 4 完成（asset 域）：21 个文件归位（服务拆为接口 + impl，17 个方法；客户端/存储/视觉归 support）、20 条注解 SQL 外置 XML（列表/计数/占用共用的筛选条件抽成 SQL 片段）、跨域直连收口 2 处（上下文组装与会话删除改走 asset 门面的 3 个引用关系方法）、补数据访问测试 2 个用例；R4 从 219 降至 199，白名单 25 条；114 个用例全绿 + 启动成功 |
| v1.9 | 批次 3 完成（datasource 域）：10 个文件归位（4 个服务类拆为接口 + impl + 3 个 support）、6 条注解 SQL 外置 XML、补数据访问测试（重点验可见性规则：系统级 + 本人，userId 为空返全部）；R4 从 225 降至 219，白名单 27 条；112 个用例全绿 + 启动成功 |
| v1.8 | 批次 2 遗留清零：① 跨域直连收口 —— chat 域与 conversation 域不再注入 cost 的 Mapper，改调 `TokenUsageService` 新增的 4 个门面方法（`recordUsage` / `recordUsageWithoutTurn` / `latestUsage` / `deleteByConversationId`）；② 守卫新增 R2 规则（跨域禁引他域 mapper / impl，仅对已迁域包生效）；③ 补 `TokenUsageServiceImplTest` 5 个用例（降级返回、命中率口径、门面空值防护、两条写入转发）。验证：111 个用例全绿 + 启动成功 |
| v1.7 | 批次 2 试点完成（cost 域）：8 个文件归位、服务拆接口 + impl、15 条注解 SQL 外置 XML 并用 H2 内存库逐条验证、补数据访问测试；修正两条工具链事实（`mapper-locations` 已补；`@MapperScan` 原本并非未配置——启动类写死了顶层 mapper 包，是域迁移的必踩坑，编译与单测都发现不了，只有启动装配才暴露） |
| v1.6 | 按新设计**全量重构 `AGENTS.md`**（保留并强化「唯一写法原则」，具体化为四条硬边界：接口与实现分包、SQL 外置 XML、构造器注入、测试用 `@Test`）；同步域优先包结构、架构守卫与测试要求；字数控制 3910/4000 |
| v1.5 | 新增 4.3「为什么域包内还要再加一层」：对比域内平铺与域内分层，给出三条理由（域体量、与 impl 分包规范的冲突、契约与实现混放）与代价对比表；明确记录已决事项——控制器保持 `<域>/controller/`，不改平铺也不改层优先集中；同步 `AGENTS.md` 第 2 节接口层位置 |
| v1.4 | 批次 0、1 落地：新增零依赖模块边界守卫（扫描 473 个源文件，基线 248 处违规归并为 34 条白名单）、34 个控制器按 12 域归位、5 处控制器直连数据访问全部收口（新增 Provider 配置服务与 P2P 节点服务，会话域补 3 个门面方法）；验证：编译通过 + 105 个用例全绿 + 守卫未豁免违规 0 |
| v1.3 | 新增 7.4「每个模块重构必须补全测试」：定义每域 DoD 五层、各阶段测试重心（P2.5 强制数据访问测试、P3 先写护栏再拆）、实测家底与空洞（83 个测试文件；git / 文件资产 / 经验库业务层 / 智能体配置 / 控制器契约测试几乎为 0）、自检程序命名陷阱与「执行 0 个测试」验收陷阱，并给出 6~10 天单列工作量 |
| v1 | 首版：现状实测、问题诊断、12 域划分、依赖规则、P0~P5 迁移路线 |

---

## 1. 背景与目标

后端是按「一个功能一个功能」增量长出来的：早期结构清晰，随着功能域变多，出现了两类组织方式并存、域边界模糊、巨型类膨胀的问题。

本文要回答三件事：

1. 后端**应该**分成哪些功能模块（域），每个域的职责与边界是什么；
2. 域内怎么分层、跨域怎么依赖（可机器校验的规则）；
3. 从现状迁移过去的**分阶段路径**，每阶段的验收标准与不能破坏的约束。

设计原则（与 `AGENTS.md` 保持一致，不引入第二套规范）：

- **垂直切分优先**：先按业务域分，域内再按「控制器 → 服务 → 数据访问」分层；
- **不为重构而重构**：只做结构收敛，不顺手改业务逻辑；
- **一处一写法**：迁移一个域，就把该域收敛到目标结构，不留第三种写法。

---

## 2. 现状实测（2026-12-11）

| 维度 | 实测值 | 说明 |
|---|---|---|
| 顶层包 | 17 个 | common / config / controller / filter / initializer / log / mapper / mcp / model / p2p / projectcontext / scheduler / service / tool / util / verify |
| 控制器 | **35 个** | 全部平铺在 `controller/`，最大 Git 42KB、P2P 43KB |
| 数据访问接口 | **26 个** | 全部平铺在 `mapper/`；**全部是注解式 SQL，仓库内无 XML 映射文件**（与目标规范「SQL 必须外置 XML」冲突，见 2.2） |
| 模型 | **69 个** | 实体 26 / 入参 13 / 出参 30，按技术分类平铺 |
| 业务服务 | **93 个文件** | `service/` 根 31 个接口 + `impl/` 17 个实现 + 11 个域子包 |
| 工具实现 | **42 个文件** | `tool/impl/` 平铺，另有 browser / desktop / permission / postedit / task 支持包 |
| 最大单文件 | 427KB / 106KB / 95KB / 79KB / 75KB / 71KB / 55KB | 对话引擎 / 压缩 / 子 Agent 管理 / 上下文组装 / 委托执行 / 经验库 / 文件资产、Provider 注册表 |

### 2.1 `service/` 下的两套范式（核心问题）

> 说明：本节描述**现状**。目标规范已在 4.2 节明确为「接口在 `service/`、实现在 `service/impl/`、类名统一 `XxxServiceImpl`」，下图中「接口与实现同包」的写法属历史存量，**不是**目标态。

```
service/
├── UserService.java              ← 范式 A：接口在根
├── TokenUsageService.java           （31 个接口）
├── ...（共 31 个）
├── impl/
│   ├── DeepSeekServiceImpl.java  ← 范式 A：实现在 impl（17 个）
│   └── ...（共 17 个）
├── lesson/                       ← 范式 B：按域分包，接口+实现同包（11 个域包）
├── llm/
├── files/    （包内又自建 impl/ 与 model/ 子包 ← 第三套写法）
├── subagent/
├── agentinvoke/
├── agentactivity/
├── dbconnection/
├── codeindex/
├── fim/
├── codeformat/
└── support/
```

### 2.2 已知的结构违规（实测）

- **控制器直连数据访问层 4 处**：会话、Provider、模型列表、快照四个控制器直接 `import ...mapper.*`；
- **服务包内部再分层**：`service/files/` 下自建 `impl/` 与 `model/`，与根目录的 `impl/` 语义冲突；
- **横切关注点散落**：权限、审计、格式化、诊断、事件推送分别寄居在 `tool/permission`、`tool/postedit`、`service/impl` 三处，改一处策略要在三个包里找；
- **SQL 写在注解里**：26 个数据访问接口全部用注解承载 SQL（仓库内无任何 `*Mapper.xml`，`application.yml` 也未配置 `mapper-locations`），与目标规范「数据访问层强制 XML 映射、禁止把 SQL 写进代码」冲突，属存量欠账；
- **实现类与接口同包**：`lesson`、`llm`、`subagent` 等域包的实现类直接与接口同包（如 `LessonService` 旁放实现），与目标规范「接口与实现分包、实现类统一 `Impl` 后缀」不一致；
- **文档数字滞后**：`ARCHITECTURE.md` 记为「核心引擎 187KB / 控制器 25 个 / 数据访问 24 个」，实测为 427KB / 35 个 / 26 个，并缺 `codeindex`、`fim` 两个模块。

---

## 3. 问题诊断

| # | 问题 | 具体表现 | 后果 |
|---|---|---|---|
| P1 | **两种组织方式并存** | 根目录技术分层 vs 子包按域分包 | 新人无处安放新功能，只能继续往根上堆；同类问题永远有“第二种合法写法” |
| P2 | **有功能无边界** | 427KB 的对话引擎被几乎所有域依赖，它又反向依赖工具/模型/知识 | 双向依赖，改一处牵连全局，无法独立演进与测试 |
| P3 | **分层被穿透** | 4 处控制器直连数据访问；工具层直接调各域服务；`files` 包内部再分层 | 数据契约绕过业务规则，事务边界失控 |
| P4 | **横切关注点无归属** | 权限/审计/格式化/诊断/事件推送散在三处 | 策略变更需多点同步，易漏改 |
| P5 | **契约不按域组织** | 69 个模型类按 entity/dto/vo 平铺 | 改字段难评估影响面；跨域共享的出参成为隐式耦合 |
| P6 | **归属不一致** | P2P 自带控制器子包，其他域平铺；调度器在顶层而定时任务服务在根目录；项目知识库与项目/文件域边界模糊 | 找代码靠记忆，不靠结构 |

---

## 4. 目标模块划分

**12 个业务域 + 1 个协作域（P2P）+ 1 个平台基础包**。每个域 = 一块能独立演进的功能 + 自己的一组数据表 + 一个对外门面。

### 4.1 域清单

| # | 域 | 一句话职责 | 对外门面（供其他域调用） | 主要数据 |
|---|---|---|---|---|
| 1 | **对话引擎** `chat` | 一次用户提问的完整生命周期：上下文装配、模型调用、工具循环、流式事件、压缩、中断与补充、审批与澄清 | 发起对话、中断、补充需求、查询运行态 | conversation_message、conversation_compaction、agent_task |
| 2 | **会话消息** `conversation` | 会话的增删改查、按轮游标分页、消息查询 | 会话 CRUD、按轮取消息 | conversation、conversation_message |
| 3 | **智能体与协作** `agent` | 智能体配置与运行时、子 Agent 分身、跨智能体委托、协作活动记录 | 取智能体运行时、fork/collect、委托 | agent_config、sub_agent_log、agent_invoke_log |
| 4 | **模型接入** `llm` | 各平台客户端适配、Provider 注册与能力、模型列表、余额、限流、健康检查、用量帧解析 | 按 code/id 取客户端、能力查询、余额查询 | llm_provider |
| 5 | **成本用量** `cost` | 每轮记账、按轮/会话/时间汇总、定价配置 | 记录用量、汇总查询 | llm_token_usage |
| 6 | **工具系统** `tool` | 工具注册、执行、三层权限、审计、后处理（格式化 + 诊断）、结果体积预算 | 执行工具、注册/查询工具、权限档位 | —（无业务表） |
| 7 | **项目工作区** `workspace` | 项目打开与文件浏览、构建、快照回滚、代码索引、行内补全、代码格式化、终端进程 | 项目根、文件读写、构建、快照、索引查询 | —（快照落盘） |
| 8 | **Git** `git` | 查询、提交、分支、储藏、标签、远程六类操作 | Git 操作门面 | — |
| 9 | **文件资产** `asset` | 上传、远端文件接口适配、图像理解、附件引用、回收站 | 上传/取用文件资产、读取附件 | file_asset、file_reference |
| 10 | **外部数据源** `datasource` | 连接配置、凭据加解密、SQL 执行、库表结构读取 | 连接管理、执行 SQL、库表元数据 | db_connection |
| 11 | **知识与成长** `knowledge` | 踩坑经验的检索/记录/复盘/归一化、技能库与目录注入、项目知识库 | 经验检索与记录、技能目录、项目地图 | lesson、lesson_rule、lesson_norm_cache、skill |
| 12 | **运维与接入** `ops` | 身份权限（用户/角色/菜单/鉴权）、定时任务与调度、MCP 扩展、系统配置、运行日志、外观与头像 | 鉴权、权限校验、配置读写、调度注册 | sys_user、sys_role、sys_menu、sys_role_menu、sys_config、schedule_task、mcp_server |
| 13 | **设备互联** `p2p` | 对等网络、Agent 远程调用、信令与加密 | P2P 连接与远程 Agent 调用 | p2p_* 四张表 |
| — | **平台基础** `platform` | 统一响应与异常、通用工具、鉴权过滤器、启动初始化、程序级配置 | 被所有域依赖 | — |

> 为什么把「知识」「运维」合成较大的域：它们内部是多个小能力的集合，各自体量小、共享少量基础表，拆太细会产生大量跨域调用；但**域内仍按子能力分子包**（如 `ops/identity`、`ops/schedule`、`ops/extension`、`ops/system`）。

### 4.2 域内标准结构

```
<域>/
├── controller/        控制器（含该域入参/出参）
├── service/           业务接口（只放接口，不放实现）
│   └── impl/          业务实现，类名统一 XxxServiceImpl
├── model/             实体 / 入参 / 出参（域内自留，不再跨域共享）
├── mapper/            数据访问接口（只放接口，不写 SQL）
└── support/           本域辅助类（策略、解析器、缓存等，不上浮到全局 util）

src/main/resources/mapper/<域>/   数据访问 XML（与接口同名，一句 SQL 一个语句）
```

**三条强制规范（本方案的硬约束）**：

1. **接口与实现分包**：业务接口放 `service/`，实现放 `service/impl/`，实现类名统一 `XxxServiceImpl`；**禁止**接口与实现同包，**禁止**实现类不带 `Impl` 后缀。
   - 适用范围：限于「有接口的业务服务」。基础设施与适配器类（如各平台 LLM 客户端、解析器、管理器、注册表、缓存）不强制「接口 + `Impl`」，但必须留在所属域的 `support/` 或 `service/` 下，不得上浮到全局。
2. **SQL 必须外置到 XML**：数据访问层强制 XML 映射 —— `mapper/` 下只允许接口方法声明与非 SQL 注解（`@Mapper` / `@Param` / `@Options` 等），**SQL 一律写在 `src/main/resources/mapper/` 下的 XML 中**；禁止 `@Select` / `@Insert` / `@Update` / `@Delete` / `@*Provider` 等把 SQL 写进代码的写法。
   - 配套配置：`mybatis.mapper-locations: classpath*:mapper/**/*.xml`（**当前未配置**，落地时必须补，否则 XML 不会被加载，表现为「方法找不到对应语句」异常）；`type-aliases-package` 已是根包，无需改动
   - XML 约定：按域分目录、与接口同名（`mapper/conversation/ConversationMessageMapper.xml`），`namespace` 写接口全限定名，便于文件名与命名空间双向定位
   - 存量欠账：现状 26 个接口全部注解式，按 7 节 P2.5 阶段逐个外置；**新增代码一律不许再写注解 SQL**
3. **依赖注入只用构造器**：依赖字段写 `final`，类上标 Lombok `@RequiredArgsConstructor`，单构造器不写 `@Autowired`；禁止字段注入（含 `@Autowired` / `@Resource`）；同类型多实现用构造器参数上的 `@Qualifier` 选择。
   - 存量现状：`@Autowired` 字段注入约 65 处，`@RequiredArgsConstructor` 仅 2 处 —— 按 `AGENTS.md` 第 9 节「改到哪收敛到哪」，不做集中重构
   - 改造顺序风险：巨型类（对话引擎 9 个注入字段）改构造器注入会让被字段注入掩盖的循环依赖在启动期直接暴露，**必须先 P3 拆中枢、再改注入方式**

### 4.3 为什么域包内还要再加一层（而不是行业示例里的平铺）

行业里常见的「按域分包」示例是**域包内直接平铺**：

```
order/OrderController.java   order/OrderService.java   order/OrderRepository.java
```

本项目**不采用平铺**，域包内再分 `controller / service / service/impl / model / mapper / support`。三条理由，按权重排序：

**1. 域体量决定了平铺会变成杂物堆（最硬的理由）**

实测各域文件规模：运维 `ops` 20+、知识与成长 `knowledge` 30+、对话引擎 `chat` 20+、智能体协作 `agent` 20+、项目工作区 `workspace` 15+。

行业示例里的 `order` 域通常只有 4~6 个类；把 30 个类平铺在一个目录，只能靠类名前缀导航，
本质是从「全局杂物堆」变成「域内杂物堆」，并没有真正解决问题。

**2. 与「接口与实现分包」的硬规范直接冲突**

本项目规范要求实现类必须放 `impl` 子包、不得与接口同包。一旦有 `impl` 子包，就不存在真正的「完全平铺」；
若为平铺而放弃该规则，接口与实现混在一起，依赖守卫也无法按包路径区分「可引用的门面接口」与「禁止引用的实现类」——而后者正是本次重构要守的东西。

**3. 契约与实现不混放，语义可读**

平铺会把控制器、服务接口、实现、数据访问、VO 全摊在一层：「这个域对外承诺了什么」与「内部怎么实现」在视觉上无法区分。
分层后语义清楚：进 `service/` 看到的是契约，进 `service/impl/` 看到的是实现，进 `controller/` 看到的是入口，进 `support/` 看到的是内部辅助。

**两种做法的代价对比**

| | 域内平铺 | 域内分层（本项目） |
|---|---|---|
| 目录深度 | 3 层 | 4 层 |
| 小域（≤8 个类） | 更清爽 | 略哆唢 |
| 大域（≥20 个类） | 杂物堆 | 可导航 |
| 与 impl 分包规范 | 冲突 | 兼容 |
| 守卫能否区分「门面 vs 实现」 | 不能 | 能 |
| 「找所有控制器」 | 方便 | 需翻各域 |

结论：本项目的域是「少量大域 + 大量服务类」形态，与平铺示例的前提（域小、类少）不匹配，
因此**域内分层是必要成本，不是过度设计**。

> **已决（2026-12-11）**：控制器与业务域同源，保持 `<域>/controller/` 不变；不改平铺，也不改层优先的控制器集中结构。

平台基础包保持技术分层（它没有业务语义）：

```
platform/
├── common/            统一响应、分页结果、响应码
├── exception/         全局异常处理与自定义异常
├── util/              纯技术工具（命令、差异、编码、哈希）
├── filter/            鉴权过滤器
└── config/            程序级配置（数据库、OpenAPI、静态资源回退）
```

---

## 5. 依赖规则（机器可校验）

三条硬规则，落地后由依赖守卫脚本（ArchUnit 或 CI 里的包引用检查）强制执行：

1. **分层单向**：`controller → service → mapper`。控制器**禁止**引用任何 `mapper` 包；服务**禁止**引用其他域的 `mapper`。
2. **跨域只走门面**：A 域要使用 B 域能力，只能引用 `B.service` 下标注为对外门面的**接口**；**禁止**引用 `B.service.impl.**`（实现类一律在 `impl` 子包）、`B.mapper.**`、`B.support.**`；`B.model.*` 仅限显式标注为跨域契约的出参。
3. **核心依赖倒置**：`chat` 依赖的是 `tool` / `llm` / `knowledge` 暴露的**接口**，实现由各域提供；`chat` 不得引用任何域的实现类。

守卫实现建议（P0 阶段落地，不改任何业务类）：

- 方案 A（推荐）：引入 ArchUnit 测试，把三条规则写成 3 个测试方法，`mvn test` 即校验；注意 `AGENTS.md` 已提示「`mvn test` 曾出现执行 0 个测试」，需配合启用 surefire 报告确认实际执行数。
- 方案 B：写一个轻量脚本扫描 `import` 语句，按「允许的域间依赖矩阵」比对，失败即退出非 0，挂到构建或 CI。

配套产出：`docs/MODULE_BOUNDARIES.md` 记录**允许的域间依赖矩阵**（哪些域可以依赖哪些域），作为评审与守卫的唯一依据。

---

## 6. 现有代码 → 目标域映射

> 标注：🟢 归属明确、机械搬迁即可；🟡 归属需评审确认。

### 6.1 对话引擎 `chat`（🟢 主体 / 🟡 审批与中断）

| 现有代码 | 目标位置 | 备注 |
|---|---|---|
| `service/impl/DeepSeekServiceImpl`（427KB） | `chat/service/` | P3 阶段按职责拆分，先只搬家不拆 |
| `service/impl/ToolLoopManager`（43KB） | `chat/service/` | 工具循环驱动 |
| `service/impl/ContextBuilder`（79KB） | `chat/service/` | 上下文装配 |
| `service/impl/CompactionService`（106KB） | `chat/service/` | P4 再拆估算/决策/执行/持久化 |
| `service/impl/AgentEventBus` | `chat/service/` | 流式事件推送 |
| `service/impl/MessagePersister` | `chat/service/` | 消息持久化 |
| `service/impl/TaskEventEnvelope` | `chat/model/` | 事件载体 |
| `service/PendingQuestionStore` 🟡 | `chat/service/` | 审批与澄清状态 |
| `service/SupplementStore` 🟡 | `chat/service/` | 补充需求队列 |
| `service/LatestReminderService` 🟡 | `chat/service/` | 上下文提醒 |
| `service/PromptOptimizeService` + 对应控制器 | `chat/service/` `chat/controller/` | 提示词优化属对话输入侧 |
| `service/impl/CharacterPromptUtil` 🟡 | `agent/support/` | 角色设定提示词，偏智能体 |

### 6.2 会话消息 `conversation`（🟢）

`ConversationService` + `ConversationServiceImpl` + `ConversationController` + `ConversationMapper` + `ConversationMessageMapper` + 按轮分页出参。

### 6.3 智能体与协作 `agent`（🟢）

`AgentConfigService` + `Impl` + 控制器；`service/subagent/`（7 个类，含 95KB 的 `AgentForkManager`）；`service/agentinvoke/`（2 个类，含 75KB 实现）；`service/agentactivity/`（2 个类）；`SubAgentController`、`AgentInvokeController`、`AgentActivityController`；`SubAgentResult` 等模型。

### 6.4 模型接入 `llm`（🟢）

`service/llm/` 全部（客户端抽象 + 10 个平台实现 + Provider 注册表 + 能力服务 + 模型列表 + 余额 + 限流 + 健康检查 + 用量帧解析 + 工具调用序列净化 + 错误格式化）；`LLMProviderController`、`ProviderBalanceController`、`ProviderModelListController`；`ProviderConfigMapper`；Provider 相关模型。

### 6.5 成本用量 `cost`（🟢）

`TokenUsageService` + `TokenUsageController` + `LlmTokenUsageMapper` + 用量相关出参（按轮/会话/时间汇总共 6 个 VO）。

### 6.6 工具系统 `tool`（🟢）

`tool/` 全部（含 `permission/`、`postedit/`、`browser/`、`desktop/`、`task/`、`impl/` 42 个实现）+ `ToolRegistryController`。

> 说明：`tool` 是横切能力域，被 `chat` 调用，但**不反向依赖 chat**；工具实现调用其他域时一律走门面。

### 6.7 项目工作区 `workspace`（🟢 主体 / 🟡 代码索引与补全）

`ProjectService` + `Impl` + `ProjectController`、`ProjectFsController`、`ProjectBuildService` + `ProjectBuildController`、`SnapshotService` + `SnapshotController`、`service/codeindex/`（3 个类）、`service/fim/`（1 个类）、`service/codeformat/`（1 个类）、`scheduler/RunningProcessManager`（终端子进程管理）。

### 6.8 Git `git`（🟢）

`GitController`（42KB，建议按操作类别拆 2~3 个控制器）+ `tool/impl/Git*`（6 个工具 + 执行器 + 凭据存储）。

### 6.9 文件资产 `asset`（🟢 主体 / 🟡 回收站）

`service/files/` 全部（其「接口在域包、实现在包内 `impl/`」的写法**已符合新规范**，搬迁时保持；包内 `model/` 下沉到 `asset/model/`）、`AttachmentReaderService`、`AttachmentStore`、`FileAssetController`、`FileAssetMapper`、`FileReferenceMapper`、`TrashService` 🟡（若仅服务于文件资产则归此域）。

### 6.10 外部数据源 `datasource`（🟢）

`service/dbconnection/` 全部（4 个类）、`DbConnectionController`、`DbConnectionMapper`、SQL 执行相关入参/出参。

### 6.11 知识与成长 `knowledge`（🟢）

`service/lesson/` 全部（13 个类）、`service/support/DetourHintCacheStore`、`SkillService` + `Impl` + `SkillCatalogBuilder` + `SkillAssetService` + `SkillExportService` + `SkillImportService` + `SkillController`、`projectcontext/` 整包、`LessonController`、`LessonMapper` 家族、`SkillMapper`、经验与技能模型。

> 项目知识库（模块地图/符号扫描/规则沉淀）与「踩坑经验」同属「让 AI 越用越懂这个项目」的能力，故合并为一域，域内分 `lesson/`、`skill/`、`projectmap/` 三个子包。

### 6.12 运维与接入 `ops`（🟡 需评审细分）

| 子域 | 现有代码 |
|---|---|
| 身份权限 | `UserService`+`Impl`、`RoleService`+`Impl`、`MenuService`+`Impl`、`ConfigService`+`Impl`、对应 4 个控制器、`UserMapper`/`RoleMapper`/`RoleMenuMapper`/`MenuMapper`/`SysConfigMapper`、`filter/` 鉴权过滤器、`UserInitializer`（启动初始化，v1.51 已归 `ops/support`） |
| 调度 | `ScheduleTaskService`+`Impl`、`scheduler/ScheduleTaskScheduler`、`ScheduleTaskController`、`ScheduleTaskMapper` |
| 扩展 | `McpServerService`、`McpServerController`、`mcp/` 整包、`McpServerMapper`、MCP 相关模型 |
| 系统 | `SystemController`（数据统计/导出导入/重置）、`DataTransferService`、`LogController` + `log/LogService`、`AppearanceController`、`AvatarController`、`AvatarStore`、`BackgroundStore` |

### 6.13 设备互联 `p2p`（🟢 保持现状）

`p2p/` 整包（含自有控制器）+ `P2p*Mapper` 4 个 + `P2p*` 实体 4 个。

### 6.14 平台基础 `platform`（🟢）

`common/`、`util/`、`config/`、`filter/`（若归属身份权限则随 `ops`）、`GlobalExceptionHandler`。

### 6.15 复用性与边界的待定项（🟡 评审清单）

1. `AttachmentReaderService` 属 `asset` 还是 `chat`（附件读取最终服务于对话）；
2. `ShellDiscoveryService` / `CommandEnvironmentService` 属 `workspace` 还是 `tool`；
3. `TrashService`、`DataTransferService` 的域归属；
4. `Service/PromptOptimizeService` 的未来归属（若提示词优化要复用给智能体配置页，则应上浮为独立小域或 `agent` 能力）；
5. `verify/` 包职责未纳入本方案（需确认是否属于启动自检，若是则归 `platform`）。

> **批次 14 已全部拍板**：AttachmentReaderService → `chat/service`、ShellDiscovery/CommandEnvironment → `tool/support`、TrashService → `workspace/support`、DataTransferService → `ops`、PromptOptimizeService → `chat/service`、`verify/` 包已不存在（仅剩 `tool/desktop/VerifyPreviewRenderer`）。
>
> **批次 15 契约清零**：全局 `model/` 不再保留跨域契约；三个类全部下沉到拥有域（`ChatRequest`/`PendingQuestion` → `chat`，`TurnPromptVO` → `conversation`），跨域调用改走门面原子参数/域内命令对象。

---

## 7. 迁移路线

| 阶段 | 内容 | 工作量 | 风险 | 前置 |
|---|---|---|---|---|
| **P0 立规矩** | 产出 `docs/MODULE_BOUNDARIES.md`（域清单 + 依赖矩阵）；加依赖守卫（ArchUnit 测试或脚本）；**不改任何业务类** | 0.5 天 | 零 | 本文通过评审 |
| **P1 控制器域化** | 35 个控制器按域分目录（`git mv` 保留历史）+ 控制器命名带域前缀；一次性修掉 4 处控制器直连数据访问 | 1 天 | 低 | P0 |
| **P2 服务归域** | `service/` 根 31 个接口 + `impl/` 17 个实现按映射表归位；域包内与接口同包的实现类移入 `impl/` 并补 `Impl` 后缀（如 `lesson`、`subagent` 包内）；`service/files` 内部 `model/` 下沉；`AGENTS.md` 需同步改两处（分层表述 + 接口实现分包，**需用户明确批准后修改**） | 1.5~2 天 | 低 | P1 |
| **P2.5 SQL 外置** | 数据访问层从注解 SQL 迁到 XML：先补 `mapper-locations` 配置 + 一接口一 XML 骨架，再按「简单读 → 复杂动态 SQL」顺序逐个搬；每搬一个跑冒烟 | 2~3 天 | 中（动态 SQL 与分页 SQL 最易语义漂移） | P2 |
| **P3 拆中枢** | 对话引擎按职责提取协作类：请求编排、工具循环驱动、上下文装配、压缩编排、事件推送、持久化、审批与澄清。**只提取 + 委托，不改行为**，对外入口保持原签名；拆出的协作类统一改为构造器注入（`@RequiredArgsConstructor` + `final` 字段），**但必须逐个类启动验证**——现有巨型类靠字段注入掩盖了循环依赖，构造器注入会让循环依赖在启动期直接暴露 | 3~5 天 | 中 | P2.5 |
| **P4 拆次级巨类** | 压缩（106KB）、子 Agent 管理（95KB）、委托执行（75KB）、经验库（71KB）二次拆分；模型类按域下沉 | 2~3 天 | 中 | P3 |
| **P5 文档同步** | 更新 `ARCHITECTURE.md`（数字 + 新增模块）、`AGENTS.md` 分层约定、本文件状态改为「已落地」 | 0.5 天 | 零 | P4 |

### 7.1 每阶段验收

**通用**（P1 起必做）：

1. `mvn -q -DskipTests compile` 通过；
2. **实际启动**应用，确认端口监听正常（不能只看 BUILD SUCCESS）；
3. 冒烟四件事：跑一轮对话、触发一次工具调用、触发一次上下文压缩、检查成本明细有落库；
4. `mvn test` 通过，且确认**实际执行用例数 > 0**；本阶段涉及的域，补齐的测试必须**同批提交**（不得「先搬完、以后再补」，见 7.4）。

**P2.5 追加**：每个 Mapper 迁到 XML 后必须逐方法验证 —— 冒烟覆盖不到的语句，用一次针对性调用（或临时接口）比对迁移前后返回结果完全一致；**动态 SQL（`<if>` / `<foreach>`）与按轮分页语句是重点核对对象**，这是注解转 XML 最容易出语义漂移的地方。

**P3 追加**：迁移前后对比同一轮对话的 SSE 事件序列与关键日志，**事件种类与顺序必须一致**。

### 7.2 为什么这个顺序

先 P0/P1：目录搬迁是机械变更、可批量、可回滚，收益立刻可见（依赖图变清楚、新人能靠结构找代码）；拆 427KB 那个大文件必须先把边界与规则固化，否则拆出来的东西会按旧习惯重新耦合 —— 顺序反了等于白拆两次。

### 7.3 风险与回滚

- 每阶段独立一个提交/分支，阶段内纯搬迁（不改逻辑），出问题 `git revert` 单次即可恢复；
- 搬迁前确认工具链假设（见 8.4）；
- P3 起引入行为护栏：短会话 + 工具调用 + 压缩 + 中断四个场景的回归脚本，作为人工冒烟清单固化在本文件附录。

### 7.4 测试要求：每个模块重构必须补全测试

**原则**：重构与测试**同批交付**。一个域的「重构完成」= 代码归位 + 该域测试全绿 + 缺口测试补齐；**不允许**「先搬完、以后再补」—— 搬迁后补测试时原行为契约已经无人记得，补出来的往往是「照着现状写一遍」。

#### 7.4.1 每个域的完成定义（DoD）

| 层级 | 要求 | 适用域 |
|---|---|---|
| 架构守卫 | 依赖规则测试通过（P0 产出） | 全部 |
| 单元测试 | 域内服务公开行为有覆盖：正常路径 + 关键失败分支；用假对象注入依赖（构造器注入天然便于测试） | 全部 |
| 数据访问测试 | 每个数据访问接口至少一条「真实 SQL 执行」用例（内存库 + `schema.sql`），覆盖动态条件与分页边界 | 全部有表的域，**P2.5 后强制** |
| 契约测试 | 控制器路径、入参校验、响应结构不变（MockMvc） | 被前端直接调用的域 |
| 行为护栏 | 引擎关键路径（工具循环、压缩、序列净化、中断）用例化 | `chat`，**P3 拆分前置条件** |

#### 7.4.2 不同阶段的测试重心

| 阶段 | 测试要求 |
|---|---|
| P1 控制器域化 | 纯搬迁不要求新增单测，但**至少补一条最小编译期校验**（上下文能启动，证明组件扫描没搬坏） |
| P2 服务归域 | 每个被搬动的域：**先把现有测试跑绿再搬，搬完再跑绿**；该域如果有明显空洞，补 1~2 个核心用例 |
| P2.5 SQL 外置 | **每个数据访问接口必配数据访问测试**，逐方法验证「注解版与 XML 版结果一致」；动态 SQL 与分页是本阶段断言重点 |
| P3 拆中枢 | **先写行为护栏测试，再动刀**。没有测试就不允许拆 —— 427KB 引擎的任何拆分，在没有护栏的情况下都属于裸改 |
| P4 拆次级巨类 | 同上：压缩、子 Agent、委托执行、经验库四处必须有对应单测才能拆 |

#### 7.4.3 现有测试家底与空洞（实测 2026-12-11）

- 后端已有 **83 个测试文件**，覆盖较好的域：模型接入（10+）、工具系统（15+）、压缩（5）、项目知识库（3）、P2P（2）、成本（2）；
- **明显空洞**：`git` 域 0 个、文件资产域 0 个、经验库业务层 0 个（只有工具层测试）、智能体配置与委托几乎 0、**35 个控制器只有 1 个有契约测试**；
- **命名陷阱（重要）**：仓库里存在一批 `XxxCheck` / `XxxSelfCheck` / `XxxSmokeTest` 形式的**自检程序**（`main` 方法 + 断言，**没有 `@Test`**），surefire 不会单独执行，而是由 `SelfCheckSuiteTest` 用动态测试统一聚合。因此：
  1. **新写的测试一律用标准 `@Test`**，不要再增加 `main` 自检程序；
  2. 验收看 surefire 的「执行用例数」，不看退出码（`AGENTS.md` 第 8 节已记录「`mvn test` 曾显示成功但执行 0 个测试」）。
- 新增测试**不得依赖真实外部服务**（LLM Provider、网络、桌面环境），一律假对象或本地临时目录；需要真实环境的自检继续保留「手动运行」定位，不进 CI。

#### 7.4.4 工作量

每个域 0.5~1 天（补到 DoD 底线）；整体约 **6~10 天**，其中 P3 前置的引擎行为护栏最贵（2~3 天）。这笔投入**不算在 P1~P5 的工作量里**，需要排期时单列 —— 但它决定后面几个阶段到底是「有护栏的重构」还是「靠运气的大改」。

### 7.5 开工顺序：先全局两步，再按域垂直切片

**结论**：P0 与 P1 **全局一次做完**；从 P2 起改为**一次一个域、域内把搬迁 + 测试 + SQL 外置 + 注入收敛一次做完**（垂直切片），而不是「P2 全量搬完、再 P2.5 全量外置、再 P3 拆中枢」这种按阶段横向推。

> **执行进度（2026-12-15）**：批次 0 ✅、1 ✅、2（`cost`）✅、3（`datasource`）✅、4（`asset`）✅、5/5b（`git`）✅、6a~6c-3（`knowledge` 全域）✅、7a+7b（`llm` 模型接入域）✅、8a+8b（`conversation` 会话域）✅、9a+9b（`workspace` 项目工作区）✅、10a~10d-3c（`agent` 全域）✅、11a~11d（`ops` 运维与接入）✅、**12a~12d-4（`chat` 对话引擎：归位 + 跨域收口 + 行为护栏 + 拆中枢四步）✅**、**13（`p2p`：SQL 外置 + 命名对齐 + 白名单清零）✅**。验证：编译通过；413 个用例全绿；守卫严格模式未豁免违规 0；白名单已清零。重构批次全部完成；守卫已默认严格并挂进构建（见 v1.48）。**批次 14 收尾 ✅**：顶层只剩 13 个业务域 + 平台基础（已无 `model/` 目录）；**批次 15 契约清零 ✅**：3 个跨域契约下沉（`ChatRequest`/`PendingQuestion`→`chat`、`TurnPromptVO`→`conversation`），跨域引用全部改为门面原子参数/域内命令对象，XML resultMap type 同步。**批次 16 补漏 ✅**：`UserInitializer` 归入 `ops/support`，顶层 `initializer/` 包删除；顶层只剩 13 个业务域 + 4 个平台基础包（`common`/`config`/`util`/`filter`）+ 启动类。**批次 17 资源资产 ✅**：resources 按域归位（`tool/browser`、`tool/desktop`、`config/pricing`）、抽出 `EmbeddedScript`、新增 `ResourceAssetContractTest`。**批次 18 SQL 初始化归并 ✅**：启动期 DDL / 补列 / 种子全部收敛到 `schema.sql`（Java + P2P Mapper XML 侧零 DDL）；416 个用例全绿。**批次 19 边界守卫 + 平台反向依赖 ✅**：矩阵进守卫（R1~R6）、平台基础零业务依赖、目录小清理与文档对齐；416 个用例全绿。**批次 20 字段注入清零 ✅**：21 个文件改构造器注入（含 `DeepSeekServiceImpl`/`SystemController`/`P2pController` 等多依赖类），字段注入归零；416 个用例全绿 + 实际启动成功。

**为什么不按阶段全量横向推**：

| 横向推的问题 | 垂直切片的解法 |
|---|---|
| 中间态持续时间长（26 个 Mapper 全量外置要 2~3 天，其间新旧并存） | 每个域一次收敛到目标态，不留半成品 |
| 风险集中在一两个大阶段末尾，出问题时改动面巨大 | 每批只动一个域，出问题 `git revert` 一次即可 |
| 该域测试与搬迁不同批，违反 7.4 原则 | 测试与代码同批提交 |
| 无法早期发现「规则是否可落地」 | 第一批就是试点，能验证整套流程 |

**推荐批次顺序**（自底向上，被依赖者先动）：

| 批次 | 内容 | 为什么这个顺序 | 预估 | 前置 |
|---|---|---|---|---|
| **0** ✅ | **P0 立规矩**：依赖矩阵 + 守卫（零依赖 JUnit 扫描器 `ModuleBoundaryTest`）+ 白名单外置 | 规则先于搬迁，否则搬完才发现边界说不清 | 0.5 天（已完成） | 评审通过 |
| **1** ✅ | **P1 控制器域化**：34 个控制器按域分目录 + 5 处控制器直连数据访问全部收口 | 最薄的一层，机械搬迁，改完不再碰 | 1 天（已完成） | 0 |
| **2** ✅ | **试点：`cost` 成本用量域**（8 个文件归位、拆接口 + impl、15 条 SQL 外置 XML、补数据访问测试） | 最小域，最适合验证「搬迁→外置→测试→提交」整条流水线 | 0.5 天（已完成） | 1 |
| **3** ✅ | `datasource` 外部数据源（10 个文件归位、服务拆接口 + impl、6 条 SQL 外置 XML、补数据访问测试） | 只 4 个类 1 张表，练第二遍「Mapper 转 XML」 | 0.5 天（已完成） | 2 |
| **4** ✅ | `asset` 文件资产（21 个文件归位、服务拆接口 17 方法、20 条 SQL 外置 XML、跨域引用收口 2 处） | 有测试空洞，边搬边补；包内 `impl`/`model` 子包一并理顺 | 1 天（已完成） | 3 |
| **5** ✅ | `git`（结构归位）：`GitCommandExecutor` / `GitAuthStore` 从 `tool.impl` 移入 `git/support`，修正「业务域 → 工具域」的层次倒置；6 个 Git 工具补 import | 无 mapper、无 service，控制器直接编排命令 | 0.5 天（已完成） | 4 |
| **5b-1** ✅ | `git` 第一组抽 service：`GitWorkspaceService`（状态/差异/暂存/提交/历史 5 个方法）+ `GitResults` 结果封装；控制器 978 → 779 行 | 无测试先补 10 个用例；只搬不走样 | 0.5 天（已完成） | 5 |
| **5b** ✅ | `git` 控制器全部抽 service：7 个领域服务（工作区/凭据/储藏/分支与同步/标签/远程/历史与还原）、控制器 978 → 353 行、补 40 个用例 | 按能力分组，每组配测试；顺手给分支/标签名补了 '-' 前缀拦截 | 1.5 天（已完成） | 5 |
| **6a** ✅ | `knowledge` 域整体归位：4 Mapper + 4 Entity + 18 Service 全部迁入 `knowledge/`；43 条 SQL 外置 XML；补 7 个数据访问用例 | 数据层与 service 同批搬，否则会出现 7 处跨域引 mapper 的临时违规 | 1 天（已完成） | 5 |
| **6b** ✅ | `skill` 子域规范收敛：3 个无接口服务拆为接口 + impl；`SkillCatalogBuilder` 归入 `support/`；补 6 个 service 层用例 | 纯构建器抽接口无收益，归 support | 0.5 天（已完成） | 6a |
| **6c-1** ✅ | `lesson` 子域第一步：抽 `LessonAdminService`（管理查询/看板/聚类归并 7 个方法），`LessonService` 1357→1160 行；补 9 个用例 | 管理组依赖最少、风险最低，先切走 | 0.5 天（已完成） | 6b |
| **6c-2** ✅ | `lesson` 子域第二步：抽 `LessonSearchService`（检索/提示/命中追踪 25 个方法），`LessonService` 1160→531 行；分词与 OS 识别提为 support | 检索是只读链路，与写入闭环解耦后可独立演进 | 1 天（已完成） | 6c-1 |
| **6c-3** ✅ | `lesson` 子域第三步：抽 `LessonRecordService`（写入与反馈闭环 6 个方法），`LessonService` 删除 | 经验库写入闭环，改动影响面最大，放最后 | 1 天（已完成） | 6c-2 |
| **7a** ✅ | `llm` 域归位：Mapper/Entity/Service/Support/Profile 全部进 `llm/`；6 条 SQL 外置；2 处跨域收口 | 先让结构到位再抽接口 | 1 天（已完成） | 6c-3 |
| **7b** ✅ | `llm` 域接口化：`ModelListService` / `ProviderBalanceService` / `ProviderCapabilityService` 抽接口 + 失败路径测试；`ProviderRateLimiter` 归 support | 限流器是基础设施，抽接口无收益 | 1 天（已完成） | 7a |
| **8a/8b** ✅ | `conversation` 会话域：数据层归位（3 Mapper + 38 条 SQL 外置）+ 查询门面（8 个周边调用方收口） | 对话引擎四个文件的 7 处直连留给批次 12 | 2 天（已完成） | 7b |
| **9a** ✅ | `workspace` 归位：5 个服务 + 1 对接口/实现 + 2 个辅助类进 `workspace/`；无数据表，不涉 SQL | 该域只能做结构 + 接口化 | 1 天（已完成） | 8b |
| **9b** ✅ | `workspace` 接口化：`SnapshotService`（11 方法 + 9 个静态类）/ `CodeIndexService` / `CodeFormatService` / `FimService` / `ProjectBuildService`（6 方法 + 6 record） | 内部类随接口暴露保证调用方零改动 | 1 天（已完成） | 9a |
| **8（原）** | `workspace` 项目工作区 | 已拆为 9a/9b 执行 | — | — |
| ~~9~~ | ~~`conversation` 会话消息~~ | **已并入 8a/8b 完成**（原表把 workspace 编为 8、conversation 编为 9，实际执行时先做了 conversation） | — | — |
| **10** 🔄 | `agent` 智能体域（共 6 子批，已完成 4） | 归位 + SQL 外置 + 护栏已完成；剩大类拆分 | — | 9b |
| **10a** ✅ | `agent` 归位：13 service + 3 mapper + 11 model + 3 测试进 `agent/`；实现移入 `impl`，R5 三条豁免清空 | 纯移动，两个大文件不拆 | 0.5 天（已完成） | 9b |
| **10b** ✅ | `agent` SQL 外置（24 条 / 3 个 Mapper → `resources/mapper/agent/`）+ R2 收口（`P2pAgentService` / `AgentInvokeTool` 改走 `AgentConfigService`） | 白名单 20→15 条，豁免 121→95 处 | 0.5 天（已完成） | 10a |
| **10c** ✅ | `agent` 补护栏：5 个零测试类 56 用例（Hub 9 / Config 15 / Query 14 / Activity 7 / Invoke 11） | 267 用例全绿；Invoke 主链路留 10d | 1 天（已完成） | 10b |
| **10d** ⬜ | `agent` 大类拆分：`AgentForkManager` 95KB / `AgentInvokeServiceImpl` 75KB | **不可提前**，依赖 10c | 1~1.5 天 | 10c |
| **10d-1** ✅ | `AgentForkManager` 抽辅助类：`SubAgentPromptBuilder` + `SubAgentFileChangeExtractor`，1797 → 1636 行 | 纯函数，零风险 | 已完成 | 10c |
| **10d-2** ✅ | `AgentForkManager` 拆 `executeSubAgentCycle`：460 → 约 291 行 | 按变化点隔离，三步全部完成 | 已完成 | 10d-1 |
| ✅ 10d-2a | 完成判定抽为纯函数 `SubAgentCompletionJudge`（9 用例） | 零依赖，规则历史反复调过 | 已完成 | 10d-1 |
| ✅ 10d-2b | 工具执行抽为 `SubAgentToolRunner`（10 用例） | 授权工具集校验 + 高危判定，两条安全规则 | 已完成 | 10d-2a |
| ✅ 10d-2c | 高危授权等待抽为 `SubAgentApprovalWaiter`（10 用例） | 唯一阻塞 120s 的块；中断标志复位是历史 bug | 已完成 | 10d-2b |
| **10d-3** ✅ | `AgentInvokeServiceImpl`（1419 行）拆分 + poll 越权路径补测试 | 按职责分三段拆完 | 已完成 | 10d-2 |
| ✅ 10d-3a | 注册表拆为 `InvokeRecordRegistry` + `InvokeRecord` 提独立文件（9 用例） | 解开「poll 越权路径测不了」的结 | 已完成 | 10d-2c |
| ✅ 10d-3b | 消息/任务查询抽为 `InvokeMessageQuery`（272 行、11 个查询，13 用例） | 纯数据访问，可 mock 单测 | 已完成 | 10d-3a |
| ✅ 10d-3c | 结果打包抽为 `InvokeResultPacker`（221 行，15 用例） | 只格式化不改状态 | 已完成 | 10d-3b |
| ✅ **11** | `ops` 运维与接入 | 涉及鉴权过滤器与启动初始化，影响面大，放在控制面稳定后做 | 11a、11b、11c-1、11c-2、11c-3 全部完成 | 10 |
| ✅ 11a | 归位：7 mapper + 7 entity + 3 dto + 16 service（含接口分包） | 只需改包声明 | 已完成 | 10 |
| ✅ 11b | SQL 外置 XML（46 条）+ `OpsMapperXmlTest` 6 用例 | 规范硬要求 | 已完成 | 11a |
| ✅ 11c-1 | 接口分包：`McpServerService` 8 方法、`DataTransferService` 3 方法；`McpServerVO` 提顶层 VO | 规范硬要求 | 已完成 | 11b |
| ✅ 11c-2 | `mcp` 包（client 3 + server 4）归入 `ops/mcp` | 结构收益 | 已完成 | 11c-1 |
| ✅ 11c-3 | `LogServiceSearchTest` 由 main 自检转 JUnit（8 个用例，Suite 78→77、总数 339→346） | 存量整改 | 已完成 | 11c-2 |
| 🔄 11d | 剩余 main 自检逐步转 JUnit（首批 4/78；已被 `SelfCheckSuiteTest` 托管、不算裸奔）。已转：`FormatSmokeTest`、`ToolStatusTest`、`FimServiceBaseUrlTest`、`OutsideNoticeTest`（其中 `ToolStatusCheck` 已改名 `ToolStatusTest`） | 质量提升 | 持续 | 11c-3 |
| **12** 🔄 | `chat` 对话引擎（含 P3 拆中枢） | 它依赖所有域，**必须最后**；拆分前先写行为护栏 | 12a 已完成 | 11 |
| ✅ 12a | `chat` 域归位：15 类进 `chat/`（`service` 8 / `service/impl` 5 / `support` 2）+ 7 个测试跟随；`service/impl/` 清空删除；白名单 15→8 条 | 纯移动，不动结构 | 已完成 | 11 |
| ✅ 12b | 8 处跨域接回：14 个门面方法 + 38 处调用改走门面（对话引擎 4 个文件）；白名单 8→4 条，R2 豁免清零 | 周期耦合收口 | 已完成 | 12a |
| ✅ 12c | 对话引擎行为护栏：`DeepSeekServiceImplBehaviorTest` 15 个 @Test 锁 15 个纯逻辑方法（反射调用，34 个依赖传 null） | 拆中枢前先写测试 | 已完成 | 12b |
| **12d** 🔄 | 拆中枢 `DeepSeekServiceImpl`（6553 行） | 分四步走 | — | 12c |
| ✅ 12d-1 | 抽 `ChatPromptFragments`（4 个纯逻辑方法）；删 4 个死方法；6553→6421 行 | 纯逻辑先走，零行为变化 | 已完成 | 12c |
| ✅ 12d-2 | 抽 `ChatRequestFields`（6 方法）+ `ChatResultParsing`（5 方法）；23 处调用改静态调用；6420→6242 行 | 仍是纯逻辑，无依赖 | 已完成 | 12d-1 |
| ✅ 12d-3 | 抽经验追踪子系统：`chat/support/LessonTracker`（注入去重表 + F3 注入追踪表 + 清算/清理，10 个用例） | 有自己的状态，相对独立 | 已完成 | 12d-2 |
| ✅ 12d-4 | 拆 `handleStreamingPhase`（1186 → 约 460 行）：抽出 11 个私有方法 + 2 个 record（流式完成处理链 / 工具调用审批流 / 自动执行 / 审批预检 / 摘要构建 / 空回合与截断续写） | 主方法减负约 61%，行为不变（只搬位置） | 已完成 | 12d-3 |
| ✅ 13 | `p2p` | 最小对齐完成：4 个 Mapper 41 条注解 SQL 外置到 `resources/mapper/p2p/`（新增 `P2pMapperXmlTest` 4 用例 H2 验真）；3 个 `*Helper` 命名对齐为 `P2pCrypto` / `P2pTlsManager` / `ConnectionStringUtil`；白名单清零 | 不动结构 | 已完成 | 12d-4 |
| ✅ 14 | 收尾（顶层清理） | P2P mapper/实体归位；projectcontext→knowledge、service 根 4 类归 tool/workspace/knowledge；scheduler→workspace；单域 model 按域下沉；全局 model 只留 3 个跨域契约 | 顶层只剩 13 个业务域 + 平台基础 + model(3) | 已完成 | 13 |
| ✅ 15 | 契约清零（拆除跨域 model 引用） | 3 个跨域契约下沉到 chat/conversation；chat 门面改原子参数 + 委托命令 DTO；PendingQuestionStore 新增跨域安全 API；快照提问改返回 Map；全局 model/ 目录删除 | 顶层只剩 13 个业务域 + 平台基础 | 已完成 | 14 |
| ✅ 16 | 补漏：`initializer` 归位 | `UserInitializer`（依赖 ops 门面）→ `ops/support/`，顶层 `initializer/` 目录删除 | 顶层只剩 13 个业务域 + 4 个平台基础包 + 启动类 | 已完成 | 15 |

**每批的固定动作（模板，9 步）**：

1. 跑基线：`mvn test` 记录**执行用例数**与失败数（必须是绿）；
2. 补该域 DoD 底线测试（缺口大的域先补，参考 7.4.3）；
3. 建目标包 → `git mv` 搬迁（纯移动 + 改 import，不改逻辑）；
4. 该域数据访问接口转 XML（配 `mapper-locations`，逐方法比对结果）；
5. 改到的类顺手收敛为构造器注入（`final` + Lombok）；
6. `mvn -q -DskipTests compile` + 实际启动 + 冒烟四件事；
7. `mvn test` 全绿且执行数不下降；
8. 清理守卫白名单中该域条目（**不允许留着**）；
9. 单个提交 `refactor(<域>): ...`，更新台账。

**三条硬例外（不能按批随便动）**：

1. **`platform` 基础包不搬家**：`common` / `util` / `config` / `filter` 被所有域依赖，搬它牵连全项目 import、收益极低 —— 保持原位置，只做内部子包整理（`initializer/` 例外：它只有 `UserInitializer` 且依赖 ops 门面，已在 v1.51 归入 `ops/support`）；
2. **跨域共享契约最后动**：`model` 里被多个域共用的出参，等所有域搬迁完成后再按域下沉，否则每批都要连带动别的域；
3. **`chat` 永远最后**：它是编排者，依赖所有门面；先动它只会反复返工。

**试点建议（重要）**：先只做批次 0、1、2 三步，用 `cost` 域跑通整条流水线（其中包括一次真实的「注解 SQL 转 XML」）。跑完后复盘三件事：守卫会不会误报、搬迁有没有漏改暗坑、测试能否兜住。确认流程顺畅，再按批次表规模化 —— **别一上来就开三个域并行**。

---

## 8. 不能破坏的约束（迁移红线）

### 8.1 对外契约

- **REST 路径保持不变**（前端已固化，路由一律 `/api/<资源复数>`）；控制器换包不影响路径，但**禁止顺手改名**；
- **SSE 事件协议不变**：事件种类与字段名不得改动（`tool_call_start` / `ask_user` / `delegate_progress` / `task_error` 等）；
- 统一响应结构（`ApiResponse`）与响应码枚举不变。

### 8.2 工具与缓存

- **工具 schema 不得变化**：`system + tools` 前缀缓存一旦变化，命中率归零（回本周期 100~150 轮）。搬包/拆类时**禁止改动工具名、描述、参数结构**；
- 工具结果体积预算只允许在单一位置定义，搬迁时不得在新位置复制阈值。

### 8.3 数据

- 表结构与字段名**零变更**；表结构变更只允许追加到 `schema.sql`；
- 数据访问接口迁移时保持 SQL 与参数语义完全一致；禁止 `SELECT *`；
- **SQL 一律写在 XML 中**，代码里只允许保留 `@Mapper` / `@Param` / `@Options` 这类非 SQL 注解；注解 SQL 属存量欠账，只减不增。

### 8.4 工具链假设（本次已核实）

| 假设 | 结论 | 对迁移的影响 |
|---|---|---|
| MyBatis 是否有 XML 映射文件 | **无**（`src/main/resources` 下无 `*Mapper.xml`），全部注解式 SQL | 与目标规范冲突，需 P2.5 外置；搬迁期先建 XML 骨架 |
| `mapper-locations` 配置 | **已配置**（批次 2 补齐）`classpath*:mapper/**/*.xml` | 不配则 XML 不被加载，表现为启动或调用报「找不到语句」 |
| 类型别名扫描范围 | `type-aliases-package: com.example.agentdeepseek`（根包） | 实体换包不影响别名解析 |
| 是否有 `@MapperScan` / `@ComponentScan` 限定路径 | **有**：启动类原写 `@MapperScan("com.example.agentdeepseek.mapper")`（只扫顶层 mapper 包）；批次 2 已改为 `basePackages = 根包` + `annotationClass = Mapper.class` | **必须随域迁移同步放宽范围**：Mapper 移入 `<域>/mapper/` 后若不放宽，启动报「required a bean ... could not be found」，而编译与纯 MyBatis 测试都发现不了 |
| 服务是否按包名做 AOP 切面 | 需在 P1 前用一次全量检查确认（切点若写死包路径，换包会静默失效） | P1 前置检查项 |

### 8.5 规范文件

- `AGENTS.md` 是团队资产，**仅在用户明确要求时修改**。v1.6 已按用户指令**全量重构**（保留「唯一写法原则」并具体化为四条硬边界）：
  1. **包结构改为域优先**：`<域>/controller/`、`<域>/service/`、`<域>/service/impl/`、`<域>/model/`、`<域>/mapper/`、`<域>/support/`；明确「不再新增 `service/` 根接口、`service/impl/` 实现、顶层 `controller/` 包」；
  2. **依赖注入**：`final` + `@RequiredArgsConstructor`、单构造器不写 `@Autowired`、禁止字段注入（含 `@Resource`）、多实现用 `@Qualifier`；
  3. **SQL 外置 XML**：新增硬要求（`mapper/` 只放接口与非 SQL 注解）；
  4. **构建验证与测试**：新增架构守卫命令、豁免清单只减不增、测试必须用 `@Test`（禁 `main` 自检）、验收看执行用例数、改域同批补测试；
  5. **第 9 节**：新增「重构按批次表推进、每批只动一个域」。
- 字数约束：重构后 **3910 字符**，仍在 4000 预算内（超限会被静默降级为章节清单，见项目台账约束）；后续往里加内容先核字数。

---

## 9. 与现有文档的关系

| 文档 | 关系 |
|---|---|
| `ARCHITECTURE.md` | 保持「现状全景」定位；P5 时同步数字与新增模块（当前滞后：427KB vs 187KB、35 vs 25 控制器、26 vs 24 数据访问，缺 `codeindex`/`fim`） |
| `AGENTS.md` | 开发规范唯一权威；v1.6 已按新设计**全量重构**（域优先包结构、构造器注入、SQL 外置、测试与守卫要求），字数 3910/4000 |
| `docs/MODULE_BOUNDARIES.md`（待产出） | 将来作为依赖矩阵与守卫规则的唯一依据 |

---

## 10. 待决策事项

1. 域划分是否认可（特别是 `ops` 合并四个子域、`knowledge` 合并经验/技能/项目地图）；
2. 迁移节奏：一次性完成 P1+P2，还是按域分批（推荐分批：每批一个域，独立提交、独立验收）；
3. 依赖守卫选型：ArchUnit 测试 vs 轻量脚本；
4. `AGENTS.md` 分层表述是否要同步改为「域优先」；「实现放 `impl` 子包」与「构造器注入写法」已于 v1.2 按用户指令写入；**「数据访问层强制 XML 映射、禁止注解 SQL」尚未写入**，待确认后补进第 6 节；
4.1 XML 放置位置：`resources/mapper/<域>/`（推荐，便于按域定位）还是与接口同目录镜像（便于方法级跳转）；
4.2 注解 SQL 存量迁移节奏：一次性全量外置，还是按域分批（推荐分批，每个域的 Mapper 一次搬完，避免同一个接口长期半注解半 XML）；
5. 6.15 列出的 5 个归属待定项；
6. 是否补一份英文版本文档（与 `ARCHITECTURE_EN.md` 的维护习惯一致）；
7. 是否引入覆盖率门槛（Jacoco + 最低阈值）—— 建议按域渐进开启（先要求「新增/改动的类」有覆盖），避免一次性卡死历史欠账。

---

## 附录 A：P3 拆分对话引擎的建议切分

| 协作类 | 职责 | 来源代码 |
|---|---|---|
| 请求编排器 | 接收请求、创建/复用运行态、串联上下文装配与模型调用、收尾落库 | `DeepSeekServiceImpl` 的入口与生命周期段 |
| 工具循环驱动 | 迭代判定、工具执行调度、死循环检测、评委与扩容 | `ToolLoopManager` + 入口内循环段 |
| 上下文装配器 | 系统提示词、历史、压缩摘要、技能目录、语言指令、消息净化 | `ContextBuilder` |
| 压缩编排器 | 估算口径、阈值决策、摘要执行、压缩记录落库 | `CompactionService` |
| 事件推送器 | SSE 事件构造与广播 | `AgentEventBus` |
| 持久化器 | 用户/AI/工具消息落库、占位补全 | `MessagePersister` |
| 交互协调器 | 审批与澄清、补充需求、中断标志 | `PendingQuestionStore` + `SupplementStore` + 中断守卫 |

目标：单个类控制在 1200 行 / 50KB 以内；公共入口签名不变，内部改为委托调用。

## 附录 B：冒烟清单（每次迁移后人工执行）

1. 新会话发一句话，能正常流式返回；
2. 让 AI 读一个文件（触发工具调用与结果卡片渲染）；
3. 长会话触发一次上下文压缩，观察压缩状态条与压缩记录落库；
4. 触发一次中断，再发一句话，确认没有残片污染；
5. 检查成本看板有本轮记录；
6. 切会话、翻历史（按轮分页）正常；
7. 桌面端启动一次，确认终端、文件树、Git 面板可用。