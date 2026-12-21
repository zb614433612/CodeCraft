> 🌐 English Version：[🇬🇧 FAQ_EN](./FAQ_EN.md)

# 常见问题 FAQ

> 按当前代码（v5.2.7）的实际行为整理。
> 构建、运行、测试、打包的完整步骤见 [BUILD_AND_RUN.md](../BUILD_AND_RUN.md)；发版流程见 [RELEASE_CHECKLIST.md](./RELEASE_CHECKLIST.md)。

---

## 一、启动与登录

### Q1：启动提示 8084 端口被占用 / 后端起不来

```bash
# Windows：找出占用者
netstat -ano | findstr 8084

# macOS / Linux
lsof -i :8084
```

- 最常见原因：上一次 CodeCraft 没有完全退出，残留的 `java` 进程（命令行含 `codecraft.jar`）还占着端口与 H2 文件锁。先完全退出 CodeCraft（关闭所有窗口并确认进程已结束），再结束该 java 进程后重试。
- 桌面端启动失败时，弹窗会附带后端日志尾部；也可查看 `<userData>/runtime/logs/backend-console.log`（Windows 为 `%APPDATA%\codecraft-desktop\runtime\logs\backend-console.log`），里面记录了 Java 路径、JAR 路径、工作目录与全部原始输出。
- 后端日志另有 `logs/app.log`（滚动切割，保留 7 天 / 总量 200MB）。

### Q2：为什么 8084 只能在当前电脑访问，局域网访问不了？

`application.yml` 的 `server.address` 固定为 `127.0.0.1`，后端只服务本机的 Electron 壳与本地浏览器，这是有意为之。
确需局域网访问（手机调试 / 跨机协作）时，需显式改回 `0.0.0.0` **并同步收紧鉴权**，不要只改绑定地址。

### Q3：默认账号是什么？怎么改？

首次启动**不再自动创建任何账号**：会先进入引导页，由你设置本机管理员账号与密码（密码以 MD5 存储）。忘记密码没有找回入口，可在「重置所有数据」后回到引导页重新设置。

**问：重装软件后为什么又出现引导页？引导为什么每次都出现？**
答：引导完成态存在**本机安装标记**（不在后端），所以重装、或重置全部数据后都会重新进入引导页；已配好的账号/模型两步会自动跳过（落点 O1，快照自动剔除 A1/A2）。若引导中途未走完（没点「进入 CodeCraft」也未点「跳过引导」），下次启动也会继续引导，并从首个未满足的强制步骤继续。

### Q4：登录后操作提示 401 / 登录过期

登录 Token 有效期为 7200 秒（2 小时），验证码 60 秒——由 `TokenStore` 的缓存过期控制。重新登录即可；过期后前端会引导回登录页。

### Q5：启动很慢 / 首次启动像卡住了

- 首次启动要执行 `schema.sql` 的 100+ 条 DDL，H2 每条都会 fsync；`WRITE_DELAY=2000` 已把多次 fsync 合并，慢盘（HDD、被安全软件扫描的盘）上耗时数秒到数十秒属正常。
- 桌面端等待后端的上限是 300 秒，并且**只要后端仍在输出日志就会自动续期**，只有「长时间零输出 + 端口无响应」才判失败；超过约 60 秒时启动画面会提示「首次启动较慢」。
- 若确实长时间无输出：看 `backend-console.log` 是否只有启动头（说明 java 没起来，检查内置 JRE 是否存在、架构是否匹配），或看 `app.log` 停在哪一步。

### Q6：H2 数据库锁表 / `Database may be already in use`

说明同时有多个进程在使用同一个数据库文件（常见于上次强制结束进程后残留）。处理：

```bash
# 1) 确认没有 CodeCraft 或 java(codecraft.jar) 进程在跑
# 2) 删除锁文件后重启
del data\codecraft.lock.db      # Windows
rm  data/codecraft.lock.db      # macOS / Linux
```

---

## 二、模型与对话

### Q7：发消息一直没回复 / 一直转圈

- 大概率是**该 Provider 的 API Key 未配置或无效**：API Key 不在配置文件里，而是存在本地数据库（`sys_config` / `llm_provider`），在前端「配置 / 模型配置」页面填写。
- 确认该 Provider 已启用、模型名正确；`logs/app.log` 里若有 `401 Unauthorized` 基本就是 Key 问题。
- 429 / 5xx 或网络抖动会按 `llm.retry` 配置自动退避重试（默认最多 3 次），等待即可。

### Q8：思考模式有哪几档？

