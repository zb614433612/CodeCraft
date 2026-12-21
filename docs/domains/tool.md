> 🌐 English Version：[🇬🇧 TOOL_EN](./tool_EN.md)

# tool 域 — AI 工具（执行器 · 权限 · 后处理 · 内置工具集）

> 版本：v5.2.5 ｜ 更新：2026-12-21
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`tool` 行）

---

## 1. 一句话

tool 域是 **AI 工具的统一执行与治理层**：工具接口与注册表、`ToolExecutor` 统一执行管道（参数校验 / 快照 / diff / 结果裁剪 / 原文存档 / 失败记录）、三层权限防护、编辑后处理（格式化 + 诊断）、搭车式任务进度，以及 26 个内置工具（另有 9 个已废弃的兼容层 `InternalTool`）。

## 2. 包结构

### 2.1 顶层（域骨架）

| 文件 | 职责 |
|---|---|
| `Tool` | 工具契约：`getName` / `getDescription` / `getParameters`（JSON Schema）/ `execute(JsonNode)` |
| `ToolRegistry` | 工具注册表（`ConcurrentHashMap`：register / getTool / getAllTools / removeTool） |
| `ToolInitializer` | `ApplicationRunner`：启动时把 `List<Tool>` 全部注册进 `ToolRegistry` |
| `InternalTool` | 已合并 / 已废弃工具的兼容标记接口（实现它 = **不注册**进 ToolRegistry） |
| `ToolExecutor` | 统一执行器（工具调用解析、校验、执行、结果构建、裁剪、存档；1766 行，域内最大类） |
| `ToolException` | 结构化失败异常（`INVALID_ARGS` / `NOT_FOUND` / `PERMISSION_DENIED` / `TIMEOUT` / `INTERNAL` / `NOT_EXECUTED`，码长上限 64） |
| `PermissionContext` | ThreadLocal 权限请求上下文 + 会话级「全部同意」+ 定时任务权限档位 |
| `ExecutionTokenManager` | 旧的会话级授权令牌（历史机制，已由 `ToolExecutionPipeline` 取代） |
| `ToolSetMerge` | 工具清单「稳定合并」（旧顺序保留、新工具尾部追加）——前缀缓存契约 |

### 2.2 子包

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `ToolRegistryController`、`BrowserSessionController` | `/api/tools/registry`、`/api/browser/sessions*` |
| `service` | `ToolDetailService`（门面）+ `impl/ToolDetailServiceImpl` | 操作详情 markdown、参数级 `displayMeta`、是否受限 |
| `permission` | `ToolPermission`（注解）、`OperationCategory`、`ToolPermissionLevel`、`ToolPermissionMetadata`、`ToolPermissionRegistry`、`ToolExecutionPipeline`、`PathSecurityChecker`、`DeleteBoundary`、`OutsidePathNotice`、`SideEffectFreePreflight`、`ToolAuditLogger` | 三层权限 + 审计 |
| `postedit` | `PostEditPipeline`、`Formatter`、`Diagnostic` | 编辑后格式化 → 诊断 |
| `task` | `TaskProgressStore`、`TaskProgressSupport`、`TaskListJson`、`TaskItem`、`TaskStatus`、`TaskPriority`、`TaskProgressConfig` | 搭车式任务进度（`task_progress` 字段） |
| `browser` | `BrowserBridgeClient`、`BrowserConfig`、`PageSnapshotter` | 浏览器桥（Electron 主进程 HTTP 通道）+ 页面快照 |
| `desktop` | `DesktopPlatformAdapter` / `DesktopPlatforms`、`UiaElementDetector`、`UiaElementOperator`、`UiaScriptRunner`、`OcrTextDetector`、`DesktopWindowEnumerator` / `Focuser` / `Baseline` / `Registry`、`DesktopElementRegistry`、`DesktopVerifyRegistry` / `Support`、`DesktopBackgroundInput`、`CaptureContext` / `CaptureContextRegistry`、`ClickFeedbackSupport`、`DesktopActionSummary` 等 | 桌面自动化底座（UIA / OCR / 窗口 / 元素 / 预检校验） |
| `support` | `CommandEnvironmentService`、`ShellDiscoveryService` | 命令环境卡（启动时探测一次、缓存不变，拼进 command 工具描述） |
| `impl` | 26 个注册工具 + 9 个 `InternalTool` + 专题子包（见 4.7 / 4.8） | — |

