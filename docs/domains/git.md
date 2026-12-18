> 🌐 English Version：[🇬🇧 GIT_EN](./git_EN.md)

# git 域 — Git 操作接口

> 版本：v5.1.6 ｜ 更新：2026-12-18
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`git` 行）

---

## 1. 一句话

git 域把 **git 仓库操作**封装成服务：工作区（状态 / 差异 / 暂存 / 提交 / 历史）、分支与远程同步、不可逆操作防护（reset / revert / restore）、储藏、标签、Token 凭据管理；所有命令统一经 `GitCommandExecutor` 执行，供前端 Git 面板与 AI 的 `git` 工具共用同一套口径。**没有 mapper、没有数据库表。**

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `GitController` | `/api/git/**`（35 个端点） |
| `service` | `GitWorkspaceService`、`GitHistoryService`、`GitBranchService`、`GitStashService`、`GitTagService`、`GitRemoteService`、`GitAuthService` | 7 个门面，按操作组划分 |
| `service/impl` | 对应 7 个实现 | 参数校验、结果解析、错误改写成可操作提示 |
| `support` | `GitCommandExecutor`（统一执行 git 命令）、`GitAuthStore`（Token 加密持久化）、`GitResults`（`{success, output, error}` 统一封装） | 基础设施 |

## 3. 对外接口（`/api/git`，35 个端点）

### 3.1 工作区与提交

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/status` | 仓库状态：是否 git 仓库、当前分支、变更文件清单、是否有 Token、远程地址 |
| GET | `/diff?file=&staged=` | 文件差异，**始终以 HEAD 为基准**（`git diff [--cached] HEAD -- file`） |
| POST | `/add` | 暂存文件（`all=true` 走 `git add -A`） |
| POST | `/commit` | 提交（**暂存区为空直接失败**，不产生空提交） |
| GET | `/log?maxCount=` | 提交历史（`git log --oneline -n`） |
| POST | `/init` | 初始化仓库（可选设置 remote 并保存 Token） |
| POST | `/unstage` | 取消暂存（保留工作区改动）；`all=true` 取消全部 |
| POST | `/restore` | 还原未暂存改动（`file` 或 `all=true`） |
| GET | `/show?file=` | 取文件在 HEAD 中的内容（`git show HEAD:file`） |
| POST | `/restore-hunks` | 按块还原文件改动（`git apply --reverse`） |

### 3.2 远程同步

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/pull` | 拉取并合并（自动注入已保存 Token） |
| POST | `/fetch` | 获取远程更新不合并（可选 `prune`） |
| POST | `/push` | 推送（`-u` / `--force`）；被拒绝时给出「先 pull」的可操作提示 |
| GET | `/remotes` | `git remote -v` |
| POST | `/remote` | 不存在 `git remote add`，已存在 `git remote set-url` |
| DELETE | `/remote` | `git remote remove`（仅移除本地配置） |