四档，对应官方 `reasoning_effort`：`non-thinking`（关闭）、`thinking_low`（浅思考）、`thinking`（默认）、`thinking_max`（最深）。配置在 `deepseek.thinking-mode`。

### Q9：上下文太长会怎样？会突然断片吗？

不会直接丢。压缩配置（`deepseek.compaction`）：用量过 70% 预警、过 85% 触发压缩、过 95% 只告警不裁剪；默认保护最近 2 轮不压缩，并可异步预压缩（请求完成后后台进行，下次请求零延迟）。
全局上下文上限默认 1,000,000 token，可按 Provider 单独覆盖（`provider-max-context-tokens`）。

### Q10：工具输出被截断了，模型怎么办？

统一由 `ToolResultBudget` 在**写入前**截断：去尾保留头部 + 提示剩余字符数；原始全文入库（`tool_result_raw`），模型用 `read_tool_result(result_id, offset, limit)` 分页续读，而不是重跑原工具。
各工具预算在 `application.yml` 的 `tool.result-budget.tools` 里（如 `file_explorer: 120000`、`command: 20000`），可按需调整。

### Q11：AI 一直在重复调用同一个工具不停止

`ToolLoopManager` 内置重复调用检测（连续多轮相同工具 + 相同参数即判定），命中后会终止循环并给出原因；也可以手动点停止。

---

## 三、工具与权限

### Q12：为什么老弹授权窗？哪些操作会被拦？

三层防护（注解 `@ToolPermission` 声明）：

| 场景 | 触发条件 |
|---|---|
| 数据影响 | `affectsData=true` 的工具，手动模式下执行前弹窗 |
| 路径穿透 | `isPathSensitive=true` 且路径超出项目根目录，手动模式下弹窗 |
| 高危操作 | `highRisk=true` 的工具，**自动模式**下也会弹窗 |

减少弹窗：改用自动模式（高危仍会弹），或在弹窗里选择本轮全部同意。

### Q13：新写的工具模型看不到 / 调用被拒

检查两处：

1. 工具类是否实现了 `Tool` 且标了 `@Component`（`ToolInitializer` 启动时自动注册所有 `Tool` bean）；
2. **是否把工具名加进了 `application.yml` 的 `deepseek.tool-groups` 对应提示词组**——漏了的话既不会下发工具声明，调用时也会被白名单拒绝，且不会有任何报错。

另外：有 `action` 参数的工具还需要同步 `ToolExecutor` 里的必填参数/动作相关表，可用 `node scripts/run-selfchecks.cjs ToolMetadataConsistency` 自检。

### Q14：AI 改坏了文件能回滚吗？快照在哪？

会。凡是标了 `modifiesFiles=true` 的工具（`file_writer`、`word_edit`、`excel_edit` 等）在执行前会自动创建代码快照，快照存放在 `snapshots/`，索引为 `.snapshots_index.json`；可在前端快照页面按文件回滚。
配额：快照总量超过 500MB 时自动删除最旧的，直到降到 300MB 以下。

### Q15：删除的文件能找回吗？

- 项目内的文件：直接删除（单文件有代码快照兜底）；根目录、`.git`/`node_modules`/`target` 等受保护目录会拒绝删除；一次删太多会先提示确认。
- 项目外的文件：默认移入系统回收站（可恢复）；移动失败时**拒绝删除**，不会降级成永久删除。
- 磁盘根目录、用户主目录、系统目录一律拒绝。

---

## 四、P2P 远程协作

### Q16：P2P 连不上 / 扫码没反应

1. 确认双方 P2P 监听端口（默认 9527，`p2p.port`）没有被防火墙拦截；
2. 双方都要能访问到对方地址（P2P 走 IPv6 直连，同一局域网或双方都有 IPv6 时最容易成功）；
3. 可改用手工连接串：`p2p://<地址>:9527?peerId=<id>&fp=<证书指纹>`（格式见 `ConnectionStringUtil`）；
4. 证书存放在 `data/p2p/certs`，日志里搜 `[P2P]` 开头的记录。

### Q17：P2P 调用我的 Agent 被拒绝 / 没有响应

- P2P 连接需要经过「连接认证」（挑战-签名 + 待确认队列），对端需确认后才建立连接；
- 对方取消授权后本地立即生效，不需要网络通知；此时需要对方重新授权（授权记录状态回到 active）。

---

## 五、数据、备份与版本

### Q18：数据存在哪？怎么备份 / 迁移？