## 3. 对外接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/tools/registry` | 工具注册表（按分类分组，含描述） |
| GET | `/api/browser/sessions` | 查询 AI 浏览器标签状态（`available=false` 表示本机没有桌面客户端桥） |
| POST | `/api/browser/sessions/show` | 显示 / 隐藏某会话的 AI 浏览器窗口 |
| POST | `/api/browser/sessions/close` | 关闭某标签，或 `all=true` 关闭全部 |

## 4. 核心链路

### 4.1 注册与下发

- 启动：`ToolInitializer`（`ApplicationRunner`）把容器中所有 `Tool` bean（`@Component`）注册进 `ToolRegistry`；
- 下发：`DeepSeekServiceImpl` 按 `deepseek.tool-groups`（提示词 → 工具名清单）与 Agent 配置解析工具名，交给 `ToolExecutor.buildToolDefinitions(...)`；
- **顺序即契约**：工具定义在请求体头部，上下文缓存按前缀匹配。`ToolSetMerge.stableMerge(previous, latest)` 保证「旧清单里仍在的保持原相对顺序，只有新出现的工具追加在末尾」——库里的顺序 = 在飞顺序，否则一次改工具会把缓存前缀打断两次。

### 4.2 执行链路（`ToolExecutor.executeSingleToolCall`）

按顺序：

1. 清空「注入 user 消息」通道（M5 防御）；
2. 校验 `toolCallId` / `function.name`：**缺失时返回明确错误结果而不是 null**（生成 `call_xxxxxxxx` fallback id 保证能配对回传）；
3. 解析 `arguments` JSON；找不到工具 → 记录经验并返回明确错误；
4. **搭车进度** `TaskProgressSupport.consume(...)`：提取 `task_progress` → 更新清单与台账 → **从参数中剥离**（放在白名单/动作补齐/必填校验之前）；
5. **授权白名单**：`ToolContext.getAllowedTools()` 非 null 时，不在清单内的工具直接拒绝；
6. **action 自动补齐** `fixMissingAction`：缺 `action` 时按工具语义推断（如 `inferFileExplorerAction`），推断失败返回精确修复指导；
7. **必填参数前置校验** `validateRequiredParams`：在创建快照 / 执行之前拦截「缺了必然失败」的参数；
8. **代码快照**：`isFileModifyingTool`（读 `@ToolPermission.modifiesFiles()`，**不再按工具名判断**）→ 执行前 `snapshotService.createSnapshot(...)`；
9. **执行**：`ToolExecutionPipeline.execute(...)`（三层权限 + 审计，见 4.3）；
10. **diff 与空快照丢弃**：工具失败先 `discardSnapshotIfUnchanged`（内容一致才丢弃），否则 `computeDiffStats`；
11. **进度回显**：`progress.ack()` 追加到结果末尾（模型下一轮一定读得到）；
12. **展示元数据**：`ToolDetailService.generateMeta(...)`（失败只降级为空，不让成功调用变失败）；
13. **状态判定** `deriveStatus` → `success / error / cancelled`（`null` 视为 error；空串是合法成功；`未获批准` / `⛔ 任务已取消` 判 cancelled；不要用「已取消」做关键词——`git_submit` 的「✅ 已取消全部暂存」是成功）；
14. **错误码**：文本判据命中 error → 统一 `BUSINESS_ERROR`（不要按工具名穷举错误码表）；抛异常走 `describeFailure` 归一化（`ToolException` 自带码，普通异常 → `INTERNAL`）；
15. **成长体系**：`LessonRecorder.recordAsync(...)` 异步记录失败样本；
16. **任务台账**：`recordFailuresToLedger(...)` 把本轮失败记进 `.codecraft/tasks/<domain>/findings.md`。

