> 🌐 English Version：[🇬🇧 RELEASE_CHECKLIST_EN](./RELEASE_CHECKLIST_EN.md)

# 打包发布清单

> 从代码到用户手中的完整发布流程。适用版本：v5.1.6+
> 构建、运行、测试的完整步骤见 [BUILD_AND_RUN.md](../BUILD_AND_RUN.md)，本文只讲「发版」。

---

## 0. 两条路

| 方式 | 怎么做 | 结果 |
|---|---|---|
| **自动（推荐）** | 推 `v*` 标签，或手动触发 `workflow_dispatch` 并填版本号 | `.github/workflows/release.yml` 三平台构建 + 自动创建 GitHub Release |
| **手动（本机）** | `scripts\build.bat [版本]`（Windows） / `./scripts/build.sh [版本]`（macOS·Linux） | 版本同步 → Maven → jlink → electron-builder，产物在 `electron/release/` |

---

## 1. 发布前检查

- [ ] `pom.xml` 的 `<version>` 已改为目标版本
- [ ] 运行 `scripts/sync-version.bat` / `bash scripts/sync-version.sh` —— 会同步：
      `electron/package.json`（`version` 与 `extraResources` 的 `code-craft-<版本>.jar` 路径）、
      `electron/package-lock.json` 顶层 `version`、`frontend-v3/package.json` 与其 lock 顶层 `version`
- [ ] 手工同步 `CodeCraftMcpServer.SERVER_VERSION`（版本同步脚本不会改 Java 常量）
- [ ] `application.yml` 的 `app.version` 仍是 `@project.version@` 占位符（**不要写死数字**，否则「版本与更新」页会与 jar 实际版本脱节）
- [ ] `CHANGELOG.md` 已写本次版本段落（标题形如 `## [x.y.z]`，CI 会用它生成 Release 说明；缺失时 CI 会退化为 CHANGELOG 链接）
- [ ] `git status` 干净；无敏感信息提交（`.env`、`application-local.yml` 已在 `.gitignore` 中，不要强制加入）
- [ ] 本地 `mvn test` 通过（模块边界守卫默认严格，会随 CI 一起跑）

---

## 2. 构建

### 2.1 一键脚本（本机）

```bat
scripts\build.bat [版本号]      :: Windows
```
```bash
./scripts/build.sh [版本号]     # macOS / Linux
```

执行顺序：版本号（缺省读 `pom.xml`）→ 同步版本 → `mvn clean package -DskipTests` → `jlink` 裁剪 `electron/jre`（存在且与当前平台匹配则跳过）→（macOS）由 `icon.png` 生成 `icon.icns` → `cd electron && npm install` → `npm run dist:win|dist:mac|dist:linux`。

> 注意：一键脚本跳过测试（`-DskipTests`）；CI 不会跳过。

### 2.2 手工步骤

```bash
# 1) 同步版本号（不传参时读 pom.xml）
bash scripts/sync-version.sh 5.0.1

# 2) 构建后端 JAR（含前端，产物 target/code-craft-5.0.1.jar）
mvn clean package -B

# 3) 裁剪内置 JRE（首次、换平台或 JDK 变化时）
#    Windows 用 %JAVA_HOME%\bin\jlink.exe，macOS/Linux 用 $JAVA_HOME/bin/jlink
jlink --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata \
      --include-locales=zh,en \
      --strip-debug --compress 2 --no-header-files --no-man-pages \
      --output electron/jre

# 4) Electron 打包
cd electron
npm install
npm run dist:win        # 或 dist:mac / dist:linux
```

### 2.3 CI 自动发布

- 触发：`push` 形如 `v*` 的标签，或在 Actions 里手动 `workflow_dispatch` 并填写版本号（不带 `v`）。
- 三个平台 job 并行：
  - `windows-latest`
  - `macos-26-intel`（x64）+ `macos-latest`（arm64）
  - `ubuntu-latest`
- 每个 job：`scripts/sync-version.sh <版本>` → `mvn clean package -B`（**带全部测试**）→ jlink → electron-builder → 上传产物。
- `create-release` 汇总全部产物创建 GitHub Release（正式发布），并从 `CHANGELOG.md` 抽取本次版本段落作为发布说明。
- 构建失败时，测试报告与 electron-builder 日志会作为 artifact 上传。

