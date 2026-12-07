> 🌐 English Version：[🇬🇧 BUILD_AND_RUN_EN](./BUILD_AND_RUN_EN.md)
# CodeCraft 构建与运行指南

> - **只是想使用 CodeCraft？** 前往 [GitHub Releases](https://github.com/zb614433612/CodeCraft/releases) 下载打包好的安装包：
> - **Windows**：`CodeCraft-Setup-x.x.x.exe`
> - **macOS**：`CodeCraft-x.x.x.dmg`
>
> 双击安装即可使用，无需阅读本文档。
>
> 本文档仅供**开发者**或**需要自行构建**的用户参考。
> 
> 💡 **懒人通道**：如果只是想快速打包，直接使用一键脚本：
> - Windows：`scripts\build.bat [版本号]`
> - Mac/Linux：`./scripts/build.sh [版本号]`
> 
> 脚本会自动完成版本同步 → Maven构建 → JRE裁剪 → Electron打包。详见 [scripts/](scripts/) 目录。

## 环境要求

| 依赖 | 版本 | 说明 |
|------|------|------|
| Java | 17+（JDK） | 构建时需要 `JAVA_HOME`，运行时无需安装 Java |
| Maven | 3.8+ | 用于后端构建 |
| Node.js | 20+ | 前端和 Electron 构建 |
| npm | 10+ | 随 Node.js 安装 |
| H2 Database | 嵌入式 | 启动时自动创建，无需额外安装 |
| Caffeine | 3.x（内置） | 本地缓存，已替代 Redis，无需额外配置 |

---

## 配置说明

### LLM Provider 配置（必须）

CodeCraft 需要配置至少一个 LLM Provider 才能正常使用。支持 DeepSeek、OpenAI、Anthropic、Ollama、MiMo、MiniMax 等多种大语言模型。

**推荐方式：通过页面配置**

启动后端服务后，打开浏览器访问 `http://localhost:8084`，按以下步骤操作：

1. 使用默认账号登录（如需）
2. 点击左侧菜单 **「模型配置」**（原「配置」）
3. 点击 **「新增 Provider」**，填写 Provider 信息（编码、名称、Base URL、API Key、模型列表等）
4. 点击 **「创建 Provider」** 即可

配置保存后即时生效，所有聊天请求将使用选定的 Provider 调用对应的大模型 API。

> 💡 支持添加多个 Provider，运行时可在聊天界面随时切换。每个 Agent 也可以绑定特定的 Provider。
> 详见 [LLM Provider 系统文档](docs/LLM_PROVIDER_SYSTEM.md)。
>
> ⚠️ API Key 统一通过「模型配置」页面管理并存储在数据库中（`llm_provider` 表），代码已不再从环境变量或配置文件读取 API Key。

### 其他配置（可选）

- **代理配置**：网络工具（web_search / web_fetch / http_request / check_network）默认**自动探测**本机代理（`network-tool.proxy.mode: auto`，自动识别 Clash / Clash Verge / v2rayN 等常用代理端口并验证出网），无需手动配置；如需固定使用指定代理，可改为 `mode: always` 并填写 `host`/`port`
- **服务器端口**：默认 `8084`，可通过环境变量 `SERVER_PORT` 或修改 `application.yml` 中的 `server.port`

> 💡 **可选配置**：项目启动时会自动加载 `application-local.yml`（Spring Boot local profile，优先级高于 `application.yml`）。
> 如需覆盖本地配置（如代理、数据源），可复制根目录模板 `application-local.yml.example` 为 `application-local.yml`：
> ```bash
> cp application-local.yml.example application-local.yml
> ```
> 该文件已在 `.gitignore` 中排除，不会提交到 Git。
>
> ⚠️ 注意：API Key **不通过** `application-local.yml` 配置——请在「模型配置」页面中添加 LLM Provider（支持 DeepSeek / OpenAI / Anthropic / Ollama / MiMo / MiniMax 等多种模型）。

---

## 开发模式运行

### 1. 启动后端服务

```bash
# 编译打包（含前端自动构建）
mvn clean package -DskipTests

# 启动 Spring Boot
mvn spring-boot:run
```

后端启动后访问 `http://localhost:8084` 即可打开前端页面。

> **默认登录账号**：`admin` / `123456` ✅
> ⚠️ 首次登录后请务必在「用户管理」中修改密码，确保安全！

> 第一次构建时 `frontend-maven-plugin` 会自动下载 Node.js 和 npm 并编译前端代码。
> 若不需要编译前端可跳过：`mvn clean package -DskipTests -DskipFrontend=true`

### 2. 单独启动前端（开发模式，热更新）

```bash
cd frontend-v3
npm install
npm run dev          # 开发服务器，端口 5173；/api 默认代理到 http://127.0.0.1:8084（可用 CC_BACKEND 覆盖）
```

前端开发模式下需先启动后端（`mvn spring-boot:run`）。

### 3. 启动 Electron 桌面应用（开发模式）

```bash
# 先构建后端 JAR（含前端静态文件）
mvn clean package -DskipTests

# 安装 Electron 依赖（仅首次）
cd electron
npm install

# 启动桌面应用
npm start            # 生产模式：自动启动 JAR + 打开窗口（启动画面实时展示后端启动进度）
npm run dev          # 开发模式：不启动 JAR，需先手动启动后端
```

---

## 后端 JAR 构建

```bash
# 完整构建（含前端编译）
mvn clean package -DskipTests

# 跳过前端编译
mvn clean package -DskipTests -DskipFrontend=true

# 输出文件
# target/code-craft-4.8.0.jar  （约 67MB）
```

---

## 测试

> 2026-12 起测试已接入构建流程：`mvn test` 会驱动 `src/test/java` 下的 **70 个自检程序**（子进程隔离执行）。
> 其中部分自检有已知环境依赖，见 `SelfCheckSuiteTest` 的 `KNOWN_FAILING` 列表。

```bash
# 跑全量自检（约 60 秒，不编译前端）
mvn test -DskipFrontend=true -B

# 本地批量跑自检（逐类 PASS/FAIL + 耗时 + JSON 结果）
node scripts/run-selfchecks.cjs

# 前端类型检查与构建
cd frontend-v3
npm run typecheck
npm run build
```

> 注意：CI（`.github/workflows/release.yml`）三个平台已使用 `mvn clean package -B`（**不带 `-DskipTests`**），
> 即测试失败会阻断发布。紧急发布时可手动加回 `-DskipTests`。

---

---

# 🪟 Windows 打包

## Windows：打包为 EXE 安装程序（NSIS）

打包后的 EXE **自带 JRE 运行环境**，目标机器无需安装 Java。

### 前置条件

1. **JDK 17+**（仅构建时需要，用于 `jlink` 裁剪 JRE）
   ```cmd
   :: 验证 JDK（需要 JDK，仅 JRE 不够）
   "%JAVA_HOME%\bin\jlink" --version
   ```

2. **后端 JAR** 已构建：
   ```bash
   mvn clean package -DskipTests
   ```

3. **裁剪内置 JRE**（首次或 JDK 版本变更时需要）：
   ```cmd
   cd electron

   :: 用 jlink 裁剪最小化 JRE（约 43MB）
   "%JAVA_HOME%\bin\jlink" ^
     --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata ^
     --include-locales=zh,en ^
     --strip-debug --compress 2 --no-header-files --no-man-pages ^
     --output jre
   ```

4. **网络问题处理**（国内环境常见）：
   ```cmd
   :: nsis-resources（如果提示下载超时）
   mkdir "%LOCALAPPDATA%\electron-builder\Cache\nsis-resources"
   cd /d "%LOCALAPPDATA%\electron-builder\Cache\nsis-resources"
   curl -L -o nsis-resources.7z https://github.com/electron-userland/electron-builder-binaries/releases/download/nsis-resources-3.4.1/nsis-resources-3.4.1.7z
   ```

5. **符号链接权限问题**（如果解压 winCodeSign 时报错）：
   - 打开 **设置 → 隐私和安全性 → 开发者选项**
   - 开启 **开发者模式**
   - 无需重启

### 打包命令

```bash
cd electron

# 安装依赖（首次）
npm install

# 打包为安装程序（NSIS 安装包）
npm run dist:win
```

### 打包输出

```
electron/release/
├── CodeCraft-Setup-4.8.0.exe       # NSIS 安装程序（发行用）
└── CodeCraft-4.8.0-win.zip         # 绿色版压缩包（可选）
```

### 安装运行

双击 `CodeCraft-Setup-4.8.0.exe` 安装，安装后桌面会生成快捷方式。

> **运行注意事项：**
> - ? **无需安装 Java** — JRE 已内置在 EXE 中
> - ? 后端 JAR 已内置，无需额外放置
> - ? 启动时自动使用内置 JRE 启动后端（等待约 10-30 秒，启动画面实时展示进度），然后加载前端页面
> - 💡 H2 数据库文件默认存储在 `./data/codecraft`，无需额外配置

---

---

# 🍎 macOS 打包

## macOS：打包为 DMG 磁盘映像

打包后的 DMG **自带 JRE 运行环境**，目标机器无需安装 Java。

> ⚠️ **重要提示**：DMG 打包**只能在 macOS 上执行**，无法在 Windows 或 Linux 上交叉打包。因为 DMG 创建依赖 macOS 的 `hdiutil` 系统工具。

### 前置条件

1. **macOS 系统**（Intel 或 Apple Silicon 均可）

2. **JDK 17+**（用于 `jlink` 裁剪 JRE）
   ```bash
   # 验证 JDK 已安装
   /usr/libexec/java_home -V
   jlink --version
   ```

3. **后端 JAR** 已构建：
   ```bash
   mvn clean package -DskipTests
   ```

4. **裁剪 macOS 版内置 JRE**（首次或 JDK 版本变更时需要）：

   > ⚠️ 必须使用 **macOS 版 JDK** 来裁剪，裁剪出的 JRE 仅能在 macOS 上运行。

   ```bash
   cd electron

   # 先删除旧的 Windows 版 JRE（如果有）
   rm -rf jre

   # 用 jlink 裁剪最小化 JRE（约 43MB）
   # 注意：macOS 上 java 路径不含 .exe 后缀
   export JAVA_HOME=$(/usr/libexec/java_home -v 17)

   "$JAVA_HOME/bin/jlink" \
     --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata \
     --include-locales=zh,en \
     --strip-debug --compress 2 --no-header-files --no-man-pages \
     --output jre
   ```

   > 验证裁剪结果：`ls jre/bin/java` 应该存在（不是 `java.exe`！）

5. **准备 macOS 图标**（将 `icon.png` 转为 `icon.icns`）：

   ```bash
   cd electron

   # 创建临时 iconset 目录
   mkdir icon.iconset

   # 生成各尺寸 PNG（macOS 要求）
   sips -z 16 16     icon.png --out icon.iconset/icon_16x16.png
   sips -z 32 32     icon.png --out icon.iconset/icon_16x16@2x.png
   sips -z 32 32     icon.png --out icon.iconset/icon_32x32.png
   sips -z 64 64     icon.png --out icon.iconset/icon_32x32@2x.png
   sips -z 128 128   icon.png --out icon.iconset/icon_128x128.png
   sips -z 256 256   icon.png --out icon.iconset/icon_128x128@2x.png
   sips -z 256 256   icon.png --out icon.iconset/icon_256x256.png
   sips -z 512 512   icon.png --out icon.iconset/icon_256x256@2x.png
   sips -z 512 512   icon.png --out icon.iconset/icon_512x512.png
   sips -z 1024 1024 icon.png --out icon.iconset/icon_512x512@2x.png

   # 生成 icns 文件
   iconutil -c icns icon.iconset

   # 清理临时目录
   rm -rf icon.iconset
   ```

   > 最终得到 `electron/icon.icns`，`electron-builder` 会自动使用它。

6. **（可选）DMG 背景图**：在 `electron/` 目录下放一张 `dmg-background.png`（540×380），作为 DMG 打开后的背景。

### 打包命令

```bash
cd electron

# 安装依赖（首次）
npm install

# 打包为 DMG
npm run dist:mac
```

### 打包输出

```
electron/release/
├── CodeCraft-3.0.0.dmg              # DMG 磁盘映像（发行用）
├── CodeCraft-3.0.0-mac.zip          # 绿色版压缩包（可选）
└── mac/                             # 未打包的 .app 目录
    └── CodeCraft.app
```

### 安装运行

1. 双击 `CodeCraft-3.0.0.dmg` 挂载磁盘映像
2. 将 `CodeCraft.app` 拖到 `Applications` 文件夹
3. 首次打开时，由于未签名，需要**右键 → 打开**（或到「系统偏好设置 → 安全性与隐私」中允许）

> **运行注意事项：**
> - ? **无需安装 Java** — JRE 已内置在 .app 中
> - ? 后端 JAR 已内置，无需额外放置
> - ? 启动时自动使用内置 JRE 启动后端（等待约 10-30 秒，启动画面实时展示进度），然后加载前端页面
> - 💡 H2 数据库文件默认存储在 `~/Library/Application Support/CodeCraft/data`，无需额外配置

### macOS 代码签名（可选）

如果需要分发到未开启"任何来源"的 Mac，建议进行代码签名和公证：

```bash
# 设置签名环境变量
export APPLE_ID="your@email.com"
export APPLE_APP_SPECIFIC_PASSWORD="xxxx-xxxx-xxxx-xxxx"
export APPLE_TEAM_ID="YOUR_TEAM_ID"

# 签名 + 公证
cd electron
npm run dist:mac
```

在 `electron/package.json` 的 `build.mac` 中补充：
```json
"mac": {
  "hardenedRuntime": true,
  "gatekeeperAssess": false,
  "entitlements": "entitlements.mac.plist",
  "entitlementsInherit": "entitlements.mac.plist"
}
```

> 以上配置已在 `package.json` 中预设好了。

---

---

# 🐧 Linux 打包

## Linux：打包为 AppImage / deb

```bash
cd electron

# 裁剪 Linux 版 JRE（与 macOS 类似，使用 Linux 版 JDK）
rm -rf jre
export JAVA_HOME=/path/to/linux-jdk-17
"$JAVA_HOME/bin/jlink" \
  --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata \
  --include-locales=zh,en \
  --strip-debug --compress 2 --no-header-files --no-man-pages \
  --output jre

# 打包
npm install
npm run dist:linux
```

输出：
```
electron/release/
├── CodeCraft-3.0.0.AppImage    # AppImage（免安装，双击运行）
└── CodeCraft-3.0.0.deb         # deb 包（Debian/Ubuntu）
```

---

---

## 完整流程速查

### Windows 全流程

```bash
# ===== 从零开始 =====

# 1. 构建后端 JAR（含前端）
mvn clean package -DskipTests

# 2. 裁剪 Windows 内置 JRE（仅首次或 JDK 变更时）
cd electron
"%JAVA_HOME%\bin\jlink" --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata --include-locales=zh,en --strip-debug --compress 2 --no-header-files --no-man-pages --output jre

# 3. 打包
npm install
npm run dist:win

# 4. 安装
# 双击 electron/release/CodeCraft-Setup-3.0.0.exe
```

### macOS 全流程

```bash
# ===== 从零开始 =====

# 1. 构建后端 JAR（含前端）
mvn clean package -DskipTests

# 2. 裁剪 macOS 内置 JRE
cd electron
rm -rf jre
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
"$JAVA_HOME/bin/jlink" \
  --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata \
  --include-locales=zh,en \
  --strip-debug --compress 2 --no-header-files --no-man-pages \
  --output jre

# 3. 生成 macOS 图标
mkdir icon.iconset
sips -z 16 16 icon.png --out icon.iconset/icon_16x16.png
sips -z 32 32 icon.png --out icon.iconset/icon_16x16@2x.png
sips -z 32 32 icon.png --out icon.iconset/icon_32x32.png
sips -z 64 64 icon.png --out icon.iconset/icon_32x32@2x.png
sips -z 128 128 icon.png --out icon.iconset/icon_128x128.png
sips -z 256 256 icon.png --out icon.iconset/icon_128x128@2x.png
sips -z 256 256 icon.png --out icon.iconset/icon_256x256.png
sips -z 512 512 icon.png --out icon.iconset/icon_256x256@2x.png
sips -z 512 512 icon.png --out icon.iconset/icon_512x512.png
sips -z 1024 1024 icon.png --out icon.iconset/icon_512x512@2x.png
iconutil -c icns icon.iconset
rm -rf icon.iconset

# 4. 打包
npm install
npm run dist:mac

# 5. 安装
# 双击 electron/release/CodeCraft-3.0.0.dmg 挂载后拖入 Applications
```

---

## 项目结构

```
codecraft/
├── src/                        # Java 后端源码（Spring Boot）
│   ├── main/java/              # 主代码
│   │   └── com/example/agentdeepseek/
│   │       ├── common/         # 通用枚举、响应封装
│   │       ├── config/         # 配置类
│   │       ├── controller/     # REST API 控制器（含 LLM Provider 等 API）
│   │       ├── mapper/         # 数据访问层
│ │   │       ├── mcp/             # MCP 双向（client/server）
│   │       ├── model/          # DTO、实体（含 ProviderConfig）、VO
│   │       ├── scheduler/      # 定时任务
│   │       ├── service/        # 业务逻辑层
│   │       │   ├── llm/        # LLM 客户端层（LLMClient + 6 个 Provider 实现）
│ │   │       │   └── lesson/     # 成长体系（经验库：检索/记录/复盘/归一化）
│   │       ├── tool/           # AI Agent 工具（29 个工具）
│   │       └── util/           # 工具类
│   └── main/resources/         # 配置文件和静态资源
├── frontend-v3/                # Vue3 前端源码（唯一前端；4.x 起经典版 frontend/ 已移除）
│   ├── src/
│   │   ├── api/                # 后端 API 调用
│   │   ├── components/         # 通用组件
│   │   ├── views/              # 页面视图
│   │   └── utils/              # 工具函数
│   ├── assets/                 # 样式真相源（tokens.css / app.css）
│   └── scripts/                # 构建辅助脚本（clean-out 等）
├── electron/                   # Electron 桌面壳
│   ├── main.js                 # Electron 主进程（启动画面 / 透明标题栏 / 窗口透明度）
│   ├── loading.html            # 启动画面（进度条 + 启动日志锚点）
│   ├── preload.js              # Electron 预加载脚本
│   ├── package.json            # Electron 构建配置（含 win/mac/linux 打包设置）
│   ├── entitlements.mac.plist  # macOS 代码签名权限声明
│   ├── icon.ico                # Windows 图标
│   ├── icon.png                # 通用图标（Linux + macOS 源素材）
│   ├── icon.icns               # macOS 图标（需手动生成）
│   ├── dmg-background.png      # DMG 背景图（可选）
│   ├── start.bat               # Windows 启动脚本
│   └── start.sh                # Linux/Mac 启动脚本
├── pom.xml                     # Maven 构建配置
├── README.md                   # 项目主页
├── CHANGELOG.md                # 更新日志
├── BUILD_AND_RUN.md            # 构建与运行指南（本文档）
├── LICENSE                     # MIT 开源许可证
├── .gitignore                  # Git 忽略规则
├── data/                       # 运行时数据（H2 数据库文件，gitignore）
├── logs/                       # 运行时日志（gitignore）
└── snapshots/                  # 自动生成的快照（gitignore）
```