> 异常出口唯一：任何异常都变成结构化失败结果，`ToolCallResult` 带 `status` / `errorCode` / `statusSource`（`text` 或 `exception`）。

### 4.3 三层权限（`ToolExecutionPipeline`）

`@ToolPermission`（标在 `Tool` 实现类上）字段：`category`、`affectsData`、`isPathSensitive`、`highRisk`、`modifiesFiles`、`description`。

三层防护语义：

- 层面一（数据影响）：`manual` 模式下 `affectsData=true` → 弹窗授权；
- 层面二（路径穿透）：`manual` 模式下 `isPathSensitive=true` 且路径超出项目根目录 → 弹窗授权；
- 层面三（高危操作）：`auto` 模式下 `highRisk=true` **也需要**弹窗授权。

执行阶段顺序（`ToolExecutionPipeline.execute`）：

| 阶段 | 内容 |
|---|---|
| 0 | 会话级「全部同意」→ 跳过全部检查（**定时任务档位优先**：传了 `taskPermissionLevel` 时不认会话级批准，防「复用上次会话时点过全部同意」把 read/workspace 边界拆掉） |
| 0.5 | `SideEffectFreePreflight`：工具声明「本次调用无副作用」（如桌面坐标预检只生成校验图）→ 免授权直接执行，避免预检轮 + 执行轮两次弹窗 |
| 1.0 | 定时任务权限档位：`read` → 拒绝会改数据或高危的工具；`workspace` → 路径敏感工具越界直接拒绝（无人值守不能等弹窗）；`full` → 上下文已 `setApproved` |
| 1.1 | 层面一：`manual + affectsData` → `PermissionContext.requestPermission` |
| 1.2 | 层面二：`manual + isPathSensitive` → `PathSecurityChecker.checkAndRequest` |
| 1.3 | 层面三：`auto + highRisk` → `requestHighRiskPermission` |
| 2 | 审计日志 `ToolAuditLogger.log(...)` |
| 3 | `tool.execute(arguments)` |

配套：
- `ToolPermissionRegistry`：在 `afterPropertiesSet` 阶段扫描 `List<Tool>` 的注解生成元数据（早于 `ToolRegistry` 的 Runner 阶段）；同时支持 `register/unregister` **动态注册**（MCP 外部工具，同名覆盖）；
- `PermissionContext`：ThreadLocal 承载 `PendingQuestionStore` 请求通道；`sessionApprovedConversations` 存「全部同意」的会话；拒绝文案固定含「未获批准」（`deriveStatus` 据此判 cancelled）；
- `DeleteBoundary` / `OutsidePathNotice`：删除边界与「项目外操作」提示（项目外删除走回收站，见 `delete-file.*` 配置）。

### 4.4 结果裁剪与原文存档（`buildToolMessages`）

- 统一截断在**写入前执行一次**（`ToolResultBudget.apply(工具名, 原文, 可存档则传 toolCallId)`）；历史组装阶段只做幂等兜底，不能回溯改写（截断点漂移会让前缀缓存全量失效）；
- 截断形态：**去尾保留头部** + 剩余字符数提示 + `result_id`（= `tool_call_id`，三处同一个值：截断提示、落库原文、`read_tool_result` 查询）；
- 展示侧同语义（2026-12-17）：后端结构化 `tool_result` 事件截断（8000 字符，`ToolLoopManager#clipForEvent`）与前端工具卡片截断（4000 字符，`clipToolDetail`）同样**保头去尾**（不再「中间省略」），仅保留尾部 `[TOOL_RESULT]` 差异块与 `---TASK_JSON---` 任务清单块；
- 被截断的原文经 `ToolResultRawService.saveRaw(...)` 存入 `tool_result_raw`（不进上下文），模型用 `read_tool_result` 按 `result_id + offset/limit` 分页续读；
- 无会话 ID 时传 null 引用号（提示里不承诺「已存档」，避免模型去查查不到）；
- 预算：`tool.result-budget.default-chars=12000`，按工具覆盖（`file_explorer: 120000`、`web_fetch: 24000`、`read_tool_result: 30000`、`task_manager: 30000`、`lesson: 20000`、`command: 20000` 等）；`enabled=false` 是应急回退开关。