数据目录以 java 进程的工作目录为基准（开发运行为项目根，打包运行为 `<userData>/runtime`，Windows 即 `%APPDATA%\codecraft-desktop\runtime`）：

| 内容 | 位置 |
|---|---|
| 数据库 | `data/codecraft.mv.db`（H2 文件库） |
| 日志 | `logs/`（app.log）；桌面端另有 `runtime/logs/backend-console.log` |
| 快照 | `snapshots/` |
| P2P 证书 | `data/p2p/certs` |
| 运行时文件 | `runtime/`（如浏览器桥接握手文件） |

- 页面「数据管理」支持导出 / 导入 JSON 备份（单文件上限 500MB，对应 `spring.servlet.multipart` 的 500MB 配置）。
- 桌面端升级前会把数据库备份到 `<userData>/backups`；升级只替换程序文件，不动数据目录。
- 「数据管理 → 重置所有数据」会清空业务数据，慎用。

### Q19：怎么确认自己用的版本？为什么浏览器里点「检查更新」没反应？

- 桌面端：「设置 → 版本与更新」（`/about`）；浏览器：`http://127.0.0.1:8084/v3/#/about`；接口：`GET /api/system/version`。
- 界面**故意分开显示**「客户端版本」（安装包）与「后端版本」（jar），二者不一致一般意味着只替换了 jar 没重装客户端。
- 自动更新依赖 Electron 主进程的更新能力；纯浏览器没有这个通道，页面会自动降级为只读版本卡片并提示到 GitHub Releases 手动下载。

---

## 六、构建与打包

### Q20：`mvn clean package` 失败

依次排查：

1. `JAVA_HOME` 是否指向 **JDK 17+**（不是 JRE，打包需要 `jlink`）；
2. 前端类型检查失败：`cd frontend-v3 && npm run typecheck` 先修类型（`mvn` 构建过程中会先跑 typecheck 再 build）；
3. 网络问题导致 node 下载失败（`frontend-maven-plugin` 会自动下载 node v22.14.0 到 `./node/`）。

急用时可以跳过：

```bash
mvn clean package -DskipTests -DskipFrontend=true   # 只编后端
```

注意 `-DskipFrontend=true` 跳过后产物里没有 `/v3/` 前端（访问会 404），仅用于本地调试。

### Q21：Electron 打包时网络超时

```bash
set ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/   # Windows
export ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/ # macOS / Linux
```

CI 里的 Electron 打包步骤也设置了该镜像。若 `nsis-resources` 下载失败，可手动下载后放进 `%LOCALAPPDATA%\electron-builder\Cache\nsis-resources\`。

### Q22：打包后打开 `/v3/` 404 或白屏

- 构建时是否带了 `-DskipFrontend=true`（导致 `v3-static` 没生成）；
- `frontend-v3/vite.config.ts` 的 `base` 是否被改成了绝对路径（必须保持 `'./'`，Electron 以 `file://` 加载）；
- 打包后启动失败先看 `backend-console.log`：常见是内置 JRE 到底层架构不匹配（x64 / arm64 混用）。

### Q23：`mvn test` 里的模块边界测试失败

看报告 `target/module-boundary-report.txt`，按提示修 import（规则 R1~R6；依赖矩阵的数据源是代码 `ModuleDependencyMatrix`）。
排查期间可临时 `-Dmodule.boundary.strict=false` 退回报告模式，但**不要往 `ModuleBoundaryAllowlist` 里加新条目**（只减不增）。

---

## 七、其他

### Q24：macOS 上关掉窗口后再打开就白屏？

现在的实现已经处理过这个问题：macOS 上**关窗 ≠ 退出**——窗口关闭后应用与后端仍在后台（Dock 图标在，属预期行为）；再点 Dock 图标会秒开窗口。要彻底退出请用 `Cmd+Q`（或 Dock 右键 → 退出），否则会残留 java 进程占着 8084 端口。应用还有单实例锁：再次双击 `.app` 只会激活已有窗口，不会启动第二个实例。

### Q25：后端端口能改吗？

可以，但不建议：

- 打包后可用环境变量 `SERVER_PORT` 覆盖（Electron 主进程读取它）；
- 开发环境下 Electron 也会读 `application.yml` 的 `server.port`；
- 但前端开发代理（`vite.config.ts`）默认指向 `127.0.0.1:8084`，需用 `CC_BACKEND=http://host:端口` 覆盖；文档与脚本里的端口也都是 8084。

### Q26：怎么查看 AI 的思考过程？

前端聊天界面的消息里可展开「思考过程」面板；子 Agent 的思考过程在子 Agent 面板中查看。
