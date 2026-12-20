> 🌐 English Version：[🇬🇧 WORKSPACE_EN](./workspace_EN.md)

# workspace 域 — 工作区（文件 · 快照 · 检索 · 构建 · 补全）

> 版本：v5.2.2 ｜ 更新：2026-12-20
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`workspace` 行）

---

## 1. 一句话

workspace 域管理「用户的项目工作区」：文件树与读写、路径解析与检索、**按轮代码快照与回滚**（文件系统存储，不落库）、javac 语法树符号索引、项目构建 / 运行 / 终端执行、编辑器行内补全（FIM）、代码格式化，以及文件系统操作（复制 / 移动 / 回收站）。

> 本域**没有 mapper、没有数据库表**：快照与回收站都在文件系统，索引在内存。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `ProjectController`、`ProjectFsController`、`ProjectBuildController`、`SnapshotController`、`CodeCompletionController` | `/api/project`、`/api/project/fs`、`/api/snapshots`、`/api/code` |
| `service` | `ProjectService`、`SnapshotService`、`CodeIndexService`、`ProjectBuildService`、`FimService`、`CodeFormatService` | 6 个对外门面 |
| `service/impl` | 对应 6 个实现（`SnapshotServiceImpl` 1031 行、`ProjectServiceImpl` 约 35KB 为域内大头） | — |
| `support` | `JavaSourceIndexer`（javac 语法树建倒排索引）、`TrashService`（系统回收站）、`RunningProcessManager`（后台运行进程 + 5000 行输出缓冲） | 基础设施 |
| `model` | entity：`CodeIndex`；dto：`FileInspectDto`、`FileStatDto`；vo：`ProjectTreeNode`、`DirectoryEntry`、`TextMatchVO`、`DefinitionVO` | — |

## 3. 对外接口

### 3.1 `/api/project`（`ProjectController`）

`GET /tree`（文件树，支持 `depth`）、`/drives`（盘符 / 根目录）、`/children`（逐层导航）、`/inspect`（二进制守卫）、`/read`、`/raw`（原始字节，图片/PDF 预览）、`/stat`（一次 stat）、`/resolve`（短路径解析）、`/search`（文件名/路径模糊）、`/search-text`（全项目文本搜索）、`/definition`（Ctrl+左键跳转）、`/symbols`（符号总表）；`POST /write`、`POST /format`（当前只支持 Java）。

### 3.2 `/api/project/fs`（`ProjectFsController`）

`POST /copy`、`/move`、`/delete`、`/restore`、`/rename`、`/mkdir`、`/touch`。

- `delete` 是**移入 `.codecraft/trash/` 并返回 `trashId`**，可用 `/restore` 撤销；
- `move` 跨盘自动退化为「复制 + 删除」；
- `copy` 目录递归复制，`restore` 按 `trashId` 搬回原路径。

### 3.3 `/api/project`（`ProjectBuildController`）

`POST /build`、`POST /run`、`POST /stop`、`GET /run/status`、`GET /run/output?tail=`、`POST /exec`（终端用，默认 30s 超时）。

### 3.4 `/api/snapshots`（`SnapshotController`）

`GET /list`、`GET /preview`（回滚预览：restore / delete）、`POST /rollback`、`GET /session-changes`、`POST /rollback-file`、`POST /rollback-session`、`GET /file-content`。

### 3.5 `/api/code`

`POST /complete`（行内补全）。

## 4. 核心链路

### 4.1 代码快照（`SnapshotService`）

- **存储**：文件系统 `snapshots/<snapshotId>/snapshot.json` + `files/`，总索引 `.snapshots_index.json`（`totalSize` + 条目）；不写数据库；
- **粒度**：每次文件修改**前**建快照；**同一 `turnId` 内多次修改复用同一个快照**（`turnIdToSnapshotId`）；
- **配额**：`MAX_SNAPSHOT_SIZE = 500MB`，超出裁剪到 `TARGET_SNAPSHOT_SIZE = 300MB`（清理最旧）；
- **路径安全**：元数据记 `projectRoot`；相对化结果凡以 `..` 开头一律按「根外文件」处理（同盘不同目录时 `relativize` 会返回 `../../x`，直接拼进 `files/` 会逃逸出快照目录）；根外文件以 `absolutePath` 为准，`relativePath` 只作展示名；
- **空快照**：工具失败但文件没变 → `discardSnapshotIfUnchanged` 丢弃，避免「本轮改了这个文件」却无 diff 的脏记录；改动行数由 `computeDiffStats` 异步补；
- **回滚**：`previewRollback`（每个文件给 `restore` 或 `delete` 动作，`wasNewFile=true` 即删除）→ `rollback(snapshotId)` / `rollbackFile(sessionId, relativePath)` / `rollbackSession(sessionId)` / `getSnapshotFileContent(...)`；
- **列表回填**：`GET /list` 按时间升序返回快照并回填每轮用户提问（跨域调 conversation 门的 `getUserPromptMapByTurnIds`）；
- **数据类**（`SnapshotSummary`、`SnapshotMetadata`、`FileEntry`、`RollbackPreview` 等 9 个）定义在接口里，是接口契约的一部分——调用方不接触 impl 包。