### 4.5 编辑后处理（`postedit`）

- `PostEditPipeline.execute(path)`：**先 `Formatter.format`，再 `Diagnostic.diagnose`**（格式化后的代码诊断更准），各环节独立、单环节失败不阻塞；
- `Formatter`：Java → Maven Spotless / JavaFormat；前端与配置类文件（ts/tsx/js/jsx/vue/css/scss/less/json/html/md/yml/yaml）→ Prettier；Python → autopep8 / Black；
- `Diagnostic`：`.java` → javac 单文件（fast）/ `mvn compile`（full）；`.ts/.tsx` → `tsc --noEmit`；`.js/.jsx` → `node --check`；`.py` → `py_compile`；`.json` → json.tool / node；
- 配置：`edit-file.formatter.*` / `edit-file.diagnostic.*`（`level: fast|full`，各自超时不阻塞）。

### 4.6 搭车式任务进度（`task` 包）

- 字段名 `task_progress`（与 Cline 同名），任意工具调用都可附带；`TaskProgressSupport.EXCLUDED_TOOLS = {task_manager, ask_clarification}`（下发与执行共用同一份集合）；
- 流程：提取 → `TaskProgressStore` 更新（会话级，读写锁串行，30 分钟 TTL）→ 剥参 → 结果末尾回显 `ack`；
- **合并规则（防丢任务）**：新清单是权威；消失且已完成 → 移除；消失但仍未完成 → **保留**并告警；新增 → 追加编号顺延；空清单 → 拒绝（防误清空）；
- 失败只记日志、不阻断主工具。

### 4.7 内置工具清单

**26 个已注册工具**（与 `deepseek.tool-groups` 的 `code_agent_prompt.txt` 组一致，顺序即下发顺序）：

| 分组 | 工具名（类） |
|---|---|
| 文件与项目 | `file_explorer`（`FileExplorerTool`）、`file_writer`（`FileWriterTool`）、`word_edit`、`excel_edit`、`project_info` |
| 命令 | `command`（`CommandTool`） |
| 网络 | `web_search`（`SearchTool`）、`web_fetch`（`WebFetchTool`）、`check_network`（`NetworkCheckTool`）、`http_request`（`HttpRequestTool`） |
| 数据 | `execute_sql`（`ExecuteSqlTool`） |
| 协作与过程 | `agent`、`agent_invoke`、`agent_config_manager`（6 个 action：`list` / `get` / `update_tools` / `update_prompt` / `create` / `delete`）、`task_manager`、`ask_clarification`、`schedule_task`、`skill`、`lesson`、`mcp_server_manager`、`query_tool_history`、`chat_attachment` |
| Git | `git`（`GitTool`，六合一） |
| 桌面 / 浏览器 | `desktop`（`DesktopTool`）、`browser`（`BrowserTool`） |
| 截断续读 | `read_tool_result`（`ReadToolResultTool`） |

**9 个 `InternalTool`（不再注册，兼容层）**：`GitQueryTool`、`GitSubmitTool`、`GitBranchTool`、`GitStashTool`、`GitTagTool`、`GitRemoteTool`（已被 `git` 合并）、`ScreenCaptureTool`、`DesktopControlTool`（含 `VerifyPreviewRenderer`）、`DesktopWindowTool`（已被 `desktop` 合并）。