### 3.3 分支与历史

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/branches` | 本地 + 远程分支（带 `hasLocal` 标记）+ 当前分支 |
| POST | `/branch/checkout-remote` | 检出远程分支：已有同名则切换，否则建跟踪分支 |
| POST | `/branch/switch` | 切换分支（`git switch`） |
| POST | `/branch/create` | 创建（`switch=true` 时创建并切换） |
| POST | `/branch/delete` | 删除（`force=true` 走 `-D`） |
| POST | `/merge` | 合并到当前分支（可选 `--no-ff` 与 message）；冲突时把 git 输出改写成可操作提示 |
| POST | `/reset` | 回退提交：`soft` / `mixed` / `hard`；**`hard` 必须 `confirm=true`** |
| POST | `/revert` | 撤销指定提交（`no_commit` 可选） |

### 3.4 储藏 / 标签 / 凭据

| 方法 | 路径 | 说明 |
|---|---|---|
| POST / GET / POST / POST | `/stash`、`/stash`、`/stash/pop`、`/stash/drop` | 储藏 push / list / pop / drop（`stash@{n}` 可选） |
| GET / POST / DELETE / POST | `/tags`、`/tag`、`/tag`、`/tag/push` | 标签 list / create（`-a -m` 附注）/ delete（`git tag -d`）/ push（不传 name 推全部 `--tags`） |
| POST / GET / DELETE | `/auth` | 保存 / 检查（`hasToken`）/ 清除 Git Token |

## 4. 核心链路

### 4.1 统一命令执行（`GitCommandExecutor`）

| 约定 | 原因 |
|---|---|
| 用 `ProcessBuilder` 传**参数数组**（不经 shell） | 避免 shell 注入；但名字仍可能被 git 当选项，需要额外校验（见 4.3） |
| 超时 60 秒 | 防命令挂死 |
| `GIT_PAGER=cat`、`PAGER=cat` | 禁止分页器，防止进程挂起 |
| **不合并 stderr**（`redirectErrorStream=false`） | autocrlf 警告等噪声不能混进业务输出 |
| **注入 `HOME` 环境变量** | `ProcessBuilder` 不继承父进程环境 → 找不到 `~/.gitconfig` → `core.autocrlf` 缺失，`git diff` 会把 786 个文件全标成已修改 |
| 非 `init` 命令先检查 `.git` 目录存在 | 提前报「不是 git 仓库」 |
| Token 注入 | `executeWithAuth` / `executeWithStoredAuth` 自动读取已存 Token（pull / push 等使用） |

### 4.2 凭据存储（`GitAuthStore` / `GitAuthService`）

- 加密后写入 `<projectRoot>/.git/git-auth.json`：**AES/GCM**（12 字节 IV、128 位 tag）；
- 密钥优先取环境变量 `ZB_AGENT_GIT_AUTH_SECRET`，无环境变量时用内置默认密钥（向后兼容）；
- **兼容迁移**：旧版 AES/ECB 密文在读取时自动检测并迁移为 GCM 格式；
- 对外只有 `saveToken` / `hasToken` / `clearToken`——**不回显 Token**。

### 4.3 危险操作防护

| 约束 | 说明 |
|---|---|
| `reset --hard` 必须 `confirm=true` | 否则直接拒绝 |
| `restore`（`restoreFile`）会丢弃未暂存改动 | 必须明确给 `file` 或 `all=true` |
| `unstage` 与 `restore` 语义不同 | unstage 只移出暂存区、保留工作区改动，不能混用 |
| **分支名 / 远程名以 `-` 开头一律拒绝** | 否则会被当选项传入（`--force` / `--orphan` 选项注入） |
| 冲突输出改写 | merge / revert / push 被拒时，把 git 原始输出改写成可操作提示（如「先 pull」） |

### 4.4 结果封装（`GitResults`）

统一 `{success, output, error}` 结构：失败时额外带 `error`（= output），参数校验等「未执行命令」的错误用 `GitResults.error(message)`——控制器与新服务共用同一封装，避免失败分支字段分叉、前端靠猜。

### 4.5 与 tool 域的关系

AI 的 `git` 工具（`GitTool`，六合一）与前端 Git 面板共用本域服务；已合并的旧工具类（`GitQueryTool`、`GitSubmitTool`、`GitBranchTool`、`GitStashTool`、`GitTagTool`、`GitRemoteTool`）改为 `InternalTool` 不再注册进 `ToolRegistry`。

## 5. 配置

本域无 `application.yml` 配置节；凭据密钥来自环境变量 `ZB_AGENT_GIT_AUTH_SECRET`；仓库级代理等属 `.git/config`，不由本域代码管理。

## 6. 依赖与协作

- 允许依赖（`git` 行）：`workspace`、`ops`、`platform`。
- 被依赖：`tool`（`git` 工具）、`workspace`、`ops`。
- 无 mapper、无表；不依赖 conversation / agent / chat。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `git/service/impl/GitWorkspaceServiceImplTest` | 状态 / 差异 / 暂存 / 提交 / 历史 |
| `git/service/impl/GitBranchServiceImplTest` | 分支操作与名字校验（`-` 前缀拒绝） |
| `git/service/impl/GitHistoryServiceImplTest` | reset（confirm 门槛）/ revert / restore / hunks |
| `git/service/impl/GitStashServiceImplTest`、`GitTagServiceImplTest`、`GitRemoteServiceImplTest`、`GitAuthServiceImplTest` | 储藏、标签、远程、凭据 |

## 8. 改动注意

- 所有 git 调用必须走 `GitCommandExecutor`（不要经 shell 或 `command` 工具拼接命令）；
- `HOME` 注入、`GIT_PAGER`、`redirectErrorStream=false` 三条都是踩过坑的，不能"顺手简化"；
- 名字以 `-` 开头必须拒绝（防选项注入）；
- `--hard` 与 `restore` 的确认门槛不能去掉；
- Token 的 GCM / ECB 兼容迁移别破坏，不要在任何接口回显 Token；
- 失败返回统一用 `GitResults`，别在某个方法里另造字段名。