### 4.2 项目文件服务（`ProjectService`）

| 能力 | 要点 |
|---|---|
| `inspectFile` | 读前二进制守卫：返回存在性 / 体积 / 能否按文本打开 / 类别 / 提示 |
| `resolveFilePath` | 把「省略前缀的短路径」按后缀匹配为候选相对路径（精确在前，最多 50，共用目录排除规则） |
| `searchFiles` | 文件名 / 相对路径模糊查找；排序：全等 > 前缀 > 包含 > 仅路径；limit 1~300；关键字超 200 字符截断 |
| `searchText` | 全项目逐行搜索（忽略大小写）；跳过构建产物 / 依赖 / IDE 目录；单文件 > 2MB 或二进制扩展名跳过；limit 1~500 默认 200 |
| `statFile` | 只做一次 stat（exists / size / mtime），编辑器轮询判断外部修改 |
| `searchDefinition` | 基于 `CodeIndexService` 查内存倒排表，不遍历目录 |

### 4.3 代码索引（`CodeIndexService`）

- 用 **javac 语法树**建「符号 → 文件」倒排索引，支撑「跳到定义」与「符号搜索」；
- 索引按项目根**懒加载并缓存**，文件变更后由调用方 `invalidate(rootPath)` 失效，下次访问重建；
- `warmUp()` 启动后异步预热当前项目索引（不阻塞启动）；
- JDK / 三方库符号不在索引内 → 返回空列表。

### 4.4 构建与运行（`ProjectBuildService` + `RunningProcessManager`）

- 按项目类型自动选命令（Maven / npm / Gradle）；`build` 有超时上限，超时**终止整棵进程树**并返回失败（否则命令挂住会一直占着线程与请求）；
- `run`：后台启动（Windows 用 `cmd /c`、其他用 `sh -c`），输出缓冲最多 5000 行，`getOutput(tail)` 取尾部；
- `stop`：终止整棵进程树；`getStatus` 返回 running / pid / elapsed；
- `exec`：在指定工作目录执行任意命令（终端入口），默认 30s 超时。

### 4.5 行内补全（`FimService`）

- prefix / suffix 拼 Fill-In-Middle 请求（过长时 prefix 只取尾部窗口、suffix 只取头部窗口）；
- **校验**：「前缀 + 补全 + 后缀」能拼回原文才算合规，不合规直接丢弃（防补全内容在光标处错位）；
- 缓存命中不重复调模型；不满足条件返回带 `reason` 的空结果（`disabled` / `failed` / `empty`），不抛异常。

### 4.6 代码格式化（`CodeFormatService`）

`supports(path)` 按扩展名判断；`formatJava(content)` 只格式化 Java，**无法解析时返回原文不抛异常**（不让格式化失败阻断保存）；启动时 `selfCheck()` 只记日志。

### 4.7 回收站（`TrashService`）

用于「项目外删除」的可恢复兜底：调用桌面端系统回收站（`Desktop.moveToTrash`），返回 `MOVED` / `UNSUPPORTED` / `FAILED` 三态，**任何失败都不降级为永久删除**——项目外文件不在代码快照范围内，永久删了无法找回。不抛异常，异常一律兜住。

## 5. 配置

本域无专属 `application.yml` 配置节：快照配额（500MB / 300MB）与目录名（`snapshots/`）为代码常量；回收站目录 `.codecraft/trash/` 由文件系统操作流程约定；删除保护与 `use-trash` 在 tool 域的 `delete-file.*` 下。

## 6. 依赖与协作

- 允许依赖（`workspace` 行）：`conversation`、`llm`、`tool`、`git`、`datasource`、`knowledge`、`ops`、`platform`。
- 对外门面：`SnapshotService`（tool 域建快照 / 丢弃 / 统计）、`ProjectService`、`CodeIndexService`、`ProjectBuildService`、`FimService`、`CodeFormatService`。
- 被依赖：`tool`（文件工具、快照、项目信息）、`chat`、`git`（工作区）、`asset`、`knowledge`、`ops` 等。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `workspace/service/SnapshotDirGuardTest` | 快照目录逃逸防护 |
| `workspace/service/impl/ProjectSearchTest` | 文件名 / 文本搜索 |
| `workspace/service/CodeIndexSmokeTest` | 符号索引冒烟 |
| `workspace/service/FormatSmokeTest` | Java 格式化 |
| `workspace/service/FimServiceBaseUrlTest` | FIM 端点拼接 |

## 8. 改动注意

- 快照路径处理：把 `relativize` 的结果直接拼进 `files/` 会逃逸（`..` 开头必须按根外处理）——改这里前先看 `SnapshotDirGuardTest`；
- 快照必须「修改前建、没改就丢」；回滚预览的 `restore` / `delete` 语义不能反；
- 文本搜索的两道门（2MB、二进制扩展名）与目录排除规则不能去，否则大仓库会卡秒级；
- 回收站三态不要简化成 boolean，失败绝不永久删除；
- 构建 / 运行的超时必须终止整棵进程树；
- FIM 的「拼回原文」校验不能省；格式化失败必须返回原文而不是抛异常。