**`agent_config_manager` 的安全约束**：`delete` 走两段式确认——先不带 `confirm` 调用拿到「将删除什么」的预览，向用户复述并取得明确同意后再带 `confirm=true` 才真删（`confirm` 只认布尔 `true`）；**七道闸门**（其中硬拒绝 5 条）按「缺 `agent_config_id` → 配置不存在 → 内置 → 系统级 → 非本人 → 当前会话在用 → `confirm`」判定，**内置必须早于系统级**；`create` 只能建归属当前用户、非默认、非内置的智能体，`tools` 不传或空数组 = 不限定工具（不写 `"[]"`），且不会切换当前会话。

### 4.8 子包专题

- **browser**：`BrowserBridgeClient` 读 Electron 主进程写的握手文件 `<userData>/runtime/browser-bridge.json`（`{port, token, pid}`，系统分配空闲端口 + 零配置），并**硬绕过系统代理**（发往 127.0.0.1 的请求被代理接管是常见坑）；`PageSnapshotter` 执行 `resources/tool/browser/snapshot.js` 采集「可见可交互元素清单」，渲染成紧凑文本（不用 outerHTML，几万 token 变几百 token）。
- **desktop**：平台抽象 `DesktopPlatformAdapter`（Windows UIA 实现 + 默认兜底），UIA 元素检测 / 操作 / 脚本执行，OCR 文本识别兜底，窗口枚举 / 置前 / 基线 / 注册表，元素注册表，预检校验（`DesktopVerifyRegistry` / `VerifyPreviewRenderer`），背景输入，点击前后帧差分回执，采集上下文。
- **webfetch**：`WebFetchTool` 只是编排器（参数校验、通道调度、内容提取、结果格式化）。通道按成本排序：`OfficialApiChannel`（模型服务商自带抓取）→ `JinaChannel`（第三方渲染，有代理/额度前提、429 冷却）→ `LocalHttpChannel`（本地抓取，多 UA 重试 + 反爬拦截页识别，永远可用）。任一成功即终止，失败把「试过什么、为什么失败」完整告诉模型；`QualityGate` 是唯一质量判定（不合格返回诊断与升级建议），`UrlSafety` 做 URL 安全（内网目标跳过所有第三方通道），`EmbeddedDataExtractor` 在正文不足时补充内嵌数据。
- **websearch**：`QueryRouter` 按「网络模式 + 查询语言」排通道顺序（有代理可排全球源，直连只排国内可达源；中文优先 `bing-cn`，其余优先 `bing-global`）；提供方 `BingRssProvider` / `DuckDuckGoProvider` / `BaiduProvider`，`ResultFuser` 融合多源结果，`RedirectUnwrapper` 解跳转链接。
- **readfile**：`FileReadEngine` 流式读取（`Files.lines`，防大文件 OOM）：行范围 / 分页 / 单行截断（8000 字符），**输出总量不在这里截断**（统一交 `ToolResultBudget`）；`CodeOutline` 代码骨架、`FileNotFoundHandler` 相近文件建议、`FileOutputFormatter` 行号格式化。
- **document / office**：`ParserFactory` → `PdfParser` / `WordParser` / `ExcelParser` / `TextParser`（附件读取）；`WordDocService` / `ExcelDocService`（POI，锚点式编辑：读到的段落编号 / 单元格坐标直接是编辑入参）。
- **support**：`ShellDiscoveryService` 探测本机 shell 类型；`CommandEnvironmentService` 启动时生成一次「命令环境卡」拼进 command 描述（内容稳定不变以保前缀缓存）。

## 5. 配置（`application.yml`）

