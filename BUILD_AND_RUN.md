> 🌐 English Version：[🇬🇧 BUILD_AND_RUN_EN](./BUILD_AND_RUN_EN.md)

# CodeCraft 构建与运行指南

> 本文面向**开发者**与需要自行构建的用户。
> 只想安装使用：到 [GitHub Releases](https://github.com/zb614433612/CodeCraft/releases) 下载安装包（Windows `.exe` / macOS `.dmg` / Linux `.AppImage`·`.deb`），安装包自带 JRE，无需另装 Java。

---

## 1. 环境要求

| 项 | 版本 / 说明 |
|---|---|
| JDK | 17+（CI 用 Temurin 17；打包需 JDK 自带 `jlink`） |
| Maven | 3.9+（仓库内无 `mvnw`，请用本机 Maven） |
| Node.js | 无需手装：`mvn package` 会由 `frontend-maven-plugin` 自动把 `node v22.14.0` + `npm 10.9.2` 装到根目录 `./node/`（已 gitignore）。单独开发前端时可用本机 Node 20+ |
| Electron | `electron/` 目录 `npm install`（含 `node-pty` 预编译件） |

---

## 2. 目录速查

| 目录 / 文件 | 作用 |
|---|---|
| `src/main/java/com/example/agentdeepseek/` | 后端主代码（13 个业务域，见 `AGENTS.md`） |
| `src/main/resources/application.yml` | 全部运行配置（端口、H2、工具预算、Provider 单价等） |
| `src/main/resources/schema.sql` | 建表 DDL，启动时自动执行（UTF-8） |
| `src/main/resources/mapper/<域>/*.xml` | MyBatis 映射与 SQL（SQL 不允许写在注解里） |
| `src/main/resources/prompts/` | 系统提示词（`code_agent_prompt.txt` 等） |
| `src/main/resources/tool/` | 桌面自动化 / 浏览器脚本资源（`.ps1`、`snapshot.js`） |
| `src/test/java/` | JUnit 5 测试 + `main()` 自检（由 `SelfCheckSuiteTest` 统一驱动） |
| `frontend-v3/` | Vue 3 前端；`npm run build` 输出到 `src/main/resources/v3-static/` |
| `electron/` | Electron 桌面壳（`main.js`、`preload.js`、`pty-manager.js`、`browser-bridge.js`）与 electron-builder 配置 |
| `scripts/` | `build.bat` / `build.sh`（一键打包）、`sync-version.*`、`pack-v3.bat`、`run-selfchecks.cjs` 等 |
| `.github/workflows/release.yml` | 推 `v*` 标签触发的三平台发布流水线 |
| `data/` `logs/` `snapshots/` `runtime/` | 运行期数据目录（均已 gitignore） |

---

## 3. 常用命令

| 目的 | 命令 |
|---|---|
| 全量构建（后端 + 前端） | `mvn clean package` |
| 只编后端（前端产物已存在） | `mvn clean package -DskipFrontend=true` |
| 跳过测试快速打包 | `mvn clean package -DskipTests` |
| 跑测试（含守卫与自检） | `mvn test`（也会先跑前端，建议 `-DskipFrontend=true`） |
| 模块边界守卫降级为报告模式 | `mvn test -Dmodule.boundary.strict=false` |
| 单独构建前端 | `cd frontend-v3 && npm install && npm run build` |
| 前端类型检查 | `cd frontend-v3 && npm run typecheck` |
| 前端开发服务器 | `cd frontend-v3 && npm run dev` |
| 单独跑某个测试类 | `mvn test -Dtest=ModuleBoundaryTest -DskipFrontend=true` |

`pom.xml` 关键点（改构建前必读）：

- **前端挂在 Maven 构建里**：`frontend-maven-plugin` 在 `generate-resources` 阶段依次执行「安装 node/npm → `npm install` → `npm run typecheck` → `npm run build`」，产物直接落 `src/main/resources/v3-static/`。跳过开关是 `-DskipFrontend=true`（4 个 execution 一起跳过）。CI 只跑 `mvn clean package`，所以前端必须在这里构建，否则发布包 `/v3/` 会 404。
- **资源过滤**：`application.yml` 里的 `@project.version@`、`@maven.build.timestamp@` 由 `spring-boot-starter-parent` 的资源过滤（分隔符 `@…@`）注入；IDE 直接跑时未替换的字面量由后端兜底。
- **surefire**：`forkedProcessTimeoutInSeconds=900`（自检子进程挂死兜底）；并把 `module.boundary.strict`（默认 `true`）传给测试 JVM。
- **产物**：`target/code-craft-<version>.jar`（当前 `5.2.1` → `target/code-craft-5.2.1.jar`）。

---

## 4. 本地运行

### 4.1 只起后端

```bash
mvn clean package -DskipTests            # 首次构建（含前端）
java -jar target/code-craft-5.2.1.jar
```

- 端口 `127.0.0.1:8084`（`server.address` 固定回环，不要改成 0.0.0.0 以免暴露到局域网）。
- 访问 `http://127.0.0.1:8084/` → 302 到 `/v3/`；REST 前缀 `/api`；接口文档 `/swagger-ui.html`、`/api-docs`。未构建前端时 `/v3/` 会 404。
- 数据库：H2 文件库 `./data/codecraft.mv.db`（相对 java 进程 cwd）；首次启动执行 `schema.sql` 建表，`spring.sql.init.mode=always`、编码强制 UTF-8。
- 管理员账号：**无默认账号** —— 首次启动后按引导页创建本机管理员（`POST /api/onboarding/bootstrap-account`）；引导完成态存**本机安装标记**（Electron `onboarding-pending` / 浏览器 `cc-onboarding-seen`），所以**重装后仍会进引导页**（已配的账号/模型两步自动跳过）；重置全部数据后也会回到引导页。
- 日志：`logs/app.log`（50MB 滚动、保留 7 天、总量 200MB；`LOG_PATH` 环境变量可覆盖）。
- 也可用 `mvn spring-boot:run`（会触发前端构建；一般直接用 `java -jar` 更省事）。

### 4.2 前端热更新开发

```bash
# 终端 1：起后端（8084）
java -jar target/code-craft-5.2.1.jar

# 终端 2：起 Vite
cd frontend-v3
npm install
npm run dev            # http://localhost:5173
```

`vite.config.ts` 已把 `/api` 代理到 `http://127.0.0.1:8084`；后端不在本机时用 `CC_BACKEND=http://host:8084 npm run dev` 覆盖。

### 4.3 桌面端开发（Electron）

```bash
cd electron
npm install
npm run dev          # DEV_MODE=true：打开 DevTools、跳过启动画面
```

- Electron 会 `spawn` 后端：**开发模式扫描 `target/` 下最新的 `code-craft-*.jar`**，所以先跑一次 `mvn clean package -DskipTests`。
- 也可用 `electron/start.bat`、`electron/start.sh`（检查 jar 是否存在后 `npx electron .`）。
- 启动流程（打包模式）：`findJava`（内置 JRE > `JAVA_HOME` > PATH）→ `java -version` 预检 → `spawn` jar → 轮询 8084 就绪（最多 300s，期间有输出就续期）→ 加载页面。
- 数据目录：开发时是项目根（`data/` 等）；打包后 `cwd = <userData>/runtime`（Windows 为 `%APPDATA%\codecraft-desktop\runtime`），覆盖安装不会丢数据。

### 4.4 端口与地址

| 地址 / 端口 | 用途 |
|---|---|
| `127.0.0.1:8084` | 后端 HTTP（仅回环） |
| `5173` | Vite 开发服务器（仅开发） |
| `9527` | P2P 监听端口（`p2p.port`，可改） |
| `/v3/` | 前端（`SpaConfig` 映射 `classpath:/v3-static/`） |
| `/api/**` | REST 接口（经 `TokenAuthenticationFilter`） |
| `/mcp` | MCP Server（`codecraft.mcp.server.enabled` 默认 `false`） |

---

## 5. 测试与自检

```bash
mvn test -DskipFrontend=true          # 最快：JUnit 5 + 守卫 + 自检
```

- **JUnit 5 测试**：`*Test` 类，`surefire` 执行。
- **main() 自检**：`src/test/java` 下大量既有自检程序（`passed/failed` 计数 + `System.exit`），由 `SelfCheckSuiteTest` 自动扫描、**子进程隔离**逐个执行（每类 180 秒超时）；`KNOWN_FAILING` 目前只有 `CommandToolBackgroundTest`（CI Linux 平台差异）。
- **单个自检单独跑**：

  ```bash
  mvn -q test-compile -DskipFrontend=true
  mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DskipFrontend=true
  node scripts/run-selfchecks.cjs <类名过滤>
  ```

- **重要守卫**：`architecture/ModuleBoundaryTest`（默认严格，报告 `target/module-boundary-report.txt`）、`SchemaIndexTest`、`ResourceAssetContractTest`、`tool/DefaultToolGroupTest`、各域 `*MapperXmlTest`。

---

## 6. 打包与发布

### 6.1 一键脚本

```bat
scripts\build.bat [版本号]      :: Windows
```
```bash
./scripts/build.sh [版本号]     # macOS / Linux
```

脚本依次做：① 版本号（缺省读 `pom.xml`）→ `scripts/sync-version.*` 同步 `electron/package.json`、`frontend-v3/package.json` 及 lock 文件的版本与 jar 路径 → ② `mvn clean package -DskipTests` → ③ `jlink` 裁剪 `electron/jre`（已存在且平台匹配则跳过）→ ④（macOS）`icon.png` 生成 `icon.icns` → ⑤ `cd electron && npm install` → ⑥ `npm run dist:win|dist:mac|dist:linux`。

产物在 `electron/release/`：

- Windows：`CodeCraft Setup <version>.exe`（NSIS，`installer.nsh` 自定义）
- macOS：`CodeCraft-<version>-<arch>.dmg`（x64 / arm64 分别构建）
- Linux：`CodeCraft-<version>.AppImage` / `.deb`

### 6.2 手工步骤（与脚本等价）

```bash
bash scripts/sync-version.sh 5.0.1
mvn clean package -B
# 裁剪内置 JRE（--add-modules 清单见 .github/workflows/release.yml）
jlink --add-modules java.base,java.logging,... --include-locales=zh,en \
      --strip-debug --compress 2 --no-header-files --no-man-pages \
      --output electron/jre
cd electron && npm install && npx electron-builder --win   # 或 --mac / --linux
```

### 6.3 CI（GitHub Actions）

- `.github/workflows/release.yml`：推送 `v*` 标签触发（也支持 `workflow_dispatch` 手填版本号）。
- 三个平台 job 并行：`windows-latest`、`macos-26-intel`（x64）+ `macos-latest`（arm64）、`ubuntu-latest`；每个都跑 `mvn clean package -B`（**不带 `-DskipTests`**，全量回归）+ `sync-version.sh` + jlink + electron-builder。
- `create-release` 汇总三平台产物创建 GitHub Release，并从 `CHANGELOG.md` 抽取 `## [x.y.z]` 段落作为发布说明。

### 6.4 打包注意事项（踩过的坑）

- `electron/package.json` 的 `build.npmRebuild=false` **不可移除**：`node-pty` 自带 prebuild，去掉会触发 node-gyp 重编译导致构建机失败。
- macOS 的 x64 / arm64 必须分别在对应架构机器上 `jlink`（JRE 架构随构建机，跨架构会启动不了）。
- `frontend-v3/vite.config.ts` 的 `base: './'` 不能改成绝对路径（Electron `file://` 加载会全 404）。
- 只改后端代码、想更新已安装的桌面端：用 `scripts/relink-backend.bat`（重编 jar 并替换进安装目录的 `resources\backend\codecraft.jar`，会先备份旧 jar）。
- 版本号同步后别忘了手工改 `CodeCraftMcpServer.SERVER_VERSION`（脚本不会改 Java 常量）。

---

## 7. 常见问题排查

| 现象 | 排查方向 |
|---|---|
| 8084 被占用 / 启动报端口占用 | `netstat -ano | findstr 8084` 找进程；完全退出旧 CodeCraft（含托盘）后再启动 |
| 打包后 `/v3/` 404 或白屏 | 构建时是否带了 `-DskipFrontend=true`；`v3-static` 是否存在；`base` 是否被改成绝对路径 |
| 模块边界测试失败 | 看 `target/module-boundary-report.txt` 定位 import；修代码，不要往 `ModuleBoundaryAllowlist` 加条目 |
| 自检失败 | `node scripts/run-selfchecks.cjs <类名>` 单跑拿完整输出 |
| 桌面端启动超时 | 看 Electron 启动画面日志与后端 stdout；确认 JRE 架构与平台一致、端口未被残留 java 占用 |
| 前端类型错误阻挡构建 | `cd frontend-v3 && npm run typecheck` 先排干净（构建前会先跑 typecheck） |

---

## 8. 运行期数据

| 目录 | 内容 |
|---|---|
| `data/` | H2 文件库 `codecraft.mv.db`、P2P 证书 `data/p2p/certs` 等 |
| `logs/` | `app.log`（logback 滚动，见 `logback-spring.xml`） |
| `snapshots/` | 代码快照备份（工具改文件前自动生成，可回滚） |
| `runtime/` | 运行期握手文件（如 `browser-bridge.json`） |

配置覆盖：`application.yml` 在 jar 内，可用 Spring 标准方式（命令行 `--server.port=…`、环境变量、外部 `application-local.yml`）覆盖；但**端口/静态资源/前端路径**等核心项不建议改。