---

## 3. 产物与平台注意

### 3.1 产物命名

| 平台 | 产物 |
|---|---|
| Windows | `CodeCraft Setup <version>.exe`（NSIS） |
| macOS | `CodeCraft-<version>-x64.dmg` / `CodeCraft-<version>-arm64.dmg` |
| Linux | `CodeCraft-<version>.AppImage` / `.deb` |

`electron/update-utils.js` 按文件名匹配更新包：Windows 取含 `Setup` 的 `.exe`（优先架构后缀），macOS 取 `.dmg`（优先 `-x64` / `-arm64`），Linux 取 `.AppImage` / `.deb`，因此**不要改产物命名**。

### 3.2 平台注意

- macOS 的 x64 / arm64 必须**在对应架构的机器上**分别 `jlink` 并打包（JRE 架构随构建机，混用会启动失败）。
- 跨平台打包前先删掉旧的 `electron/jre` 再重新裁剪（`build.sh` 会检查二进制格式，不匹配自动重裁）。
- **不要删** `electron/package.json` 的 `build.npmRebuild=false`：`node-pty` 带预编译件，去掉会触发 node-gyp 重编译导致构建失败。
- `frontend-v3/vite.config.ts` 的 `base` 必须保持 `'./'`（Electron 以 `file://` 加载，绝对路径会全 404）。
- Windows 图标需存在 `electron/icon.ico`（多尺寸 ico）。

---

## 4. 发布后验收

- [ ] GitHub Release 页面可访问，产物齐全可下载（exe / dmg × 2 / AppImage / deb）
- [ ] 安装并启动后：桌面「设置 → 版本与更新」（`/about`）里**客户端版本**与**后端版本**都是本次版本
- [ ] `GET /api/system/version`（登录后）返回的 `version` 与 `pom.xml` 一致，`buildTime` 不是 `@maven.build.timestamp@` 字面量
- [ ] 桌面端「检查更新」能拿到最新 Release（含说明与安装包）
- [ ] 浏览器打开 `/about` 只显示只读版本卡片 + 手动下载提示，控制台无报错
- [ ] 打开 `/v3/` 能正常进入并登录，发一条消息确认 AI 回复正常
- [ ] `README.md` / `README_EN.md` 的版本徽章已同步（手写数字）

---

## 5. 自动更新对 Release 的硬要求

客户端（`electron/update-manager.js`）读的是 `https://api.github.com/repos/<repo>/releases/latest`，因此：

- Release 必须是**正式发布**（draft / prerelease 不会被 `/releases/latest` 返回）；
- 产物必须上传到**该 Release 的 assets**（只放仓库文件不生效）；
- 资产文件名必须能被 `electron/update-utils.js` 匹配（见 3.1）；
- tag 使用 `vX.Y.Z` 形式；
- 旧版本用户需先手动升级到含自动更新能力的版本（v2.0.3+）一次。

> 重发同一版本时，CI 有一步会清理采用旧命名的 macOS dmg 资产，避免用户下载到旧包。

---

## 6. 版本号规范（SemVer）

`主版本.次版本.修订号`：

| 变更类型 | 版本号 | 示例 |
|---|---|---|
| Bug 修复 | 修订号 +1 | 1.0.5 → 1.0.6 |
| 新功能（向后兼容） | 次版本 +1 | 1.0.5 → 1.1.0 |
| 破坏性变更 | 主版本 +1 | 1.0.5 → 2.0.0 |

---

## 7. 常见打包问题

| 问题 | 解决 |
|---|---|
| `jlink` 报 module not found | `JAVA_HOME` 要指向 JDK（非 JRE），版本 ≥ 17 |
| Electron 下载超时 | 设镜像：`set ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/` |
| `nsis-resources` 下载失败 | 手动下载放到 `%LOCALAPPDATA%\electron-builder\Cache\nsis-resources\` |
| macOS 打包提示无权限 | 开启开发者模式：`设置 → 隐私与安全 → 开发者选项` |
| Windows 打包缺少图标 | 确认 `electron/icon.ico` 存在（256×256 多尺寸 ico） |