| 键 | 说明 |
|---|---|
| `tool.result-budget.*` | 统一截断（`enabled`、`default-chars=12000`、`include-guide`、按工具预算表） |
| `delete-file.*` | 受保护目录、目录删除告警阈值、`use-trash`（项目外移回收站，禁止永久删除、三类灾难禁区） |
| `edit-file.*` | 后处理开关 / 超时 / `level: fast|full` |
| `network-tool.*` | 搜索源顺序（有/无代理两套）、缓存、UA 池、重试、反爬关键词、Jina 策略、`proxy.*`（auto 探测端口） |
| `desktop.*` | 总开关、截图标准化（长边 1280）、元素检测、批量动作上限、动作延迟、`verify-before-click`、点击回执 |
| `codecraft.browser.*` | 浏览器开关、默认可见、视口、`allowed-hosts` / `blocked-hosts`、桥超时、快照元素上限 |
| `codecraft.task-progress.*` | 搭车进度开关、`max-lines=20`、`max-line-length=120` |
| `command.*` | `exec.background-after-seconds=20` / `background-after-build-seconds=10`（前台超时转后台） |

## 6. 依赖与协作

- 允许依赖（`tool` 行）：`conversation`、`agent`、`workspace`、`git`、`asset`、`datasource`、`knowledge`、`ops`、`platform`；**不依赖 `chat`**（避免引擎与工具互相咬死），也**不依赖 `llm`**。
- 现状例外：`WebFetchTool` / `OfficialApiChannel` / `SearchTool` / `DeepSeekAnalyzer` 等引用 llm 平台客户端或他域 support，属于 `ModuleBoundaryAllowlist` 的 **R6 / R2_SUPPORT 豁免基线**（只减不增）。
- 对外门面：`ToolDetailService`（展示详情与元数据）；`ToolRegistry` / `ToolExecutor` / `ToolPermissionRegistry` 被 chat 引擎、agent fork、p2p 等直接使用。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `tool/controller/ToolRegistryControllerTest` | 注册表接口 |
| `tool/impl/ReadToolResultToolTest`、`CommandNeverEndingTest`、`DeleteFlowTest`、`GrepMergeTest`、`OutsideNoticeTest` | 截断续读、长命令、删除边界与回收站、grep 合并、项目外提示 |
| `tool/impl/AgentConfigManagerToolTest`、`DesktopWindowToolTest`、`ScreenCaptureTextTest` | 配置管理工具（含 `create` / `delete` 的参数校验与七道删除闸门）、窗口工具、截图坐标文本 |
| `tool/impl/office/OfficeDocServiceTest`、`tool/impl/readfile/ReadFileEnhancementTest` | Office 编辑、文件读取增强 |
| `tool/impl/webfetch/WebFetchCoreLogicTest`、`tool/impl/websearch/SearchCoreLogicTest` | 抓取通道与质量闸门、搜索路由与融合 |
| `tool/permission/DeleteBoundaryTest` | 删除边界 |
| `tool/task/TaskProgressStoreTest`、`TaskProgressSupportTest` | 合并规则、搭车提取与剥离 |
| `tool/desktop/*Test` | 自动化底座（元素观测、窗口基线、UIA 脚本等） |

另有元数据一致性自检：`node scripts/run-selfchecks.cjs ToolMetadataConsistency`（新增 / 改动带 `action` 的工具后必须跑）。

## 8. 改动注意

- 新工具：`impl` 下 `@Component implements Tool` + `@ToolPermission`（落盘改文件必须 `modifiesFiles = true`）→ 在 `application.yml` 的 `deepseek.tool-groups` 登记 → 有 `action` 的同步 `ToolExecutor` 元数据表并跑 `ToolMetadataConsistency` → 补 `@Test`；
- **工具清单只能在尾部追加**（`ToolSetMerge`），不要重排；
- 不要自己截断结果，交给 `ToolResultBudget`；
- 权限判定不要加回「按工具名硬编码」；三层语义与阶段顺序改动要同步 `ToolExecutionPipeline` 类头与测试；
- 工具异常想精确报错就 `throw new ToolException(码, 人话消息)`（消息不要自带「【参数错误】」前缀）；
- 新字段 / 新配置进入 `ToolExecutor` 前先想清楚「是否该在所有工具之前剥离 / 校验」，避免污染业务参数。
