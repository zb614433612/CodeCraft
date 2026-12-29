> 🌐 English Version：[🇬🇧 CHANGELOG_EN](./CHANGELOG_EN.md)
# 更新日志

本文档记录 CodeCraft 项目的所有重要版本变更。

---

## [5.5.1] - 2026-12-29

> **5.5.0 媒体生成与聊天展示修复：补全默认工具组、修正百炼媒体接口地址重复 /api/v1、图片/视频按原始宽高比展示、生成图片支持点击灯箱缩放，并清理启动页多余的启动中文字**

### 🛠 修复

- **图像/视频工具对模型不可见**：智能体编辑页的「全部工具」按注册表 `/api/tools` 返回的 28 个工具展开（页面看起来已选中），保存时按约定留空；但后端运行时对空清单回退读取 `application.yml` 的静态默认工具组，该列表只有 26 项、漏了 `image_generate` / `video_generate` → 模型实际收到的工具声明里没有它们。改法：把两个工具追加到默认工具组末尾（不改动已有工具顺序、不影响前缀缓存），使静态默认组与注册表的 28 个公开工具对齐；非百炼仍由请求级过滤剔除。
- **百炼媒体接口返回 404**：`resolveApiV1Base` 已输出 `https://host/api/v1`，而图像/视频/任务查询三条路径常量又各自带 `/api/v1`，真实请求变成 `/api/v1/api/v1/...`。改法：路径常量改为相对 `/api/v1` 书写（`/services/...` 与 `/tasks/`），端点拼接统一收成方法，并补充 5 种 baseUrl 形态的测试断言（`compatible-mode/v1`、带尾斜杠、`/api/v1`、`/v1`、裸域名），确保只出现一次 `/api/v1`。
- **聊天里的图片/视频被拉伸变形**：工具卡片 `.cc-tr` 是纵向 flex 容器，默认 `align-items: stretch` 会把媒体宽度拉满容器，再叠加 `max-height` 截断高度，宽高比失效。改法：图片与视频统一 `align-self: flex-start` + `width/height: auto`，只保留 `max-width` / `max-height` 上限并用 `object-fit: contain` 兜底，按固有比例等比缩放。
- **启动页多余文字**：正常启动时隐藏旧的静态「启动中…」标题行，只保留进度条与阶段文案；启动失败时才显示「启动失败」标题（该行不是自动重启功能新增的）。

### ✨ 新增

- **生成图片点击看原图**：工具结果卡片里的图片支持点击打开全站图片灯箱（复用 `ImageLightbox`），支持放大/缩小按钮、鼠标滚轮缩放、按住拖拽平移、双击或 `1:1` 复位、ESC 关闭与下载原图；图片光标改为放大镜提示。

### 🧪 测试

- 新增/调整回归：`DefaultToolGroupTest` 锁定默认工具组必须包含两个媒体工具；`BailianMediaClientTest` 锁定三条媒体端点在各 baseUrl 形态下都只出现一次 `/api/v1`；`BailianMediaSupportTest`、`MediaGenerateToolsTest` 全部通过；前端 typecheck 与构建在本地验证中通过，并已完成用户实测。
- 修复自检 `ProxyResolverTest` 缓存用例的 Linux 偶发失败：假服务器阻塞在 accept 时 close 监听的 fd 可能短时间仍可连接，改用确定无监听的空闲端口验证 invalidate 后重新探测，本地连续运行 3 次均通过。

### 🔢 版本号同步

- 5.5.0 → 5.5.1：代码侧 6 文件 9 处 + 文档侧 36 文件 46 处（版本头日期保持 **2026-12-29**）；已排除误伤点（pom 只改第 13 行项目版本、lockfile 只改头部 15 行、Safari UA 与第三方依赖版本未动）；残留校验：5.5.0 只剩 CHANGELOG 历史条目。
- 顺带补齐 CHANGELOG 顶部缺失的分隔线（5.5.0 条目上方）。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.5.1 安装包**并重启应用（后端配置/媒体接口、前端样式与交互、Electron 启动页均已更新）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响；无新增配置项。
- 工具清单为「全部工具（留空）」的智能体无需重新保存，安装 5.5.1 后新会话即可在百炼 Provider 下看到图像/视频生成工具；若是「精细授权」且显式清单没有这两个工具，需在智能体编辑页补勾后保存。
- 媒体生成功能仅当前 Provider 为阿里百炼（含 Token Plan 与千问AI平台镜像）时可用，按 Credits 计费。

---

## [5.5.0] - 2026-12-29

> **百炼图像/视频生成接入 + 视觉能力自动探测降级 + 百炼 auto 智能路由适配 + 桌面端后端崩溃自动重启：新增两个仅百炼可用的生成工具（固定最强图像/视频模型、Credits 标注、聊天图片直传、生成中正文卡片与流式视频播放器）；发图被上游拒收时自动剥图重试并把探测结论回写能力面板；百炼 auto 模型自动剔除不支持参数；顺带修复运行状态栏窄宽挤压**

### 🎨 图像 / 视频生成（阿里百炼扩展能力）

- 新增图像生成工具（固定 qwen-image-3.0-pro，支持文生图与图生图/编辑）与视频生成工具（固定 happywan，支持文/图/视频/音频参考、编辑/延长、有声）；模型不开放选择。
- 可选参数支持：图像尺寸、反向提示词、提示词改写、水印、随机种子；视频分辨率（480P/720P/1080P/4K）、比例（16:9/9:16/1:1/4:3/3:4/21:9/adaptive）、时长（-1 或 2~45 秒）、有无声音、参考任务类型（auto/reference/edit/extend）、最长等待秒数；异步任务支持凭任务号继续查询。
- 图片输入统一转 Base64 data URI：聊天上传的图片用上下文 [图片引用] 里的 file_asset_id 读取本地副本；本轮仅 1 张图时工具自动兜底采用；也兼容 URL/本地路径。实测图像编辑与视频首帧都直接接受 data URI，无需图床。
- 仅阿里百炼 Provider 可用，双层闸门：请求准备阶段按 Provider 剔除工具（模型看不到 schema、授权白名单同步不含）、工具集刷新时同步过滤、工具执行首行再兜底拒绝；判定只认官方域名（aliyuncs.com 与千问AI平台镜像 qianwenaiapi.com）+ 有效 API Key，不强依赖模板名。
- Credits 计费单独标注：工具描述、结果文本、前端卡片与工具注册表均标明「Credits 计费（按次抵扣，非 token）」。
- 视频异步任务：提交后轮询任务，非法参数（异步校验）会把上游原始原因透出；超时返回任务编号；结果 URL 24 小时过期，生成后立即下载保存到工作区 .codecraft/generated-media/。
- 生成进度：工具执行上下文新增进度回调，图像（绘制/保存）、视频（提交/排队中/生成中每 10 秒/下载）推送会话瞬时事件；前端正文区新增媒体生成卡片（骨架屏 + 阶段文案 + 已等待秒数），完成后原地切换真实资源卡。
- 视频流式播放：新增票据接口（需登录、仅绝对路径且仅 mp4/webm、2 小时有效）与流式端点（支持 Range 分段：200/206/416，随机读+64KB 缓冲，不整段读入内存）；前端视频卡片改用原生播放器，可拖动进度条。
- 资源删除回显：图片先试文件资产预览，失败回退工具输出绝对路径；都失败显示「图片资源不可用（文件不存在或已被删除）」；视频票据缺失或播放器加载失败显示「视频资源不可用」；任务被中止/授权未通过显示「已取消/未返回结果」，不再出现空白结果卡。
- 依赖边界：tool 域不直连 llm 域，经 asset 域门面 → llm 域门面两层适配（模块边界守卫 0 新增豁免）。

### 👁 视觉能力自动探测与失败降级

- 删除发送前的硬拦截；新增视觉降级支持：识别上游「不支持图片输入」错误（文案清单、400/415/422 状态码、兜底正则与否定守卫，避免把尺寸/格式错误误判成不吃图），剥掉图片块（兼容 image_url / Anthropic image / Ollama images）后重试一次。
- 无工具主链路与工具循环两条发送出口都挂降级重试；上下文压缩请求也支持剔图重试一次。
- 探测结论按 Provider|模型 缓存：能力接口优先展示「已自动探测到默认模型不支持图像理解，发图会自动按纯文本发送」；前端每轮结束刷新能力，提示文案改为「发图时会自动探测，不支持则按纯文本发送」。
- 百炼 auto 模型加入视觉白名单（Token Plan 实测可识图）。

### 🤖 阿里百炼 auto 智能路由适配

- auto 模型不支持 temperature / top_p / stop / presence_penalty / thinking_budget（下发即 400），在请求构建期与发送前兜底两处自动剔除；tools / tool_choice / enable_thinking / reasoning_effort 保留（实测可用，不误删）。
- 前端模型选择器在 auto 模型时禁用思考模式下拉，显示「自动·由平台自动选择」。

### 🖥 Electron：本地后端崩溃自动重启

- 后端进程在就绪后意外退出（非主动停止、非应用退出、非开发模式）时：重建启动页（进度与文案重置为「本地服务意外退出，正在自动重启…」）、销毁主窗口并重新拉起后端；恢复期间不拆浏览器桥/桌宠，恢复中再次崩溃用待处理队列接住。
- 主动关闭窗口 / Cmd+Q / 覆盖安装前停后端均不触发重启；复用外部已有后端实例无退出事件不自动恢复。

### 🎨 样式修复

- 运行状态栏窄宽下不再把状态文字、速率、补充需求、轮次改动压成竖排：状态文字单行省略（悬浮 title 显示完整），右侧徽标与按钮禁止压缩与换行。

### 🧪 测试

- 新增 8 个测试类：百炼 auto 参数裁剪、auto 视觉白名单、视觉降级支持（文案/状态码/正则/否定守卫/双索引缓存）、百炼媒体判定与端点推导、媒体客户端请求体与解析、媒体生成工具（成功/等待/失败/参数校验/进度上报）、媒体门面适配、媒体流 Range 与票据；并扩充登录白名单边界测试。
- 相关回归：模块边界守卫 0 违规、对话主流程、工具定义注入、工具详情等测试通过；前端 typecheck 与构建通过。

### 🔢 版本号同步

- 5.3.0 → 5.5.0：代码侧 6 文件 9 处 + 文档侧 36 文件 46 处（版本头日期 → 2026-12-29）；已排除误伤点（pom 只改第 13 行项目版本、lockfile 只改头部 15 行、Safari UA 与第三方依赖版本未动）；残留校验：5.3.0 只剩 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需重新下载安装 5.5.0 安装包并重启应用（后端新增接口、工具与事件，前端资源同步更新）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响；无新增配置项。
- 图像/视频生成工具仅在当前 Provider 为阿里百炼（含 Token Plan 与千问AI平台镜像）时出现，按 Credits 计费；自动模式下直接执行，手动模式下生成前会请求授权。
- 百炼 auto 模型无需手动删参数，客户端已自动剔除；发图遇到不支持图像的模型会自动剥图重试并在能力面板标注。
- 生成结果保存在工作区 .codecraft/generated-media/；文件被删除后历史消息对应卡片会显示「资源不可用」提示。

---

## [5.3.0] - 2026-12-28

> **桌面自动化一轮大整修 + 任务清单提醒上线：窗口矩形统一到 DWM 可见区口径（消灭 7~8px 系统性偏移）、截图基准收紧到 5 分钟、元素清单里机器算的坐标免准星预检、窗口枚举失败改为拒执行；顺带修掉长驻 PowerShell 会话二次 Add-Type 抛错吞掉 DPI 感知、后台投递在高 DPI 下坐标错位，以及聊天表格右侧常驻渐隐**

### 🧭 桌面定位：三级定位路线 + 元素清单坐标免预检

- **模型可见的定位路线**：desktop 工具描述新增【定位路线】三级顺序 —— ① 策略动作（免坐标）→ ② 元素清单坐标（机器算的，比目测准）→ ③ 网格兜底；【标准流程】指向它，旧主路径整句「读网格/元素清单定坐标」删除。描述长度 1809 → 2209（+22.1%），长度预算常量由 +20% 上调到 +25%（断言不删，只在常量里写明原因）。
- **新增坐标覆盖判定**：一个归一化坐标是否已落在清单里某元素的中心邻域（±2 归一化单位 ≈ ±0.2%）或 ≤50px 小元素整块内 — 命中即免准星预检。不变量：**豁免依据不得比坐标基准旧**（快照时间戳 ≥ 基准时间戳），跨 capture 的旧快照一律不放行；越界/非法/空输入一律不放行（回退原预检）。
- **预检闸门**：`pendingVerifyPoints` 的 `hasBaseline` 换成直接传 ctx（避免与基准不一致的 true）；清单覆盖坐标跳过预检，无基准仍早退；预检闸门与授权豁免共用同一个快照取值方法（两处判定必须同源，否则授权层与执行层会不一致）。
- **时序不变量**：一次 capture 只取一次时刻，ctx 的时间戳取自元素快照写入**之前** → 恒有 snapshot ≥ ctx，同一次 capture 的清单才能生效；预检图刷新基准时**复用原 capturedAtEpochMs**（刷成 now 会让同清单其它坐标全部失效 → 退化成逐点预检循环）。
- **TTL 同源**：截图基准 30 分钟 → **5 分钟**（与描述里的「截图基准 5 分钟内有效」同值）；元素快照保持 30 分钟（基准先过期拿不到基准，旧快照不会被误放行）；准星校验 3 分钟不变。

### 📐 窗口矩形统一到 DWM 可见区口径（dwm / rect）

- **真因**：`win-list` 用 GetWindowRect、UIA 元素矩形用 DWM 可见区 —— 两侧每边差 7~8px，高 DPI 下更明显，窗口基准与元素坐标不在同一空间。
- `win-list.ps1` 改用 DWMWA_EXTENDED_FRAME_BOUNDS（attr 9，最小化窗口跳过），失败回退 GetWindowRect，并输出 `frame=dwm|rect` 标记本次口径。
- `win-capture.ps1` 打印整窗后裁到可见区（`$enableCrop` 是脚本内常量：不进 param、不读环境变量），裁剪后**再做一次黑帧检查**，输出 `frame` + `diag`（只供人工核对，不参与任何判定）。
- `DesktopWindow` / `CaptureContext` 各加 `frame` 字段 + `frameKind()`（空串/未知一律当 rect）+ 旧参数个数的兼容构造；枚举与逐窗图都解析 frame。
- **基准校验**：容差 8px → **1px**（DWM 取整抖动 ±1px；旧值会掩盖口径边界差异）；口径不一致直接判 MOVED（**数值碰巧相等也拒**，且不打印自相矛盾的数值对比行）；DPI 变化的话术单独保留，不被口径分支吃掉。
- **枚举失败不再降级放行**：新增 UNAVAILABLE 状态与【窗口基准校验失败】文案（原因 → 为什么不放行 → 三个出口：重枚举 / 重截 / 改用全屏），error 摘要压成单行并截断到 120 字符；拒绝不消耗基准状态。
- `ScreenCaptureTool` 逐窗图与窗口清单必须同口径（不一致回退屏幕矩形抓取并说明原因）。

### 🖥 显示器几何换数据源（不再问 AWT）

- 新增 `win-display.ps1`（EnumDisplayMonitors + GetMonitorInfo、DPI 感知、stdout 完全静默）+ `DesktopDisplayCatalog`（60s 缓存；PowerShell 起进程约 300~500ms，一次 capture 多处取用只跑一次脚本）。
- 降级链三级：脚本不可用 → Toolkit 主屏（整段 try/catch，无头环境不抛错）→ 1920×1080；全虚拟屏并集永不为 null。
- `ScreenCaptureTool` / `DesktopControlTool` 不再用 GraphicsEnvironment 取屏幕矩形与显示器数量。

### 🩹 长驻 PowerShell 会话的脚本健壮性

- **真因**：uia-worker 是长驻 PowerShell 会话，脚本被反复执行；第二次 Add-Type 同一类型会抛错且被外层 catch 吞掉 —— `win-list` 连 `SetProcessDpiAwareness(2)` 一起跳过，此后整个进程按逻辑像素走（不再与截图同空间）。
- 改法：`uia-act` / `uia-dump` / `win-focus` / `win-list` / `win-post` / `win-capture` 的 Add-Type 全部加「类型已存在就跳过」判断。
- `win-post.ps1` 补 DPI 感知，并对 DPI UNAWARE 的接收窗口按比例换算投递坐标（仅当窗口 unaware 且 dpi>96 才除比例，100% 缩放下完全恒等）；输出 JSON 新增 `scale` 字段（纯增量，老调用方不受影响）。

### 🗒 任务清单提醒（提示型，不拦截）

- 新增 `TaskProgressGuard`：无未完成清单时每 3 次推进型调用提醒一次建清单（K），有未完成清单时每 6 次提醒一次打勾（M）；一次成功的进度更新把 M 归零；清单全部完成 → K = M = 0 并清空残留清单；静默 10 分钟归零；同 tool_call_id 幂等（LRU 256）；会话状态 30 分钟过期 + 60 秒节流惰性清理（不新开定时器、不起线程）。
- 提醒拼在工具结果**体积裁剪之后**（超长结果被裁剪时提醒仍完整存在）；执行器记下本会话授权结果决定 K 分支是否注入；提醒依赖缺失时静默跳过（可选增强，不影响工具执行）。
- `TaskManagerTool` 描述末尾追加开局规则（产品定稿原文，逐字不改）；`application.yml` 新增 `codecraft.task-progress.guard.*`（k-threshold / m-threshold / idle-reset-minutes / push-tools，均有默认值）。

### 🛠 修复

- **聊天 / 文档预览表格右侧常驻渐隐**：表格上的 mask-image 常驻生效，表格宽过容器时最右侧 8% 的文字被逐字洗白 → 删除 mask，保留横向滚动，滚动条改细并用强边界色提示「还有内容」；聊天正文与文档预览共用这套样式。
- **任务上下文注册表缺省时 NPE**：桌面控制的「是否有活跃任务上下文 / 是否已取消」两处未判空（构造调用或单测不注入即崩整个执行）→ 加判空，无注册表视为无活跃上下文、无取消信号。

### 🧪 测试

- 新增 4 个测试类：显示器几何、坐标覆盖判定、截图上下文时序、任务清单提醒。
- 扩充：定位路线与描述长度预算、截图基准 TTL 断言、窗口矩形容差 1px / 口径不一致 / 校验不可用 / 兼容构造、预检放行与不放行、授权豁免、拒执行、空注册表不 NPE、脚本纯 ASCII 与 win-display / win-post / DWM 契约。

### 🔢 版本号同步

- 5.2.9 → 5.3.0：代码侧 7 文件 10 处 + 文档侧 36 文件 46 处（版本头日期保持 **2026-12-28**）；已排除误伤点（`pom.xml` 只改第 13 行、lockfile 只改头部 15 行、Safari UA 与第三方依赖版本未动）；残留校验：5.2.9 只剩 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.3.0 安装包**并重启应用（桌面工具后端 + PowerShell 脚本 + 模型可见描述都改了）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响。
- 行为变化：截图基准有效期 30 分钟 → **5 分钟**（超时需重新截图）；窗口矩形容差 8px → **1px**；窗口枚举失败时窗口级坐标动作会被拒绝执行并提示【窗口基准校验失败】（不再放行）。
- 配置项：新增 `codecraft.task-progress.guard`（默认 k-threshold=3 / m-threshold=6 / idle-reset-minutes=10 / push-tools 为 8 个推进型工具），不配也有默认值；停用提醒把阈值调大或把 push-tools 置空即可。
- 任务清单提醒会在工具结果尾部追加一行文本（每 3 次 / 6 次推进型调用一次），不影响工具执行。

---

## [5.2.9] - 2026-12-28

> **上下文压缩重写为「一次性调用 + 复用主对话请求前缀」：从 11 批串行（实测第 5/11 批已用 339s）压到一次调用、命中上下文缓存；顺带修好无工具分支守卫压缩当轮不生效，并把外观设置页的两张卡片对齐**

### ⚡ 上下文压缩重写：一次性调用 + 复用主对话请求前缀

- **旧实现为什么慢**：按 15 万字符/批 + 每批带上一版累进摘要串行分批（实测「第 5/11 批 已用 339s」）—— 每批都是一份「单条 user」的独立新 prompt，与主对话前缀毫无关系 → 缓存一次都吃不到；11 批还要各写 3000 字，总耗时十几分钟。
- **新实现**：直接把主对话那份请求体（同一 model、同一 system、同一 tools、同一份 messages）原样发出，只在消息序列尾部补一句压缩指令；公共前缀 = 主对话整个 prompt → 上下文缓存命中接近满，输出也从「11 份」变「1 份」，耗时降到几十秒量级。
- **前缀一致性**：出站构造与主对话发送出口同序 —— 去 `_` 内部字段 → `OutboundMessageNormalizer.reorder` → `ToolCallSequenceSanitizer` → `ensureReasoningContent`，唯一新增只有末端指令。末条是 user/assistant（无 tool_calls）且非 Anthropic 时追加一条新 user（原前缀 0 改动，100% 命中）；末条是 tool / 带 tool_calls / Anthropic 严格交替时改为把指令尾注到末条 content（不改消息数/角色，命中损失只限最后一条）。
- **压缩输入截断到压缩上界之前**（倒数第 protectRounds 条真实用户提问之前）：保护带（最近 2 轮）与用户刚发、还没请求过 API 的新消息不进压缩输入（不在压缩区间、也没被 API 请求过）—— 相比全量带着它们少花未命中 token，摘要覆盖范围与水位线对齐，也顺手消除了「两条连续 user」。
- **失败策略**：同一份请求体重试 3 次（1 次 + 3 次，退避 1.5s / 3s / 6s）；认证/余额类不可重试直接结束；最终失败把原因写进上下文面板。**不降级、不拆批**（拆批会让缓存前缀断掉）。
- **配置**：删 `compaction.batch-size` 与 `compaction.model`（压缩必须与主对话同模型才会命中缓存）；新增 `compaction.summary-max-tokens: 8000`（提示词要求 + 请求 `max_tokens` 硬限）、`compaction.timeout-seconds: 180`。
- **清理**：断点续跑（`pendingProgress` 与 `@Scheduled` 清理）、`splitBatches`、减半重试、旧摘要分批归并、旧单批 prompt 全部删除；`CompactionRuntimeStatus.batch/totalBatches` 恒为 0（前端本来就按「总批数 > 0」才显示，无需改）。
- **手动压缩**用「最近一次主对话请求体快照」（LRU 64）复用同一段前缀；没有快照就报原因（不重建上下文）。

### 🛠 修复

- **无工具（纯聊天）分支：请求前守卫压缩当轮不生效**：该分支的请求体（requestBody / preparedBody）原先在「订阅前」就构造好，而守卫压缩（guardPrelude）在订阅时才执行、改的是 `apiRequest` 里的 messages 原列表；构造时 `stripInternalMessageFields` 已把 messages 换成了新列表 → 压缩结果传不进去，这一轮仍发压缩前的全量（有工具分支因为构造在 `Flux.defer` 里所以没这个问题）。修法：把「构造请求体 + 发请求」整体放进 `Flux.defer`（排在 guardPrelude 之后），与有工具分支对齐；原来挂在 `guardPrelude.doOnComplete` 上的前缀指纹检查也挪进 defer（同样在压缩之后）；请求发起时刻时间戳顺便更准。

### ✨ 外观设置页布局

- 主题卡跨两行（`grid-row: 1 / span 2` + `align-self: stretch`）、窗口卡固定右列（`grid-column: 2`）：左列主题、右列「字体 + 窗口」上下堆叠对齐，不再是窗口卡孤零零掉在左下单行、右上留空；窄屏单列断点同步把 grid-row / grid-column 重置回 auto。

### 🔢 版本号同步

- 5.2.8 → 5.2.9：代码侧 7 文件 10 处（新增 `ops/acp/client/AcpClientHandshake` 的 clientInfo 版本 1 处）+ 文档侧 36 文件 46 处（版本头日期 → **2026-12-28**）；残留校验：5.2.8 只剩 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.9 安装包**并重启应用（后端压缩逻辑 + 前端样式都改了）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响。
- 配置项变化：新增 `compaction.summary-max-tokens`（默认 8000）、`compaction.timeout-seconds`（默认 180），都有默认值可不配；旧 `compaction.batch-size` / `compaction.model` 已删除。
- 压缩现在是一次性大请求 + 3 次重试；若套餐限速很严，可能看到「压缩失败（请求限流/超时）」—— 重试 3 次后把原因显示在上下文面板。

---

## [5.2.8] - 2026-12-21

> **四条修复 + 值守交互简化：截图不再把桌宠挤下去、值守只留「开始（选目标）/ 结束」、授权卡被值守批准后立即收起、对话气泡与输入框过渡更自然**
> 实测钉钉截图（Ctrl+Shift+A）会清掉其它置顶窗口的置顶位并持续压制；值守只在桌宠右键菜单开始/结束，不给桌宠显示任何值守卡片；聊天页的 ask_user 卡片在值守自动批准后也会收起。

### 🛠 修复

- **钉钉截图（Ctrl+Shift+A）后桌宠被窗口盖住**：实测截图工具的全屏遮罩会先把其它置顶窗口的 `WS_EX_TOPMOST` 清掉，并在截图期间持续压制——期间任何 `setAlwaysOnTop(true)` 都会被立刻压回；旧看门狗 4 秒才查一次（而且盲调），遮罩销毁后最多被盖 4 秒。改法：`reassertTopmost` 先判 `isAlwaysOnTop()`（Electron 33 读 OS 真实 `WS_EX_TOPMOST`）只在真丢了才补；看门狗 4s → 1s；新增 `browser-window-focus` 得焦立即补一次（截图/切屏回来即时恢复）。
- **聊天页授权弹框在值守自动批准后不消失**：答复只清了后端的待处理队列，聊天页那张卡片只靠「用户自己点按钮」或「整轮结束」才清 → 值守自动批准时没人清。修法：答复落定后广播新 SSE 事件 `ask_user_answered`（带 uuid），聊天页按 `pendingUuidMap` 对 uuid 收卡（uuid 不匹配不动，避免误收下一轮新卡）。
- **值守到期提示框关不掉**：该提示是已删除的值守卡片的 expired 态，随卡片一并移除。
- **值守期间点桌宠没反应**（发版前自查发现）：删掉卡片后 `onWinUp` 里还留着「值守卡片在屏就早退」的判断（`cardVisible` 在值守中仍为 true）→ 值守期间部位互动 / 双击开输入框全失效。删掉该守卫；同时修掉输入框淡出与重新打开的小竞态（`inputGen` 代号）。

### ✨ 值守交互简化

- 桌宠窗口不再显示值守卡片（`PetWatchCard.vue` 删除）：值守状态、宽限、到期汇报等一切值守信息都不再显示（也顺带修了「值守到期，已停止代为确认」框关不掉）。
- 值守只留两个动作，都在右键菜单：
  - 「开始值守」→ 菜单内容切成「值守目标」列表（运行中的会话）→ 点哪个盯哪个 → 冒一句「开始值守了」；
  - 「结束值守」（值守中可点）→ 冒一句「值守已结束」；
  - 说话命中值守意图 → 直接盯所有运行中会话（不再出确认卡）；
  - 自动批准成功 → 冒一句短气泡「已自动批准：<工具名>」显示 4 秒（失败不打扰）。
- `/pet` 管理页：⑤ 对话区块去掉输入/发送/清空/试说一句，只留开关 + 模型来源/模型选择 + 最近 20 条记录（只读）；⑥ 值守区块去掉范围/时长/开始/结束/暂停/恢复/汇报与状态徽标，只留值守记录表。

### 🎨 对话交互过渡

- 气泡层：新气泡重新挂载重播入场动画（不再文字突变）；到点先 140ms 淡出再移除（不再瞬消）。
- 输入框：出现淡入、收起淡出 120ms 后再卸载。

### 🔢 版本号同步

- 5.2.7 → 5.2.8：代码侧 7 文件 10 处 + 文档侧 36 文件 46 处（`pom.xml` 只改第 13 行；lockfile 只改头部 15 行；版本头日期保持 **2026-12-21**）；残留校验：5.2.7 只剩 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.8 安装包**并重启应用（主进程 + 后端 + 前端都改了）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响。
- 值守的开始/结束改到桌宠右键菜单；`/pet` 页只看记录。

---

## [5.2.7] - 2026-12-21

> **四处修复：重装后头像丢失（引导页登录漏了补拉资料）、mp4 动态背景卡帧自愈、桌宠置顶保活、值守入口与状态快照**
> 头像只在个人资料接口里返回，重装后重走引导的登录路径漏了补拉；动态背景的 `play()` 失败被静默吞掉、卡帧也没人发现；桌宠的置顶位会被窗口操作洗掉。三条都按「补上缺失的兜底」修，不改变正常路径行为。

### 🛠 修复

- **重装后头像不显示（个人信息面板里还能看到原头像）**：头像只在 `GET /api/user/profile` 里有（`/user/login` 的返回不带头像）。重装时安装器会重写引导标记 → 重走新手引导；引导里「管理员登录」（A1s）与「建号后自动登录」（A1）都只做了「登录 + 写 store」，**漏了像登录页那样补一次 `/user/profile`** → 侧栏与聊天气泡的头像为空、退回昵称首字；而个人信息面板自己请求 `/user/profile`，所以还能看到原头像。修法：`useOnboardingSession.login()` 与 `useOnboardingBootstrap.submitAccount()` 登录成功后 `await ensureIdentity(true)`（与登录页同一条路径）；`App.vue` 挂载时再兜一层——「有身份但没头像」就 `refreshProfile()` 一次。
- **mp4 动态背景会卡住（重启才好）**：旧实现只在 `visibilitychange` 里 pause/play，`play()` 返回的失败（最小化还原时 pause 与 play 赶在一起抛 AbortError）被静默吞掉后就再也不播；另外 mp4 解码/取流抖一下时画面停住、但元素还认为自己在播（`currentTime` 不再前进），页面永远不会自己恢复。新增 `composables/useBackgroundVideo.ts`（`AppShell` 接入）：隐藏暂停 / 可见续播、`play()` 被拒 300ms 后重试、每 2s 巡检（可见却 paused → 续播；画面连续两拍不前进 → 重新加载源，reload 间隔 ≥8s 防刷屏）。
- **桌宠会被任意窗口遮挡**：Windows 上窗口的置顶位（WS_EX_TOPMOST）会被窗口操作洗掉（显示/隐藏切换、覆盖层进出、走动定位等），丢掉后桌宠就被任意普通窗口盖住；而原实现只在建窗与改设置时设一次置顶。修法：`electron/pet-manager.js` 新增 `reassertTopmost()`——每次显示后（可见性恢复 / 退出全屏 / 渲染层就绪）重新声明置顶，并加 4s 低频看门狗保活；置顶开关关掉时不做任何事。
- **桌宠没法值守 / 右键菜单的「结束值守」永远是灰的**：值守状态在主进程，而 `pet:watchState` 只在「状态变化」时推——桌宠窗（或 `/pet` 页）刚打开时本地快照是 null，菜单的「结束值守」与面板徽标就一直当未值守；`/pet` 页「授权值守」的范围（运行中会话）只在 onMounted 拉一次不刷新，打开页面时没有运行中任务 → 「开始值守」按钮永远灰着；右键菜单也没有「开始值守」入口（只能靠在输入框里说命中暗语，条件苛刻）。修法：① `usePetWatch.bind()` 订阅后用既有只读 IPC（watchReport）补一次初始快照；② `/pet` 面板每 5s 刷新范围并剔除已结束的已选项；③ 右键菜单新增「开始值守」（值守中禁用），与说话命中值守意图走同一条确认卡流程；④ 范围拉取失败不再报成「没有在跑的任务」。

### 🔢 版本号同步

- 5.2.6 → 5.2.7：代码侧 7 文件 10 处 + 文档侧 36 文件 46 处（`pom.xml` 仍只改第 13 行项目版本；两个 lockfile 只改头部 15 行；版本头日期保持 **2026-12-21**）；残留校验：5.2.6 只剩 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.7 安装包**并重启应用（主进程改动打包在安装包里）。
- 覆盖安装即可，设置 / 引导状态 / 数据不受影响。
- 安装后若头像仍是昵称首字，重启一次应用即可（`App.vue` 的兜底会自动补拉一次资料）。
- mp4 动态背景再遇到卡帧会在几秒内自动恢复，不用再重启软件。

---

## [5.2.6] - 2026-12-21

> **桌宠「点一下就再也不动」的真凶：Vue ref 代理与原始对象 `===` 永假，一次性动作的定时回收判断从未生效**
> 5.2.4/5.2.5 的「定时回收」判断写成了 `activeTap.value === picked` —— 但 Vue 的 ref 存对象后读出来是 reactive 代理（Proxy），与传入的原始对象 `===` 永远为 false。定时器确实到点跑了（隔离台插桩证实 SET 1210 → FIRE），但比较失败 → activeTap 永不清零 → 心跳一直认为「被占用」→ 待机自动动一下 / 走动 / 主动短句全部停摆。

### 🛠 修复

- **一次性动作回收判断失效（点一下桌宠 / 它回一句话之后就永久静止）**：`usePetStage.startOneShotTap` 与 `usePetWindow.playTap` 的回收回调都写成 `if (activeTap.value === picked / tap) activeTap.value = null`。Vue 的 `ref` 会把对象包成 reactive 代理，`activeTap.value` 读出来是 Proxy，与传入的原始对象比较永远不相等 —— 定时器到点确实触发了，但 `if` 永远走不进去，`activeTap` 一直非空，`behavior.getBlocked()` 恒为 true。**改为赋值后立刻取一次 `activeTap.value` 作为基准（`const mine = activeTap.value`），回收时与 `mine` 比较**。
- 这一条同时解释了三个动作的现象：① 点击桌宠 → 卡住（就是它）；② 说一句话（「主动对话」的说话动作 `playTalkAction` 走同一个起播口，主动短句同理）→ 同样卡住；③ 打开 `/pet` 管理页本身无害，只是此时已经卡住了。

### 🔬 定位过程（实测数据）

- 实机 5.2.5：装好 30 分钟日志里一条 `[pet] chat` 都没有（主动短句被挡死）；背景换成静态壁纸后像素采样 18 秒 0 变化；点击桌宠 → tap 视频能播（说明可见性 / 视频管线正常，是 blocked）；之后 15 秒 idle 不回。
- 隔离台（真实窗口参数 + 假 IPC 复刻桌宠窗）：模拟点一下 → `<video>` 的 `src` 一直停在 `tapXX.webm`（activeTap 未清零），idle 22 秒不回来 —— 稳定复现。
- 给 `setTimeout / clearTimeout` 插桩：`SET ms=1210` 后确实 `FIRE ms=1210`（定时器没问题）→ 失效点就在回调里的比较表达式。

### ✅ 修复后验证

- 隔离台重跑：点击后 1 秒内回到 idle 视频，A8 / A14 / A20 起 idle 自动动作恢复（约每 6 秒一次）
- `vue-tsc` 0 error；`vite build` 成功（v3-static 重建，bundle 哈希 `pet-H1MP4pnS.js` → `pet-CSXfUVvc.js`）

### 🔢 版本号同步

- 5.2.5 → 5.2.6：代码侧 7 文件 10 处（`pom.xml` **仅第 13 行项目版本** —— Apache POI `poi-ooxml` 的依赖版本恰好也是 5.2.5，已按行定位排除、未动；`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`electron/package.json`（版本 + `code-craft-5.2.6.jar`）、`electron/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 46 处（`README` / `README_EN` 徽章各 2 处、`BUILD_AND_RUN` 各 4 处、`docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 各 1 处、`docs/domains` 26 份各 1 处，其中 `ops` 中英文另有 1 处 `SERVER_VERSION` 示例）；版本头日期保持 **2026-12-21**；残留校验：5.2.5 只剩 CHANGELOG 历史条目、POI 依赖版本、`usePetStage` 注释里的历史说明与 `.factorypath`（未入 git）。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.6 安装包**（桌面端运行安装包内置 jar / asar），装好后重启应用。
- 无需改任何设置；桌宠设置文件不受影响。
- 装好后点一下桌宠再观察：应该在 6~7 秒内又能看到它自己动一下，之后每 60~120 秒会走一小段。

---

## [5.2.5] - 2026-12-21

> **桌宠自动动作「刚启动正常、过一会再也不动」的真正根因修复（减少动效锁死 / 走动撞边死循环 / 拖动态不复位）**
> v5.2.4 的一次性动作定时回收只解决了「播完不清」这一类；这次把另外三条能让 1 秒心跳永久停摆的问题一起补上，另加走动看门狗兜底。

### 🛠 修复

- **「减少动效」偏好被一次性锁死**：`usePetBehavior` 的 1 秒心跳里写着 `if (reduced || isReduced()) { reduced = true; return }` —— 只要某一拍读到系统 `prefers-reduced-motion` 为真，`reduced` 就永远为 true，此后每拍都在这里 return：待机自动动一下（S-10）、走动（S-9）、主动短句**全部永久停摆**。而图片组件是**动态**读这个偏好的，所以手动点击的一次性动作还能播 —— 症状就是「刚启动正常、过一会怎么点都不自动动」。现改为**每拍动态判定**，不再锁死。
- **走动撞到屏幕边缘会原地空转 20 秒（默认位置必中）**：桌宠默认锚点就贴在屏幕右缘（本机 x=1692、宽 228、屏宽 1920）；`walkTick` 的撞边分支只改方向、**不把位置夹回可走区间** → 下一拍仍命中同一边界 → 每 16ms 原地重复推 `turn`、`walk.remaining` 永不减少，直到 20 秒超时才结束；期间渲染层 `walking=true` 一直挡着待机自动动作和主动短句（还白刷 1250 条 walkState IPC）。现在撞边**先把位置夹回可走区间再掉头**，并立即朝新方向迈一步；可走区间宽度为 0 时直接收尾。
- **`toIdle()` 不复位拖动状态**：拖动中若被隐藏 / 换形象 / 改尺寸（这几条路都走 `toIdle()`），`pointerup` 可能再也不会来 → `dragging` 永久为 true → 心跳里的 `isBusy()` 恒真 → 自动动作全被挡。`toIdle()` 现在同时清 `dragging` 与拖动心跳定时器。

### 🚨 加固

- 走动看门狗：`walking` 超过 25 秒仍未收到主进程终态（`done` / `aborted`，正常 20 秒内必到）就自行解除，事件丢失也不会永久 blocked。

### 🔢 版本号同步

- 5.2.4 → 5.2.5：代码侧 7 文件 10 处（`pom.xml`、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`electron/package.json`（版本 + `code-craft-5.2.5.jar`）、`electron/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 46 处（`README` / `README_EN` 徽章各 2 处、`BUILD_AND_RUN` 各 4 处、`docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 各 1 处、`docs/domains` 26 份各 1 处，其中 `ops` 中英文另有 1 处 `SERVER_VERSION` 示例）；版本头日期保持 **2026-12-21**；残留校验：旧号只剩 CHANGELOG 历史条目与 4 个旧版静态产物（无关字串）。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.5 安装包**（桌面端运行安装包内置 jar / asar），装好后重启应用。
- 无需改任何设置；桌宠设置文件不受影响。
- 装好后建议观察 1~3 分钟：待机时每 6~7 秒会动一下，每 60~120 秒会走一小段。

---

## [5.2.4] - 2026-12-21

> **桌宠两个问题的修复：对话可选模型（多 Provider 不再只能用第一个）+ 自动动作失效（一次性动作播完不回收）**
> 自 v5.2.3 以来的改动全部来自工作区（无中间提交）。

### 🛠 修复

- **桌宠对话只能用第一个 Provider，第一个欠费 / 不可用时彻底说不了话**：`/pet` 页「跟我说话」新增**模型来源 / 模型**两个下拉（读已启用的 Provider 与其模型清单，默认「自动（第一个可用）」；换来源会自动清空模型避免跨 Provider 错配；清单读不到时只提示一句、不阻断对话）。选择结果写进桌宠本机设置 `petLlmProvider` / `petLlmModel`（空串 = 自动），由主进程在 `POST /api/pet/chat` 请求体里带上 `provider` / `model`。后端 quick-ask 解析顺序改为：**指定的 Provider 当前启用（在配置缓存里）才采用**，否则回退到第一个可用 Provider —— 且**此时模型也一并回退**（把 A 家的模型名发给 B 家网关会直接 400）；指定的模型为空则用该 Provider 的默认模型。
- **桌宠自动动作会「卡住」然后彻底失效**：部位点击（`playPartAction`）与说话动作（`playTalkAction`）起播的是一次性 tap 段（`loop=false`），但**播完之后没有任何地方把 `activeTap` 清回 null** —— `frameState` 永远钉在 tap 段、`behavior.getBlocked()` 与 `stageBusy` 恒为 true，于是待机自动动一下（S-10）、每 60~120 秒走动（S-9）与主动短句全部被挡死（点一下桌宠或说一句话之后就再也不动了，只有拖动 / 换形象 / 隐藏才会恢复）。现在两条路径统一走 `startOneShotTap`：**按该段真实时长（`durationMs`）定时回收，且只清「当前仍是这一条」的动作**（避免把后起播的误清）；走动接管时一并清掉旧定时器。
- **老的整点击路径的回收定时器会误清后起的动作**：`usePetWindow.playTap()` 的 1200ms 定时器原先无条件清空动作状态，会把 300ms 后起播的部位动作提前约 0.3s 打断 —— 改为只清自己抽的那一条。

### 🔢 版本号同步

- 5.2.3 → 5.2.4：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.2.4.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 46 处（`README` / `README_EN` 徽章各 2 处、`BUILD_AND_RUN` 各 4 处、`docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 各 1 处、`docs/domains` 26 份各 1 处，其中 `ops` 中英文另有 1 处 `SERVER_VERSION` 示例），版本头日期保持 **2026-12-21**；残留校验旧版本号只留在 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.4 安装包**（桌面端运行安装包内置 jar），装好后重启应用。
- 桌宠设置文件自动补 `petLlmProvider` / `petLlmModel` 两个字段（默认空 = 自动：第一个可用 Provider），无需手工处理，原有设置不会被清空。
- 桌宠说不了话时，可到 `/pet` 页「跟我说话」选一个余额正常的来源 + 模型重试。

---

## [5.2.3] - 2026-12-21

> **桌宠交互与对话收尾修复（REQ-20261220-003）：部位点击延迟判决 / 对话框支持值守意图 / 失败原因可读化**
> 自 v5.2.2 以来的改动全部来自工作区（无中间提交）。

### 🛠 修复

- **双击打开输入框时仍会冒部位台词 / 播部位动作**：部位点击改为「延迟判决」两段式 —— 段 A 同步判定（命中部位 + 双击判定），命中后先挂起；**+300ms 无第二击才执行段 B（起播部位动作 + 冒该部位台词）**；第二击（双击）则取消挂起并打开输入框（不冒台词、不播动作）。挂起项在 6 个时点清掉（双击命中 / 进拖动 / 菜单开 / 输入框开 / 桌宠隐藏 / 组件卸载）；**值守卡片在屏时点本体直接早退**（不冒泡、不播动作、不报交互、不开框）。
- **`/pet` 对话框与桌宠输入框不认「值守」类意图**：输入「结束值守」「汇报一下」等会被当成普通聊天发给模型。现在 `intentOf` 识别 `watchStop` / `report` → **直接处理、不调 LLM**：未在值守时回「现在没在值守」；结束值守走唯一停止路径；汇报用与桌宠气泡同一份模板拼装（同源 `pet-report`）；桌宠窗里值守实例未挂上时用一次只读查询兜底。
- **桌宠对话失败时只有预设句、看不出原因**：新增 `utils/pet-report.ts`（失败原因 → 一句可读人话，≤40 字、不出现技术词），在预设句之后条件性追加（`IN_FLIGHT`/`COOLDOWN`/`EMPTY`/`TEXT_TOO_LONG`/`NO_API` 不追加，行为不变）；`/pet` 对话框的失败 / 汇报行改为本地行渲染，刷新后仍可见。
- **余额不足（402）被当成上游错误**：后端速问链路沿异常链（最多 8 层 + Set 防环）识别 402 / 余额不足，单独归一为 `INSUFFICIENT_BALANCE`（在超时判定之前）；桌宠对话接口的失败码白名单同步放行该码 —— 前端因此能给出「账户余额不足，去『模型配置』充一下值」这句提示。
- 探针（只读、仅验收用）：桌宠窗新增气泡日志 / tap 起播日志 / 输入框打开计数（`__petDebug.bubbleLog / tapLog / inputOpenCount`），不改变任何业务路径。

### 🔢 版本号同步

- 5.2.2 → 5.2.3：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.2.3.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token），全部版本头日期改为 **2026-12-21**；残留校验旧版本号只留在 CHANGELOG 历史条目与依赖/法务文本。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.3 安装包**（桌面端运行安装包内置 jar），装好后重启应用。

---

## [5.2.2] - 2026-12-20

> **桌宠授权值守的登录态治理（REQ-20261220-002）：token 同步、401 自清与失败提示**
> 自 v5.2.1 以来的改动全部来自工作区（无中间提交）。

### 🛠 修复

- **桌宠「授权值守」在 token 失效 / 切换账号后失灵或静默失败**：新增桌宠登录态全链路同步 ——
  - **主窗为权威推送方**（`App.vue`）：启动、登录成功 / 换账号、登出 / 401 判废（`onAuthCleared` 立即推空）、窗口可见 / 聚焦时均幂等把当前 token 推给桌宠主进程；
  - `http-client` 新增 `readStoredTokenFresh()`（与 `getStoredToken` 同口径：`codecraft.token` → 经典版 `user` 键兜底 → 判废标记，跳过模块内存缓存；localStorage 不可用时退回既有口径），并新增 `onAuthCleared` 订阅（在写入判废标记**之后**触发）；
  - **桌宠窗只做兜底**（`PetWindowApp`）：改用 `readStoredTokenFresh()`（不再裸读 localStorage），只读非空才推、读空不推不清（空值由主窗权威推）；挂 `visibilitychange` / `focus` 时补推；
  - **`pet` IPC 统一 AUTH 拦截**（`utils/pet.ts` 的 `getPetApi()`）：任何 pet 接口返回 `code === 'AUTH'`（主进程拿到真 401/403）→ 渲染层自行清 token 并推空（不跳登录页、不打断主窗操作）；用普通对象逐键包装（不用 Proxy，避免 contextBridge 冻结对象违反 Proxy 不变量），WeakMap 缓存保证对象身份稳定；
  - **主进程 `pet-api.js`**：无 token 时**不发任何 HTTP**，统一返回 `{ ok:false, code:'NO_TOKEN' }`；`setAuthToken` 只在布尔变化时打一条 `[pet] auth hasToken=<true|false>` 日志（绝不打 token 值 / 长度）。
- **值守面板操作失败无提示**：`/pet` 页值守面板的结束 / 暂停 / 恢复 / 获取汇报失败时给出可读提示；桌宠窗内「拒绝」失败时冒一条提示气泡（不再静默丢弃）。

### 🔢 版本号同步

- 5.2.1 → 5.2.2：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.2.2.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token），版本头日期保持 **2026-12-20**；残留校验旧版本号只留在 CHANGELOG 历史条目与依赖/法务文本。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.2 安装包**（桌面端运行安装包内置 jar），装好后重启应用。

---

## [5.2.1] - 2026-12-20

> **桌宠第二版收尾修复（REQ-20261220-001）：长气泡折行 / 右键菜单两项恒灰 / 主动短句配额与交互活跃上报**
> 自 v5.2.0 以来的改动全部来自工作区（无中间提交）。

### 🛠 修复

- **过长气泡被截断 / 单行塞不下**：新增气泡折行分支 —— 单行 148px 放不下（按 Canvas 实测宽度判定 `bubbleNeedsWrap`）时改用 `.pw-bubble--wrap`（宽度按内容自适应 120~220、高度不再锁 32px、最多 4 行）；`part-line / reply / proactive` 底边锚定 + 贴顶保护，值守汇报气泡维持原锚定口径；气泡几何（定位与命中区）改为读实测 `offsetWidth/offsetHeight`，首次提示气泡与气泡层拆成两个独立来源，互不清除对方的实测框。
- **右键菜单「跟我说话…」「结束值守」总是灰的**：父层此前没把 `llmEnabled` / `watching` 传给菜单（Vue 对缺失的 Boolean prop 取 false），且禁用判定写法过于宽松；现在显式传值并严格按 `=== true` 判定；同时补齐两项的分流动作（先关菜单再执行：`talk` → 打开输入框，`watchStop` → 走值守唯一结束路径）。
- **主动短句「每小时最多 6 句」退化为「每天最多 6 句」**：小时键漏了小时（只到日），已补成 `YYYYMMDDHH`；上限值改为由主进程统一提供（`proactiveMaxPerHour`），`/pet` 页「试说一句」配额满时禁用并提示「这一小时说够啦」。
- **桌宠主动阶段每秒空转一次设置查询**：开关关闭时也补上 60 秒退避，不再每秒调用一次状态接口。
- **交互活跃上报补齐**：部位点击、气泡入列、输入框打开、菜单打开与菜单项选择、拖动结束、`/pet` 对话发送成功等用户入口统一上报交互（PS-3/PS-4），用于值守与主动节奏判定。

### 🧮 几何与迁移

- 窗口最小宽改为 `max(scale, 228)`（= 折行气泡最大宽 220 + 8）、顶部气泡预留 56 → 100（4 行 ×18 + 上下内边距 16 = 88，加底距 8 = 96 ≤ 100），窗口高度 = `scale + 100`；
- 读取 `pet-settings.json` 时按 `version` 一次性迁移旧几何下的位置（`1 → 2`，x − Δw/2、y − Δh → 宠物屏幕坐标不变，随后夹回 workArea，幂等）；默认锚点改为「宠物中心锚定 + 夹进 workArea」两步；
- `npm run check:pet` ⑩ 新增同源断言：`PET_BUBBLE_MAX_W` 主进程/前端一致、`BUBBLE_RESERVE=100`、`WIN_MIN_W = PET_BUBBLE_MAX_W + 8`（公式不写死第二份）。

### 📄 文档

- `docs/ARCHITECTURE.md` / `docs/ARCHITECTURE_EN.md`：桌宠窗口几何与位置迁移说明同步新值。

### 🔢 版本号同步

- 5.2.0 → 5.2.1：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.2.1.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token），版本头日期保持 **2026-12-20**；残留校验旧版本号只留在 CHANGELOG 历史条目与 lock 依赖。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 桌宠设置文件新增几何版本位（自动从 1 迁移到 2，位置不跳），无需手工处理；
- 需**重新下载安装 5.2.1 安装包**（桌面端运行安装包内置 jar），装好后重启应用。

---

## [5.2.0] - 2026-12-20

> **桌面宠物第二版（REQ-20261219-001）：真帧动画 + 五部位互动 + 接入已配模型说话 + 授权值守**
> 自 v5.1.8 以来的改动全部来自工作区（无中间提交）。

### 🐾 新功能：桌宠第二版（`/pet` v2，REQ-20261219-001）

- **真帧动画（S-9）**：5 套形象改为 **VP9-alpha 透明 webm** 帧动画（每套 13 段：`idle` / `walk` / `drag` + `tap01..tap10`，共 **65 段**、≤13MB）；**眨眼 / 摆臂 / 踢脚都在 `idle` 帧里**，不再用 CSS 变换假动；每 60~120 秒自己走一小段（60px/s、撞边折返不瞬移、走完精确回原位且不改位置记忆）。
- **动着节奏（S-10）**：静止（`idle` 第 1 帧 paused）→ 隔 4~6 秒播一段 `idle` → 回静止；走动算一次动；`/pet` 卡片仍循环。
- **五部位互动**：头 / 脸 / 身体 / 手 / 脚各有不同动作与台词（每部位 2 候选 tap 段）；双击本体或右键「跟我说话…」可在宠物上直接打字说话。
- **接你自己的模型说话**：新增 `POST /api/pet/chat`（走已配 Provider，不新配 key、不带工具，8s 硬上限）——没配 Provider / 超时 / 出错一律**静默回落预设句**；花销计入 token 用量统计（`conversation_id` 为空，不混进任务侧统计）；另有**主动短句**（挂机 5~10 分钟一句，可关、有配额）与说话同步动作。
- **授权值守**：对桌宠说一句「我离开一下，有「会话名」任务在跑，需要授权请帮我确认一下」（或到 `/pet` 页手动开）→ 值守期间范围内会话的待授权自动批准；**先冒泡再提交**（默认 3 秒宽限窗，窗内可点「拒绝这条」）、**每次自动批准都留审计**（`userData/pet-watch-audit.json`，`/pet` 页可看）；只代答 `askType=permission` 且仅限值守范围内、本人会话的待授权（**外部 ACP 审批卡不代答**）；全屏让位 / 隐藏立刻停止代答；5 分钟超时按未批准处理。
- **Electron 新模块**：`pet-api.js`（唯一 HTTP 出口）、`pet-watch.js`（值守引擎）、`pet-talk.js`；`preload.js` 新增 23 个通道（合 44）；`pet-manager.js` / `package.json` 同步。
- **后端**：chat 域新增 `PetController`（`/api/pet/*`）、`PetChatService`、`PetApprovalQueryService`；llm 域新增 `LlmQuickAskService`（快速问答）；`PendingQuestionStore` 增加待授权列表能力；`ToolLoopManager` 登记点；`TokenUsageParser` 新增 quick-ask 用量解析；`SubAgentApproval*` 同步适配。
- **前端**：新增 `PetAvatarMedia` / `PetChatPanel` / `PetWatchPanel` / `PetPendingTable`、`usePetStage` / `usePetBehavior` / `usePetPart` / `usePetTalk` / `usePetWatch` 等；`pet-avatar.css` / `pet-window.css` / `app.css` 同步；`check:pet` 静态检查扩到 14 项。
- **素材**：65 段 webm（≤13 MB）进包；**4 套形象更换来源**（CrossPet → `linyucion/dsh-pet-ai-sisters`，MIT）；**署名与许可改为按套**：大肥鱼 CC BY-NC-SA 4.0（**非商业**），GPT / Claude / 豆包 / Gemini 为 MIT（随包附 LICENSE 全文 + Co-Creator 段）。

### 🛠 修复

- **走动面朝方向不对 / 倒着走**（BUG2-09）：素材自带朝向不一致（大肥鱼朝左）→ 按方向做 `scaleX(-1)` 镜像，回程 / 撞边同样翻面。
- **气泡先出现在胸口、过一会儿跳到头顶**（BUG2-21）：`activeTap` 读到的是 reactive Proxy，`tapOwner` 的 WeakMap 查不到 → bbox 回落 0 → 气泡位置算错；改为剥 `__v_raw` 后查 + 永不返回 0 的 bboxBase。
- **待机 / 点击 / 走动时形象大小不一致**（BUG2-22）：素材本身尺寸不一（最严重 `dafeiyu/walk` 只有 idle 的 63%）→ 修 18 段素材（画布内缩放/平移 + 两段换段），`idle` 未动。

### ✅ 测试

- `mvn test` **799 例 0 失败**（新增 5 个 JUnit 类）；前端 `vue-tsc` 0 错；`npm run check:pet` 14 项全过（exit 0）。
- 测试用例 156 条，实机 12 轮；缺陷 **20/20 全部关闭**（验收 AC1~AC13 13/13 通过）。

### 📄 文档

- `README.md` / `README_EN.md` 桌宠章节扩到第二版；`THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md` 改为按套许可；`docs/domains/chat{,_EN}.md`、`llm{,_EN}.md`、`docs/ARCHITECTURE{,_EN}.md`、`frontend-v3/README.md` 同步；新增随包素材许可全文 `02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt`。

### 🔢 版本号同步

- 5.1.8 → 5.2.0：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.2.0.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token），版本头日期改为 **2026-12-20**；残留校验旧版本号只留在 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 需**重新下载安装 5.2.0 安装包**（桌面端运行的是安装包内置的 jar，原地覆盖旧版不会带入新代码）；装好后重启应用。
- 桌宠素材许可**按套**：大肥鱼 CC BY-NC-SA 4.0（非商业，商业化前须换素材）；其余 4 套 MIT（保留署名与 LICENSE 全文）。
- 本版 `v3-static` 与 Electron 侧均有改动，需重新打包客户端。

---

## [5.1.8] - 2026-12-19

> **桌面宠物（`/pet`）+ 智能体活动快照的委托状态修复 + 背景遮罩清晰度修复**：
> 自 v5.1.6 以来的改动全部来自工作区（无中间提交），仓库没有 v5.1.7 tag，本版直接从 5.1.6 升到 5.1.8。
> ⚠️ **本版本已重发一次**（同一版本号 v5.1.8）：首发后补了「背景不透明度滑块只作用于背景图自身、外层页面遮罩写死导致背景图雾蒙蒙」的修复，以同一版本号重新发布。

### 🐾 新功能：桌面宠物（`/pet`，REQ-20261218-001）

- **桌宠悬浮窗**（Electron 独立窗口）：透明无边框、不占任务栏、不抢焦点（`focusable:false` + 仅 `showInactive()`）；**只有宠物本体可点、其余区域鼠标穿透**（命中判定在主进程，100ms 光标轮询；拖动期恒不穿透）；拖动换位置并记忆，右键菜单（换形象 / 选择形象… / 隐藏 / 关闭 / 打开主界面），尺寸三档（120/160/200）与不透明度 40–100%；**全屏自动让位仅 Windows 生效**（macOS / Linux 按「不自动隐藏」等效降级，可经接口断言）；关闭主窗口即同步销毁宠物窗、随应用退出不残留进程。
- **内置 5 套 Q 版 AI 形象**：大肥鱼 / GPT / Claude / 豆包 / Gemini，全部离线内置（31 张 webp，480/360 档，合计约 1.45MB）；状态 = 待机（st1）+ 拖动（st3）+ **点击动作池 `tap[]`**（大肥鱼 5 个、其余 4 套各 4 个，shuffle-bag 抽取相邻不重复、换形象重置）+ 7 套可区分 CSS 动效。
- **`/pet` 页面**：5 张形象卡、状态条、显示设置、互动说明与署名页脚；三个入口：侧栏「更多 → 系统配置 → 桌宠」、设置聚合页、宠物右键菜单「选择形象…」（Electron 下经导航事件跳路由）。
- **零后端改动、零数据库表**：设置在**本机** `userData/pet-settings.json`（8 项，原子写），无 REST 接口；浏览器访问 `/pet` 降级为只读提示、不报错。
- **前端第二入口**：`pet-window.html` + `src/pet-window.ts`（Vite `rollupOptions.input = { main, pet }`，产物同样落 `v3-static/`，由 `/v3/pet-window.html` 服务；不加载 `tokens.css` / `app.css`，只引 `pet-avatar.css` + `pet-window.css`）。
- **打包**：`electron/package.json` 的 `build.files` 新增 `pet-manager.js`、`pet-fullscreen-probe.ps1`（漏一个就是「开发态能跑、打包后崩」）。
- **素材授权**：5 套形象均为 **CC BY-NC-SA 4.0** 的非官方 Q 版二创（**不适用仓库根 MIT**，file-level carve-out）；新增 `THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md`，`/pet` 页脚逐字声明。
- 静态守卫：新增 `npm run check:pet`（12 项：ps1 纯 ASCII、5×3 素材齐全、体积/像素、无外链、宠物窗不引 tokens/app、`build.files` 含新文件、共享常量同源…）。

### 🛠 修复

- **智能体选择器一直显示「被「项目经理」委托 · 34m」，智能体任务早已结束**：委托记录的终态只在 A 侧 poll / await 时才写回（内存注册表），A 用异步派发后不再 poll、或 A 的任务被打断 / 会话结束，记录就永远停在 INVOKED / RUNNING（注册表对活跃记录不做 TTL 清理），全局活动快照 `/api/agent-activity` 一直把它当「被委托执行中」。现改为**生成活动快照时按 B 会话的任务行真相补刷非终态内部委托**（终态顺带落库、1 分钟窗口后消失），外部 ACP 委托不在任务表内、跳过。
- **背景图总是「雾蒙蒙」，不透明度滑块拉满也不清楚**：滑块之前只改背景图自身的透明度，而图上的明暗校正纱层（深色 60% 黑纱 / 浅色 32% 白纱）与页面纸面、卡片、侧栏、顶栏、代码视角面板等遮罩全部是写死的固定百分比，叠起来图就被压糊了。现改为滑块统一驱动整条遮罩链（`--cc-p-*` / `--cc-veil-*` 变量由 AppShell 写入）：**50%（默认）与旧版数值一致、观感不变**，拉到 100% 时各层压到 25% 底衬、背景图清晰可见；越往下遮罩越厚。

### 📄 文档

- `README.md` / `README_EN.md` 新增「桌面宠物」小节（入口、持久化、平台差异、素材授权）；
- `docs/ARCHITECTURE.md` / `docs/ARCHITECTURE_EN.md` 补桌宠前后端与 Electron 实现要点（第二入口、素材单一真源、主进程状态机、全屏探针、生命周期约束、打包白名单）；
- `frontend-v3/README.md` 补桌宠章节；新增 `THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md`。

### 🔢 版本号同步

- 5.1.6 → 5.1.8：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.8.jar`）、`electron/package-lock.json` 头部 2 处、`frontend-v3/package.json`、`frontend-v3/package-lock.json` 头部 2 处、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token），全部版本头日期改为 **2026-12-19**；残留校验旧版本号只留在 CHANGELOG 历史条目。

### 🗄 数据库变更

无数据库结构变更。

### ⚠️ 升级说明

- 桌宠为新增能力，需**重新下载安装 5.1.8 安装包**（旧安装包不含桌宠；桌面端运行的是安装包内置的 jar，原地覆盖旧版不会带入新代码）；装好后请直接重启应用；
- 本版无表结构变更。

---

## [5.1.6] - 2026-12-18

> **引导页返工轮 v2（在原引导页上做加法）+ 定时任务权限档位修复**：
> ⚠️ **本版本已重发三次**（同一版本号 v5.1.6）：首发后依次补了「Agent 配置的工作目录未传到工具层」「引导页最后一步（桌面端）不跳转」「定时任务「允许高危」档仍弹授权框」修复，均以同一版本号重新发布。
>
> 上一版把引导页整页重做、原有效果与动画被改没了 —— 本版把前端引导页**回退到 v4.8.x 基准原样**（原 4 步效果与动画一字未改、`frontend-v3/assets/onboarding.css` 零删改），再在其上**做加法**：新增 A1 账号设置 / A1s 管理员登录（条件） / A2 LLM 模型配置 / O3 个性化里的背景图面板；
> 触发口径回到「**重装必进引导页**」（本机安装标记 `installCompleted`）：账号 / 模型两步按真实配置状态跳过，其余步骤每次都在；未完成引导关闭软件后下次仍进（同一次安装内中断续引导）；
> 后端收敛为**两个端点**（`GET /api/onboarding/status` 纯读 6 字段 + `POST /api/onboarding/bootstrap-account`），**删除 `POST /api/onboarding/complete`**；引导完成态改存**本机标记**（Electron 三个新 IPC + 浏览器 localStorage），`sys_config` 旧两键废弃不读不写（零 DDL）；
> 另修掉定时任务「权限档位选『允许高危』保存无效」（列表映射漏字段 → 标签 / 编辑回填永远回到「工作区可写」）。

### ✨ 引导页返工（在原有引导页上做加法）

- **流程**：`O1 欢迎 → O2 功能速览（6 卡动画）→ A1 账号设置 → （A1s 管理员登录·条件）→ A2 LLM 配置 → O3 个性化（+ 背景图）→ O4 完成`。
- **回退 + 加法**：`OnboardingView.vue` / `useOnboardingGuide.ts` 回到原实现基准后只做增量改动；原有欢迎幕布、功能速览拼图舞台、个性化过场 reel、完成页彩带等动画与原 4 步文案一字未改（`onboarding.css` 零删改）。
- **去掉顶部步骤条**（唯一显式变更）：只删 `nav.ob-steps`，保留原「跳过引导」按钮与细进度线。
- **新增 4 个组件**：`components/onboarding/{OnboardingAccountStep,OnboardingLoginStep,OnboardingModelStep,OnboardingBgPanel}.vue`（第一轮多余的 3 个组件已移除；`assets/onboarding-v2.css` 只补新状态样式）。
- **A1 账号设置**（强制；已有可用管理员则跳过）：用户名 / 密码 / 确认密码 / 可选头像（本地选择、随建号请求提交），服务端强制 `role=admin`；建号成功后走现有两步登录（`/api/user/random-code` → `/api/user/login`）自动登录。
- **A1s 管理员登录**（条件步）：会话失效 / 未登录时出现；就地登录后自动重放被打断的操作（ST-9 阻塞卡）。
- **A2 LLM 模型配置**（强制；已配置则跳过）：平台模板按钮组（来自 `GET /api/llm-providers/templates`，共 11 个模板）+ API 地址 / API Key / 模型名 / 默认模型 + 右侧说明面板；`modelReady` 口径含 ollama 免 key。
- **O3 背景图面板**：上传 / 更换 / 移除 / 不透明度 / 模糊 / 预览（复用 `/api/appearance/*`），旁挂在原个性化步骤上，不改变原 3 档主题 + 19 套皮肤 + 字体清单的展现。
- **「跳过引导」不可跳过强制步骤**：点击时未就绪会跳到阻塞点（`!accountReady → A1`；`accountReady && !modelReady → A2`），都就绪才真正结束引导（不禁用按钮、不加常驻提示文字）。
- **模板清单同源**：新增 `frontend-v3/src/utils/provider-templates.ts` 作唯一来源（「模型配置 → 新增 Provider」抽屉与引导页 A2 共用）：后端模板优先、离线兜底清单与后端 11 个逐条对齐（去掉旧别名 `qwen`）；A2 在**进入步骤时**拉取（未登录 401 不再走兜底后锁死）。

### 🔁 触发口径与状态（本版核心）

- **是否进引导页 = 本机安装标记**（`installCompleted`）：**重装必进**（安装器重写标记）；已完成且未重装 → 不进；未完成关闭软件 → 下次仍进，同一次安装内中断则续引导（`onboardingStarted` 二分支：全新 / 重装 / 重置落 O1，续引导落首个未满足强制步）。
- **某步是否跳过**只看真实配置状态：`accountReady` 跳 A1、`modelReady` 跳 A2；`O1/O2/O3/O4` 每次都出现，不整页跳过。
- **Electron 新增三个 IPC**：`onboarding:getState`（读 `installCompleted / started`）、`onboarding:markStarted`（进入引导页即置 started）、`onboarding:reset`（重置引导：重写标记，让「重置全部数据」能回到待引导）；`electron/preload.js` 同步暴露。
- **「重置全部数据」**：后端清 `sys_config` + `TokenStore.invalidateAll()`，前端清本机两个标记并跳 `/welcome`。

### 🛠 后端与接口收缩

- `GET /api/onboarding/status` 改为**纯读**、只返 6 字段（`accountReady` / `accountUnavailableReason` / `modelReady` / `loggedIn` / `adminSession` / `sessionSteps`），不再写 `sys_config`。
- **删除 `POST /api/onboarding/complete`**（连同 `OnboardingCompleteVO`、`OnboardingSteps`）；匿名白名单仍为两条**叶子路径**（`/api/onboarding/status`、`/api/onboarding/bootstrap-account`）。
- 引导完成态改存**本机标记**；`sys_config` 的 `onboarding.status` / `onboarding.completed-at` 旧两键**已废弃**（不读不写；schema 零 DDL）。
- 保留上一版成果：默认 `admin/123456` 凭据全链路清理、个人页改用户名（`PUT /api/user/profile` + `TokenStore.updateUsername`）等。

### 🐛 修复

- **Agent 配置的工作目录未传到工具层**：内部请求里保存的 `_projectRoot` 只认请求自身的 `projectRoot`，Agent 配置里的工作目录（例：把某智能体的工作目录设为桌面上的某个文件夹）被忽略 → 工具层拿不到配置目录，退回进程启动目录，文件被写到应用运行目录下。改为用**最终解析出的工作目录**（Agent 配置 → 请求 projectRoot → 傅底）写入。
- **定时任务权限档位保存无效**：`frontend-v3/src/composables/useSchedulePage.ts` 的列表转换漏掉 `permissionLevel` / `maxIterations` → 行标签永远显示「工作区可写」、编辑抽屉永远回填「工作区可写」，且编辑别的字段保存时会把库里的「允许高危」覆盖回「工作区可写」。已补映射（带默认兜底）。
- 引导页（用户验收反馈）：**BUG-14**「跳过引导」不再能跳过账号 / 模型（点击跳到阻塞点 A1 / A2）；**BUG-15** A2 改用后端全部 11 个模板（原只硬编码 6 个、首访 401 走兜底含旧别名）；**BUG-16** A2 保存 Provider 时补 `modelList`（= `[默认模型]`）并刷新 Provider 列表 —— 修「引导配的模型在聊天页选不到、固定显示 `deepseek-v4-flash`」。
- **引导页最后一步「进入 CodeCraft」不跳转（桌面端）**：引导收尾调用的「写已完成态」是异步的（Electron 要等 IPC 回来才置缓存标记），原代码没等它就紧接着跳转 —— 路由守卫读到的仍是「待引导」，又把 `/chat` 弹回 `/welcome`，表现为点了没反应（且「正在离开」锁已置上，再点也无效）。改为先等完成态写入成功再跳转，失败时复位锁、留在完成页可重试（浏览器端写本地存储是同步的，所以此前没暴露）。
- **定时任务「允许高危」档仍弹授权框（浏览器自动化等高危工具）**：执行前的审批预检只放行「会话级全部同意」与内部委托，_unattended_（无人值守）没被识别 —— 定时任务新建的会话本就没批准过，auto 模式下高危工具（如浏览器自动化）被弹窗拦下、等 5 分钟超时后任务停摆（工具执行层的 full→放行 / read·workspace→拒绝 根本轮不到）。改为带无人值守标记时不弹窗：full 档由执行层放行，read/workspace 档由执行层直接拒绝。

### ✅ 测试

- `mvn test` **754 例 0 失败**（含模块边界守卫 0 违规）；前端 `vue-tsc` 0 错、`vite build` 重建 `v3-static`。
- 引导相关：`OnboardingServiceTest`(6)、`OnboardingBootstrapTest`(7)、`ResetDataOnboardingTest`(2)、`TokenAuthenticationFilterTest`(6)、`UsernameRenameTest`(5)、`TokenStoreTest`、`UserMapperOnboardingSqlTest`；删除 `OnboardingStepsTest`（随 `OnboardingSteps` 下线）。
- 缺陷总账：16/16 全部关闭（返工轮 13 条 + 用户验收反馈 3 条 BUG-14/15/16）。

### 📄 文档

- 中英成对同步：`README` / `BUILD_AND_RUN` / `docs/FAQ` / `docs/ARCHITECTURE`（§4.1.1 引导时序改为本机标记 + 两端点）/ `docs/domains/ops` / `frontend-v3/README`（只加注记）；文档体系结构无变更。

### ⬆️ 升级说明

- **无数据库结构变更**（`schema.sql` 未改）——上一版写入的 `sys_config` 两键（`onboarding.status` / `onboarding.completed-at`）本版**已废弃**（不读不写，可留可清）。
- **行为变化**：引导完成态改存**本机**；升级后**重装软件会再进一次引导页**；已配置好的账号 / 模型两步会自动跳过（其余步骤每次都在）。
- 修复前已落库的旧 Provider（`model_list` 为空）需到「模型配置」编辑保存一次补齐（未做 DB 迁移）。
- 需重新打包客户端（引导页与定时任务修复都在 `v3-static` 与 Electron 侧）。

### 🔢 版本号同步

- 5.1.5 → 5.1.6：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.6.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version`）+ 文档侧 36 文件 42 行（46 个版本 token；版本头日期保持 2026-12-18）。

---

## [5.1.5] - 2026-12-18

> **双向 ACP 接入（方向 A + 方向 B 均已落地）+ 引导页升级为「首次使用初始化向导」（初始管理员账号 / LLM 模型配置 / 背景图 / 开放改用户名）+ 移除默认 admin/123456 凭据**：
> 自 v5.1.3 以来两块能力：① CodeCraft 既能作为 ACP Agent 被外部编辑器 / ACP 兼容客户端以 `java -jar <codecraft.jar> --acp-stdio` 拉起（方向 A），也能作为 ACP Client 委托外部 ACP Agent（方向 B）—— 已用本机真实 Claude Code 适配器（`claude-agent-acp`）跑通「连接 → 委托 → 流式 → 审批 → 终态」端到端闭环；
> ② 引导页从一次性展示页升级为首用初始化向导：初始管理员账号与 LLM 模型配置必填、个性化（含背景图）可跳过、引导未完成时每次启动都回引导页；完成态由后端 `sys_config.onboarding.status` 三态权威落盘；同时取消默认账号密码 `admin/123456`，个人信息页开放改用户名。

### ✨ 新功能（一期：方向 A —— CodeCraft 作 ACP Agent）

- **ACP 管理页**（`/acp`，仅管理员；菜单位置：「更多 → 能力」里「MCP 配置」之后）：对外提供总开关、工具白名单三态（只读集 / 指定工具 / 全部开放，后两者需二次确认）、允许目录、权限档位（**手动 / 只读两档**）、启动命令复制、最近会话记录表（6 列，含空态与清空确认）。
- **桥进程**（`java -jar <codecraft.jar> --acp-stdio [--port=8084]`）：轻量 stdio JSON-RPC 2.0 桥，**不启容器**（不建 Tomcat、不碰 H2 文件锁）；业务经本机回环 HTTP/SSE 调桌面端后端（`/api/acp/bridge/**`，回环来源 + 一次性握手令牌）。`--acp-stdio` 分支位于 `AgentDeepseekApplication.main` 最前面；桌面端未运行 / 开关为关时打印可读原因并以退出码 1 结束。
- **协议层单点**：`ops/acp/protocol`（`AcpCodec` / `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion` / `AcpRedactor`）—— 方法名 / 错误码 / 协议版本不散落，业务代码不写字面量；`NoSpringImportTest` 守住「桥进程侧不得引容器框架」。
- **权限复用既有 `PendingQuestion` 机制**：`PendingQuestionService` 成为 `/api/deepseek/answer` 与 `POST /api/acp/bridge/permission/{uuid}/answer` 的**同一实现**（原 controller 逻辑下沉，`{success,error}` 契约不变）；ACP 的权限请求**只提供「允许一次 / 拒绝」**（`allow_once` / `reject_once`），桥端点白名单拒绝 `approve_all`；权限档位只有 `manual`（默认）/ `readonly`（无 auto）。
- **会话记录表 `acp_session_record`**：只留计数与终态原因（不落提示词与工具输出原文）；启动时把遗留 `RUNNING` 置 `FAILED`（「应用已重启，会话未正常结束」）并按 200 条 / 30 天裁剪（`AcpStartupMaintenance`）。
- **数据导出 / 导入 / 重置**：新增第 8 类 `acp`（一期只含 `acp_session_record`）；`reset-data` 清理范围含该表，并随 `sys_config` 清空把方向 A 开关自动回关。
- **开关（唯一闸门）**：`sys_config.acp.server.enabled`（默认 `false`），在「ACP 管理」页的「对外提供」开关里改、即时生效 —— 关闭时握手不发令牌、除握手外的桥端点一律 403（不需要任何配置文件开关）。

### 🗂️ 数据与配置

- 新增表 `acp_session_record`（+ `uk_acp_session_key` / `idx_acp_session_started` 两个索引）；新增菜单 id=20「ACP 管理」（`menu_type=AI`，仅管理员，含老库迁移兜底与 admin 授权）。
- 新增表 `acp_agent_config`（+ `uk_acp_agent_name` / `idx_acp_agent_enabled` 两个索引；`env` 列密钥永不回显）。
- `agent_invoke_log` 新增 `target_kind`（默认 `'AGENT'`）与 `target_acp_config_id` 两列，老数据回填 `'AGENT'`（H2 + MySQL/MariaDB 兜底句成对）。
- 新增配置 `codecraft.acp.*`（7 键，基础设施常量）：`max-active-sessions`（3）/ `permission-timeout-sec`（120）/ `heartbeat-timeout-sec`（30）/ `max-connections`（8）/ `client-io-threads`（8）/ `client-write-queue`（256）/ `reverse-request-timeout-sec`（120）。对外提供开关不在这里，走 `sys_config`（页面可改）。
- 新增 `sys_config` 运行时键：`acp.server.enabled` / `acp.server.tool-whitelist-mode` / `acp.server.tool-whitelist` / `acp.server.allowed-dirs` / `acp.server.permission-mode` / `acp.server.agent-config-id` / `acp.session.retention-max` / `acp.session.retention-days`。
- 引导侧零 DDL：完成态落 `sys_config` 运行时键 `onboarding.status`（**键不存在 = 未写入** / `notCompleted` / `completed`）与 `onboarding.completed-at`；schema 中**禁止**预置这两个键的初始行（否则会把老库用户拉回引导页）。

### ✅ 测试

- 新增 `@Test`：`AcpCodecTest`(10)、`AcpServerSessionRegistryTest`(6)、`NoSpringImportTest`(2)、`AcpBridgeControllerTest`(10)、`AcpServerConfigServiceTest`(7)、`AcpMapperSqlTest`(3)、`AcpStartupMaintenanceTest`(2)；不新增 `main()` 自检。
- 二期新增：`AcpConnectionStateTest`(6)、`AcpPermissionGateTest`(7)、`AcpProcessLifecycleTest`(4，真起 `node mock-agent` 子进程)、`SubAgentProgressServiceTest`(4)、`AcpAgentConfigServiceTest`(7)、`AcpAgentControllerTest`(14)、`AcpAgentConfigMapperSqlTest`(4)；`AcpRealAgentPromptIT`（真实适配器，默认跳过，带 `-Dacp.real.agent=<路径>` 才跑）。
- 同步既有测试：`OpsMapperXmlTest`（XML 枚举 +1）、`SchemaMenuMigrationTest`（id=20 / AI 组 6 / 菜单总数 17）、`DataTransferLogicTest`（导出类别 7→8）、`AgentConfigServiceImplTest`、`AgentInvokeServiceImplTest`（新增「内置 ACP 智能体不得成为委托目标」断言）。
- 全量 `mvn -DskipFrontend=true test` 0 失败（主套件 642 + `SelfCheckSuiteTest` 71）；`--acp-stdio` 用 `scripts/acp-mock-client.cjs`（+ mock 后端）走通 `initialize → session/new → session/prompt`；模块边界守卫 0 处未豁免违规。

### ⬆️ 升级说明

- 升级后 ACP **默认关闭**：如需使用，登录后在「ACP 管理」页打开「对外提供」开关即可（即时生效，无需改配置文件、无需重启）。
- 无破坏性变更：`/api/deepseek/answer` 契约与行为未变；`conversation` 列表 SQL 只多了一条排除条件（`agent_type <> 'acp_session'`）；`agent_config` 列表多一条「内置 ACP 智能体」的按 id 排除（仅当 ACP 曾开启过才存在该行）。

### 🤝 二期（方向 B：CodeCraft 作为 ACP Client 调外部 ACP Agent）

- **外部 ACP Agent 配置**（ACP 管理页区块 B / 管理员）：新增 `acp_agent_config` 表（启动命令 / 参数 / 环境变量（密钥永不回显）/ 工作目录 / 权限档位 MANUAL·AUTO / 连接与单任务超时 / 启停 / 自动连接）；接口 B-1~B-9：列表、详情、新建、更新、删除、启停、连接/断开/重连、**测试连接**（真实连接尝试，不改状态、不写记录）、可委托列表。
- **连接六态**（DISABLED / IDLE / CONNECTING / CONNECTED / FAILED / DISCONNECTING，状态机唯一判定，非法流转直接拒绝）+ **6 类失败原因**（未找到启动命令 / 工作目录不可用 / 连接超时 / 子进程启动后立即退出 / 响应格式异常 / 其它）。
- **进程与线程**：子进程 `ProcessBuilder(List)` 永不经 shell；`acp-client-io`（定长）/ `acp-client-writer`（1 + 有界队列）/ `acp-client-timer` 专用池（**惰性创建**，没配置外部 agent 就不建线程）；读线程绝不阻塞等审批（防死锁）；子进程退出、超时、非法输出都会收敛到终态且**不残留进程**（PID 落库 + 启动扫描 + 关闭回收三段兜底）。
- **反向请求**：`fs/read_text_file`（工作目录内且非受保护目录 → 两档位都自动通过并留痕；目录外 / 受保护目录 → 人工确认）、`fs/write_text_file`（**一律人工确认**，2MB 上限）、`terminal/*`（**每次人工确认**，弹窗展示完整命令行 + 工作目录）。「本次任务内始终允许」**只对 permission 类开放**、按 callId 生效、任务终态清除；写文件与 terminal 没有该选项。
- **委托入口复用**：`agent_invoke` 未命中内部智能体 → 试外部 ACP 目标（同一个入口）；`agent_invoke_log` 加 `target_kind`（AGENT / ACP_AGENT）与 `target_acp_config_id` 两列；外部委托**不享受「委托即授权」豁免**。
- **进度通道**：新增 `SubAgentProgressService` 成为 SSE `delegate_progress` 的**唯一发射点**（既有内部委托心跳下沉到它）；外部任务带可选 `phase` / `textDelta` 增量，事件名与旧字段语义不变（**未**引入 `SubAgentStreamHub` 通道）。
- **数据**：导出/导入的 `acp` 类别补齐为 `acp_agent_config` + `acp_session_record`（父表在前；导入后不自动连接）。

### ⬆️ 二期升级说明

- 升级后旧数据行 `agent_invoke_log.target_kind` 自动回填 `'AGENT'`；外部 ACP Agent 默认停用，需要在「ACP 管理 → 外部 ACP Agent」里配置并连接。
- 破坏性变更：无（既有 `/api/deepseek/answer`、内部委托链路与 `delegate_progress` 旧字段均不变）。

### 🔧 ACP 真机联调与缺陷修复（三、四期）

- **真实 Claude Code 联调**（`@agentclientprotocol/claude-agent-acp`）：`enable → CONNECTING → CONNECTED`（约 1.8 秒）、已连接时 `test` 被拒（「请先断开再测试」）、未连接 `test` 成功、`disconnect → IDLE`、`reconnect → CONNECTED`、`delegatable` 随启停变化；`prompt` 级测试拿到 `sessionId`、`agent_message_chunk` 累计文本增量 `PONG`、进度事件 4 条、终态 `COMPLETED`。
- **端到端闭环**：主模型 `agent_invoke` 委托外部 Agent → SSE `delegate_progress` 5 条（`INVOKED → RUNNING → RUNNING(textDelta "P") → COMPLETED(textDelta "ONG") → COMPLETED`，累计 `PONG`）→ `agent_invoke poll` 拿到结果回传 → 落库 `targetKind=ACP_AGENT`、`status=COMPLETED`；外部委托不进 `sub_agent_log`；`cancel` 真发 `session/cancel`。
- **ACP 官方 schema 校对（Q-1）**：以本机官方 ACP SDK 的 `schema.json` 为权威核对方法名 / 协议版本 / `stopReason` 等字面量；发现 2 个自定义错误码与官方语义撞车 → 收敛到专用码段 `-32050..-32055`（ENTRY_DISABLED / SESSION_BUSY / SESSION_LIMIT / SESSION_NOT_FOUND / PERMISSION_DENIED / TOOL_NOT_EXPOSED），官方码 `-32800 / -32000 / -32002 / -32022` 已登记。
- **本轮修复的缺陷（累计 10/10 关闭）**：
  - 停用后连接态不收敛为 `DISABLED`、停用态 `connect` 仍返回 200（BUG-05）；
  - 停用后再启用，`enable` 响应快照里 `state` 短暂报 `DISABLED`（BUG-06）；
  - `delegate_progress` 的 `textDelta` 被 1 秒节流直接丢弃（累计文本只剩 `P`）（BUG-07）；
  - （严重）外部委托的 `callId` 在 `agent_invoke poll/cancel` 定位不到（未登 registry 且 `acp-` 前缀无 DB 兜底）→ 主 Agent 拿不到结果、不能取消（BUG-08）；
  - `GET /api/agent-invokes` 的 `targetKind` 恒为 `null`（`toVO` 漏赋值）（BUG-09）；
  - 2 个自定义错误码与官方语义冲突（BUG-10，随 Q-1 校对修复）。

### ✨ 新手引导升级（首次使用初始化向导）

- **引导页升级为 6 步初始化向导**：S1 欢迎 → S2 功能速览 → S3 创建管理员账号 → S4a 登录（条件步）→ S4 LLM 模型配置 → S5 个性化 → S6 完成；账号与模型为必填，个性化可跳过；去掉步骤条与「跳过引导」（只保留不可点的细进度线）。
- **新增初始管理员账号**（服务端强制 `role=admin`）：用户名 / 密码 / 确认密码 / 可选头像（本地选择、随建号请求提交）；已有可用管理员（`role=admin && status=1 && password 非空`）则自动跳过 S3。
- **取消默认账号密码 `admin/123456`**：删除 `createDefaultAdminIfNotExists` 及 4 处引用；登录页删掉「初始账号 admin / 123456」提示块；6 组中英文档同步。
- **新增 LLM 模型配置步骤**：平台模板 / API 地址 / API Key / 模型名 / 默认模型；「已配置模型」口径 = ≥1 条启用 Provider 且凭证齐备（含 ollama 免 key 分支）。
- **个性化步骤新增背景图面板**：上传 / 更换 / 移除 / 不透明度 / 模糊 / 预览（复用 `/api/appearance/*`），并恢复 3 档主题 + 19 套皮肤 + 完整字体清单。
- **引导状态由后端权威驱动**：新增 `GET /api/onboarding/status`（匿名，聚合 `accountReady / modelReady / onboardingStatus / loggedIn / adminSession / steps / firstStep`）、`POST /api/onboarding/bootstrap-account`（匿名 multipart）、`POST /api/onboarding/complete`（需管理员会话）；完成态落 `sys_config`（`onboarding.status` 三态：键不存在 = 未写入 / `notCompleted` / `completed`，老库一次性推断）；`localStorage` 仅作启动缓存。
- **引导未完成时每次启动都回引导页**：`needOnboarding = onboardingStatus != completed || !accountReady`；中断重入从首个缺失步骤续走（欢迎 / 功能页不重复）。
- **个人信息页开放修改用户名**：`PUT /api/user/profile` 支持 `username`（3~32 位、`[A-Za-z0-9_-]`、首字符字母数字、不区分大小写唯一）；重复 → 40902、非法 → 40001（字段级就地错误）；改名后同步 token 内 `username` 副本与 `rememberedUsername`，无需重新登录；用户数据均按 `user_id` 绑定，改名后会话 / 技能 / 智能体 / 定时任务 / 文件资产全部仍在。
- **前端**：新增 `api/onboarding.ts`、`utils/credentials.ts`、`useOnboardingSession.ts`、`useOnboardingBootstrap.ts`、`useProfileForm.ts`；`utils/onboarding.ts` 重写为后端状态 + `refreshOnboardingStatus` 唯一入口；`http-client` 的匿名路径改**段边界匹配**并新增 `OnboardingBlockedError`（401/40301 接管）；`OnboardingView` 拆 7 个子组件 + `onboarding-v2.css`；`ProfileView` 504 → 363 行。
- **加固项**：`TokenStore` 新增 `invalidateAll()` 并接进重置流程（修「重置后旧 token 仍可调管理员接口」）、新增 `updateUsername`；重置数据后前端清登录态并跳引导页。
- **测试**：新增 `OnboardingStepsTest`、`OnboardingServiceTest`、`OnboardingBootstrapTest`、`UserMapperOnboardingSqlTest`、`TokenStoreTest`、`TokenAuthenticationFilterTest`、`ResetDataOnboardingTest`、`UsernameRenameTest` 共 58 例；`mvn test` 全量 **772 例 0 失败**；前端 `vue-tsc` 0 错误。

### ⬆️ 本版升级说明（汇总）

- **数据库变更**：新增 `acp_session_record`、`acp_agent_config` 两张表（+ 4 个索引）；`agent_invoke_log` 新增 `target_kind` / `target_acp_config_id` 两列并回填 `'AGENT'`；新增菜单 id=20「ACP 管理」并授权给 admin；引导侧零 DDL（仅 `sys_config` 运行时键）。
- **ACP 默认关闭**：开关只有一处 —— 「ACP 管理」页的「对外提供」（`sys_config.acp.server.enabled`，默认 `false`），打开后即时生效、无需改配置文件；外部 ACP Agent 默认停用。
- **默认凭据移除**：新库首启无默认管理员，需在引导页创建；老库存量数据不动，只是不再宣传默认密码。
- **升级后首次启动**：老库已有可用管理员 → 自动跳过建号步；未配置模型 → 进引导补模型；未完成引导 → 每次启动都回引导页（完成后回 `/chat`）。
- **无破坏性变更**：既有 `/api/deepseek/answer`、内部委托链路与 `delegate_progress` 旧字段语义均不变。

### 🔢 版本号同步

- 5.1.3 → 5.1.5（仓库无 v5.1.4 tag，本次直接升到 5.1.5）：代码侧 7 文件 10 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.5.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`、`AcpClientHandshake` 的 `clientInfo.version` —— 新增代码里的一处硬编码，随发版同步）+ 文档侧 36 文件 42 行（46 个版本 token：README 双语徽章、BUILD_AND_RUN 双语、`docs/ARCHITECTURE` / `docs/FAQ` / `docs/RELEASE_CHECKLIST` 版本头、`docs/domains` 26 份版本头，ops 域文档另含 1 处 `SERVER_VERSION` 示例），全部版本头日期改为 2026-12-18。

---

## [5.1.3] - 2026-12-17

> **多智能体并行流式输出修复：把「阻塞等待」与「流式链路」彻底拆池 —— A 委托 B 进入等待期间，B 自己的会话页恢复实时流式输出**：
> 现象是「A 委托 B 进入阻塞等待（`agent_invoke` 的 `wait` / `invoke(await=true)`）时，B 自己会话页的流式输出停住，A 的等待一结束 B 一次性涌出来」；两个互不委托的智能体各自跑任务时一切正常。
> 根因是长阻塞调用与流式链路共用线程：工具执行、等待类工具、子 Agent 自动收集、审批后同步执行的工具都落在「流式链路会用到的那几条线程」上（其中两处阻塞直接跑在 Netty event loop 上），任意一处长时间阻塞就会把同线程上其它会话的流式派发一起卡住。
> 本次新增工具专用线程池把长阻塞统一隔离出去、委托等待改为「终态唤醒 + 兜底轮询」，并拔掉「任务事件计数在事件发射线程上同步写库」这颗雷；子 Agent（fork）的两处自动收集与工具收尾段属同类问题，一并纳入工具池。

### 🧵 并发 / 流式（本次主修复）

- **新增工具执行专用线程池**（`chat/support/ToolExecutionScheduler`，线程前缀 `agent-tool-`，容量取 8 与 2×核数的较大者、排队上限 2000）：自动模式与审批通过后的工具执行都改投这里；等待类工具（委托 wait/await、子 Agent collect/batch_collect、命令 wait 等）无论阻塞多久都只影响这个池，不再占用流式链路的线程。
- **委托等待改事件驱动**（`util/TaskDoneSignals`）：任务进终态（完成 / 失败 / 取消）立刻唤醒等待方，数据库轮询降级为兜底（最多多等一个兜底周期）；`agent_invoke` 的 `invoke(await=true)` 与 `action=wait` 两处等待都已改。
- **子 Agent 自动收集挪出网络线程**：主任务收尾回调与工具循环结尾的 `concatWith` defer 原本跑在「完成上游流的线程」（流式阶段即 Netty event loop）上，里面直接阻塞等 `collectPendingAgents`（最长 300 秒）；现改为投递到工具专用池执行。
- **审批后的工具执行不再占用请求线程**：原本在 `/api/deepseek/answer` 的 Tomcat 线程上同步执行（连该接口的响应都要等工具跑完才返回），现切到工具专用池。
- **事件计数写库异步化**：`agent_task.event_count` 的 UPDATE 原先在事件发射线程上同步执行（每 50 个事件一次），数据库稍慢就会卡住该 event loop 上的所有连接；改为单线程异步落库（纯观测数据，丢一次不影响任何判断）。

### ✅ 测试

- 新增 `TaskDoneSignalsTest`（5 个用例：立刻唤醒 / 超时不悬挂 / 重复登记唤醒旧等待者 / 注销后不再通知 / 批量任一完成即唤醒）。
- 回归全过：`AgentInvokeServiceImplTest`、`AgentEventBusConcurrencyTest`、`DeepSeekServiceImplBehaviorTest`、`AgentForkManagerCancelTest`、`AgentToolCancelTest`、`ModuleBoundaryTest`（0 处未豁免违规）。

### 🔢 版本号同步

- 5.1.2 → 5.1.3：代码侧 6 文件 9 处（`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.3.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`）+ 文档侧 36 文件 46 处（README 徽章、BUILD_AND_RUN、`docs/ARCHITECTURE`、`docs/FAQ`、`docs/RELEASE_CHECKLIST`、`docs/domains` 26 份，ops 域文档另含 1 处 `SERVER_VERSION` 示例）。全部用脚本按预期命中数断言替换，已排除依赖版本 / UA 字符串等巧合命中。

### ⬆️ 升级说明

- 无数据库变更、无新增配置项；重启后端即生效。
- 行为变化：等待类工具的阻塞只占工具专用池线程（池满排队，不再抢占流式链路）；委托等待在任务结束时立即返回（不再多等一个轮询周期）。

---

## [5.1.2] - 2026-12-17

> **桌面自动化 P0–P2 对齐 deepseek-harness + 子 Agent 超时不再中断（改由主 Agent 自行取消）+ 流式空闲超时兜底 + 多智能体并行 SSE 队头阻塞修复**：
> 桌面工具补齐窗口级抽象：逐窗口抓图（PrintWindow，不再把压在它上面的窗口截进来）、UIA 常驻 worker（省掉每次约 1.3 秒冷启动）、语义动作改「快照直引」、后台投递 PostMessage + 前后帧差分回执、用户空闲门禁与安全开关（系统输入总开关 / 密码管理器黑名单）、按住键账本、批内条件与等待（when / onError / wait_for）、增量读树（showDiff）、应用目录与启动（apps / launch）；
> 子 Agent 收集等待超时不再结束任务（返回「⏳ 仍在运行」，任务继续在后台跑），是否结束改由主 Agent 用新增的 `agent action=cancel` 自行决定；
> `agent_config_manager` 补齐 `create` / `delete`（delete 两段式确认 + 七道闸门）；
> 流式响应加 300 秒空闲超时，Provider 中途挂起不再让任务永远停在「生成中」；
> 并修掉两处前缀缓存断裂（图像块缓存被就地改写、桌面截图注入的块键顺序与重建侧不一致）与多智能体并行时全部会话 SSE 一起顿住的队头阻塞；浅色主题再做一轮压暗（用户反馈「还是太亮」）。

### 🖥 桌面自动化（P0–P2，对齐 deepseek-harness CUA）

- **逐窗口抓图**：`desktop(action=capture, window=N)` 改为逐窗口抓取（`PrintWindow(PW_RENDERFULLCONTENT)`，不包含遮挡窗口与光标）；16×16 采样黑图检测 + 尺寸比对判失败后回退屏幕矩形抓取，并在返回文本里显式告知「可能含遮挡物」。新增开关 `desktop.capture.window-capture`（默认开）。
- **坐标基准更稳**：窗口级坐标基准除「句柄 + 窗口矩形」外新增 DPI 比对（`win-list.ps1` 取 `GetDpiForWindow`），显示缩放变化也能识别；8px 容差防阴影/抖动误判，窗口枚举失败时降级为不校验；归一化坐标 1000 一律 clamp 到区域内（原先会落到边界外一像素）。
- **UIA 常驻 worker**：`uia-worker.ps1` + `UiaScriptRunner`（Spring 单例，检测器与操作器共用）常驻 PowerShell 进程，首次约 1.7 秒、之后约 0.85 秒（原每次现起约 2.1~2.2 秒）；stderr 有独立守护线程读空，避免写满管道把 worker 卡在写错误流上（表现为整轮桌面操作偶发全超时）。
- **语义动作走「快照直引」**：`uia-dump` 在 worker 内保留本次披露的元素引用并回传 `snapshotId`，`uia-act` 带 `snapshotId + 1-based 编号` 直接触发（`matchedBy=snapshot`），不再全量扫描打分（同名/同型控件不再点错，也省掉每次约 0.3 秒的 FindAll）；快照失效（worker 重启 / 被新快照顶掉 / 控件消失）明确报 `stale_snapshot` 让模型重读；OCR 兜底出来的元素一律不带 snapshotId。
- **后台投递（PostMessage）**：`targetWindow` 动作优先走后台投递（不挪鼠标、不抢前台）；投递成功 ≠ 生效，失败一律回退系统级键鼠，投递成功也用前后帧差分给出回执；落点被遮挡（`point_not_in_window` / `no_target_control`）**不再回退**系统级，直接拒执行并提示先 focus / 移开遮挡物再重截。
- **用户空闲门禁与安全开关**：系统级键鼠派发前读 `GetLastInputInfo`（`win-idle.ps1`，在常驻 worker 内跑），`quiet 500ms / maxWait 1000ms`，等不到就不派发（读不到读数一律放行）；新增 `desktop.control.allow-system-input`（关掉后彻底禁用系统级 Robot 输入，只留后台投递与免坐标语义动作）与 `desktop.control.blocked-apps`（默认拦下 1password / keepass / bitwarden 等密码管理器）。
- **批内条件执行（轻量版 PTC）**：每个动作支持 `when={name, elementType, aid}` 前置守卫（命中才执行）与 `onError=continue`（失败也继续，默认 stop）；新增 `desktop(action=wait_for)`——`until=element` 等控件出现并刷新元素快照、`until=change` 按抽样网格比像素变化，默认 3 秒超时 / 250ms 轮询，可放进 `actions` 批量里「点按钮 → 等「确定」出现 → 点确定」一个批次跑完。
- **按住不放的键进账本**：`key_down` / `key_up` / `release_held` + `DesktopHeldInputRegistry`（大小写归一化去重）；取消或失败（非 `onError=continue`）时自动释放，成功回执里若还有没放的键会明确提醒（防 Ctrl/Shift 粘住导致之后所有点击都变成 Ctrl+点击）。
- **少花往返的三处新能力**：`capture(elements=false)` 单次跳过 UIA；新增 `desktop(action=read_tree)`（只跑 UIA 枚举、不截图不上传、不消耗图片上下文，沿用最近一次截图的坐标基准但不建基准）；`capture` / `read_tree` 支持 `showDiff=true` 输出【元素变化】（+ 新增 / ~ 变化 / - 消失；有 AutomationId 按 aid 对齐、否则按 type+name、同名按出现顺序配对）。
- **应用目录与启动**：新增 `desktop(action=apps)`（开始菜单 `shell:AppsFolder` 枚举，可 `query` 过滤）与 `desktop(action=launch)`（先查目录唯一命中取其 target，否则把参数当 target；盘符路径直接起、其余走 `shell:AppsFolder\<target>`）。
- **键码分两套**：PostMessage 要 Win32 虚拟键码、`java.awt.Robot` 要 `KeyEvent` 常量（回车 13 vs 10、Delete 46 vs 127），不能互用；脚本只收数值键码。
- **窗口变化提醒**：`desktop_window` 清单对比上次给出「标题 / 位置 / 尺寸 / 前台」变化（新窗口不算变化，避免刷屏）。

### 🤖 子 Agent / 委托：超时不再中断，是否结束由主 Agent 决定

- **collect / batch_collect 等待超时不再结束子 Agent**：超时只返回 `SubAgentResult.stillRunning`（status=`running`，附「继续等 / inspect 看进度 / cancel」指引），**不再** `future.cancel` + 断流 + interrupt + 清注册表；任务继续在后台跑、已产出进度保留。
- **新增 `agent action=cancel`**：主 Agent 可自己判断卡住（两次 inspect 进度完全无变化 / collect 连续超时）后主动取消，再用**新的 agent_id** 重新 fork；取消走与主任务取消同一套中断链路（`future.cancel(true)` + 断流 + 中断线程 + 清理注册表），带会话归属校验。
- **inspect 给「实时进度头」**：运行中的子 Agent 在详情前先给出「第几轮 / 快照消息数 / 最近活动 N 秒前」，超过 2 分钟无新活动附卡住提醒。
- **`agent_invoke` 的 poll 加无进展判定**：把「事件数 + 最近动作」当进度签名，连续 2 次无变化直接提示可 `cancel` 后重新委托（`create_session` 重做 / `continue_session` 续跑）。
- **自动收集与汇总口径同步**：主任务结尾的自动收集把「仍在运行」单独统计并提示「⏳ 还有 N 个子 Agent 仍在后台运行（未中断、进度保留）」；存在仍在运行的子 Agent 时汇总提示词改为「如实汇总，仍在运行的必须标注 ⏳ 仍在运行并列出 agent_id，禁止编造结果」。
- **清理口径修正**：`cancelByConversation` 的目标集合改为「待收集清单 ∪ 运行中注册表里属于本会话的子 Agent」，避免已报告「仍在运行」的子 Agent 在主任务取消时变成孤儿线程继续烧 token。

### 🧩 `agent_config_manager` 补齐 create / delete

- **新增 `create` / `delete` 两个 action**（由 4 个扩为 6 个）：模型可在对话里自建归属于当前用户的智能体（`name` 必填，`description` / `avatar` / `tools` / `system_prompt` 可选；`tools` 不传或空数组 = 不限定使用全部工具，**不会**写成空清单）；模型 / 温度 / 执行模式 / 工作目录等调度参数仍不可由工具设置（传了忽略并在文案里点名），新建的智能体也不会自动切换当前会话。
- **`delete` 两段式确认 + 七道闸门**：硬拒绝 5 条（配置不存在 / 内置 / 系统级 / 非本人 / 当前会话在用）+ 缺 `agent_config_id` + 未带 `confirm=true`，按此顺序判定，**内置必须早于系统级**（种子内置智能体同时是系统级）；不带 `confirm` 只返回「将删除什么」的预览（含 5 类级联数据与不可恢复提示、默认智能体额外警示），确认后带 `confirm=true` 才真删；`confirm` 只认布尔 `true`；`delete` 的 ID 必须显式传入，**不回退当前会话智能体**。
- **`ToolExecutor` 同步**：可用动作清单补 `create` / `delete`，`buildCorrectExample` 补 create 示例与带 `confirm: true` 的 delete 示例，`inferAgentConfigManagerAction` 新增 `name` 护栏（带 `name` 且无 `agent_config_id` 时不推断为 `update_tools`，避免「想创建却忘传 action」把当前会话的工具清单覆盖掉）；必填参数前置校验表**不新增条目**（`confirm` 永不入表）。
- **`ToolLoopManager` 重复调用签名**：`create` 补 `name` 维度（否则 create 时 `agent_config_id` 为空会塌成 `agent_config_manager:create`，连续建两个不同名智能体被误判打转）、`delete` 补 `confirm` 维度（「预览 → 真删」不再同签名）。

### ⏱ 流式响应空闲超时与错误措辞

- **300 秒空闲超时兜底**：无工具路径与工具循环路径的流式响应都加「相邻两帧最大间隔 300 秒」超时（与 `responseTimeout`、`AbstractLLMClient.DEFAULT_STREAM_TIMEOUT` 对齐）；Provider 中途挂起（连接不断、数据不来）不再让 `agent_task` 永远 running、前端永远显示「生成中」。工具调用参数已收齐时超时按正常完成收尾，否则走任务级错误回调把任务置 failed 并下发 `task_error`。
- **超时措辞单独区分**：流式空闲超时不再说成「无法连接到模型服务」，改为「模型响应超时」（`errorKey` 仍保持 `network_error`，不影响前端已有分类）。

### 🛠 前缀缓存与并发修复

- **图像块缓存被就地改写导致前缀断裂**：`FileVisionService` 块缓存改为返回副本（含内层 `image_url` map），适配器出口 `stripImageDetail` 的就地改写不再污染缓存（否则下一轮重建少 13 个字符 → 整段前缀失效）。
- **桌面截图注入的消息键顺序不一致**：`DeepSeekServiceImpl.appendInjectedUserMessages` 的 text 块由 `HashMap` 改为 `LinkedHashMap`，与 `ContextBuilder.buildHistoryUserContent` 重建时一致（`type → text`），修掉一次丢 20~30 万字符前缀的「改写型断裂」。
- **多智能体并行时 SSE 队头阻塞**：`spring.task.execution` 线程池由 Boot 默认 core=8 扩到 `core=32 / max=64 / queue=512`（此前全应用所有会话的 SSE 流共用 8 个线程，任一慢客户端就占死一个）；`AgentEventBus` 由方法级 `synchronized`（全局一把锁）改为按通道加锁，seq 分配与游标推进仍在锁内，保证同一通道严格单调。

### 🧪 测试

- 新增 `DesktopP0Test` / `DesktopP1Test` / `DesktopP2Test`、`DesktopP1ToolTest` / `DesktopP2ToolTest`、`AgentForkManagerCancelTest`、`AgentEventBusConcurrencyTest`、`ToolLoopManagerToolKeyTest`、`ToolExecutorActionInferTest`、`FileVisionServiceBlockCopyTest`。
- 补齐 `AgentConfigManagerToolTest`（16 条 create + 15 条 delete + 4 条元数据/回归护栏，action 枚举断言由 4 改 6）、`DeepSeekServiceImplBehaviorTest`（流式空闲超时三种分支）、`InvokeMessageQueryTest`（无进展判定）、`LLMErrorFormatterTest`（超时措辞）。

### 🎨 浅色主题第三轮压暗

- **底色再压一档**（用户反馈「还是太亮」）：`frontend-v3/assets/tokens.css` 默认浅色块应用底色 `#E4E7EE → #D6DAE4`、次面 `#DBDFE8 → #CBD0DC`、卡片 `#F3F5F9 → #E4E8F0`、卡片内次级 `#E9ECF3 → #D9DEE9`、用户气泡底 `#E2DCFA → #D5CCF5`。
- **描边 / 阴影 / 遮罩同步压深**：`--border #C9CEDB → #BCC3D2`、`--border-strong #B2B9C9 → #A2AAC0`，遮罩 `.38 → .42`，三级阴影整体加深一档（暗底上不显白边，层次感不靠亮度拉）。
- **字色整体压深一档**：主 / 次 / 辅助 / 占位 `#12121C / #3C3C55 / #5D5D79 / #8888A0 → #0F0F18 / #31314A / #4F4F68 / #75758D`，更暗的底上小字仍达 AA（text-3 约 6.4:1）。
- 只改默认浅色块：深色主题与各皮肤块（自带基底）不动。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.2.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 36 文件 46 处：`README.md` / `README_EN.md` 徽章各 1 行 2 处、`BUILD_AND_RUN.md` / `_EN` 各 4 处、`docs/ARCHITECTURE.md` / `_EN`、`docs/FAQ.md` / `_EN`、`docs/RELEASE_CHECKLIST.md` / `_EN` 版本头共 6 处、`docs/domains/` 26 份版本头 + `ops.md` / `ops_EN.md` 的 `SERVER_VERSION` 示例 2 处；版本头日期同为 `2026-12-17`。
- 已排除误伤点：lockfile 依赖版本、`NetworkToolConfig` / `application.yml` 的 Safari UA 字符串（`605.1.15` 含 `5.1.1` 子串）、历史 CHANGELOG 条目、`WebFetchCoreLogicTest` 里的 UA 常量。

### ⬆️ 升级说明

- 无数据库变更（`schema.sql` 未改）；后端有变更，需重新打包或重启后端。
- 新增 `desktop.*` 配置项都有默认值，不配也能跑：`desktop.capture.window-capture`、`desktop.control.user-activity-check` / `user-activity-quiet-ms` / `user-activity-max-wait-ms`、`allow-system-input`、`blocked-apps`（默认拦密码管理器）。
- `spring.task.execution` 线程池已调大（32/64/512），多智能体并行时 SSE 不再互相排队。
- 前端静态资源有改动（`tokens.css` 浅色主题第三轮压暗），需重新打包或重启桌面端生效；安装包内 jar 名随版本变为 `code-craft-5.1.2.jar`。

---

## [5.1.1] - 2026-12-17

> **修订版：上下文计量对齐 deepseek-harness + 纯压缩模型收口 + 工具展示截断与模型侧统一 + 四处前端体验修复**：
> 自 v5.1.0 以来的全部改动（未发版工作区）：
> 上下文 token 计量改为「会话锚点（真实 usage）+ 同口径 raw 有符号增量」，展示端用同一函数重建并新增可持久化表面快照；
> 无锚点 / 换 Provider / 请求头指纹不一致时退回固定启发式绝对值（不再乘学得比率）；
> 彻底删除滑动窗口裁剪，压缩关闭时就是真的不压不剪；
> 工具结果展示层的「中间省略保头保尾」改为与模型侧一致的「保头去尾 + 剩余字符数提示」；
> 修复附件缩略图裂图、技能胶囊过长被硬切、引导页步骤条被桌面壳遮住、浅色主题偏亮四类体验问题；并同步版本号与文档。

### 📐 上下文计量（对齐 deepseek-harness token-meter）

- **会话锚点 + 有符号增量**：绝对值只信最近一次真实 usage 的 `prompt_tokens`，启发式只算同口径 raw 差值（压缩后增量为负、显示立即回落）；锚点随用量落库（`llm_token_usage.prompt_raw_tokens`），重启后由最新一条用量自动接回；守门、工具循环、异步预压缩、展示统一走 `TokenEstimator.measureContextTokens` / `measureDisplayContextTokens` 单一入口。
- **展示端同口径对齐**：会话上下文统计不再手写累加，改为按与请求侧重建完全相同的规则拼 API 形态消息（跳过 `interrupted_partial`、剥工具结果展示包装、摘要按 `HistorySummaryFormat` 包装、assistant/tool 走 `OutboundMessageNormalizer`）再调 `estimateMessagesRaw`；新增「可持久化表面」raw（`prompt_base_raw`，剔除 `latest_reminder` 合成行与图片/文件块），与锚点成对落库，避免差值把瞬态内容算丢；新增公共包装 `HistorySummaryFormat` 统一压缩域与会话域的摘要格式。
- **兜底分支对齐 harness**：无锚点 / 换 Provider 时不再乘学得比率，返回固定启发式绝对值（raw 本身、增量归零）；新增请求头指纹 `prompt_envelope_digest`（provider | model | tools 定义的 SHA-256），换模型 / 换工具集 / 改配置即作废旧锚点，下一次成功用量重新锚定。

### ✂️ 纯压缩模型收口（彻底移除滑动窗口裁剪）

- 删除 `ContextBuilder` 的 `trimToTokenBudget` / `trimWithinProtectBand` / `trimToolLoopToBudget` / `findNextSummaryCursor` / `findProtectStart` / `TRIM_SUMMARY_MARK` / `PROTECT_RECENT_TOOL_ROUNDS` 等约 400 行裁剪逻辑，以及压缩关闭时的「退回滑动窗口丢弃」分支（压缩关闭 = 真不压不剪）；
- 删除 `DeepSeekConfig.Compaction.dropThreshold`、`application.yml` 的 `deepseek.compaction.drop-threshold`、前端 `CompactionDetail.dropThreshold` 与输入区危险档样式判断；
- 删除已无意义的 `ContextBuilderTrimTest`；压缩/守卫/展示路径保持原分工。

### 🖥 工具结果展示截断与模型侧统一

- **后端结构化事件**：`ToolLoopManager.clipForEvent` 由「保头保尾、中间省略」改为「保头去尾 + 原文共/已显示/剩余字符数提示」，仅完整保留尾部 `[TOOL_RESULT]` 差异块与 `---TASK_JSON---` 任务清单块；
- **前端工具卡片**：`clipToolDetail` 同步改为保头去尾（后端 8000 / 前端 4000 两层一致），不再出现「中间省略」；
- 新增 `ToolLoopManagerClipTest` 护栏。

### 🐛 体验修复

- **发图后气泡缩略图裂图**（阿里百炼等平台可复现）：切会话/新建会话改为只回收「未被任何消息引用」的本地预览地址（`releaseUnusedLocalPreviews`），并在缩略图加载失败时自动改用服务端预览、仍失败退回占位图标（`ChatMessage.vue`）；
- **技能/协作胶囊标签过长被硬切**：`.cc-skill-hit` / `.cc-proc` / `.cc-collabpop__name` 改为可折行并解除固定像素宽，子 Agent 与委托汇总标签一并修复；
- **引导页步骤条被桌面壳顶部 32px 遮住一半**：`onboarding.css` 在桌面壳下整体下移 32px，并把整页高度改为 `100%` 避免底部被截；
- **浅色主题偏亮**：`tokens.css` 第二轮压暗（应用底色 `#E4E7EE`、卡片 `#F3F5F9`、次面 `#E9ECF3`、描边与字色整体压深，保证小字对比度达标）。

### 📚 文档

- 更新 `docs/domains/chat.md` / `chat_EN.md`、`conversation.md` / `_EN`、`tool.md` / `_EN`：记录锚点+增量口径、可持久化表面快照与请求头指纹、兜底分支、展示侧截断语义；
- 全部版本头日期同步为 `2026-12-17`（文档体系无增删文件）。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.1.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 36 文件 42 行（46 个版本 token）：`README.md`/`README_EN.md` 徽章各 1 行 2 token、`BUILD_AND_RUN.md`/`BUILD_AND_RUN_EN.md` 各 3 行 4 token、`docs/ARCHITECTURE.md`/`_EN`、`docs/FAQ.md`/`_EN`、`docs/RELEASE_CHECKLIST.md`/`_EN` 版本头 6 行、`docs/domains/` 26 份版本头、`docs/domains/ops.md`/`ops_EN.md` 的 `SERVER_VERSION` 示例 2 行；全部带 `更新 / Updated` 的版本头日期改为 `2026-12-17`。
- 已排除误伤点：lockfile 依赖版本（如 `ora`、`commander` 等 `^5.1.0`）、历史 CHANGELOG 条目、`BailianClient` 历史注释。

### 🗄 数据库变更

- `llm_token_usage` 新增 3 列：`prompt_raw_tokens`（请求侧 raw，锚点配对）、`prompt_base_raw`（可持久化表面 raw，展示端同口径）、`prompt_envelope_digest`（请求头指纹）；`schema.sql` 建表与老库 `ALTER` 迁移均已补齐（H2 `IF NOT EXISTS` + MySQL 兼容写法），历史数据为 NULL 时平滑退回旧行为（不校验指纹、用完整 raw 当展示基准）。

### ⬆️ 升级说明

- 无需手工改库：启动时自动补列；老会话发一次真实请求后重新锚定。
- 关闭压缩（`deepseek.compaction.enabled=false`）后不再有任何滑动窗口丢弃行为。
- 工具卡片展示改为保头去尾（仅保留 `[TOOL_RESULT]` / `---TASK_JSON---` 尾部块）；完整结果仍以模型侧统一截断的头部 + 续读工具为准。
- 前端静态资源有改动，需重新打包或重启桌面端生效。

---

## [5.1.0] - 2026-12-16

> **次版本：上下文全量注入 + 统一工具截断与续读 + 桌面窗口级操作 + 新手引导与外观增强 + 文档体系重构**：
> 自 v5.0.0 以来共 1 个功能提交（`7a92caf`，150 文件、+10995/-2868），外加本次文档体系重构与版本号同步。
> 后端把「上下文模式」整套拆掉——历史思考链与工具结果一律原样回传；token 估算收敛为「raw(CL100K，含 tools) × provider 校准比率」；
> 工具结果截断收敛成「一层闸门 + 去尾保留头部 + 原文存档 + `read_tool_result` 分页续读」；
> 新增 `agent_config_manager` 工具让模型自管理智能体；桌面操作升级为窗口级抽象（窗口枚举 / 聚焦 / 窗口级截图 / 后台投递）；
> 前端新增新手引导页、7 款中文手写字体与皮肤、背景视频支持；文档体系同步重构：`docs/` 删 20 份旧文档、新增 13 个域的双语细节文档（26 份），依赖矩阵从文档迁入代码。
> 后端用例 416 → 503 条全过，模块边界守卫保持严格零违规。

### 🧠 上下文全量注入与 Token 估算

- **上下文模式整体移除**：`full` / `balanced` / `compact` 三档废弃，历史 reasoning 与工具结果一律原样回传；请求参数（`ChatRequest`）、`sys_config`、接口参数、前端开关一并清理，`ContextMode` / `ContextModeTracker` 删除，`ContextBuilder` 瘦身约 190 行。
- **回传口径**：`ReasoningPassback` / `OutboundMessageNormalizer` 随新模式简化——不再按档位裁剪历史思考链。
- **token 估算统一为「raw(CL100K，含 tools) × provider 校准比率」**：`TokenEstimator` 增加按 provider 从真实 usage 学习的字符系数；移除 0.425 字符口径兜底（`TokenEstimatorCharFactorTest` 覆盖）。
- **usage 落库更准**：流式响应不再 `takeWhile` 提前取消上游，确保 usage 帧完整落库；上下文显示优先展示最近一次真实 `prompt_tokens`。
- **前缀缓存护栏**：`ContextFingerprint` 的「合法变更」标记改为一次性消费，避免同一变更被反复认作合法而持续破坏缓存。

### 🧰 工具结果统一截断与续读

- **一层闸门**：`ToolResultBudget` 重构为统一出口——去尾保留头部 + 剩余字符数提示 + 原文存档引用；各工具内部的整条体积截断全部移除（`FileReadEngine` / `FileOutputFormatter`、`WordDocService` / `ExcelDocService`、`WebFetchTool`、`HttpRequestTool`、`CommandTool`、`GitQueryTool` 等，约 12 个工具）。
- **原文存档**：新增 `tool_result_raw` 表与 `ToolResultRaw` 实体 / `ToolResultRawMapper` / `ToolResultRawService`；被截断的工具结果原文整份落库，查询键 `(conversation_id, tool_call_id)`，截断提示里的 `result_id` 就是 `tool_call_id`；会话删除时级联清理（`ConversationServiceImpl` 同步）。
- **续读工具 `read_tool_result`**：按 `result_id` 分页读取原文（`ReadToolResultTool` 149 行 + `ReadToolResultToolTest` 224 行）。
- **默认工具组补 `read_tool_result`**（`application.yml` 的 `deepseek.tool-groups`），否则截断提示全是死路；新增 `DefaultToolGroupTest` 回归守护。

### 🤖 模型自管理智能体与工具集刷新

- **新增 `agent_config_manager` 工具**（`AgentConfigManagerTool`，449 行）：模型可自查 / 增删改智能体配置；配套 `AgentConfigManagerToolTest` 332 行。
- **工具循环每轮稳定刷新工具集**：`ToolLoopManager` 每轮重新解析可用工具，`ToolSetMerge`（+92 行）保证「旧顺序保留、新工具追加末尾」，不打乱前缀缓存；`AgentToolSetResolver` 抽出解析逻辑并配 `AgentToolSetResolverTest`。

### 🖥 桌面窗口级操作

- **窗口级抽象**：新增 `DesktopWindowTool`（`windows` / `focus_window`）与支撑类 `DesktopWindow` / `DesktopWindowEnumerator` / `DesktopWindowFocuser` / `DesktopWindowRegistry` / `DesktopWindowBaseline`；新增 PowerShell 脚本 `win-list.ps1` / `win-focus.ps1` / `win-post.ps1`。
- **窗口级截图与坐标基准校验**：`CaptureContext` / `DesktopControlTool` / `ScreenCaptureTool` 支持按窗口截图，坐标以窗口基线校验后再落点；`DesktopWindowBaselineTest` 覆盖。
- **后台投递（PostMessage）**：新增 `DesktopBackgroundInput`（168 行），不抢前台焦点也能向窗口投递输入。
- **常驻 UIA 脚本进程**：新增 `UiaScriptRunner` + `uia-worker.ps1`（常驻进程复用，避免每次调用都起 PowerShell），`uia-dump.ps1` 重写 277 行；元素清单支持树形缩进与文本值（`DetectedElement` / `UiaElementDetector` / `DeskElementObservationTest`）。
- **修复**：UIA 常驻进程错误流未消费（写满管道会卡死）——已单独消费 stderr。

### 🎨 新手引导与外观增强

- **新手引导页**（安装后引导一次）：新增 `OnboardingView.vue`（420 行）/ `useOnboardingGuide.ts`（770 行）/ `onboarding.css`（840 行）/ `utils/onboarding.ts`；`installer.nsh` + `electron/main.js` / `preload.js` 配合首次启动只引导一次。
- **界面字体与皮肤**：新增 7 款中文手写字体（柳建毛草 / 龙藏 / 马善政 / 文楷 / 小赖 / 站酷快乐 / 志莽行，`frontend-v3/assets/fonts/`）、`utils/fonts.ts`、`utils/themes.ts`（+292 行）、`tokens.css` 扩展 536 行、`app.css` 调整。
- **背景视频支持**：`AppearanceController` / `BackgroundStore` 支持 mp4 / webm（视频 ≤500MB、图片 ≤10MB），背景图片类型白名单与后端对齐；`AppearanceView` / `useAppearancePage` / `utils/appearance.ts` 同步；配套 `AppearanceControllerTest` 与 `BackgroundStoreTest`。
- **文档附件改走文件资产通道**：`ChatAttachmentTool`、`ConversationController` / `ConversationServiceImpl`、前端 `api/conversation.ts` 与 composer 调整。

### 🐞 修复

- 默认工具组缺 `read_tool_result`（截断提示无法续读）——已补齐并加测试。
- UIA 常驻进程错误流未消费（管道写满卡死）——已消费。
- 背景图片类型白名单前后端不一致——已对齐。
- 指纹「合法变更」标记可被重复消费——改为一次性。
- Anthropic / Bailian 客户端适配「全量回传」口径（`AnthropicClient`、`BailianClient`、`AbstractLLMClient`），不再下发与上下文模式相关的字段。

### 📚 文档体系重构

- **根目录文档重写**：`README.md` / `README_EN.md`、`BUILD_AND_RUN.md` / `BUILD_AND_RUN_EN.md` 按当前代码重写（构建链路、端口、默认账号、目录清单、文档索引）。
- **`docs/` 精简**：删除 20 份过期或与代码不符的文档（`MODULE_BOUNDARIES`、`CONTEXT_SYSTEM`、`TOOL_SYSTEM` 双语、`LLM_PROVIDER_SYSTEM` 双语、`MCP_SYSTEM`、`P2P_SYSTEM` 双语、`SNAPSHOT_SYSTEM` 双语、`DEEPSEEK_SERVICE_IMPL` 双语、`DEV_QUICKREF` 双语、`ARCHITECTURE_REVIEW`、`AGENT_INVOKE_DESIGN`、`LESSON_GROWTH_OPTIMIZATION`、`REVIEW_P3_ROUND3`、`WEB_FETCH_RESEARCH`）。
- **重写三份主文档**：`docs/ARCHITECTURE(_EN)`（全景 + 链路十节）、`docs/FAQ(_EN)`（7 分类 26 条，含默认账号 / Token 7200s / 验证码 60s / 上下文压缩水位 70-85-95% / 工具权限三层 / 快照配额 / P2P 端口与连接串前缀等）、`docs/RELEASE_CHECKLIST(_EN)`（只讲发版：CI 推 tag 与本机构建两条路径、`sync-version` 同步范围、CHANGELOG 格式、三平台 CI、SemVer 表）。
- **新增 13 个域的双语细节文档（26 份）**：`docs/domains/` 下 chat、conversation、agent、llm、cost、tool、workspace、git、asset、datasource、knowledge、ops、p2p，每域中英各一份，统一 8 节模板（定位 / 包结构 / 对外接口 / 核心链路 / 数据表与配置 / 依赖 / 测试 / 改动注意）。
- **依赖矩阵迁入代码**：新增 `src/test/java/.../architecture/ModuleDependencyMatrix.java` 作为唯一定义，`ModuleBoundaryTest` 改读代码矩阵判定 R6 并删除文档解析与一致性测试；`docs/MODULE_BOUNDARIES.md` 随之删除（净减约 100 行测试代码）。
- `README(_EN)` 文档索引、`docs/ARCHITECTURE(_EN)` 文档清单同步；`AGENTS.md` 死链与旧表述定点修订（本地文件，不入库）。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`electron/package.json`（版本 + `code-craft-5.1.0.jar`）、`electron/package-lock.json`（头部 2 处）、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 36 文件 42 处：`README(_EN)` 徽章行（4 个版本 token）、`BUILD_AND_RUN(_EN)` 各 3 处、`docs/ARCHITECTURE(_EN)` / `FAQ(_EN)` / `RELEASE_CHECKLIST(_EN)` 版本头、26 份域文档版本头、`docs/domains/ops(_EN)` 中 `SERVER_VERSION` 示例各 1 处。
- 发版日期当天为 2026-12-16，各文档头日期无需变动。
- 依赖版本、lockfile 依赖条目、历史 CHANGELOG 条目、以及 `BailianClient` / `BailianAdapterTest` 注释里提到「5.0.0 的错误理解」的历史说明一律未动。

### 🗄 数据库结构变更

- **新增表 `tool_result_raw`**（工具结果原文存档）：`id`、`conversation_id`（外键 → `conversation(id)` `ON DELETE CASCADE`）、`tool_call_id`、`tool_name`、`content LONGTEXT`、`total_chars`、`created_at`；索引 `idx_tool_result_raw_conv_tc (conversation_id, tool_call_id)`。
- `schema.sql` 用 `CREATE TABLE IF NOT EXISTS`，老库启动时自动建表，无需手工迁移。

### ⬆️ 升级说明

- 覆盖安装即可；启动自动创建 `tool_result_raw` 表，无需手工迁移。
- 上下文模式已移除：此前设置的上下文档位参数不再生效（会被忽略），历史思考链与工具结果一律原样回传。
- 若自定义过工具组，请确认包含 `read_tool_result`（默认工具组已补齐）。
- 前端产物已重新打包进 jar；桌面端新增脚本资源随安装包发布。

---

## [5.0.0] - 2026-12-16

> **主版本：领域架构重构收尾 + 阿里百炼适配器重写 + 上下文压缩超时修复**：
> 自 v4.8.7 以来共 45 个提交。后端完成领域化结构重构（批次 7a~20）：域优先包结构、业务接口与实现分包、SQL 全部外置 XML、启动期 DDL 统一收敛 `schema.sql`、字段注入清零，模块边界守卫默认严格挂进构建（`mvn test` 有未豁免违规直接失败）。
> 功能侧：通义千问适配器整体重写为「阿里百炼」（`BailianClient`），覆盖 Token Plan / 按量付费 / Coding Plan 与百炼托管第三方模型，新增 `BailianToolsApiClient` 接入内置联网搜索与网页抓取；修复百炼 Token Plan 的上下文压缩 45 秒超时与默认模型为空取不到模型的问题；另修两处聊天展示问题（工具汇总行失败次数、思考区批量编辑误显示「创建文件」）。

### 🏗 架构重构收尾（批次 7a~20）

- **llm 模型接入域（7a/7b）**：33 个文件按职责归入 `llm/service`、`llm/support`、`llm/profile`；6 条注解 SQL 外置 XML；`ModelListService` / `ProviderBalanceService` / `ProviderCapabilityService` 抽接口 + impl；`ProviderRateLimiter` 归 `llm/support`。
- **conversation 会话域（8a/8b）**：会话三套 Mapper 与实体、`MessageRole` 归位，38 条注解 SQL 外置 XML；新增会话查询门面（`getById` / `createConversation` / `getMessageById`），8 个周边调用方改走门面。
- **workspace 项目工作区（9a/9b）**：9 个文件归位；`CodeFormatService` / `CodeIndexService` / `FimService` / `ProjectBuildService` / `SnapshotService` 抽接口 + impl。
- **agent 智能体域（10a~10d）**：13 个 service / 3 个 mapper / 11 个 model 归位；24 条注解 SQL 外置；5 个零测试类补 56 条行为护栏；`AgentForkManager` 拆分（`SubAgentPromptBuilder` / `SubAgentFileChangeExtractor` / `SubAgentCompletionJudge` / `SubAgentToolRunner` / `SubAgentApprovalWaiter`）；`AgentInvokeServiceImpl` 拆出 `InvokeRecordRegistry` / `InvokeMessageQuery` / `InvokeResultPacker`。
- **ops 运维域（11a~11d）**：33 个文件归位、46 条注解 SQL 外置到 7 个 XML；mcp 包（client 3 + server 4）并入 `ops/mcp`；`McpServerService` / `DataTransferService` 接口化；首批 4 个 main 自检转 JUnit。
- **chat 对话引擎（12a~12d）**：15 个类归位 chat 域，跨域 38 处 mapper 调用改走 `ConversationService` 门面；补 `DeepSeekServiceImplBehaviorTest` 15 条护栏；拆中枢四步：抽出 `ChatPromptFragments`、`ChatRequestFields`、`ChatResultParsing`，`handleStreamingPhase` 1186 → 459 行。
- **p2p 域（13）**：41 条注解 SQL 外置 4 个 XML；命名对齐（`P2pCrypto` / `P2pTlsManager` / `ConnectionStringUtil`）；`ModuleBoundaryAllowlist` 清零。
- **收尾（14~20）**：顶层 mapper/service/projectcontext/scheduler 目录删除，单域 model 下沉；跨域契约清零（全局 `model/` 目录删除，跨域改门面原子参数）；`UserInitializer` 归 `ops/support`；资源按域归位（`tool/browser`、`tool/desktop`、`config/pricing`），三份重复 `ensureScriptFile` 收口 `EmbeddedScript` + `ResourceAssetContractTest`；启动期 DDL/补列/种子全部收敛 `schema.sql`（Java + P2P XML 侧零 DDL，schema.sql 约 +180 行）；模块边界守卫接入 `MODULE_BOUNDARIES.md` 矩阵（R1~R6）并默认严格（`-Dmodule.boundary.strict=false` 可回报告模式）；21 个生产文件改构造器注入，字段注入归零。
- 全量用例从 382 → 416 条全绿，严格守卫 0 未豁免违规。

### 🤖 阿里百炼（Bailian）适配器

- **整体重写**：删除 `QwenClient` / `QwenAdapterTest`，新建 `BailianClient` / `BailianAdapterTest`；模板主名 `bailian`，保留 `qwen` / `dashscope` / `tongyi` 旧别名（旧配置无需改）。
- **端点覆盖**：Token Plan、按量付费（含各地域业务空间域名）、Coding Plan、千问AI平台等百炼系端点；模型不限厂商（Qwen 系列及百炼托管的 DeepSeek、GLM、Kimi）。
- **视觉名单**：放行百炼 DeepSeek 视觉模型（`deepseek-v4.1-flash` 及 1017 / 1214 快照），纯文本模型仍拦截。
- **内置搜索/抓取**：新增 `BailianToolsApiClient`，按官方 Responses API 接入 `web_search` / `web_extractor`，已接入 `SearchTool` / `OfficialApiChannel` / `WebFetchTool`。
- **思考与回传**：非流式请求强制 `enable_thinking=false`（修复上下文压缩超时）；流式按档位下发 `enable_thinking` / `thinking_budget` / `reasoning_effort`；出站按模型剥除 `reasoning_content`（`preserve_thinking` 默认开启的 qwen4-max / qwen3.8-max / qwen3.8-flash 例外，完整回传）。
- **能力与余额口径**：Token Plan / Coding Plan 判套餐制（不估算金额）；余额查询对这类端点直接返回「不支持余额查询」。
- **前端兜底**：`provider-capability.ts` / `ProviderEditDrawer` / `ProviderListView` 模板与能力判断同步。
- **上下文压缩超时**：百炼混合思考模型（deepseek-v4.1-flash / deepseek-v4-pro 等）默认开启思考，非流式压缩若不带关闭参数会先思考几万 token → 45 秒超时；4.8.7 的 openai 兼容通道因「公共契约不发厂商参数」同样中招。现已由百炼适配器在非流式强制关闭思考；实测不传 `enable_thinking` 返回 `reasoning_content`，传 `false` 或 `reasoning_effort=none` 无思考内容。
- **默认模型兜底**：Provider `defaultModel` 为空时 `getDefaultModel` 回退 model_list 第一个模型（否则压缩拿到空 model → 百炼 400）。

### 🛠 修复与体验

- 工具调用折叠汇总行不再显示「N 个失败」（单条工具卡片仍保留失败状态）。
- 思考区工具摘要：file_writer 批量编辑（edits 数组）识别为「编辑文件（共修改 N 处）」并输出每处 diff，不再误显示「创建文件」+ 空代码块；write 分支只有显式设置了项目根才按存在性判「创建 / 修改」，否则中性「写入文件」。

### 📝 文档

- 中英文档成对同步（LLM_PROVIDER_SYSTEM、ARCHITECTURE 等版本头与说明）。
- 补「不要用 openai 公共契约模板接百炼」提示（详见 LLM_PROVIDER_SYSTEM 中英）。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-5.0.0.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 文件 37 处 + 15 个文档头日期（2026-12-10 → 2026-12-16）。
- 依赖版本与历史 CHANGELOG 条目一处未动。

### 🗄 数据库结构变更

- 无新增数据库结构变更；启动期 DDL/补列/种子统一收敛 `schema.sql`（批次 18），老库自动迁移行为不变。

### ⬆️ 升级说明

- 覆盖安装即可；无数据库迁移。
- 若使用阿里百炼 Provider，请在「模型配置」把协议模板从 `openai`（或旧 `qwen`）切到「阿里百炼（bailian）」（旧 `qwen` 别名仍兼容，但 `openai` 模板不会发送思考开关，压缩会继续超时）；并在模型列表/默认模型里补上模型（`defaultModel` 为空的兜底也已加上）。
- 前后端产物已重新打包；新增/调整的包路径不影响 REST 路径与 SSE 协议。

---

## [4.8.7] - 2026-12-10

> **一次把「等 AI 时看不见进度」「文件点开是乱码」「模型列表要手写 JSON」这三类高频别扭收掉**：
> 聊天加了真实计时与实时输出速率，会话列表和每条 AI 回复都标上了时间；
> 编辑器打开文件前先问一次「这能不能按文本打开」，二进制与超大文件给出能看懂的原因，而不是把乱码塞进编辑器；
> Provider 的模型列表从裸 JSON 文本框改成标签式录入，并支持直接从平台接口拉取。
> 同时修正了千问 Token Plan 上三处会造成误判的能力与计费口径。

### ⏱ 任务计时与实时输出速率

- **计时起点为什么挂在 App 层**：ChatView 随路由真实卸载，组件内记的开始时间会跟着消失——切到别的页面再回来，计时就从 0 重来（那是页面存活时长，不是任务用时）。现在起点挂在 App 上，切页返回继续计时；刷新页面后由后端任务表该轮任务的创建时间恢复。
- **速率不再是「本轮平均」**：累计 token ÷ 累计时长算出来的是整轮平均，跑十分钟的任务数字几乎不动，根本看不出「现在快不快」。改为 3 秒滑动窗口，只保留窗口内的增量样本。
- **工具等待不算进分母**：相邻两帧间隔超过 2.5 秒的那一段不进分母（那是工具执行 / 等接口的空档），分子仍然计 token——空档前后的产出都是模型真的生成的。静默超过 2.5 秒直接把速率抹掉，避免用户盯着一个不动的数字以为模型还在吐字。
- **口径统一**：token 估算复用消息用量与上下文统计的同一套函数，不另立公式；思考与正文都计入。
- 展示为运行状态栏时间后的紫色小字（如 `42.3 tok/s`），用 tabular-nums 避免 9.8 → 10.2 时数字宽度变化把后面元素推来推去。

### 🗂 会话列表与消息完成时间

- **会话最后活动时间常驻显示**：今天 `10:12`、30 天内 `5天`、更早 `12月4日`、跨年带年份。常驻而不是 hover 才出——「哪条是刚才聊的」是扫列表时的第一需求，藏进 hover 等于没有。
- **修了分组丢字段**：按时间分组的函数只负责归类，旧实现顺手把时间字段丢了，列表行再也拿不到时间。
- **AI 回复完成时间标在底栏最右**：一条回复可能是「多条 assistant + 多条 tool」拼出来的，真正跑完的时刻在最后一条上，所以每来一条都刷新一次时间戳；只在首次收尾时写——续流场景下收尾逻辑会进两次，每次都写会让时间越刷越晚。
- 用户消息与系统提示不标——它们没有「完成」这个概念。IDE 视角的会话列表使用同一套时间口径，两套布局不该对「什么时候聊的」给出不同答案。

### 📂 打开文件前先判断「能不能按文本看」

- **真因**：读取接口把整份字节按猜出来的编码转成字符串，二进制文件转出来就是一屏乱码（xlsx 显示成 `PK` / `docProps` / `xl/worksheets` 的碎片）——既看不了，又白占一份内存与 JSON 体积。
- **判定顺序有意为之**：① 存在性 → ② 扩展名（Office / 图片 / 压缩包 / 可执行 / 音视频 / PDF，不读盘就能判）→ ③ 体积 → ④ 字节嗅探。扩展名排在体积之前，是为了让「一个 20MB 的 xlsx」提示「这是 Excel 文档」而不是「文件太大」——后者对用户没有指导意义。
- **8MB 文本上限**：超过就不再是「看一眼文件」，而是把整份内容搬进内存、序列化成 JSON、再塞进编辑器三处各存一份，几百 MB 的日志足以让后端堆与渲染进程一起卡死。
- **UTF-16 必须先认 BOM**：UTF-16 文本每两个字节里就有一个 NUL，按「NUL 字节占比」做二进制探测必然把它误判成二进制。带 BOM 等于明确声明「这是文本」，必须先豁免，否则正常的中文 UTF-16 文本会被编辑器拒之门外。
- **原始字节通道刻意不拦**：图片 / PDF 预览走的正是二进制，只有「按文本打开」的入口受限。读取接口自身也再判一次，兜住标签预览、历史搜索预览这些直接调用方。
- **顺手收敛路径解析**：读文本 / 读字节 / 写文件三处各自复制了一遍「相对路径基于工作目录」的逻辑，收敛成一处，保证同一入参在三个接口里指向同一个文件。
- 前端打开前先调新接口拿同样的判定，二进制与超大文件显示占位说明（含「用默认程序打开」「在文件夹中显示」两个出口）。

### 🎯 千问 Token Plan 的能力与计费口径

- **视觉判定改为「按型号精确登记」**：官方能力表写明 `qwen4-max`、`qwen3.8-max`、`qwen3.8-flash`、`qwen3.6-flash` 具备视觉理解，但名字里没有 vl / omni，`qwen3.8-max` 连 plus 都没有——只靠关键词会把它们全判成纯文本，用户贴图直接被拦。也不能把 max / flash 塞进关键词：`qwen3.7-max` 与百炼的 `qwen-max` 确实是纯文本，放宽会把「界面说能发图、图片被静默丢弃」这个老坑重新打开。
- **判定顺序**：排除项 → 型号名单 → 关键词 → 兜底；型号名单用前缀匹配，可覆盖 `qwen3.8-max-0902` 这类快照版。
- **计费形态按域名区分**：Token Plan 是 Credits 订阅套餐（额度按订阅月重置、用尽即阻断），不存在「元 / 百万 token」单价，套单价算出来的金额与真实扣费无关，判为套餐制（永不估算金额）；同一个适配器连按量计费端点时仍按 token 计价。
- **余额判定前置拦截**：Token Plan 属千问AI平台订阅，不在阿里云账单体系里；填了 AK/SK 后界面显示的阿里云账户余额会被误认为套餐剩余额度。命中该域名直接返回「不支持」，带边界校验（`fakeqianwenaiapi.com` 不会误中）。
- 前端能力判定持有同一份型号名单，两处必须同步改。

### 🔌 模型列表：从平台拉取 + 标签式录入

- **后端新增拉取能力**：按平台协议分三类——OpenAI 风格 `GET /models`、Anthropic 风格 `GET /v1/models`（需协议版本头）、Ollama `GET /api/tags`；火山方舟 / MiniMax 无公开接口时明确告知「该平台没有公开接口，请手动填写」，不假装成功。
- **端点靠探测不拼死**：先试 `/models`，404/405 才换 `/v1/models`；401 / 超时立刻失败——认证失败再换路径也还是失败，多试只是让用户白等。
- **不复用对话的连接缓存**：那份缓存按 Provider 编码存，用「尚未保存的地址 + Key」试拉会污染后续聊天，所以每次自建临时连接。
- **掩码 Key 已处理**：编辑已有 Provider 时表单里的 Key 是 `****`，后端自动回落库中真实值。
- **交互改为标签式录入**：模型列表原本是一个裸文本框，要求用户手写 `["a","b"]`。现在输入名字回车即变标签，逗号 / 分号同样触发；粘贴多行或逗号分隔的清单会自动拆成多个标签；点标签上的 × 移除，输入框为空时按退格删最后一个。
- **兼容历史手写数据**：读取端先按 JSON 数组解析，失败则按换行 / 逗号 / 分号兜底拆分——老数据里手写的 `gpt-4o, gpt-4o-mini`、甚至少了半边括号的 JSON 都能救回来，不至于显示成空白、再被一次保存静默清空。
- **保存前先收下输入框**：打了名字没回车就点保存，那一行会被直接收进清单，不会白填。
- **超时对齐**：后端单条候选 8 秒、前端这条请求放宽到 30 秒，避免「两条路径各 10 秒」顶到前端默认 15 秒，把后端算好的「认证失败」盖成「请求超时」。

### 🐞 本次自查修复

- **Ollama 的拉取从来没生效**：路径推导只给 OpenAI 风格的两种路径写了分支，Ollama 传进来的 `/api/tags` 一个条件都不匹配、被静默丢掉，实际永远请求 `/models` 与 `/v1/models`——所有本地 Ollama 都会提示「该地址没有模型列表接口」。编译、类型检查、启动、路由全都正常，只有真去点按钮才暴露。
- **切换 Provider 时候选清单残留**：拉过一次模型后切到另一个 Provider 编辑，上次的候选标签还挂在那里，很容易点错把 A 平台的模型存进 B 平台。现在每次打开抽屉都清空。
- **手写格式写错时点候选会清空原内容**：解析结果为空时点标签，会把「空数组 + 这一个模型」写回去，用户前面写的内容全丢。现在点选前先校格式，不合法就提示先修正。
- **抽屉白屏隐患**：清空逻辑必须单独一个监听，不能并进「回填表单」那个立即执行的监听——那些新变量定义在它下面，直接引用会触发变量未初始化的引用错误，表现为抽屉一打开就白屏，而编译与类型检查都发现不了。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.7.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 文件 52 处：README 双语徽章、15 个文档头（版本 + 更新日期）、打包命令与产物名示例（`DEV_QUICKREF`、`RELEASE_CHECKLIST`、`BUILD_AND_RUN` 中英）、FAQ 示例。
- 依赖版本（Spring Boot parent、PDFBox、electron lock 里的 plist 等）与历史 CHANGELOG 条目一处未动。

### ⬆️ 升级说明

- **无数据库架构变更**，覆盖安装即可。
- 后端新增三个接口（`GET /api/llm-providers/{code}/models`、`POST /api/llm-providers/models/probe`、`GET /api/project/inspect`），**必须重启后端**；前端产物已重新构建进 `src/main/resources/v3-static`。
- 模型列表的存量数据格式不变（仍是 JSON 数组字符串）；已在用手写值的 Provider 打开即会看到被整理成标签，无需迁移。

## [4.8.6] - 2026-12-08

> **发版后的自查修复**：对 v4.8.1~v4.8.5 一天内落地的 10 个提交做了一次全量审计（并发、生命周期、可观测性、发版同步四个方向），
> 修掉 7 处「编译能过但行为不对」的问题——其中终端切会话误杀 shell、中断残片去重差一步这两处影响最大。
> 顺带补齐 v4.8.5 发版时漏改的 6 个文档版本号。

### 🖥️ 终端：切会话不再杀掉正在跑的命令

- **真因**：v4.8.1 的约束是「只有标签栏的 × 才结束会话」，但工作目录变化的监听无条件调用重启逻辑，里面直接 kill 了 PTY——切到另一个工作目录不同的会话，用户跑着的构建就被杀。
- **修复**：改为「排队等自然退出」——有活着的 shell 时只记下待切换目录并在终端里提示一行，等用户 exit 后用新目录自动重开；shell 已退出（按键重连态）与简易模式则直接更新目录。
- **并发保护**：新增启动标记，目录连续变两次不会并发起两个 PTY（旧实现会覆盖前一个句柄，留下杀不掉的孤儿 shell）。

### 🩹 中断残片：去重标志补上「最外层」

- **真因**：v4.8.5 的去重标志放在请求**副本创建之后**，本层副本里根本没有这个键——第二层及以下共享守卫只落一条，最外层仍会各落一条，一次中断实际写 2 条且依然是倒序。
- **修复**：把标志的放入挪到副本创建之前，本层与所有递归层共享同一个 AtomicBoolean，一次中断只落最深一层那一条。

### 🖼️ 子 Agent 详情页：流式收尾三处

- **重复展示**：实时增量与历史快照是同一条回复的两种视图，旧实现直接追加成新气泡 → 同一段内容显示两遍。现在实时内容已包含快照（前缀匹配）时覆盖那一条，并保留它的工具卡片。
- **「生成中…」卡死**：流结束后原本要等重新拉取成功才清标记，网络抖一下失败就永久停在生成中。改为无条件清 liveMsg、缓冲与 150ms 定时器。
- **切换串台**：同一组件内切换子 Agent（路由参数变化）不会重新初始化，会残留上一条的流式内容。补路由监听，切换时先停订阅再重建状态。

### 🔌 子 Agent 事件流：结束即封口 + 并发不丢帧

- **sink 泄漏**：complete/remove 只删 map 不留标记，之后任何订阅都会重建一个永不结束的 sink——详情页每打开一次已结束的子 Agent 就泄漏一条，订阅者挂一条永不完成的流。新增「已结束」集合，之后订阅返回订阅即完成的空流。
- **并发丢事件**：Sinks 的 tryEmit 不是线程安全的，主循环与回调并发推会拿到 NON_SERIALIZED 并丢帧。改用 emitNext + busyLooping 重试（100ms 上限，超时只放弃该帧，不影响任务）。

### 💰 委托记录与用量统计

- **委托卡在「调用中」**：派发同步抛错、等不到任务行超时两条异常路径没有落终态，历史里永远显示调用中。两处都补上失败终态与明确原因。
- **子 Agent token 恒为空**：用量是单独一帧（没有 choices），旧实现先判 choices 为空就返回，永远读不到。改为先取用量再判 choices。

### 🔍 全局文本搜索：加预算防卡死

- **真因**：只看命中数，关键字一个都不命中时会同步扫完整棵目录树——误选到盘符根目录就是几分钟的阻塞，把请求线程占死。
- **修复**：总时长 8 秒 + 最多 2 万个文件，任一触顶就带着已找到的结果返回，并打 WARN 说明被截断。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.6.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 文件 37 处：README 双语徽章、架构文档头部、打包命令示例、FAQ 示例；并补齐 v4.8.5 漏改的 6 个文档（`FAQ_EN`、`MCP_SYSTEM`、`P2P_SYSTEM` 中英、`SNAPSHOT_SYSTEM` 中英）。

### ⬆️ 升级说明

- **无数据库架构变更**；文档改动仅为版本标注。
- 后端与前端均有改动，**覆盖安装即可**；终端保活、子 Agent 详情页与中断残片的新行为需重启后端后生效。

## [4.8.5] - 2026-12-08

> **中断残片与子 Agent 详情页的收尾修复**：4.8.4 上线后又发现两类问题——余额不足/手动中断时聊天记录被写成一串「倒序残片」，以及子 Agent 详情页的流式输出始终与主 Agent 割裂。
> 这一版把中断残片收敛为「只落最深层一条 + 不参与上下文/不渲染」，并把详情页的流式增量并入消息流（与主 Agent 同一条渲染链路）；
> 另补上 command start 就绪等待硬上限、工具循环埋点与请求出口日志恢复，让「卡住」不再无迹可查。

### 🩹 中断残片不再倒序重复

- **真因**：2026-12-07 引入的「取消/异常出口补落正文」挂在 `doFinally` 上，而工具循环是递归嵌套的 Flux——中断时所有未完成层依次触发（内层先、外层后），一次中断写出 10 条残片且 id 与内容完全倒序（实测 15:07:01 一秒内 10 条），前端按 id 排序就是「倒序 + 重复」。
- **修复**：`initialApiRequest` 放共享 `AtomicBoolean`（各层副本浅拷贝共享）+ `compareAndSet`，只让最深一层落库——它的正文才是真正没落过的最后一段；前 9 层早已在各自「工具调用前」正常落库。
- **类型标记**：残片落库时带 `message_type=interrupted_partial`，`ContextBuilder` 重建上下文时跳过（避免残片反复进上下文），前端历史渲染跳过（半截话不渲染，工具结果消息都在、过程仍可回看）。
- **历史迁移**：启动时按固定提示文案把存量残片一次性补标（幂等，只改 message_type 为空的行），升级后旧会话里的 10 条残片不再显示。

### 🖼️ 子 Agent 详情页：流式输出终于和主 Agent 一样

- **删掉独立的「实时输出」窗口**：流式增量（思考/正文）直接追加到消息流最后一条 assistant 消息（`streaming` 标记 + `.cc-proc` 思考折叠 + markdown 正文），与主 Agent **同一条渲染链路**——此前后台独立区块与上方历史消息割裂，用户多次反馈「要和主 Agent 一模一样」。
- **补上用户气泡**：后端 `full_messages` 只落 assistant/tool，不落最初那条 user（fork 指令）→ 详情页看不到任务描述。改用详情接口的 `instructions` 在前端补一条用户气泡；同时识别并跳过 nudge（「你上一条回复…」）——它也是 user role，但不是用户说的话。
- **去掉重复的任务描述块**：详情页顶部此前同时渲染「任务描述大段灰字」与「用户气泡」，同一条需求显示两遍；现只保留用户气泡。
- **思考折叠统一**：折叠标题从默认「思考过程」改为「思考 N 字」（与主 Agent 一致）；多轮 reasoning 合并成一段，不再展开后满屏「思考」小标签。
- **压缩耗时修复**：`getCompactionDetail` 补字段映射——后端 `elapsedSeconds` / `circuitRemainingSeconds` → 前端 `elapsedSec` / `circuitRemainingSec`，修复面板「已用 undefineds」。

### 🛠️ command start 与工具循环可观测性

- **就绪等待硬上限**：`waitForReady` 的固定秒数分支直接 `Thread.sleep(s*1000)`，`wait_for` 填 600/3000 时工具真实睡满；现统一 clamp 到 120 秒，截断时在结果里明示，并对耗时超 90 秒的启动打 WARN。
- **工具循环埋点**：`postEvents` 开始 / 结果落库后 / `iteration` 入口三处 INFO，定位「工具完成后静默卡住」时能精确到段。
- **请求出口日志恢复**：v4.8.3 把「发起LLM请求」降为 debug 后，慢请求的 `[Perf]` 又只在「收到首字节」时才打——首字节不到时整链完全静默。恢复请求出口 INFO（每轮一条）。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.5.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 23 文件 34 处：README 双语文档徽章、11 篇架构文档头部版本标注、打包命令示例与 FAQ 示例。

### ⬆️ 升级说明

- **无数据库架构变更**；`interrupted_partial` 迁移在启动时自动执行（幂等）。
- 后端与前端均有改动，**覆盖安装即可**；子 Agent 详情页与中断残片的新行为在升级后生效。

## [4.8.4] - 2026-12-08

> **子 Agent 界面的体验补丁**：4.8.3 上线后收到的 5 处界面问题一次修完——协作入口从「一排标签」收敛为一个汇总入口；协作清单浮层与两个详情页补齐暗色主题（此前误用了不存在的样式变量，暗色下全是白底浅字）；子 Agent 运行中的实时输出改为「思考折叠 + 正文 markdown」分层渲染，不再是一坨原始文本。

### 🎨 子 Agent 界面修复

- **协作入口收敛**：同一轮派多个子 Agent / 委托时，消息行只显示一个「🤖 协作：子Agent N / 委托 M」汇总标签（单个时显示名字），点开仍是完整清单——此前 v-for 平铺多个标签会挤爆一行。
- **暗色适配（浮层 + 两个详情页）**：根因是样式用了 `--bg-elevated` / `--border-1` / `--bg-hover` 等**不存在的变量名**，只会命中白色 fallback；改为 tokens.css 语义变量（`--card` / `--bg-sub` / `--border`），状态色从硬编码浅底改为 `--accent` / `--ok` / `--danger`，次要文字从 `--text-3` 提到 `--text-2`。
- **实时输出分层渲染**：子 Agent 详情页运行中，思考改为折叠块（默认收起只显示字数），正文改用与主聊天气泡同源的 `.cc-md` + `renderMarkdownLight`——此前二者都塞进 `<pre>`，工具调用描述与正文糊成一团。
- **协作标签交互反馈**：补 `cursor: pointer` 与 hover（反色 accent 底 + 白字 + 上浮 1px + 阴影）/ active 回落，解决「看不出能点」的问题。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.4.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 23 文件 34 处：README 双语文档徽章、11 篇架构文档头部版本标注、打包命令示例与 FAQ 示例。

### ⬆️ 升级说明

- 纯前端修复 + 版本号同步，**无后端与数据库变更**；覆盖安装即可。
- 子 Agent 相关功能与 4.8.3 保持一致，未改任何接口与数据语义。

## [4.8.3] - 2026-12-08

> **子 Agent 协作从「能跑」到「看得见、跟得上、断不了」**：这一版把 fork 子 Agent 与跨智能体委托的完整生命周期做成了可回看的一等公民——运行中能实时看消息流，结束后有独立详情页，消息行上永远挂着「这一轮派了谁」的固定入口；
> 同时把「工具参数写错导致任务莫名中断」这条老病根挖掉了：模型把 JSON 参数写坏时不再判死任务，而是自动把错误喂回让它重新生成，然后继续往下跑。
> 另外补上 Mistral Provider、SSE 空闲超时明确提示、迭代确认无连接保护等一批稳定性改动。

### 🤖 子 Agent 与委托的完整可观测链路

- **域包重构**：`AgentForkManager`、`SubAgentContext`、查询服务、事件类型统一迁入 `service/subagent/`；`SubAgentController` 只做协议转换，从 188 行降到 63 行，不再直接依赖 Mapper。
- **两个新接口**：`GET /api/sub-agents/{agentId}/detail`（运行中读内存快照、结束后读库）与 `/messages`（过滤 system 消息、正文 8000 字截断），晚订阅也不会丢历史。
- **委托落库**：新增 `agent_invoke_log` 表，发起时 INSERT、终态/超时 UPDATE；刷新页面、切走会话后仍能回看「这一轮委托了谁、产出是什么」。B 侧会话 id 与 baseline 消息 id 一并保存，委托详情页只显示本次产出，续跑不串味。
- **消息行固定入口**：与「🎯 命中技能」同一行显示 `🤖 子Agent：xxx` / `⇄ 委托：xxx`，运行中带状态点，任务结束后不消失；点开先看本轮协作清单，再进独立详情页。
- **实时通道**：新增 `SubAgentStreamHub`（每个 Agent 一条事件流，`replay(200)` 让晚订阅者先收到最近 200 条）与 `GET /api/sub-agents/{agentId}/stream`（fail-closed 权限校验，非本人会话一律 404）；详情页运行中自动订阅、150ms 批量刷新，流结束自动切回正式消息。
- **前端收敛**：委托心跳从 `useSubAgentTracking` 拆到 `useDelegateTracking`；新增 `collaboration.ts` 统一 fork / invoke 两种协作项的展示模型与状态口径，组件不再各自 map。

### 🩺 工具参数自愈：任务不再「莫名其妙中断」

- **真因**：模型（实测 deepseek-flash）会把工具参数写成非法 JSON，例如 `{"ranges": 240-360}` 少写引号；旧链路用「JSON 能否解析」判断参数是否收完整，语法错被误判成「流没传完」，到 `[DONE]` 后走中断出口把整轮工具调用丢弃，用户看到「AI 正在准备工具调用时连接中断」并需要手动重发。
- **判定拆分**：`ToolLoopManager` 新增 `checkToolCallsStatus`，返回 7 种状态（完整 / 缺函数 / 缺名称 / 缺 id / 参数空 / JSON 非法 / 无累积），`isToolCallsComplete` 只认「完整」；JSON 非法与真截断从此分开处置。
- **自动续跑**：中断出口不再判死任务——JSON 非法打 `_finishReason=tool_args_invalid_json`、其他不完整打 `tool_args_incomplete`，由外层续写通道追加「重新发起工具调用、字符串值必须加引号」指令并 `iteration+1` 重入工具循环；模型自行修正参数后任务继续，与 `length`/`empty` 共用同一条重试通道，仍受 `maxIterations` 约束不会死循环。
- **诊断增强**：日志打印 `原因=<状态>、finishReason、累积数据`，JSON 非法时额外打印解析错误位置，不再把排查方向误导到网络层。

### 🛡️ 稳定性修复

- **迭代确认无连接保护**：到达轮次上限准备弹「继续 / 结束」确认框前先检查是否已有前端 SSE 连接；没有就直接按「任务已暂停（到达轮次上限）」收尾并写清原因，不再白等 5 分钟超时。
- **SSE 空闲超时**：90 秒 → 120 秒（8 倍心跳余量），超时前先发提示「连接空闲超时，已断开；任务可能仍在后台运行，刷新页面可重新连接」，不再静默收尾。
- **删除会话级联清理委托记录**：`deleteConversation` 同步清理 `agent_invoke_log`，不再留下打不开的孤儿记录。
- **子 Agent 详情页流卡死兜底**：若在 Agent 结束后才订阅，后端会返回一条永不完成的空流；前端 60 秒无增量主动断开并按结束处理，不会一直显示「实时输出」。

### 🔌 Provider 与日志

- **Mistral 支持**：`ProviderRegistry` 新增能力档案（`template=mistral`，协议 OpenAI，复用 `OpenAIClient`），前端下拉、认证头、视觉规则自动继承；配置 baseUrl `https://api.mistral.ai/v1`、模型如 `mistral-large-latest`。
- **热点日志降级**：`[Perf] 发起LLM请求` 降为 debug；TTFB 日志改为降采样（TTFB ≥ 5 秒 / 本地准备 ≥ 1 秒 / 网络段 ≥ 5 秒才升 info），30 轮任务约减少 60 条 info。
- **Anthropic / Ollama 工具调用补全**：Anthropic 请求侧 `tool_calls`→`tool_use`、`tool`→`tool_result`，响应侧提取 `tool_use` / 拼接 `input_json_delta` / 映射 `stop_reason`；Ollama 解析 `message.tool_calls` 并为无 id 的调用补稳定 id。

### 🔢 版本号同步

- 代码侧 6 文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.3.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 23 文件 34 处：README 双语文档徽章、11 篇架构文档头部版本标注、打包命令示例与 FAQ 示例。

### ⬆️ 升级说明

- 数据库：新增 `agent_invoke_log` 表（启动时 `CREATE TABLE IF NOT EXISTS` 自动创建），无破坏性变更。
- 覆盖安装即可，**需重启后端**（子 Agent 实时通道与新接口都在后端）。
- 子 Agent 相关入口属于新增能力，不影响原有聊天、工具循环与委托调用语义。

## [4.8.1] - 2026-12-08

> **编辑器与终端的日常体验补课**：这一版把「干活时最常碰到的几处摩擦」逐个磨平——终端从「只能开一个、收起就杀进程」变成可多开、面板收起只摘视图不结束会话；
> 编辑器补上规则式括号 / 标签补全、双击 Shift 全局搜索、外部改动实时刷新（AI 改完自己跟上）；
> Git 分支面板同时显示本地与远程分支，远程分支一键检出；
> 另修掉暗色主题搜索高亮看不清、文件树看不到 target、保存弹窗过大三处体验问题。

### ✨ 新增：多终端与会话保活

- **终端会话与视图解耦**：新增会话池（`composables/terminals.ts`）——xterm 实例、承载节点与 PTY 进程活在模块级池子里，视图只做「挂载 / 摘下」。收起抽屉、切换抽屉页签、最小化终端面板、切走工作区标签都只是把视图摘下来，正在跑的构建继续跑；只有终端标签栏的 × 才真正结束会话。
- **一个位置可开多个终端**：终端面板顶部新增标签栏（新建 + 每个终端的关闭按钮），对话视角抽屉、代码视角底部、工作区终端标签三处统一。命令历史仍跳终端共享，但「翻到第几条」的游标按会话独立（此前两个终端会串历史）。
- **关闭入口收敛**：代码视角终端面板头部去掉「关闭全部终端」——它和「收起」长得几乎一样，误点的代价却是杀掉运行中的命令。面板头部只保留收起 / 最大化两个无损操作。
- **跳位置提示**：三个位置的终端会话互相隔离（一个终端屏只能挂在一个父节点下），空态会提示「其他位置还有 N 个在后台运行」，避免误以为终端被关掉。

### ✨ 新增：编辑器规则式补全与全局搜索

- **括号 / 引号自动配对**：引入 CodeMirror 官方 `closeBrackets`——输入 `(` `[` `{` `"` `'` 自动补另一半、光标停在中间；在后括号前输入闭符号只移动光标；空括号对里退格成对删除；字符串 / 注释里不乱补。Vue 的 `{{ }}` 连打两个 `{` 自然就得到。
- **HTML / Vue 标签闭合**：输入 `<div>` 自动补 `</div>`，删开标签一并删闭标签（`autoCloseTags`，只对 HTML 系语法生效）。
- **双击 Shift 全局搜索**：新增搜索面板，同时查文件名与文件内容，结果分「文件 / 文本匹配」两组；文本命中直接跳到行。后端新增 `/api/project/search-text`（逐行匹配、编码自动识别、跳过二进制与 2MB 以上文件、命中上限 500）。
- **搜索高亮分级**：普通命中改为主色系告警底 + 描边（暗色主题下原来只有 16% 透明底，几乎看不出来），当前命中用紫色高亮，选中文本后的其余相同文本统一改成主色系标记（原来是编辑器默认的淡绿）。

### ✨ 新增：编辑器外部改动实时刷新

- **AI 改完编辑器自己跟上**：每 2 秒比对一次「文件大小 + 修改时间」指纹（只做一次 stat，不读内容），没有未保存改动时静默重载，有未保存改动时改为顶部提示条，由用户决定重新加载或忽略。
- **重载不动编辑现场**：静默重载不进入加载态（否则编辑器会被卸载重建，光标回到文件头、撤销历史清空）；读取期间若用户已经开始输入，则放弃本次重载并转成提示条——绝不覆盖刚敲的字。
- **不可见标签不轮询**：只有当前显示着的文件标签才轮询，工作区一次开十几个文件也不会成倍发请求。

### ✨ 新增：Git 远程分支

- **分支面板分本地 / 远程两组**：远程分支显示完整 `origin/xxx`，并标出「本地是否已有同名分支」——有则按钮是「切换」，没有则是「拉取到本地」（建跟踪分支并切过去），正好是当前分支的直接标「当前」。
- **拆分在服务端完成**：远程名与分支名都可能含斜杠（`origin/feat/x`），按「第一个 / 之前是远程名」统一在服务端拆分，三个视图共用同一份结果；跳过 `origin/HEAD ->` 符号引用；以 `-` 开头的名字直接拒绝（否则接口会变成「传任意 git 选项」的通道）。
- 远程分支列表限高 260px 内部滚动，避免几十个远程分支把下面的「标签 / 历史」整段顶出屏幕。
- **变更列表全选**：文件列表表头新增全选复选框（半选时显示已暂存个数），作用范围是当前筛选出来的文件，与逐行勾选等价；与顶部「全部暂存」（不受筛选影响、含未跟踪文件）刻意分开，避免「筛了 3 个却把 30 个都暂存了」。

### 🎨 样式：右侧对话大纲改版

- **圆形按钮改为刻度轨**：收起态是右侧居中的一列短刻度（每轮一根，当前轮加长为主色），悬停自动展开浮层卡片，卡片内上滑加载更早的轮次（默认最近 10 轮），底部一条进度线表示浏览位置。
- **不压其他面板**：定位基准改为聊天列（工作区展开时不会被覆盖），层级介于「回到最新」按钮与抽屉遮罩之间；代码视角下卡片自动收窄到 232px。

### 🛠 修复

- **文件树看不到 target**：目录浏览与搜索共用同一份排除名单，构建产物目录被一并隐藏。现在拆成两套——树与目录选择器放行 target / dist / build（懒加载，无遍历代价），搜索与深路径解析仍排除（否则大项目搜一次要几十秒）。
- **保存成功弹提示框过大**：工作区文件标签与文件树内嵌编辑器两处保存成功后的大卡片提示移除，改由「未保存标记消失 + 保存按钮变灰」表达；失败仍然提示。
- **暗色主题搜索高亮看不清**：命中底色原来只有 16% 透明度，与深色背景混合后几乎无感。
- **Ctrl+F 面板中文化与样式**：查找 / 替换面板改为中文文案 + 浮层卡片样式（圆角、投影、跟随主题的输入框与按钮），查找与替换两行并排，窄面板自动换行。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.1.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 30 个文件 44 处：README 徽章（中 / 英）、BUILD_AND_RUN（中 4 / 英 3）、18 个 docs 版本头（中英成对）、DEV_QUICKREF（中 / 英各 2）、RELEASE_CHECKLIST（中 / 英各 3）、FAQ 中英示例。
- 已排除的误伤点：`pom.xml` 依赖版本、两个 lock 文件里的依赖版本、历史 CHANGELOG 条目。

### ⬆️ 升级说明

- **后端有变更**：新增 `/api/project/search-text`（全文搜索）与 `/api/project/stat`（文件状态）两个接口，`/api/git/branches` 返回值扩展远程分支，新增 `/api/git/branch/checkout-remote`。**必须重启后端**。
- **数据库无变更**，无需迁移。
- 前端产物已重建（`src/main/resources/v3-static`），打包版需重新安装或覆盖更新。
- 依赖新增：`@codemirror/autocomplete`（括号 / 标签补全）。

## [4.8.0] - 2026-12-08

> **定时任务无人值守能力 + 工具状态一致性**：这一版让定时任务在没人看着的时候也能把活干完——
> 权限档位在创建时预选、到达轮次上限不再弹一个没人回答的确认框、模型提问改为自行决策；
> 同时给工具结果补上结构化状态与错误码（历史回放与实时流同一份事实），
> 并让上下文缓存监控识别「用户切换上下文模式」这一合法变更。
> 数据库新增 4 列（工具状态 2 列 + 定时任务档位 2 列），老库启动时自动补列。

### ✨ 新增：定时任务权限档位与无人值守

- **权限档位（只读 / 工作区可写 / 允许高危）**：创建任务时预选执行边界。此前定时任务固定走自动模式，命令、数据库、浏览器等工具会被直接拒绝，任务「跑了但没干成」且用户看不出原因。现在：
  - 只读档：拒绝一切会改数据或高危的工具；
  - 工作区可写档（默认）：可改项目内文件，路径敏感工具越界直接拒绝；
  - 允许高危档：三层权限全部放行（仅在确认任务可信时选择）。
- **档位优先于会话级「全部同意」**：复用上次会话时，该会话早先点过「全部同意」不会把档位边界拆掉——档位是创建任务时的约定，无人值守时由它说了算。
- **子 Agent 继承档位与无人值守标记**：子 Agent 在独立线程执行，此前读不到档位（只读档任务可 fork 子 Agent 绕过限制写文件）。现在 fork 时捕获并传递，子 Agent 同样受档位约束。
- **轮次预算**：默认 100（聊天默认 50），可配 10~200。
- **无人值守轮次上限**：到达上限不再弹「是否继续」确认框（原来白等 5 分钟超时、任务停摆），改为：最近有成功工具调用 → 自动续 10 轮；无进展或累计扩容已满 → 明确结束并写明原因。
- **提问工具短路**：模型在定时任务里调用「询问用户」时返回「无人值守，请自行决策」提示，不再留下一条无人回答的确认框。

### ✨ 新增：工具结果结构化状态

- **状态随消息落库**：`conversation_message` 新增 `tool_status`（success/error/cancelled）与 `tool_error_code`。历史会话回放优先读真实状态，为 NULL 的历史数据才回退文本前缀推断——工具改措辞不再导致历史卡片误判成败。
- **异常归一化唯一出口**：新增 `ToolException` 与 `describeFailure`，执行期任何异常都转成「模型可见文案 + 结构化错误码」（BUSINESS_ERROR / INTERNAL / NOT_EXECUTED），不预测具体故障、不穷举错误。
- **前端两端同口径**：实时流与历史回放对未知状态一律单列「unknown」（显示「未返回」），不再把不认识的状态当成功。

### ✨ 新增：上下文缓存观测

- **上下文模式切换识别**：切换上下文模式（全量 / 均衡 / 精简）会同时改系统提示词与历史消息形态，属用户主动操作。现在识别为合法变更：清基线、跳过本轮判定，消除「系统提示词变更 + 消息前缀断裂」两条假告警。切档后有两轮观测盲区（与压缩一致）。
- **前缀断裂档案**：改写型断裂时落盘「上一轮 + 本轮」双份完整上下文对照，最多保留 10 份、按修改时间淘汰最老。

### ✨ 新增：右侧对话轮次大纲

- 聊天页右侧浮动导航按用户提问列出全部轮次，点击跳转（自动展开渲染窗口）、当前轮高亮；窄屏自动隐藏。

### 🛠 修复

- **自检脚本误扫 JUnit 类**：脚本按文件名全收，把 JUnit 测试当 main 自检程序跑，每次产出「找不到主类」的批量假失败（CI 必红）。现在按「源码里是否有 main 方法」过滤。
- **工具执行器外层异常兜底无错误码**：内层已归一化、外层仍是旧写法（可能输出「工具调用失败: null」且无错误码）。现在统一走归一化。
- **启动期建表兜底缺列**：工具状态两列只在 schema 脚本里补，若被执行器吞掉，工具消息插入会引用不存在的列。启动兜底区补两行同款 ALTER。
- **Git 工具异常消息为空**：空消息异常会输出「执行失败：null」，现回退异常类名。
- **失败词表漏「限制」**：`【并发限制】`（并发满拒单）不含任何失败关键词，被判定成功。已补。
- **重复调用签名补全**：工具合并改名后，连续做不同操作（如 git 的暂存→提交→推送）会被判「原地打转」而提前终止循环。现在按动作 + 关键参数签名（覆盖 git / 桌面 / 浏览器 / Office / 委托 / 任务 / 技能 / 定时任务 / 附件等）。
- **空参数白名单**：`file_writer` 写空文件、`excel_edit` 设空单元格等合法调用被必填校验拦下。现在按「工具:动作:参数」白名单放行。
- **动作推断表补全**：`agent_invoke` / `browser` / `excel_edit` / `lesson` / `mcp_server_manager` / `word_edit` 补上动作推断、选项与示例，模型漏传 action 时能自动补齐。
- **大纲进入会话无高亮**：只在滚动时计算当前轮，不滚动就永远没有高亮。现在渲染窗口变化后也刷新一次。

### 📝 文档

- 中英文档成对更新版本头与示例命令。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.8.0.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 个文件 37 处：README 徽章（中/英）、BUILD_AND_RUN（中 4 / 英 3）、15 个 docs 版本头（中英成对）、DEV_QUICKREF（中/英各 2）、RELEASE_CHECKLIST（中/英各 3）、FAQ.md 示例。
- 已排除的误伤点：`pom.xml` 依赖版本（如 netty `4.1.107.Final`）、两个 lock 文件里的依赖版本、历史 CHANGELOG 条目。

### 🗄 数据库结构变更

- `conversation_message` 新增 `tool_status` / `tool_error_code`（历史数据为 NULL，不回填）。
- `schedule_task` 新增 `permission_level` / `max_iterations`（默认 workspace / 100）。
- 老库启动时自动补列，无需手动迁移。

### ⬆️ 升级说明

- 直接覆盖安装即可，数据库列自动补齐。
- 已有定时任务默认按「工作区可写」执行（与 4.7.x 的实际行为一致），需要跑命令/数据库的任务请在任务设置里选择「允许高危」。

---

## [4.7.3] - 2026-12-07

> **工具链健壮性与状态一致性修复**：这一版集中收掉一类「界面/结果与真实状态对不上」的问题——
> 命令秒退时首次返回空输出、工具失败却留下空快照、回滚未成功却提示成功、取消任务后仍可被批准执行、
> 定时任务到达上限仍显示启用、刷新会话后系统提示变成 AI 气泡。同时给桌面工具补了免坐标语义动作。
> 无数据库结构变更。

### 🛠 修复：命令工具输出竞态与提示口径

- **秒退命令首次返回「（无输出）」**：`echo a & echo b` 这类命令进程先退出，读取线程还没读完管道，首次返回读到 0 行，稍后 `logs` 却有完整输出。现在进程退出后先等读取线程收尾（判定依据改读线程结束才置位的 finished 标记，上限 1 秒），避免模型误判命令没产出而白重跑。
- **提示口径对齐**：后台等待提示从固定「最多等 N 秒」改为按命令类型给出窗口（编译/依赖类命令单独提示）；转后台返回的尾部行数 15→50，失败输出关键行后附尾部 30→100，`logs` 默认尾部 50→200（`tail=0` 取全量），工具描述与文档同步。

### 🧰 修复：工具调用失败处理与快照一致性

- **tool_calls 缺 `function.name`**：此前返回 null 被跳过，最终给模型补一条「任务在工具返回前被中断」，把结构错误误导成网络中断、模型会重试同样的错误结构。现在直接返回明确错误（toolCallId 已校验有效，可正常配对回传）。
- **空快照进入回滚列表**：快照必须在执行前创建，但工具可能一个字节没改就失败（参数错误 / edit 原文未匹配 / 权限被拒），这种快照会以「本轮改了这个文件」出现却没有 diff。现在工具业务失败或抛异常时尝试丢弃「当前内容与备份完全一致」的空快照；同一轮已有成功修改时内容不等，照常保留。
- **回滚部分失败仍提示成功**：原实现无条件把快照标成「已回滚」并返回 true，实际有文件没恢复（备份丢失 / 定位失败），用户失去察觉机会。现在统计失败数，有失败即返回 false 并如实记录日志。
- **缺参自动修复提示被判成功**：提示文案以「🔧」开头，状态推导认不出失败前缀，这条「什么都没执行」的提示会显示绿标、漏记成长体系。开头改为「【参数缺失】」。
- **桌面 / Git 动作推断**：合并后的 `desktop` 工具传 `actions` 数组会被误判缺 action、无参截图也被拦；推断表只有旧名 `desktop_control`。现在两个名字都识别，`desktop` 无参视为截图。`git` 工具补动作推断，只推断无副作用的读操作（status / show / log / diff），写操作一律交给提示纠正。

### 🔐 修复：任务取消与授权等待

- **取消后仍可被「批准」执行**：取消只把任务标记 cancelled，等待授权的 future 还在待处理问题表里，用户之后点「批准」会让已取消任务继续执行受限工具。现在取消时清理该会话全部待确认问题，`agent_task` 的 pending 字段一并清空。
- **按 uuid 精确清除**：旧清除逻辑按「最新 running 任务」定位，旧任务超时清理时会误清新任务刚写入的待确认问题（用户刷新后看不到本该弹出的审批框）。新增按 uuid 精确匹配的清除方法，工具循环里三处授权 / 迭代等待出口全部改用。
- **子Agent 原子占位**：入口 containsKey 检查在锁外，并发（模型重试 / 并行 tool_calls）会双通过，后写覆盖前写导致先调用方永久等待。改用 putIfAbsent，重复 ID 直接报错。
- **子Agent 等待授权被中断**：InterruptedException 被通用 catch 吞掉且不复位中断标志，下一轮 isInterrupted 检查不再命中，取消形同虚设、孤儿线程继续跑完整工具循环。现在单独捕获、复位标志并返回明确结果。

### 🧠 修复：上下文压缩与历史一致性

- **手动压缩永久「压缩中」**：提交被线程池拒绝时，异常从提交点抛出，而释放会话锁的代码在任务 lambda 里，永远不会执行——该会话此后手动与自动压缩全被挡，只能重启。现在捕获拒绝异常并释放锁（异步预压缩路径此前已修，本方法漏了）。
- **压缩点与 DB 水位线错位**：内存侧定位「倒数第 N 条 user」只判 role，把系统注入块（desktop_inject / supplement_inject / inject_summary）也算成真实提问；DB 侧查询已排除它们。现在内存侧按同样的排除清单过滤，子Agent 汇总注入补打 inject_summary 标记（出站前统一剥除）。
- **删除轮次后水位线失效**：重生成某一轮会删掉该轮及之后的消息，若压缩水位线落在被删区间内，它会大于剩余消息最大 id → 模型只能拿到系统提示（用户侧表现为「AI 忘了一切」）。现在水位线 >= 删除起点时清掉该会话压缩记录，回到未压缩状态；同时清理该轮的子Agent 日志，避免子Agent 面板留下打不开的幽灵条目。
- **分页口径**：`inject_summary` 这类系统拼装的 user 消息不再算作一轮起点（此前会占掉一个 offset，导致每页可见的真实问答少一轮）。

### ⏱ 修复：定时任务

- **到达执行次数上限自动停用**：前端编辑抽屉承诺「达到上限后任务自动停用」，旧实现只靠查询条件过滤，状态一直显示「已启用」——任务永远不再执行，页面却看不出原因。现在定时触发与手动执行后都判断上限并置为停用。
- **更新接口覆盖未传字段**：UPDATE 语句对所有字段无条件覆盖，只改名字 / 指令时传 null 会把 execute_time 写成 NULL，任务随即被判为「已到期」，下一轮扫描额外执行一次。现在用库里原值回填未传字段（部分更新语义）。
- **cron 只接受 6 位**：调度端不支持 7 位（含年），旧实现放行会导致任务创建成功、到点解析失败被静默停用，且 execute_time 为空会先白跑一次 AI。

### 🖥 修复：进程管理与 MCP

- **后台进程输出串流 / 误标已退出**：读线程此前引用字段 runningProcess / pid，stop 后再 start 时旧线程会读到新进程的输入流（输出串到新会话），或在旧进程结束后把新进程误标为已退出。改为启动时局部快照，收尾只对自己持有的进程生效。
- **stop 留下孤儿进程**：外壳进程已退出但子孙进程仍存活时 isAlive() 为 false，旧实现把清理包在 if 里，真正持有端口的 java 进程成为永久孤儿。现在只要本次确实启动过进程就执行杀树；并新增应用关闭钩子（此前应用退出后 npm run dev 等进程继续占端口）。pid 用后清零，避免重复 stop 误杀被系统复用的 PID。
- **MCP 刷新失败丢工具**：刷新是「先注销旧工具、再重连注册」，重连失败会让该服务器工具全部消失。现在失败补一次重试，仍失败打明确日志（避免用户以为「刷新成功但工具没了」）。

### 🎨 修复：前端显示

- **任务看板停在旧版本**：结构化结果通道用展示用截断副本解析任务清单，任务 JSON 超过尾部保留区时标记被切断、解析失败，看板不更新（八九个任务就能撞上）。改为与文本通道、历史回放一致，用未截断原文解析。
- **刷新后系统提示变 AI 气泡**：分组阶段把项目说明书提示转成 notice 角色，但映射层把所有非 user 一律写成 assistant——刷新 / 切回会话后，「已读取项目说明书」变成一条带模型标签和 Agent 头像的 AI 回复。现在 notice 原样透传（组件本就有专门渲染）。

### ✨ 新增：桌面工具免坐标语义动作

- `desktop` 新增 `hover` / `click_element` / `set_value` / `focus_element` 四个动作：元素编号取自最近一次截图输出的【元素清单】，按名称兜底查找，支持控件类型过滤；`hover` 可设等待毫秒数（等 tooltip 出现后自动截图）与是否自动截图。动作枚举与参数同步进工具 schema 与提示词。

### 📝 文档与提示词同步

- `docs/TOOL_SYSTEM`（中英）：命令工具转后台返回尾部行数、logs 默认值、失败输出治理口径。
- `code_agent_prompt.txt`：命令链语法说明（单独 `&` 会降级到 cmd 执行）、logs 默认 200 行、git 动作全集、fork 上下文继承口径、desktop 语义动作、execute_sql LIMIT 说明。
- 命令环境探针：Windows 命令链说明改为「单独 & 会被识别并降级到 cmd 执行（命令需 cmd 兼容）」，与真实行为一致。
- 14 个工具类的参数描述统一「必填 / 可选」表述。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、`electron/package.json`（版本 + `code-craft-4.7.3.jar`）与 `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 个文件 37 处：README 中英徽章、BUILD_AND_RUN 中英打包示例、说明书文档头（架构 / 上下文 / DeepSeek 服务 / Provider / 工具 / P2P / 快照 / MCP / FAQ）、DEV_QUICKREF 与 RELEASE_CHECKLIST 打包示例。
- 已排除的误伤点：`pom.xml` 第三方依赖版本、两个 lockfile 的依赖版本（含 `pinia-plugin-persistedstate 4.7.1`）、历史 CHANGELOG 条目，均未改动。

### ⬆️ 升级说明

- 本次包含后端与前端改动，**无数据库结构变更**。
- 覆盖安装或重启后端生效；已取消任务的残留审批框刷新后不再出现。

---

## [4.7.2] - 2026-12-07

> **命令工具健壮性与成本口径修正**：这一版把 Windows 命令执行链路上几类「预检说能跑、执行却报错」
> 的边界一次收干净——相对路径按命令 cwd 解析、显式 cmd /c 直通、单独 & 命令链降级、批处理脚本参数
> 与裸脚本路由；同时修正成本面板把「有 usage 的请求数」叫作「轮」的误导文案。无数据库结构变更。

### 🛠 修复：Windows 命令执行的多处边界

- **显式 `cmd /c` 直通**：此前会被再包一层 PowerShell，PowerShell 5.1 二次解析引号（`\"` 被吞、`&` 被当运算符），SSH / kubectl 这类多层引号命令直接失败。现在检测到 `cmd /c` / `cmd.exe /C` 就把命令体原样交给 cmd，不再二次包装。
- **单独 `&` 命令链**：PowerShell 里 `&` 是调用运算符，`echo A & echo B` 会被解析成「调用 echo A，再执行 echo B」。现在识别「前后空白 + 前一个非空白字符不是 `; | ( { =`」的单独 `&` 并降级 cmd；`&&` / `||` 仍降级，引号内 `&&`、URL `?a=1&b=2`、`& "C:/App/app.exe"` 不误伤。
- **相对路径预检按命令 cwd 解析**：此前 `target/xxx.bat` 用 JVM 当前目录（桌面端是 CodeCraft runtime）解析，明明在项目根却报「文件不存在」。现在按命令自己的 `cwd` 解析；Windows 裸文件名会补 `.bat/.cmd/.exe` 检查；引号包裹的路径保留原始反斜杠，`"C:\Program Files\foo.bat"` 不再被 tokenize 吞掉 `\`。
- **批处理脚本路由**：`mvn.cmd` 等批处理带 `-Dkey=value` 时直通 cmd，避开 PowerShell 把 `-Dexec.mainClass=abc` 拆成 `-Dexec` + `.mainClass=abc` 的坑；裸 `bare.bat` / `mvnw` 也直通 cmd（PowerShell 不搜 cwd，会报 CommandNotFoundException）；显式路径（`sub/foo.bat`）保持原 Shell，避免 cmd 把正斜杠当开关。
- **cmd 路径归一化**：cmd 路由时只把首 token（以 `.bat/.cmd` 结尾）的 `/` 转成 `\`，不动引号和参数；`sub/mvnw.bat -Dfoo=bar` 可正常执行。
- **环境卡同步**：命令环境说明改为「PowerShell 5.1 不支持命令链（&&、||、单独 &）」「PowerShell 7 单独 & 是调用运算符」，避免模型再写出必然降级的命令。
- **回归**：`CommandUtilsShellCommandTest` 51/51（含真实进程断言）、`CommandToolRelativePathTest` 8/8、`CommandNeverEndingTest` 26/26、`CommandToolBackgroundTest` 13/13。

### 📊 修正：成本面板的请求次数口径

- **问题**：聊天页底部把 `requestCount` 显示成「84 轮」，悬浮说明写「工具循环共发起 84 次请求」；但它的真实含义是 **有 usage 的模型请求数**——一轮用户提问可能发起 88 次请求，其中 4 次没拿到 usage 帧，按设计不落库，于是显示 84。
- **改法**：徽标从「84 轮」改为「84 次请求」；悬浮说明改为「本轮 84 次模型请求计入成本统计（未返回 usage 的请求不计入）」；输入框会话级说明同步；类型与 VO 注释同步为「有 usage 的请求次数」。
- **为什么不能直接补成 88**：`persistTokenUsageSafely` 在 `snapshot == null` 时只做 token 估算校准、不落库，避免估算值污染真实账单；要显示 88 需要另做请求级计数或补一条 usage_missing 记录，属于后续数据口径改造。
- **影响**：只改文案与注释，不改统计和金额；成本金额仍是「有 usage 请求」的估算，未取到 usage 的请求金额未计入。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.7.2.jar`）与 `package-lock.json`（头部 2 处）、
  `CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 22 个文件 30 处：README 中英徽章、说明书文档头（架构 / 上下文 / DeepSeek 服务 / Provider /
  工具 / P2P / 快照 / MCP / FAQ）、DEV_QUICKREF 与 RELEASE_CHECKLIST 打包示例。
- 已排除的误伤点：`pom.xml` 第三方依赖版本、两个 lockfile 的依赖版本（含 `pinia-plugin-persistedstate 4.7.1`）、历史 CHANGELOG 条目，均未改动。

### ⬆️ 升级说明

- 本次包含后端与前端改动，**无数据库结构变更**；前端产物已重建到 `v3-static`。
- 覆盖安装或重启后端生效；命令工具行为变化：显式路径保持原 Shell，裸批处理脚本与批处理 `-Dk=v` 走 cmd。

---

## [4.7.1] - 2026-12-07

> **工具卡片去重与目录选择修复**：上一版对「同一次工具调用显示两次」只补了认领逻辑，
> 这次找到真正的形态差异——两路数据正文前缀天然不同，指纹永远对不上；改为统一剥离展示包装。
> 同时修掉目录选择框面包屑拼路径漏分隔符（点上级目录报错）的问题。纯前端改动。

### 🧩 修复：同一次工具调用仍然显示两次（4.7.0 未修净）

- **为什么上一版没修好**：后端对同一次调用发两份数据——结构化结果的内容是干净正文，
  文本包装的正文前多一行 `> **工具名**`。上一版只在结果侧加了「工具名 + 内容指纹」认领，
  但两路文本的前 200 字符天然不同，认领永远失败，于是两份各建一张卡片。
  实测：一轮只调用了 6 次工具，界面显示「12 个工具调用」，且每对相邻。
- **核验方式**：先查数据库——该轮库里只有 6 条工具结果，数据本身没有重复，
  说明翻倍发生在前端渲染层，而不是后端重复执行。
- **做法**：新增统一的包装拆分函数，剥离 `> **工具名**` 标题行后只留正文；
  实时流的文本包装分支、结构化结果的指纹认领、历史消息映射三处都先剥离再比对 / 存储。
- **顺带修掉两个同源问题**：历史工具卡片的详情不再把工具名重复显示一遍；
  历史失败状态推断也不再被名字行挡住（此前首行是名字行，错误前缀永远匹配不到）。
- **回归断言**：新增 4 条（含「不剥离则指纹必然不同」的反向锁），工具渲染回归 43 条全过。

### 📁 修复：目录选择框面包屑点上级目录报错

- **真因**：面包屑按层级拼路径时只给第一段补了分隔符——`C:/work` 与 `IdeaProjects` 直接相接，
  拼成 `C:/workIdeaProjects`，点上级实际请求的是不存在的路径。
- **做法**：改为「逐段 join 后再补前缀」，不在循环里手写斜杠。
  中途还发现第一版补斜杠会让盘符段出现双斜杠（`C://work`），最终用 join 同时规避
  「少斜杠」与「双斜杠」两种形态；Windows 盘符段仍保留尾斜杠，否则后端会当成相对路径。
- **验证**：12 项路径断言全过（Windows / Unix / 盘符根 / 深路径 / 尾斜杠 / 空值）。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.7.1.jar`）与 `package-lock.json`（头部 2 处）、
  `CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 23 个文件 31 处：README 中英徽章、说明书文档头（架构 / 上下文 / DeepSeek 服务 / Provider /
  工具 / P2P / 快照 / MCP）、FAQ 版本示例、DEV_QUICKREF 与 RELEASE_CHECKLIST 打包示例。
- 已排除的误伤点：`pom.xml` 第三方依赖版本、两个 lockfile 的依赖版本、历史 CHANGELOG 条目，均未改动。

### ⬆️ 升级说明

- 本次**只有前端改动**，无后端代码与数据库结构变更；前端产物已随包重建（`v3-static`）。
- 覆盖安装或重启应用即可；已经渲染出来的重复卡片刷新页面后会按数据库恢复为正确条数。

---

## [4.7.0] - 2026-12-07

> **命令环境自适应版本**：把「这台机器该写哪种 shell 命令」从模型的猜测变成事实——启动时探测一次
> 命令解释器、命令链支持情况、变量语法与常用 Unix 命令可用性，压缩成一段固定文本拼在命令工具描述末尾，
> 同时保住 prompt 前缀缓存不被逐轮改写；顺手修掉工具卡片的四处显示问题（同一调用显示两次、
> 网络检测把失败站点算成成功、编辑结果恒显示 +0 -0、缺字段被当成 0）。

### 🖥 新增：命令执行环境卡

- **问题**：模型写命令时不知道当前是 PowerShell 5.1（不支持 `&&`）、Git Bash 还是 cmd，
  变量语法 `$env:NAME` / `%NAME%` / `$NAME` 也靠猜；猜错就是执行失败外加一轮重试。
- **做法**：新增环境服务，启动时探测一次——系统名与版本、命令解释器、命令链是否支持 `&&` 与 `||`、
  变量语法、grep / head / awk / sed 是否存在、路径引号规则、多段命令与远程执行的建议——生成约 600 字符
  的固定文本，由命令工具拼到描述末尾。
- **为什么只在启动时生成一次**：工具描述随每轮请求发送，是 prompt 的稳定前缀；内容一旦变化
  （时间戳、随机顺序、动态数值），整个 tools 前缀的缓存就失效，每轮都要按全价重算。
  因此绝不把动态内容放进描述，探测结果在会话内固定不变。
- **为什么放工具描述而不是系统提示词**：环境信息只在「写命令」这个决策点有用，放在命令工具自己的描述里
  最贴近决策点，也不会给其他工具的对话增加无关 token。
- **复用同一套 PATH 探测**：把 shell 服务里原有的私有搜索方法公开，环境卡直接复用，
  不在别处再写第二份不一致的实现；顺带修正 Windows 判定改用 `startsWith` 而非 `contains`
  （某些平台的 JVM 会把系统名报成 `Darwin`，包含 win 会误判成 Windows）。
- 命令参数描述同步改为「按工具描述末尾【当前执行环境】的 shell 语义编写」；三个自检类适配构造器，
  并新增环境卡自检。

### 🧩 修复：同一条工具调用显示两次

- **真因**：结构化结果事件到达时先按调用 ID 找卡片，找不到再按「工具名 + 运行中」兜底；
  但文本包装可能先于结构化结果到达（或调用 ID 缺失），此时卡片已按另一条分支建过——
  兜底条件不成立，于是又新建一张，同一份结果渲染成两张卡。
- **做法**：再加一层「工具名 + 内容指纹（前 200 字符）」认领，从后往前找最近一条匹配，
  避免把历史中同名同内容的旧卡片覆盖掉。

### 🔍 修复：网络检测把失败站点算成成功

- **真因**：统计用「包含『可达』」计数，而「不可达」里也含「可达」，失败站点被算成成功；
  总数又用 markdown 列表符统计，而实际输出是两空格缩进的 emoji 行，总数恒为 0，徽章整个不显示。
- **做法**：按「✅ / ❌ + 可达 / 不可达 + 地址」的结构识别站点行；可达只数 ✅ 且不含「不可达」；
  单目标检测没有站点列表时改用「状态」行做徽章；目标字段兼容两种键名。

### 🔢 修复：编辑结果恒显示 +0 -0

- **真因有两处**：① 数值抽取把清洗后的空串喂给 `Number`，得到 0——缺增删行数的工具会显示成「+0 -0」；
  ② 编辑工具的三条写入路径（批量 / 精确 / 宽松匹配）此前不输出结构化 diff，前端拿不到行数，
  徽章与「改动统计」只能显示 0。
- **做法**：空串直接返回「无值」而不是 0；三条编辑路径补齐结构化 diff，且**只对替换片段做 diff**——
  整文件 LCS 是 O(n×m)，万行级文件会吃几百 MB 内存甚至 OOM。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json` 与 `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.7.0.jar`）与 `package-lock.json`（头部 2 处）、
  `CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 个文件 31 处：README 中英徽章、9 个说明书文档头、DEV_QUICKREF 与 RELEASE_CHECKLIST 打包示例、
  FAQ 版本示例。
- **同时补齐历史遗漏**：BUILD_AND_RUN_EN、FAQ_EN、MCP_SYSTEM、P2P_SYSTEM（中英）、SNAPSHOT_SYSTEM（中英）
  的版本头还停在 4.6.3 或更早，本次一并对齐到 4.7.0 并更新复核日期。
- 已排除的误伤点：`pom.xml` 的第三方依赖版本、两个 lockfile 里的依赖版本、历史 CHANGELOG 条目，均未改动。

### ⬆️ 升级说明

- 有后端改动（新增环境服务、命令工具描述与构造器签名），**需重启后端**；前端产物已随包重建（`v3-static`）。
- 无数据库结构变更，覆盖安装即可。
- **注意（缓存成本）**：命令工具描述变长，活跃会话在升级后第一次请求会重建 tools 前缀缓存，
  这一次较贵，之后恢复稳定，属预期行为。

---

## [4.6.3] - 2026-12-07

> **工具状态与文档预览版本**：把工具卡片的成败从「猜文本」改成「读结构化状态」，
> 补齐 24 个工具的渲染策略与历史消息回放；编辑器内嵌 Markdown 三态预览（源码 / 对照 / 仅预览），
> 顺手修掉代码块折叠被流式重渲染冲掉、批量编辑被判成「写入」、文件树切目录后高亮不重算等问题。

### 🧩 工具卡片：状态由后端说事实

- **成败不再靠首行正则猜**：后端新增结果状态派生（成功 / 失败 / 已取消），判据覆盖固定错误前缀、
  ❌ 与「错误：」两种工具自有前缀、【标题含失败词】（匹配失败 / 格式不支持 / 安全拦截等）、
  双层标题（错误类型 + 真实原因）、以及命令退出码。
- **命令退出码只认首行「执行命令」**：读文件或看服务日志时正文里恰好回显命令与失败退出码，
  不会再被当成命令失败；反过来退出码非 0 但输出不带错误前缀的命令也能正确判失败。
- **新增结构化结果事件**：工具结果额外带调用 ID、状态、动作与展示元数据；前端按调用 ID 归并，
  同名工具连续调用不再错配。工具调用开始事件新增结构化调用数组，并修复摘要与工具列表不等长
  导致「从第一个无摘要工具起后面全部错位」的老问题。
- **五态展示**：成功 / 执行中 / 失败 / 已取消 / 未返回。流结束时仍没收到的结果显示「未返回」，
  而不是标红失败——工具可能已正常执行完，只是结果没送达（中止 / 断连 / 拒绝授权）。

### 🗂 工具渲染策略化

- 前端工具渲染拆成领域模型 + 公共工具 + 策略注册表 + 9 个策略文件，覆盖 24 个内置工具与 MCP 兜底；
  卡片按模型渲染（diff / 终端 / 列表 / 表格 / 任务清单 / 错误卡 / 图片）。
- **历史消息回放**：旧消息只有文本，用与后端同源的错误前缀表推断成败，修掉「任意方括号开头就判失败」
  导致任务台账、项目结构、最终答复被标红的问题；取消类结果会显示「已取消」而不是「已完成」。
- **工具来源接入注册表**：MCP 工具名可由用户自定义前缀，靠名字猜必然错；现由注册表下发来源，
  MCP 工具走专属渲染策略；注册表同时下发错误前缀表，前端本地常量只作加载失败时兜底。

### 📄 Markdown 预览

- 编辑器内嵌三态：源码 / 左右对照 / 仅预览，Ctrl+Alt+P 循环切换，偏好随设置持久化。
- **窄面板只降级展示、不改偏好**：面板不足 500px 时对照临时改为仅预览并提示，用户把面板拖宽后自动恢复，
  不再出现「拖宽后再也回不到对照」。
- **文档渲染器**：顶层块带源码行号供双向滚动同步；frontmatter 折叠但用等量空行占位保持行号；
  本地图片经鉴权接口转 blob 显示；外链新窗口打开；本地链接改为数据属性由组件接管，
  避免 Electron 里点一下把整个应用导航走。
- **预览链接边界校验**：打开前先消解路径里的 `..` 再判断是否在工作区内，`../../x` 这类越界链接会被拦下。

### 🎛 代码块与命令条

- 代码块新增头部（语言 / 行数 / 复制 / 收起），超过 16 行或 1200 字符可折叠；
  折叠状态按内容指纹记忆，流式回答反复重渲染不会把用户收起的块弹开。
- 单行 shell 命令改为命令条并配一键复制，长命令不再靠横向滚动阅读。

### 🐛 其它修复

- **文件树切目录后高亮不重算**：路径归一化加缓存时漏掉了对工作目录的依赖，换 Agent / 切目录后
  高亮与未保存小点还按旧根计算；现缓存命中也会建立依赖，并在目录变化时清空缓存。
- **拖拽分隔条的监听残留**：拖拽中关闭标签页会留下全局监听并继续写设置；现统一在卸载时清理，
  并加了指针捕获，指针拖出窗口也能正常收尾。
- **批量编辑被判成「写入」**：展示元数据生成只识别单处编辑参数，批量编辑（edits 数组）会被标成写入文件；
  现能正确识别批量编辑。
- 清理两处已无调用的旧事件包装方法（约 60 行）与错位注释。
- **macOS 上命令退出码可能被判成 -1**：输出流读到结尾时会先落一次退出码，而 macOS 的管道关闭
  早于系统把退出码交回进程，此时取码失败会被缓存成 -1 —— echo 这种秒退命令也会报「退出码：-1」，
  直接导致 macOS arm64 的 CI 必然失败（T1.1 断言退出码 0 不成立）。现改为限时等一次真实退出，
  取不到就留空而不是固化 -1；Linux/Windows 时序不同，此前一直未暴露。

### 🔢 版本号同步

- `pom.xml`、`frontend-v3/package.json` 与 `package-lock.json`、`electron/package.json` 与 `package-lock.json`、
  两个 README 徽章、MCP Server 版本常量、9 个说明书文档头与打包命令示例、FAQ 版本示例。
- **同时补齐上版遗漏**：MCP Server 版本常量与 Electron 的 jar 引用（还停在 4.6.1）、文档版本头（还停在 4.6.0）。

### ⬆️ 升级说明

- 有后端改动（工具状态判据、展示元数据），**需重启后端**；前端产物已随包重建（`v3-static`）。
- 无数据库结构变更，覆盖安装即可。

---

## [4.6.2] - 2026-12-06

> **安全加固与调度增强版本**：堵住桌面壳的三处越权通道、修复一处会让构建永久卡死的缺陷、
> 收敛并发与事务的四处静默失效，补齐 MCP 入站认证与三个索引，把「重置所有数据」改成名副其实，
> 最后给周期任务加上「复用上次会话」开关。

### 🔒 安全：桌面壳的三处越权通道

- **网页标签页能继承 Node 能力**：主窗口允许嵌入网页，但子页面继承了预加载脚本与 Node 能力 ——
  等于把「执行任意命令」交给了任何被打开的网页。现移除子页面预加载脚本、关闭 Node 与再嵌套能力，
  只放行普通 http/https 地址，本地文件与脚本协议一律拒绝。
- **「用系统默认程序打开」会真的执行可执行文件**：该通道原先只校验路径存在，模型传入 `.exe` / `.bat` /
  `.ps1` / `.msi` / `.reg` 就会被系统执行。现按扩展名拦截可执行与脚本类文件（`.js` / `.py` / `.txt` 仍放行）。
- **终端可以起任意程序当 shell**：创建终端会话时界面可传任意程序路径，只校验目录存在。现收为白名单
  （命令提示符、两个 PowerShell、bash/zsh/sh），且只取文件名由系统自行解析，防止同名伪装的可执行文件。

### 🔒 安全：MCP 入站认证

- **未配令牌时服务对所有来源开放**：MCP 服务端（供 Claude Desktop / Cursor 等调用）此前未配令牌即完全开放。
  现改为未配令牌只允许本机访问，外部来源返回 403 并提示配置令牌；服务未启用时不注册认证过滤器。
- 启动日志把「认证未开启」改为「未配置（仅本机可访问）」，并对远程访问场景额外告警。
- 回环判定补齐 IPv6 映射地址（`::ffff:127.0.0.1`），双栈环境下本机请求不再被误判为外部。

### 🐛 修复：构建可能永久卡死

- **自检套件先读完输出、再判超时**：读输出这件事本身会一直等，子进程挂住时超时判断根本没有机会执行。
  实测同一份代码两次卡死 8 分钟以上（上一回只要 53 秒），CI 上命中会一直等到 6 小时上限。
  现改为另开线程读输出、主线程只负责带超时等待，并在构建配置里补 15 分钟进程级兜底。
- 改成分块读取后中文输出出现乱码（字符被切在块边界）：改用字符流，解码器自动处理跨块字符。

### 🐛 修复：并发与事务的静默失效

- **子 Agent 跑满时结果收集 100% 失败**：收集任务与业务共用同一个 20 槽线程池，满员时提交必被拒。
  现独立为弹性线程池（最多 32 个等待线程、空闲 60 秒回收），池满时降级为当前线程串行收。
- **压缩线程池无界排队**：请求一多就排队，且排队被误报成「正在压缩」。改为有界 + 队列满显式拒绝，
  拒绝时释放会话锁 —— 否则该会话会永久失去自动压缩能力。
- **定时任务的三个写操作实际无事务**：注解因同类内部调用而失效。典型故障是「会话建好了但执行时间没推进」，
  30 秒后扫描器又认定该任务到期，重复建会话重复跑。现改为显式事务模板，AI 触发留在事务外。
- 删除一个从未提交过任务的线程池，其「池满让提交者自己跑」的拒绝策略与子 Agent 模块的既定规则相反；
  评委扩容计数超过一千条时不再整体清空（会清掉其他正在运行会话的额度），改为只清无后台任务的残留条目。

### 🐛 修复：数据与索引

- **补三个索引**：按轮查消息 / 删某轮之后的消息（会话 id 前缀）、云端文件清单按服务商标识、定时任务到期扫描。
  新增自检在内存库上真实执行建库脚本，再到系统表确认三个索引确实建出，防止建库脚本的容错执行吞掉错误。
- **「重置所有数据」名不符实**：原先只清 15 张表 —— MCP 服务器配置、数据库连接、踩坑经验、文件资产都不清；
  且清了配置表却不断开已连接的 MCP 客户端，模型仍能调用已删除的工具。现清空范围扩到 22 张表、
  断开全部 MCP 连接并注销工具、清空七个磁盘目录，与「数据导出」的口径对齐。
- **重置承诺的「整体回滚」兑现不了**：清表与重置自增挤在同一循环，而重置自增属隐式提交，每张表提交一次。
  最坏情况是「大部分业务表已清空但默认管理员没重建」，用户重开应用无法登录。现拆成三段：
  清表 + 重建出厂数据在事务内，重置自增与文件删除移到事务外（失败只告警）。

### ✨ 新功能：周期任务可复用上次会话

- 创建 / 编辑周期任务时新增「复用上次会话」开关（一次性任务不显示）。
  **开启**：每次执行接着上次那个会话继续，Agent 能看到之前的执行记录 —— 适合「看看这周有什么变化」；
  **关闭（默认）**：每次新建独立会话，互不影响 —— 适合「每天生成一份日报」。默认关闭，既有任务行为不变。
- 复用的四个前置条件缺一不可：开关已开、是周期任务、上次会话还在、上次会话当前没有活跃任务。
  最后一条是因为定时链路启动时会先取消该会话的旧任务再启动新的 —— 不拦的话会打断上一次未完成的执行，
  或用户正在该会话里的对话。宁可本次新建会话丢上下文，也不能打断正在执行的事。
- 列表页会给开启了复用的任务标注「复用会话」。

### 🐛 修复：流式连接断了不会自动重连

- 任务恢复流增加自动重连（最多 3 次，间隔 1 / 2 / 4 秒）。每次重连前先查后端任务状态与最新事件序号，
  以最新序号为游标只拉增量，避免重复显示与重复弹审批；断线期间丢失的过程事件由数据库历史兜底。
- 三道刹车：用户主动停止立即退出、任务已结束不再重连、重试 3 次失败后停止并记日志。
- **关键细节**：状态查询接口内部会吞掉网络异常并返回「没有活跃任务」，直接采信会导致断网时误判任务已结束、
  重连等于没做。现给查询加「本次探测是否成功」标记，只有真正拿到后端响应才认为任务结束。

### 🧪 工程化

- 自检套件 72 项，本版新增「索引存在性」校验（在真实建库脚本上验证，不依赖代码自查）。

## [4.6.1] - 2026-12-06

> **缺陷修复与体验打磨版本**：修复 8 个会真的坏功能的缺陷（命令乱码、线程池重入、压缩一致性、
> Office 回滚、分页兜底、进程管理、日志泄露凭证、导航拦截可绕过），收敛 10 处用户可感知的粗糙，
> 并把前端类型检查接进构建、自检套件改为按能力筛选。

### 🐛 修复：会真的坏功能的 8 个缺陷

- **中文 Windows 下命令输出乱码**：原先给命令加 `chcp 65001` 前缀，但读取端按系统代码页解码 ——
  输出方与解码方走向不同编码，必然乱码。现移除该前缀，全链路统一按系统代码页，并留了防回退注释。
- **工具循环的重入没切线程池**（十一处）：循环守卫里的上下文压缩是同步 LLM 调用（超时 20~60 秒）、
  子 Agent 汇总等待最长 300 秒。这些阻塞若发生在 reactor 的 IO 线程上，**该线程承载的所有会话一起停摆**，
  表现为「回复已结束，既不吐 token 也不调工具」。改为在工具循环入口统一切到弹性线程池，
  后续新增重入点也不会再漏。
- **压缩的内存态与数据库重建态不一致**：压缩后重建上下文与内存中的结果对不上（旧摘要去留、
  水位线推进不一致），表现为刷新页面后上下文长度「自己变化」。现在两者由同一份逻辑产出。
- **Office 编辑后无法回滚**：`word_edit` / `excel_edit` 原先既不建快照也不算 diff ——
  用户改坏 .docx / .xlsx 时发现没有快照可回，而工具描述里明明承诺了「每次修改前自动创建快照」。
  根因是执行器按工具名硬编码判断，现改为在工具注解上声明 `modifiesFiles`。
- **消息分页的兜底分支没有上限**：会话的用户提问不足一页时，起点为空，查询退化成「取游标之前全部消息」——
  长工具循环会话（单个任务可产生上万条消息）首屏会一次读取几十 MB。现改为从尾部倒序取最近 2000 条。
- **进程管理的三处边界**：① 超时强杀只终止外壳进程，`mvn` 的子进程成孤儿继续跑、占端口、写坏产物；
  ② 输出读到 1MB 就停止读取，管道缓冲写满后反过来阻塞子进程，表现为「命令超时」但真实原因是卡住；
  ③ 应用退出不清理后台进程，留下幽灵服务。三处统一为「终止整棵进程树」+「继续读但丢弃」+「退出钩子批量清理」。
- **命令结果被裁剪后模型拿不到编号**：工具结果的裁剪（2 万字符）比 1MB 早得多，模型看到的是
  「输出被裁剪 + 一句『用日志功能带任务编号回看』」，手里却没有那个编号 —— 照着调只会拿到「参数缺失」，
  白烧一轮。现在结果恒定输出编号，续读指引也改成不会再次超预算的分段参数。
- **注销日志打印完整凭证**：token 等同密码，而日志是本产品最常被分享出去的东西（用户排障会截图、
  粘贴到对话里，甚至直接发给模型分析）。现只打印前缀与长度。

### 🔒 安全：两处可被绕过的判断

- **主窗口导航拦截用字符串前缀比较**：`http://127.0.0.1:8084.evil.com` 因为以应用地址开头被判定为
  「自己人」，主窗口可被替换成第三方页面。现改为比较 origin（协议 + 主机 + 端口），解析失败一律按外部处理。
- **注销日志**（同上，归入缺陷但安全性影响更重）。

### ✨ 体验：10 处用户能感知的粗糙

- 图片附件用完不释放（反复粘贴截图后越来越卡）：现在按来源区分 —— 自己创建的释放、文件库缓存的绝不碰。
- 手动触发压缩失败时**没有任何提示**，按钮闪一下恢复原样：现弹错误提示。
- 压缩详情轮询在页面关闭后继续跑（最长 5 分钟）：新增「已卸载」标志，续约前再确认一次。
- 聊天页贴底监听每收到一个分片就重算一次滚动：加 80ms 节流，并在流式收尾补一次，保证停在真正底部。
- 请求层超时在「调用方传了取消信号」时完全失效（闹钟照响、请求纹丝不动）：改为合并两个信号，谁先触发都算数。
- 后端返回非 JSON（SPA 回退页 / 代理错误页）时，用户看到 `Unexpected token '<'`：现给可读错误。
- 快照把 UTF-16 编码的纯文本误判成二进制，静默丢掉「改了几行」统计：按 BOM 先行识别。
- 命令结果里任务编号与续读指引重复出现两遍：尾部只报行数。
- 服务层返回结构异常（`null` / 数组）时又变回技术黑话：补结构校验。

### 🎨 界面：两个浮层

- **智能体协作面板此前没有任何样式** —— 模板里写了二十多个类名，样式表里一条对应规则都没有，
  渲染成裸 div、内容直接压在聊天记录上。现补齐完整样式（定位/底色/圆角/阴影全部对齐任务浮层），
  并把 Tab 改成分段式控件。
- **协作面板默认标签页**：子 Agent 执行期间点开看到的是「还没有跨智能体委托」。现改为
  「有子 Agent 在执行或排队 → 默认打开子 Agent 页」。
- **上下文用量面板**：按钮被说明文字挤到折行、进度条过细、面板偏窄，一并调整。

### ⚠️ 行为变更（需要知晓）

- **写类工具统一解除「只能在项目内」的限制**：文件写入、Office 编辑、命令执行三个工具的路径口径对齐。
  理由是本产品定位为通用 Agent，工作目录是参考目录而非操作边界 —— 用户说「改一下桌面那份台账」时，
  不该因为换了工具就给出相反答案。**补偿措施**：项目外操作会在结果末尾显式标注，
  命令工具同时补上路径敏感标记（手动模式下弹窗确认）。
  **代价**：项目外文件不创建代码快照，改动无法通过回滚恢复 —— 标注文案已写明这一点。

### 🧪 工程化

- **自检套件改为按能力筛选**：此前无条件收集测试目录下所有 `.java` 并用 `java -cp … 类名` 启动，
  隐含要求每个测试类都有 `main`。按常规写的 JUnit 测试会被当成自检程序启动、报「找不到主方法」，
  构建失败且报错看不出真因。现用反射检查是否有 `public static void main`，没有的交由 surefire 自己跑。
- **前端类型检查接进构建**：此前只跑后端打包 + 前端转译，而转译不做类型检查 —— 类型错误可以一路进到发布包。
  现在类型检查成为构建的一部分（npm build 之前），本地与 CI 行为一致。
- **删除会过时的硬编码数量**：流水线注释与自检类头部的「N 个自检程序」全部改为「全部」，
  该数字在写下的当天就已过时（注释 66、实际 72）。

### 📄 文档

- 同步版本号至 4.6.1（`pom.xml`、两个 `package.json` 与 `package-lock.json`、MCP Server 常量）。

---

## [4.6.0] - 2026-12-05

> **稳定性与安全加固版本**：修复 3 个用户可感知的真实缺陷（中断内容丢失、失败完全静默、技能创建失败），
> 补齐 P2P 连接认证的两个绕过漏洞，并把 70 个自检程序接入 `mvn test` 与 CI。
> 前端完成 App.vue（8094→3963 行）与 ProjectFileTree（1786→1449 行）的拆分收尾。

### 🔒 安全：P2P 连接认证两处绕过修复

- **伪造 `CONNECT_RESULT` 可绕过认证**（P0-1）：单向 TLS 下任何能连到 P2P 端口的设备都能发帧；
  `handleResult` 原先不校验「是否为本机发起的连接」，攻击者发一条 `{"accepted":true}` 即可把 `AUTHENTICATED` 置真，
  MessageRouter 闸门随之失效（聊天注入 / 调智能体 / 文件传输全部放行）。现校验 `PEER_ID` 非空且 `outgoingFutures` 有记录，否则断开。
- **已信任设备可冒用其他设备身份**（P0-2）：信任查询用公钥，连接池注册用请求自报的 peerId，两者原先无一致性校验。
  已信任设备 A 可声明 peerId=B，用 A 私钥签名照样通过，连接被注册成 B。现不一致直接 `rejectAndClose`。
- **鉴权白名单 `..` 折叠**：`normalizePath` 栈空遇 `..` 原先静默丢弃，`/../../api/user/login` 会规范化成 `/api/user/login` 命中白名单；
  现返回原路径，含 `..` 的路径永不匹配白名单。

### ✨ 修复：三个用户可感知缺陷

- **D1 停止生成后中断内容不落库**：流式生成中点停止，页面正常保留，**刷新后该轮 AI 回复完全消失**。
  根因是 `SseEmitter.send` 抛 IOException 后跳过落库，且 `decidePersistContent` 把「连接已断」误判为空内容。
- **D2 LLM 调用失败时完全静默**：Provider Key 无效时 AI 气泡只有头像和模型名，正文空白，状态栏直接回「就绪」。
  四段链路每段都能静默丢事件：① 错误回调的 UPDATE 失败被 `catch(ignored)` 吞掉；② `emitIfSame` 校验 sink 不匹配直接返回；
  ③ 收到事件后只弹 toast；④ **ChatView 根本没有接收错误文案的 prop**。
  现：UPDATE 失败记日志并放宽下发条件、`emitIfSame` 失败降级 emit、ChatView 新增常驻错误卡片（中性配色，避免误以为软件故障）。
- **D3 创建技能 100% 失败**（两处叠加）：① `SkillMapper` 的 `@Insert` 直接复用含 `id` 的 `COLS`，18 列 vs 17 值；
  ② `SkillController.createSkill` 读请求体里的 `userId`，而前端不传该字段 → 违反 `user_id NOT NULL`。
  现：INSERT 用独立列清单（不含自增 id），userId 从登录态注入。

### 🧪 测试：70 个自检接入构建

- `pom.xml` 加 `spring-boot-starter-test`（test scope）。
- 新增 `SelfCheckSuiteTest`：扫描 `src/test/java` 下全部自检类，**子进程隔离**驱动 `main()`（68/70 个类用 `System.exit` 报告结果，同 JVM 反射调用会杀掉 surefire）。
- `.github/workflows/release.yml` 三平台构建命令由 `mvn clean package -DskipTests -B` 改为 `mvn clean package -B`——测试失败会阻断发布。
- 新增 `scripts/run-selfchecks.cjs`：本地批量跑自检，逐类 PASS/FAIL + 耗时 + JSON 结果。
- 修好 4 个原本失败的用例（`ToolTest` 的 cmd.exe.exe 后缀问题、`SchemaMenuMigrationTest` 的菜单数量、`FileExplorerGrepLogTest` 的临时目录依赖、`QwenAdapterTest` 的过时断言）。

### 🧩 前端重构收尾

- **App.vue 8094 → 3963 行**（P1-10）：18 个页面容器化、聊天三条 composable（`useChatStream` / `useChatSend` / `useChatModel`）。
- **ProjectFileTree 1786 → 1449 行**（P1-12）：拆出 6 个 composable（`useFileTrash` / `useFileClipboard` / `useFileSearch` / `useDirCache` / `useFileTree` / `useFileEditor`）+ `utils/dir-compact.ts`。
- **树行无障碍补强**：树行加 `tabindex="-1"`（可编程聚焦、不进 Tab 顺序）+ 方向键导航（↑↓ 移动、←→ 展开折叠、Enter 执行），并新增 `focusRowAt` / `focusedRowIndex`。
- **错误提示条美化**：从大红告警卡改为中性底色 + 琥珀图标，措辞改为「暂时无法生成回复」（Key/余额/网络类问题用户自己能解决，不该做成故障告警）。

### 📄 文档同步

- 11 个文档按当前实现更新：P2P（补充连接认证整章、消息类型 12→15、端口 19527→9527、心跳 30s→15s）、
  BUILD_AND_RUN（补测试章节、版本号）、FAQ_EN（覆盖范围说明）、SNAPSHOT（版本+复核）、
  MCP（复核标记）、LESSON_GROWTH_OPTIMIZATION（「待实施」→「已实施」）、RELEASE_CHECKLIST（版本）。

### 🔢 版本号同步

- 代码侧 5 个文件 8 处：`pom.xml`、`frontend-v3/package.json` + `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.6.0.jar`）+ `package-lock.json`（头部 2 处）、`CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 24 个文件 38 处：README 徽章、BUILD_AND_RUN、ARCHITECTURE、CONTEXT_SYSTEM、DEEPSEEK_SERVICE_IMPL、
  LLM_PROVIDER_SYSTEM、TOOL_SYSTEM、P2P_SYSTEM、SNAPSHOT_SYSTEM、MCP_SYSTEM、FAQ、RELEASE_CHECKLIST、DEV_QUICKREF（均含 EN 版）。
- **历史记录不动**：CHANGELOG 的 4.5.1 条目、`LLM_PROVIDER_SYSTEM.md` 的历史章节「4.5.1 费用中心」保持原样。

---

## [4.5.1] - 2026-12-04

> **4.5.0 实测验收补丁**：修掉「批量编辑被前置校验拦住」的一致性问题——工具描述让模型用 `edits`
> 批量改，前置校验器却仍要求单条参数，只传批量参数会被拦下，模型只能退回「改一处调一次」，
> 正好抵消 4.5.0 的核心收益。同时把「工具行为变更三处同步」升级为四处：补上前置必填校验表这一「第二份参数真相」。

### 🔧 修复：file_writer 批量编辑被前置必填校验拦截

- **真因**：`ToolExecutor.REQUIRED_PARAMS` 把 edit 的必填硬编码为 `file_path + old_text + new_text`，
  未随 4.5.0 新增的 `edits` 批量模式同步；而 `doEdit` 在 `edits` 数组非空时直接走 `doEditBatch`，
  根本不读取 `old_text` / `new_text`。两份参数真相（工具 schema 的 required 只有 `action` vs 前置校验表）不一致。
- **后果**：模型严格按工具描述只传 `file_path + edits` 时被拦为「缺少必填参数：old_text、new_text」，
  收到提示后只能补齐单条参数——等于被迫退回「改一处调一次」，把批量替换的全部收益抵掉。
- **改法**：`validateRequiredParams` 增加批量短路——`edits` 为数组且非空时必填清单覆盖为 `{file_path}`；
  同时必填表里 edit 去掉 `new_text`（单条模式下它本就可省略，省略即删除，与 schema 描述一致）。
- **四处同步**：代码常量（必填表 + 短路）、工具描述（`FileWriterTool.getDescription` 写清两种模式）、
  系统提示词（`code_agent_prompt.txt` 补「批量模式不要传单条参数」）、前置校验表（本轮新增的第四同步点）。
- **验证**：修复用批量替换自身完成（一次调用改 2 处，原子落盘），`mvn compile` 通过；探针实测确认重启后生效。

### ✅ 4.5.0 功能实测记录（本轮验收）

- **文件读取**：383KB / 5979 行最大源文件无参读取返回约 130 条带签名骨架；多符号一次读回 3 个方法完整定义；
  多区段一次读两段不连续代码；1.1MB 压缩 JS 单行精确截断到 8000 字符并提示上限——四项全部符合设计。
- **批量替换**：两处一次改完且诊断通过；混入一处无效原文时整批不写入、文件分毫未动并指出失败序号——原子性符合设计。
- **命令工具**：无限 ping 被干净拒绝并给出一次性替代写法；编译 10 秒转后台，一次等待拿到最终结果（退出码 0，74 秒）——
  该时长同时验证了停滞阈值 45 → 300 秒的必要性（旧阈值会误判卡死）。
- **执行进度移除**：后端仅剩两处说明性注释、前端零命中，符合「瞬时事件机制保留、功能整体删除」的设计。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json` + `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.5.1.jar`）+ `package-lock.json`（头部 2 处）、
  `CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 16 个文件：9 个文档头（版本）、4 个打包命令示例（各 2 处）、FAQ 版本示例、README 中英徽章（同一行 2 处）。
- 已排除的误伤点：`frontend-v3/package-lock.json` 的 `entities@4.5.0` 与 `electron/package-lock.json`
  的 `lodash.difference@4.5.0` 等依赖版本，均未改动（残留扫描确认仅 8 处依赖版本）。

### ⬆️ 升级说明

- **有后端改动，需重启后端生效**（工具描述、系统提示词、前置校验表都在后端）。
- 无数据库结构变更，覆盖安装即可。
- 行为变化：`edits` 批量模式现在可以只传 `file_path + edits`；单条模式 `new_text` 可省略（省略即删除）。
- 旧调用方式保持兼容：同时传 `old_text/new_text` 与 `edits` 仍按批量分支执行。

### 📝 项目记录与提示词

- `code_agent_prompt.txt` 补充批量模式的参数说明（只需文件路径 + edits，不要同时传单条参数）。
- 项目记录新增两条约束：file-writer（批量模式必须在前置校验层放行）、
  project-context（工具行为变更的三处同步升级为四处，补 `REQUIRED_PARAMS`）。
- 踩坑经验入库：只传批量参数被误拦为缺少单条参数（PARAM 类）。

## [4.5.0] - 2026-12-04

> **工具链「一轮拿够」改造**：把「同一个文件读四五次、改二十二次、一次编译验证调十几次命令」
> 这三个实测问题从工具设计上解决，并按「每轮约 30 万 token、缓存命中价 0.04 元/百万」的成本账
> 重新校准了所有截断阈值——省钱的正道是减少轮次，不是缩小输出。
> 同时移除了实测看不到有效信息的执行进度展示。

### ⚡ 文件读取：一轮拿够

- **单次上限 32KB → 96KB**：按成本账，多给 32KB 约 0.05 元，而多跑一轮约 0.1 元——
  截断逼出一次重复读取就是净亏。96KB 覆盖 95% 以上的单文件，本项目最大源文件（383KB）才走骨架。
- **骨架带签名**：条目从「方法名 + 行号」升级为「类型 + 单行签名（含参数列表）+ 行号区间」，
  拿到骨架即可判断该改哪个方法，不必再读正文确认；条目上限 80 → 300（116 个结构的文件不再被迫二次调用）。
- **多符号一次读**：`symbol="doExec,formatCompletedResult"` 一次解析骨架、一次读文件，命中区间自动合并去重。
- **多区段一次读**：新增 `ranges="120-260,580-680"`，已知要改哪几段时一轮拿全。
- **默认行数 5000 → 20000**：短行文件（日志 / CSV）原来行数闸门先于字节闸门生效，白读一段。
- **单行截断 2000 → 8000**：压缩 JS / 单行 JSON 不再被切碎。
- **超大文件拦截**：超过 5MB 拒绝按行段读取（需整文件定位行号），引导改用 grep + 小段。

### ✏️ 文件写入：批量替换

- **新增 `edits` 数组**：一次调用改多处，整批原子——任一处未匹配 / 匹配到多个位置 / 区间重叠，整批不写入。
  实测单个文件被「改一处调一次」累计编辑 22 次，每次都要重发整个上下文，而批量替换的输入几乎相同。

### ⏱ 命令等待：一次等到位

- **停滞阈值 45 → 300 秒**：实测一次 Maven 编译静默 2 分 40 秒，几十秒级阈值必然误判。
- **静默型命令不做停滞判定**：输出重定向到文件 / `nohup` / `ssh` 远端这类命令本地永远无输出，任何阈值都是误伤。
- **等待窗口 120 → 300 秒**；转后台提示 15 → 50 行；logs 默认 50 → 200 行（编译错误链常超过 50 行）。
- **监测边界提示**：远端 / 后台 / 重定向命令的退出码 0 只代表「命令已返回」，提示改用日志轮询确认。

### 📒 项目记录与任务清单

- 台账摘要每个模块标注「共 N 条」，导航语升级为硬性要求——只凭摘要上手会推翻以前记录的取舍。
- 任务清单编号复用改为「逐项文本优先 + 同长度按位置兜底」，修复措辞改写导致清单翻倍（实测 6 项变 11 项）。
- 上下文预算：新增 `task_manager` 30000 / `lesson` 20000（台账完整记录被默认 12000 截断后只能整份重读），
  `command` 10000 → 20000，`web_fetch` 16000 → 24000。

### 🗑 移除：命令执行进度展示（tool_progress）

- 只在「命令执行中 + 卡片展开」时可见，折叠态仅两个数字；命令超过前台窗口即转后台、卡片立刻变结果态，
  前端写的进度样式类**从未落过样式表**。按「做不好就不留」整体删除前端渲染与事件类型、后端上报器与瞬时事件生产者
  （瞬时事件机制本体保留，供将来「只需当下展示」的事件复用）。

### 📝 提示词同步

- 文件读取策略改为「要改多处一次读全」（多符号 / 多区段）；新增「工具设计的成本判据」章节，
  写明成本模型与反面教材，约束后续改工具时不再「按绝对值砍一刀」。
- 长耗时命令：禁止用 sleep 推进时间、同类验证合并成一条命令。
- 项目记录「先查再写」升级为硬性要求；任务标记改为搭车更新，`batch_complete` 降级为补记兜底。

### 🔢 版本号同步

- 代码侧 6 个文件 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json` + `package-lock.json`（头部 2 处）、
  `electron/package.json`（版本 + `code-craft-4.5.0.jar`）+ `package-lock.json`（头部 2 处）、
  `CodeCraftMcpServer.SERVER_VERSION`。
- 文档侧 16 个文件：9 个文档头（版本）、4 个打包命令示例（各 2 处）、FAQ 版本示例、README 中英徽章（同一行 2 处）。
- 已排除的误伤点：`electron/package-lock.json` 的 `lodash.flatten@4.4.0` 与 `frontend-v3/package-lock.json`
  的 `entities@4.5.0` 等依赖版本，均未改动。

### ⬆️ 升级说明

- **有后端改动，需重启后端生效**（工具描述、系统提示词、各种阈值都在后端）。
- 无数据库结构变更，覆盖安装即可。
- 行为变化属增强，旧调用方式保持兼容：文件读取单次上限提到 96KB、等待停滞判定放宽到 5 分钟、
  `edit` 新增 `edits` 批量模式（`old_text/new_text` 单条模式不变）。

## [4.4.0] - 2026-12-04

> **新增 Word / Excel 文档编辑能力，并重做三类高频工具（命令、文件读取、网页抓取 / 搜索）**。
> 本次重点不是「加功能」，而是修掉三处让模型做无效劳动的根因：
> 同一文件反复读、串行任务反复等、搜索抓取拿不到准内容。
> 新增两个 Office 编辑工具后模型可直接改 `.docx` / `.xlsx`；工具总数 22 → 24，回归测试累计 184 项。

### 🆕 新增：Word / Excel 文档编辑（word_edit / excel_edit）

- **为什么需要**：`.docx` / `.xlsx` 是 zip + XML 的二进制格式，文本工具改不了，此前模型面对 Office 文档完全无法编辑。
- **读写锚点一致（核心设计）**：read 返回的段落编号 `[Pn]`、表格编号 `[Tn]`、单元格坐标 `A1`，就是编辑操作的入参。
  三条红线：① 编号即索引——`Pn` 严格对应正文段落列表的第 n-1 项，中间不做任何过滤；
  ② **空段落照常占编号**——否则后续编号全部错位，模型会改到隔壁段落；
  ③ Word 替换分两层——先在单个 Run 内替换（零格式损伤），仅在目标被拆到相邻 Run 时做最小范围合并并沿用起始 Run 格式；
  **绝不整段拼接后写回**，否则整段只剩第一个 Run 的格式（局部加粗全丢）。
- **能力范围**：Word 支持读结构 / 全文查找替换 / 改整段 / 改表格单元格；
  Excel 支持读结构 / 写单元格 / 写公式 / 批量写区域（大表一次调用写完一片，避免逐格调用）。
- **数据安全**：POI 修改全在内存、写盘才落盘（天然事务性），再叠加自动备份 `.bak` + 临时文件 + 原子替换三层保险。
- **两个静默陷阱已封堵**：Excel 写入排除前导零（`00123` 不会被写成数值 `123`，工号 / 订单号不再损坏）；
  Word 替换遍历 Run 的全部文本节（不再只改第一个文本节却报告成功）。

### ⚙️ 命令工具：从「死等」到「等得聪明」

- **wait 智能延长**：等待窗口到点时，若任务近期仍有输出则自动再延一个窗口（单次最长约 30 分钟）。
  拉镜像 / 装依赖这类串行任务从「多轮 wait」收敛为「一轮等到结束」；连续 45 秒无新输出则判定卡住并提前返回。
- **长期服务拒绝 wait**：`start` 启动的服务不会自行结束，现在直接告知正确用法（logs 查看 / stop 停止），不再白等满超时。
- **永不结束命令拦截**：`tail -f`、`journalctl -f`、`docker logs -f`、`watch`、`top`、带次数的 `ping`、
  `ssh -N`、未限次数的 `tcpdump` 会被拒绝执行，并给出一次性替代写法（如 `tail -n 200`）。
- ~~**执行进度实时可见**~~（**已移除**）：只在「命令执行中 + 卡片展开」时可见，折叠态仅显示「已运行 Xs · N 行」两个数字；
  而命令超过前台窗口就转后台、卡片立刻变成结果态，实测用户看不到有用信息，样式类甚至从未落过样式表。
  已整体删除（后端上报器、瞬时事件生产者、前端渲染与类型定义），瞬时事件机制本身保留备用。

### 📖 文件读取：大文件不再反复读

- **单次预算 14KB → 32KB**，上下文预算同步从 16000 → 40000 字符，中等规模 Java 文件可一次读完。
- **真实总行数**：以往截断时只报「至少 N 行」（实际是本次遍历到的行数），模型无法判断还剩多少、只能一段段盲试；
  现在给出真实总行数、已读百分比、剩余区间，以及**可直接照抄的续读参数**（如 `start_line=321`）。
- **按符号读取**：新增 `symbol` 参数，可直接取某个方法 / 类的完整定义（支持 Java / Kotlin / JS / TS / Go / Rust / C 系 / Python）。
  找不到符号时会把文件内可用符号列出来，避免模型反复试探。
- **大文件骨架**：代码文件超过 32KB 且未指定范围时，返回结构骨架（类 / 方法清单 + 行号）而非「前 32KB 代码」；
  非代码文件（日志 / JSON / Markdown）不启用此分支，避免拿到空骨架反而更差。

### 🔍 网页抓取重构（web_fetch）

- 766 行大类拆为「编排器 + 通道 + 提取 + 质量闸门」四层（13 个类），主类降至 321 行，每类单一职责。
- 正文提取从「删掉 6 类标签后取全文」改为文本密度评分 + 链接密度过滤 + 中文标点优化；
  未引入 Readability4J（2021 年老库、依赖 Kotlin 运行时、会带入旧版 jsoup），改为自研且保留可插拔接口。
- 质量闸门六判据（字符数 / 正文占比 / 链接密度 / 挑战关键词 / Content-Type / 正文块重复率）：
  不合格时不再返回垃圾内容，而是给出诊断说明与升级建议。
- 本地抓取升级：HTTP/2、按域 Cookie 复用、同域限速 + 随机抖动、重定向只跟同源（跨源中止并回传最终地址）、
  内嵌数据（JSON-LD / Next.js）提取作为单页应用兜底。
- 安全加固：内网地址与内嵌账号密码的 URL 拒绝外发给第三方服务；IPv4 映射的 IPv6 地址按内嵌 IPv4 判定。

### 🔎 网络搜索重构（web_search）

- **换端点**：Bing 改走 RSS 机器可读端点（与 HTML 结果页同一索引，但结构稳定、不触发验证页），
  新增 DuckDuckGo 静态结果页作为第二独立源，百度保留为中文兜底。
- **换排序**：原「权威域名加减分」会把原始第 10 位的结果顶到第 1 位、等于推翻搜索引擎的相关性排序；
  改为 **RRF 倒数排名融合**（以「在原始引擎里排第几」为核心信号，多源命中同一结果则累加），域名权重改为乘数。
- **跳转链解包**：Bing `ck/a`、`apiclick.aspx` 与 DuckDuckGo `uddg` 统一还原真实地址，
  避免上层抓取工具因跨源重定向被中止而白绕一圈。
- 域多样性改为「软限制」：结果充足时同域收敛，结果不足时不为凑数而丢弃同域结果。
- 新增 15 个可调配置（RRF 常数、文本相关度权重、域权重乘数、质量闸门阈值、请求间隔等），全部带默认值、无需改配置即可运行。

### 📝 提示词

- 新增「文件操作」读取策略：优先用 symbol、大文件无参读返回骨架、够用就动手、同一文件不要反复读。
- 新增「网络工具」章节：关键词要精确、结果不理想换关键词（有 5 分钟缓存，重复搜同一词拿到的结果完全一样）、
  官方文档优先直连、抓取失败不要重复同一 URL、按诊断换路（浏览器 / JSON 接口 / 回搜索）。
- 新增「Office 文档」小节：必须先 read 再编辑、编号即锚点、只改几个字优先用 replace_text。
- 长耗时命令补充第 8~10 条：串行依赖直接等到底、长期服务不能用 wait、永不结束命令会被拒绝。

### 🔢 版本号同步

- 代码侧 9 处：`pom.xml` 第 13 行、`frontend-v3/package.json`、`frontend-v3/package-lock.json`（前 15 行 2 处）、
  `electron/package.json`（版本 + JAR 文件名）、`electron/package-lock.json`（前 15 行 2 处）、
  `CodeCraftMcpServer.java` 的 `SERVER_VERSION` 常量。
- 文档侧 20 处：9 个文档头（版本 + 更新日期）、4 个打包命令示例（各 2 处）、FAQ 版本示例。
- 已排除的误伤点：`electron/package-lock.json` 中 `ansi-styles` 的依赖版本同为 4.3.0，未纳入替换。

### ⬆️ 升级说明

- 有后端改动：需重启后端生效；无数据库结构变更，无需迁移数据。
- 模型可见工具从 22 个增加到 24 个（新增 `word_edit` / `excel_edit`），需重启后才会下发给模型。
- 命令工具的 wait 语义、文件读取的截断阈值有调整，属行为增强，旧调用方式保持兼容。
- 覆盖安装即可。

## [4.3.0] - 2026-12-03

> **任务进度不再攒批**：把「标记完成」从一次独立工具调用，改成任意工具调用可附带的可选信息——
> 模型改文件、执行命令、读代码时顺手更新进度，不再等全部做完一次性交账。
> 同时补齐三态（待办 / 进行中 / 完成）、台账索引升级，并收尾工具合并（旧工具不再注册）。

### 🚀 新增：搭车式任务进度（task_progress）

- **机制三段**：① 所有工具的参数定义统一下发一个可选字段（排除任务工具与提问工具），一处注入覆盖全部；
  ② 执行前提取 → 更新共享状态 → **从参数里剥离**（具体工具不会收到陌生参数），任何失败只回显、不阻断主工具；
  ③ 工具结果末尾回显「已完成 x/y」，并附一份结构化清单快照。
- **三态与合并规则**：`- [ ]` 待办 / `- [-]` 进行中（同一时间最多一项，多传自动降级）/ `- [x]` 完成。
  全量替换语义；新清单里消失但仍未完成的任务**保留并告警**（模型少传几行不能删任务）；
  行数相同且文本全变时按位置复用编号（防措辞重写导致清单翻倍）；空清单拒绝。
- **前端实时刷新**：快照与任务工具同格式（统一由 `TaskListJson` 生成），前端沿用既有解析链路——
  面板随每次工具调用刷新，刷新页面也能从历史快照还原，不需要新增事件类型。
- **共享状态**：会话清单从任务工具内部抽出为共享组件，工具与执行器读写同一份（含锁与过期清理）。
- **配置**：`codecraft.task-progress.enabled` / `max-lines`（默认 20）/ `max-line-length`（默认 120）。

### 📒 台账：三态兼容与索引升级

- 阶段清单新增「进行中」标记，并补齐全链路兼容：追加去重、兜底完成**原地替换**（不再追加成两行）、
  勾选已完成、统计口径——漏一处就会出现「同一任务两行、进度变成 1/2」的假进度。
- 项目记录索引升级：预算 500 → 1200，两层结构（全部模块名 + 每模块一句最新决策），
  超出只收口摘要，模块名与磁盘数据一条不删。

### 🧰 工具合并收尾：8 个旧工具不再注册

- `git_query` / `git_submit` / `git_branch` / `git_stash` / `git_tag` / `git_remote` /
  `screen_capture` / `desktop_control` 改为实现内部接口，只作为 `git` / `desktop` 的执行单元，
  不再进入注册表与智能体勾选列表；历史配置里的旧工具名仍由映射逻辑兼容。
- 模型可见工具从 30 个降到 22 个，schema 总量下降。

### 📝 提示词

- 新增「任务进度：搭车更新」：完成或开始一项时顺手带清单，不要为标记单独发起调用。
- 新增「项目记录」节：改动即记录，决策必须带原因；与经验库分工（一个记踩坑，一个记取舍）。
- 新增「正文表达」节：正文不夹函数名/参数名等代码标识符，只保留可跳转文件路径与用户主动问到的标识符。
- 移除 `project_map` 相关说明（该工具已不在仓库中，配置同步清理死项）。

### 🖥️ 前端

- 数据管理页移除「版本页跳转」绑定，与版本与更新页的卡片调整配套。

### 🔢 版本号同步

- `pom.xml` → 4.3.0；`frontend-v3/package.json` + lockfile；`electron/package.json`
  （含 `code-craft-4.3.0.jar` 路径）+ lockfile；`CodeCraftMcpServer.SERVER_VERSION`；
  README 中英徽章；9 个 docs 文件头；`DEV_QUICKREF` / `RELEASE_CHECKLIST` 打包示例；`FAQ` 版本示例。

### ⬆️ 升级说明

- 后端与前端均有改动，**需要重新打包/重启后端、重新 build 前端**；无数据库结构变更，覆盖安装即可。
- **注意（缓存成本）**：工具定义整体变化（数量 30 → 22，且每个工具新增可选字段），
  活跃会话在升级后**第一次请求**会重新建立前缀缓存——长会话这一次较贵，之后恢复稳定，属预期行为。
- 任务进度功能默认开启；若暂不需要，可关闭 `codecraft.task-progress.enabled`。

### ✅ 测试

- 新增 `TaskProgressStoreTest`（43）/ `TaskProgressSupportTest`（22）/ `ToolDefinitionInjectionTest`（9），
  台账测试扩到 74 项，合计 148 项全部通过。

## [4.2.3] - 2026-12-03

> **审查修复与协作体验**：对 4.2.2 做了一次功能体检，修掉活动面板与文件读取的 4 个实际缺陷，
> 并把「切到后台委托会话看不到流式输出」的三段串行链路拆开（2.5 秒探测 + 重复加载 + 游标续传无首包）。
> 另外把多智能体委托的预算纪律写进工具描述，任何安装、任何自定义提示词下都生效。

### 🤝 修复：同会话多条委托互相覆盖，活动面板丢条目

- **真因**：4.2.2 的合并逻辑用 `conversationId` 作 map key 收集「无任务行的委托」，
  同一会话存在两条活跃委托时（典型：A 侧 TIMEOUT 后用 `continue_session` 重试同一 B 会话，
  旧记录未清、新记录又建），后一条会把前一条**整条覆盖**，`delegationCount` 少计；
  存活的是哪条还取决于哈希遍历序，可能留下已超时那条，面板反而显示「等待超时（B 仍在执行）」。
- **做法**：委托行改为独立列表 + `callId` 去重追加，不再以 `conversationId` 作 key；
  同时把 running 任务收集改为 `putIfAbsent`（SQL 已按 `created_at DESC`，保留最新一条），
  避免异常退出遗留的多条 running 行只保留最旧那条。

### 📄 修复：文件读取被截断时报错行数与剩余行数

- **真因**：`FileOutputFormatter` 把 `totalSeen`（截断时只是**下界**）当文件总行数输出。
  14KB 字节闸门下，绝大多数 >14KB 的文件都会截断——7000 行文件会自报「行数: 约 350 行」；
  同时 `remaining = totalLines - endLine` 在截断路径下恒为 0，输出「本次未显示的约 0 行」，
  与上一行「后续内容未包含」自相矛盾。模型可能据此判定「已经读完」直接改代码。
- **做法**：截断时改为「行数: **至少** N 行」；删除剩余行数计算，统一改为
  「本次输出已截断，文件后续内容未读入上下文」，保留「已能定位就直接改」的引导。

### ⏹️ 修复：迭代上限时【状态】仍显示 COMPLETED

- 委托结果打包里【状态】字段直接取 `record.status`，而 `ITERATION_LIMIT` 场景按设计不改 status
  （流正常结束后统一置 completed），于是正文写「已停止」、状态写「COMPLETED」，A 侧模型容易误判成功。
- 现在 `iterationLimit` 时状态行显示 `ITERATION_LIMIT（未完成，已达工具循环上限）`，数据库状态不动。

### 🧭 修复：只有自己执行也显示「1 个智能体正在协作」

- **真因**：侧栏摘要把 `running`（本机会话流式）也计入「协作」，自己聊天时 `total` 恒为 1。
- **做法**：`total` 只统计 `delegated` / `waiting` 两种真正的跨智能体委托；`running` 仍保留在
  智能体列表的状态点里（那是「本机在跑」的视觉反馈，不是协作）。

### ⚡ 修复：切到后台委托会话，流式输出要等很久才恢复

- **真因有三层**：① `checkChatActiveTask` 把「僵尸任务探测」的固定 `sleep 2500ms` 放在续流之前，
  切过去先干等 2.5 秒；② `onSelectConversation` 先 `await` 加载消息、再发起活跃任务检查，
  检查里又加载一次消息——3~4 次请求串行；③ 前端用 `cursor=最新 seq` 重连，
  后端 `skipWhile(seq <= cursor)` 会跳过全部历史事件，B 若正在长工具调用（如 `mvn compile`），
  前端连首包都收不到，观感就是「会话已经结束了」。
- **做法**：① 探测移到后台，且**只提示、不中断**（长工具调用期间无事件是正常的，绝不能误杀）；
  ② 消息加载与活跃任务检查并行，复用同一个 `Promise` 去掉重复请求；
  ③ 后端 `subscribeToTask` 在订阅瞬间先推一条 `task_status` 首包，连接建立立即有响应。

### 🧰 新增：工具描述内置委托 / fork 预算纪律

- 把多智能体编排的硬约束写进 `agent_invoke` 与 `agent` 的 `getDescription()`（每次请求都会下发，
  不依赖项目知识库、也不依赖用户自定义 systemPrompt，新安装默认生效）：
  ① 值不值得委托（单文件 / ≤30 行 / ≤2 文件小改 / ≤3 文件审查 → 自己做）；
  ② 单委托上限（文件 ≤5、检查项 ≤3、15~20 次工具调用、`max_iterations` 20~30）；
  ③ 指令五要素（精确路径 + 行号 / 禁止越界读 / 先结论后证据 / 拿到结论就停）；
  ④ 连续 2 个智能体烧光预算 → 停止委托、自己接手。

### 🔢 版本号同步

- `pom.xml` → 4.2.3；`frontend-v3/package.json` + `package-lock.json`；
  `electron/package.json`（含 `code-craft-4.2.3.jar` 路径）+ `package-lock.json`；
  `CodeCraftMcpServer.SERVER_VERSION`；README 中英徽章；9 个 docs 文件头；
  `DEV_QUICKREF` / `RELEASE_CHECKLIST` 打包示例；`FAQ` 版本示例。

### ⬆️ 升级说明

- 后端有改动（`AgentActivityServiceImpl` / `AgentInvokeServiceImpl` / `DeepSeekServiceImpl` /
  `FileOutputFormatter` / 两个工具描述），**需要重新打包或重启后端**；前端有改动，**需要重新 build**。
- 无数据库结构变更；覆盖安装即可。

## [4.2.2] - 2026-12-03

> **可观测性与稳定性**：智能体互相调用（`agent_invoke`）此前只有调用方会话能看到「委托进度」，
> 被委托方在干什么、干了多久，界面上完全不可见；同时工具循环存在「读不完 → 继续读」的正反馈，
> 以及委托方达到迭代上限时会弹出一个用户根本看不到的确认框，导致整条链路空等 5 分钟。
> 本版把「谁在跑、跑到哪」做成全局快照推到左上角与协作面板，并从信息供给侧掐断反复读取的诱因。

### 🤝 新增：智能体互调（agent_invoke）的全局活动可见性

- **此前的问题**：委托进度心跳只发给调用方 A 的会话，前端按会话切片存放；切到别的智能体后完全看不到。
  左上角智能体列表只统计「本机会话流式数」，结构上装不下委托信息。
- **后端新增 `GET /api/agent-activity`**：把 `agent_task` 的运行态（执行真相）与 `agent_invoke`
  的内存注册表（委托边 A→B）按 `conversationId` 合并成一张活动表。四条合并规则写死在实现里：
  ① 以会话为唯一键，注册表只补 caller 字段、不新增行；② 注册表有、任务行没有（`await=false` 尚未建行）
  单独出行；③ **状态真相以 `agent_task` 为准**，`TIMEOUT` 只降级为 `waitTimedOut`，不把在跑的任务标成失败；
  ④ `running` 且 15 分钟无心跳 → `STALE`（`updated_at` 每 50 事件才刷新，阈值必须容忍长工具调用）。
- **归属 fail-closed**：`userId == null` 返回空快照；`callerUserId` 必须严格等值，归属未知的记录不返回；
  SQL 带 `conversation.user_id = ?`。全程未放宽 `poll` / `cancel` 的归属校验。
- **前端**：左上角智能体列表折叠态加状态点（`↙` 被委托 / `↗` 在等待 / `!` 失败）与呼吸环；
  展开态副行改为「当前动作」，右侧徽章区分 `↙N` / `↗N` / `●N`；侧栏常驻一行「N 个智能体正在协作」；
  运行状态栏入口改为「⇄ 协作」，面板分两个物理隔离的 Tab——「委托（agent_invoke）」与
  「子Agent（fork）」，后者标注「进程内分身」，两套数据源与文案互不混排。
- **轮询**：活跃 3s / 空闲 10s，页面隐藏暂停，连续失败 3 次自动停，未登录不启动。

### 🧠 修复：工具循环「永远读不完」的正反馈

- **真因**：`file_explorer` 单次允许输出 100KB，但进入上下文前还会被预算裁到 16KB——每次读取约 84%
  被丢掉，而截断标记写着「请用 `start_line`/`end_line` 分段读取」；文件尾又写「还有约 N 行未显示，
  使用 `page`/`page_size` 分页查看」。**两个祈使句叠加**，模型据此把同一个大文件一段段读到底：
  单个 7000 行文件要读近 20 次，一次任务累计上百次 `read` 调用。
- **做法**：① 工具层输出上限 100KB → **14KB**（小于 16KB 上下文预算），让「读到的 == 进上下文的」，
  消除二次裁剪造成的残缺感；② 默认读取行数 2000 → 5000，字节上限成为唯一有效闸门，小文件一次读全；
  ③ 去掉行数信息里的「(未完)」；④ 翻页提示与截断指引统一改成「**若已能定位到要修改的位置，请直接开始修改，
  不要重复读取本文件**；确需补充时先用 `grep` 定位行号，再用行范围只读该小段（单次不超过 300 行）」。

### ⏹️ 修复：委托任务达到迭代上限时不再弹框阻塞

- **此前的问题**：B 达到工具循环上限时会向「当前会话的用户」弹确认框。但 B 的会话用户通常不在看，
  于是 `pendingQuestionStore` 与 `agent_task.pending_question_*` 白占 5 分钟；A 若 `await=true` 也在同步阻塞，
  整条委托链路一起卡住；用户下次打开 B 会话还会看到一个过期确认框。
- **现在**：委托场景（`apiRequest._internalTrust`）到上限**直接停止**——不做评委扩容、不弹框、不写
  `pending_question`，只把原因写入 `agent_task.error_message`（前缀 `ITERATION_LIMIT`）。
  结果打包时识别该前缀，返回 `code=ITERATION_LIMIT` 并附「二选一」指引：
  ① `continue_session` + `max_iterations` 追加预算续跑；② 把未完成部分拆小后重新委托。
- **新增 `max_iterations` 参数**（`agent_invoke` 的 invoke）：A 可在首次委托或续跑时显式指定 B 的迭代预算
  （默认 50，硬上限 200）。用户直聊智能体的弹框 / 评委 / 扩容逻辑一行未动。

### 🔄 修复：切换智能体后自动选中第一个会话

- **真因**：`loadConversations` 里本有「无选中会话时自动打开最新一个」的逻辑，但条件是
  `!activeConversationId`；而切换 Agent 会先调 `onNewChat()` 把当前置成草稿 key（非空），条件永远不成立。
- **做法**：新增 `selectFirstConversationIfAny()`，在「侧栏智能体切换器」与「智能体管理页卡片」
  两个入口拉完列表后各调一次。列表由后端按 `updated_at DESC` 返回，故第一个即侧栏显示的第一个；
  该 Agent 没有任何会话时保持草稿。

### 🧭 优化：两套调度工具（agent / agent_invoke）的选型信息

- `agent`（fork 分身）与 `agent_invoke`（跨实例委托）是两套不同抽象层，此前工具描述各讲各的，
  模型容易按「工作量大小」误选。现在两个工具描述开头都加了「**与另一个工具的区别（选错会白跑一轮）**」：
  分身 vs 同事、能力继承边界、判断口诀（要分身并行 → `agent`；要换人 / 换角色 / 独立目录 / 独立会话
  → `agent_invoke`），以及两个高频误判的反例。
- 参数级同步补充：`tools` 必须是主 Agent 工具集的子集、`context_mode` 继承的是主 Agent 上下文、
  `agent_id` 是分身而非 `agent_config` 智能体、`target_agent` 纯并行拆分请改用 `agent`。
- 系统提示词「智能体互调」章节补了同款决策口诀与两个高频误判，形成
  「工具描述 + 参数描述 + 系统提示词」三层约束。

### 🐞 修复：活动快照的两处数据问题

- **`conversation.title` 列不存在**（实际是 `name`）：该 SQL 报错被 `catch` 吞掉，会让运行中任务查询恒返空——
  活动列表只剩注册表孤儿行、`runningCount` 恒 0。已改 `c.name`，并把该查询的 `catch` 从 `warn` 升为
  `error`（带堆栈），避免同类 schema 漂移再次静默。
- **`agent_task.status` 小写 `running` 未转大写**：统计与前端都按大写判断，导致 `runningCount` 永远为 0、
  `SESSION` 项永不被识别为活跃。已在 `toSessionVO` 统一 `toUpperCase()`。

### 🔢 版本号同步

- `pom.xml`（4.2.2，产物 `code-craft-4.2.2.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 JAR 路径）+ `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.2.2
- README 中英徽章、9 个 docs 文档头（版本 + 更新日期）
- 4 个打包命令示例 + FAQ 版本示例

### ⬆️ 升级说明

- **无数据库 / 接口 schema 变更**：活动快照只读现有 `agent_task` / `conversation` 与内存注册表。
- **后端有 Java 改动，升级后需重启后端**；前端资源随包重建，覆盖安装即可。
- 新增的 `GET /api/agent-activity` 需登录态（沿用 token 过滤器），未登录返回空快照。
- 委托场景不再弹「迭代确认」框：若此前有残留的 `pending_question_uuid`，本次启动后不会再弹出。

## [4.2.1] - 2026-12-01

> **紧急修复**：4.2.0 安装版双击启动会直接失败（启动画面显示「后端服务启动失败：后端进程意外退出」）。
> 根因是桌面端用 jlink 裁剪过 JRE，里面没有 `jdk.compiler` 模块，而 4.2.0 的代码解析器
> 用了该模块才提供的 javac Tree API。现已改用 Eclipse JDT 的 ASTParser 重写，
> 并在与打包完全一致的精简 JRE 里跑通了全部索引测试。

### 🐞 修复：4.2.0 启动崩溃（`NoClassDefFoundError: com/sun/source/tree/Tree`）

- **现象**：安装版启动时后端进程退出码 1，控制台堆栈为
  `Failed to introspect Class [JavaSourceIndexer]` → `NoClassDefFoundError: com/sun/source/tree/Tree`。
  源码运行时（完整 JDK）一切正常，只有打包成安装版才复现。
- **真因**：`com.sun.source.tree.*` 属于 JDK 的 **jdk.compiler 模块**，
  而桌面端打包用 `jlink` 裁剪 JRE 时只保留了运行 Spring Boot 必需的模块
  （`java.base` / `java.sql` / `java.desktop` / `java.compiler` 等），**没有 jdk.compiler**
  （`java.compiler` 是编译器接口，`jdk.compiler` 才是 javac 实现）。
  于是 Spring 扫描 `@Component` 时，加载 `JavaSourceIndexer` 就触发了类缺失。
- **为什么没在自测里发现**：`mvn compile` / 冒烟测试都跑在完整 JDK 上，`com.sun.source` 一直存在，
  这个差异只有在裁剪后的运行环境里才暴露。
- **做法**：把符号解析器从 javac Tree API 换成 **Eclipse JDT 的 ASTParser**（ECJ 前端）——
  纯 Java 实现、打成普通 jar、不依赖任何 JDK 内部模块；而且 `org.eclipse.jdt.core`
  本来就已经为「一键格式化」引入，等于零新增体积、也不用给每个安装包多加十几 MB 的 `jdk.compiler`。
- **顺带**：`CodeIndex.VERSION` 从 1 升到 2，旧索引缓存（javac 产出）自动失效重建，避免残留差异。
- **验证方式**：用与 CI 打包**完全相同的 jlink 模块列表**裁了一个精简 JRE，
  在里面直接跑索引冒烟测试（接口定位 / JDK 类型返回空 / 方法跳转路径存在）——全部通过；
  `jdeps --jdk-internals` 也确认 `org.eclipse.jdt.core` 零 JDK 内部 API 依赖。

### 🔢 版本号同步

- `pom.xml`（4.2.1，产物 `code-craft-4.2.1.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 JAR 路径）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.2.1
- README 中英徽章、14 个 docs 文档头

### ⬆️ 升级说明

- **从 4.2.0 升级请务必换用本版本**：4.2.0 的安装版无法启动。
- **无接口 / 数据库变更**，可直接覆盖安装。
- 首次启动会重建符号索引（约 2~4 秒，日志里可见「代码索引预热完成」），旧缓存不再兼容。

---

## [4.2.0] - 2026-12-01

> **编辑器从「能看代码」升级为「能读代码」**：新增项目级代码符号索引（javac 语法树解析 +
> 倒排表），Ctrl+左键跳转从「每次扫全项目」变成查表，858 个 Java 文件建索引耗时 2.7 秒，
> 之后每次跳转毫秒级；新增一键格式化（Java 走 Eclipse JDT、前端语言走 Prettier）；
> 数据库连接支持「库→表→字段」结构浏览。同时修掉终端中文乱码与一批界面细节。

### ✨ 新增：代码符号索引与 Ctrl+左键跳转

- **索引结构对标 IDEA 的 Stub Index**：只存跨文件可见的声明（类型 / 方法 / implements 关系），
  不存语句和局部变量；落盘到 `<项目根>/.codecraft/code-index.json`（该目录已在 .gitignore 中）。
- **解析用 JDK 自带的 javac Tree API**（`JavacTask.parse()`，`-proc:none` 关掉注解处理器），
  零第三方依赖；分批 200 个文件解析，避免 AST 同时驻留把堆顶高。
- **增量更新**：按文件 mtime + size 判断，只重解析变化的文件；索引在应用启动后异步预热，
  用户开始写代码时已经就绪，第一次点击不用等。
- **跳转判定**：类型名查类型表（多个同名类时用 import 消歧）；方法名先按
  `receiver.method(` 反推接收者声明类型，再查该类型与其实现类，推不出来才按名字兜底。
  结果按「同文件 +200 / 同目录 +40」排序，避免 `list` 这类高频重名跳到别的模块。
- **JDK / 三方库符号返回空**：索引里没有就是项目外类型 —— 这替代了此前「靠 import 前缀猜 + 全项目扫描」
  的做法，`List` / `Long` / `String` 不会再跳到某个碰巧同名的文件。
- 新增接口 `GET /api/project/definition`（符号定位）、`GET /api/project/symbols`（可跳转符号清单）。

### ✨ 新增：一键格式化

- **Java 走后端**（`POST /api/project/format`）：用 Eclipse JDT Core 的 `CodeFormatter`，
  4 空格缩进 / 120 列，与本项目代码风格一致；对语法不完整的代码容错排版（和 Eclipse 编辑器一致）。
- **前端语言走 Prettier**：TS/JS/Vue/CSS/SCSS/LESS/HTML/JSON/MD/YAML 共 17 种扩展名；
  各语言 parser 用动态 `import()` 按需加载，主 chunk 体积不变（`typescript` parser 865KB 只在用到时下载）。
- **入口**：编辑器头部按钮 + `Shift+Alt+F`（VS Code）/ `Ctrl+Alt+L`（IDEA）双快捷键。
- **只改编辑器内容、不落盘**：这次替换会进 undo 历史，`Ctrl+Z` 能撤销，满意了再保存。

### ✨ 新增：数据库连接「库 → 表 → 字段」浏览

- 后端用 JDBC `DatabaseMetaData` 取 catalog / schema / table / column 元数据，
  一次 `getTables` 归一 MySQL（仅 catalog）、PostgreSQL（catalog+schema）、H2（catalog+PUBLIC）三种库。
- 前端新增 880px 抽屉：左栏两级树、右栏字段明细（字段 / 类型 / 可空 / 默认值 / 键 / 注释）。
- 两级懒加载（进抽屉只拉库与表，点表才拉字段）；过滤 `INFORMATION_SCHEMA` / `pg_catalog` / `mysql` 等系统模式。

### 🎨 界面：顶部三条区域压成两条

- 删除独立的面包屑工具条（路径信息与编辑器头部 100% 重叠），
  把「布局切换 / 聊天 / 终端 / 全屏」并入标签栏右侧。
- 三行合计 104px → 两行 64px，**省出 40px 可视高度**。

### 🎨 界面：标签栏改为分栏式

- 对齐设计稿：38px 高度、标签去圆角、竖分隔线、激活项底色与内容区一致 + 顶部 2px accent 条。
- 路径改为分段面包屑（`src › main › java › ...`），目录弱化、文件名加重，完整路径放 tooltip。
- 文件类型图标按扩展名著色（Vue / TS / Java / Python / JSON / CSS / HTML / SQL / YAML / Shell）。

### 🎨 界面：终端面板

- 标题栏三按钮：最小化（仅隐藏）、最大化/还原、关闭（真正销毁会话）。
- 最小化用 `v-show` 而非 `v-if`，**会话保留不断开**；状态栏新增常驻开关，最小化后仍有入口。
- 终端高度用 `ResizeObserver` 实测像素兜底，不再把状态栏顶出可视区。

### 🐞 修复：终端中文乱码

- **真因**：Windows `cmd.exe` 默认代码页 936(GBK)，而 node-pty 固定按 UTF-8 解码输出。
- **做法**：启动 shell 时按类型注入编码初始化参数 —— cmd 用 `/k chcp 65001 > nul`，
  PowerShell 用 `-NoLogo -NoExit -Command [Console]::OutputEncoding=...`（只设 OutputEncoding 时外部程序输出仍会乱）。
- 顺带修正 `defaultShell()` 的注释与实现不符（注释说优先 PowerShell，代码实际因 `COMSPEC` 总是存在而永远走 cmd）。

### 🐞 修复：编辑器细节

- **黄点消不掉**：CodeMirror 把 CRLF 规范化为 LF，而比对基准是磁盘原文（CRLF），导致「撤销到原始内容」仍判定为已修改。
  改为比较前统一换行符，并新增「还原」按钮（丢弃内存修改、重新从磁盘读取）。
- **选区没有背景色**：编辑器主题里的选择器前缀是运行时哈希类名（`ͼ1`），随 `@codemirror/view` 版本变化而失效。
  改为静态样式表 + `!important`，颜色 `rgba(124, 92, 252, 0.32)`。
- **终端内层盒子溢出 12px**：`.cc-xterm` 的 `inset` 与 `height: 100%` 冲突（`height` 优先级更高，`bottom` 被忽略），
  改为 `height: auto` 让 `inset` 的 bottom 生效。

### 🐞 修复：Ctrl 下划线提示

- 三层过滤，缺一不可：① 词必须在项目符号表里（排除 `String`/`List`/`HashMap` 等外部类型）；
  ② 不在注释 / 字符串里（用 CodeMirror 语法树判断，不是正则）；
  ③ 不是声明本身（`definition` 节点）—— 但同一个名字在别处的**调用**仍然会画线。
- 早年实现按「名字」删符号，会把别处的同名调用一起误伤；现在按**语法位置**判断。

### 🔢 版本号同步

- `pom.xml`（项目版本 4.2.0，产物 `code-craft-4.2.0.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.2.0.jar` 路径）
  + `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.2.0
- README 中英徽章、14 个 docs 文档头、打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **新增后端接口**（`/api/project/definition`、`/api/project/symbols`、`/api/project/format`、
  `/api/db-connection/{id}/schema`、`/api/db-connection/{id}/schema/columns`），需重启后端。
- **无数据库变更**，可直接覆盖安装。
- 新增依赖：后端 `org.eclipse.jdt:org.eclipse.jdt.core:3.39.0`，前端 `prettier@3.3.3`（均为运行时必需）。
- 首次跳转会在项目根生成 `.codecraft/code-index.json`（已加入 .gitignore），删掉会自动重建。
- 格式化快捷键：`Shift+Alt+F` / `Ctrl+Alt+L`；终端乱码修复需重启桌面应用（属于 Electron 主进程改动）。

---

## [4.1.7] - 2026-12-01

> **桌面自动化从「截图猜坐标」升级为「读控件真实信息 + 免坐标操作」**：新增三个语义动作
> （`click_element` / `set_value` / `focus_element`），走 UIA Control Pattern 直接触发控件，
> 不移动鼠标，因此不受窗口遮挡、最小化、DPI 缩放影响；UIA 认不出控件时用系统自带 OCR 兜底识别文字锚点。
> 受控实测（测试窗口自报 PointToScreen 真实坐标 + 点击事件回执）：12 个控件坐标与真实位置**误差 0 像素**，
> 密集小按钮（36×24、间距 4px）、同名按钮、嵌套控件全部精确命中，**误点 0 次**。

### ✨ 新增：免坐标语义操作（`click_element` / `set_value` / `focus_element`）

- **能力**：按控件自身暴露的 Control Pattern 执行——`invoke`（按钮/菜单项）、`value`（输入框）、
  `select`（列表项）、`toggle`（复选框）、`expand`（下拉框/树节点）。
- **元素定位**：优先用截图元素清单的 `#N` 编号（背后带 AutomationId + 名称 + 类型 + 物理矩形四重线索），
  也支持 `name` + `elementType`；脚本侧先走 PropertyCondition 精确查找，未命中再全量扫描打分。
  中文元素名全程走 UTF-8 JSON 文件传递，不经命令行代码页。
- **不支持时不静默降级**：控件没有对应 pattern 时返回 `no_pattern`，文案直接说明「该控件属于自绘/传统控件，
  请改用 mouse_click 点它的矩形中心」并给出该控件矩形，不会退回瞎猜。

### 🔍 新增：看图识字兜底（Windows 内置 OCR）

- 当 UIA 一个控件都认不出（自绘界面 / 游戏 / 提权程序）时，用 `Windows.Media.Ocr`（系统自带，零第三方依赖）
  识别界面文字作为可点锚点，实测语言包 `zh-Hans-CN`，1080p 全屏约 1 秒识别 80 行。
- 图片走临时 PNG + UTF-8 JSON 传输；坐标由图片像素换算回物理屏幕像素（保留缩放比分支以兼容二次缩放）。
- 新增开关 `desktop.capture.ocr-fallback`（默认开，关掉可省约 1 秒/次）。

### 🚩 修复：元素检测失败不再「静默降级」

- **真因**：旧实现检测失败一律静默返回空清单，模型看到「没有元素清单」无法区分「界面本来没控件」
  和「检测链路挂了」，于是继续按网格估读、反复点歪却不知道自己正处在降级模式。
- **做法**：检测结果带状态（OK / EMPTY / UNSUPPORTED / FAILED），截图回执按状态输出人话说明与对策；
  元素清单行尾标注 `[可免坐标触发]` / `[可免坐标写入]` / `[当前已禁用]`。

### ⚡ 性能：UIA 枚举改用 CacheRequest 批量取属性

- **真因**：旧实现对枚举到的每个元素逐个读 `Current` 属性，469 个元素即数千次跨进程 COM 调用（约 1 秒）。
- **做法**：改用 `CacheRequest` 一次批量缓存属性，扫描阶段 469 个元素降到 **37ms**；整体从约 2 秒降到约 1.1 秒。
- 元素上限 40 → **80**；并修复排序缺陷：`Window` 类型元素会被一屏几十个按钮挤出清单
  （表现为某些应用整个窗口不在名单里）。
- 内嵌 `.ps1` 统一约定纯 ASCII：PowerShell 5.1 对无 BOM 的 UTF-8 按 GBK 解码，
  中文全角字符字节数为奇数时会吞掉行尾换行，导致报错行号指向下游无关代码。

### 🐞 修复（自审发现）：OCR 兜底时元素清单整段丢失

- **真因**：兜底成功后清单在局部变量里，但拼回执时读的是 UIA 的旧结果（空清单），
  于是图上画了 `#1`~`#N` 徽标、文本里却没有清单，且「未识别到任何元素」紧跟「已识别出 N 行文字」自相矛盾。
- **做法**：抽出 `buildDetectionSection` 纯函数，清单一律用实际展示的元素；并在 Java 侧提前拦截 OCR 文字块
  （它不是真实控件，语义操作必然失败，提前拦掉可省一次约 1 秒的脚本往返）。

### 🔢 版本号同步

- `pom.xml`（项目版本 4.1.7，产物 `code-craft-4.1.7.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.7.jar` 路径）
  + `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.7
- README 中英徽章、9 个 docs 文档头、4 份打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **无后端接口 / 数据库变更**，可直接覆盖安装。
- 新增配置项 `desktop.capture.ocr-fallback`（默认 `true`），与既有 `desktop.capture.element-detection` 配合使用。
- 适用边界（实测）：WPF / Electron / Qt 类应用能力齐全；**传统 WinForms / 老 Win32** 控件只暴露为 `Pane`
  且无任何 pattern，仍只能坐标点击（但坐标来自精确读取，不再靠目测）；
  以管理员权限运行的目标程序读不到，属系统安全边界。

## [4.1.6] - 2026-12-01

> **一次「消息只进内存不落库」的前缀缓存系统性修复**：工具循环的 8 条旁路分支各自构造消息后
> 只做 `messages.add(...)`，忘了配对落库；下一轮 `buildMessagesFromHistory` 从 DB 重建时这些消息
> 消失，其后所有消息整体前移一位，从该位置起全部按未命中重新 prefill。
> 实测会话 964 首枪：输入 185,610 token，命中 70,912 / 未命中 114,698（命中率 38.2%），
> 而同轮 iteration 1~3 均为 99.9%。本次把 8 处全部补落库，并抽出统一入口让「只 add 不落库」
> 从 API 层面写不出来。

### 🔧 修复：8 处主对话消息只进内存不落库

- **真因**：`messages.add(...)` 与 `messagePersister.save*(...)` 是两套独立调用，全靠各分支自觉配对。
  工具循环有 8 条旁路分支，每加一条就多一个漏点，且只有跨轮才会暴露（同轮内命中率仍 99.9%）。
- **8 处遗漏点**：
  - 踩坑经验提示（`inject_lesson`）：`persistTurnInjection` 按 `(type, turnId)` 幂等，
    同一轮第二次工具失败被判为「本轮已存在」而跳过落库，内存却照常 add；
  - 空回复 / `finish_reason=length` 截断后的自动续写指令（user）；
  - `concatWith` 兜底路径的用户中途补充需求（user）；
  - 子 Agent 全部完成后的汇总指令（user）；
  - 模型空回复的 assistant（只有 reasoning、无正文无工具）；
  - 输出被 `max_tokens` 截断时的半截回复（assistant）；
  - 用户拒绝工具的 tool 结果（assistant 已由工具调用完成时落库，缺的只是 tool 结果）；
  - 用户选择「自定义消息」的 tool 结果（同上）。
- **做法**：逐处补落库，并与内存 content 保持逐字节一致（tool 结果不带展示包装，
  重建时 `stripToolResultWrapper` 原样还原）。

### 🧱 重构：统一入口 `appendAndPersist`，把 add 与落库绑定为原子操作

- **为什么**：漏点反复出现的结构性原因是「add 与 save 两套调用」。只要 API 允许单独 add，
  新增分支就会继续漏。
- **做法**：
  - `appendAndPersist(messages, msg, persistAction)`：唯一允许追加新消息的入口，
    `persistAction` 不可为 null，传 null 直接抛 `IllegalArgumentException`；
    落库失败仍入内存（保证当轮可用），但记 ERROR，便于第一时间发现跨轮断裂；
  - `appendExisting(messages, msg)`：显式豁免入口，仅用于「消息已在 DB」的场景
    （历史重建拷贝、已由工具调用完成时落库的 assistant 副本、`latest_reminder` 字段合成、
    首轮系统提示词置顶）。刻意单独命名，让每一处豁免都能被 `appendExisting` 关键词检索审计。
- **效果**：`messages.add(` 从 24 处降至 6 处，且全部为统一入口内部实现 / 历史注释 /
  发送前 requestBody 清洗 / 首轮系统提示词置顶。

### 🔧 修复：图片处理警告只改内存不更新 DB

- **真因**：用户上传图片触发 warning（资产失效 / 格式不支持 / 超限）时，
  `FileVisionService.appendVisionWarnings` 把警告文本拼到最后一条 user 的 content 尾部 ——
  这是「改写已落库消息」，只改内存不更新 DB，下一轮 `buildHistoryUserContent` 用 DB 原 content
  重建，该条起前缀整段断裂。
- **做法**：新增 `ConversationMessageMapper.updateUserContent`（限定 `role='USER'`）与
  `MessagePersister.updateUserMessageContent`；在警告追加后由 `syncLastUserContentToDb`
  同步回写，content 已数组化时跳过并告警。

### 🔧 修复：子 Agent 汇总指令被显示成假用户气泡

- **真因**：汇总指令用 `saveUserMessage` 落库，`message_type=null`，前端 `processMessageGroups`
  按普通用户消息渲染成气泡，用户会看到一条自己从未发过的
  「所有子Agent任务已执行完毕…请输出最终汇总报告」。
- **做法**：新增 `MessagePersister.TYPE_INJECT_SUMMARY = "inject_summary"` 与
  `saveInjectedUserInstruction`；子 Agent 汇总分支改用它。后端重建仍按 `role=user` 还原，
  前缀连续性不受影响；前端 `startsWith('inject_')` 的既有分支会自动跳过，无需改前端。

### ✅ 审查：DB 重建与内存构建的顺序一致性

- 逐环节核对两条链路：DB 按 id ASC → 摘要插位 → 净化器 → 模式裁剪 → hoist → Provider 清洗；
  内存按重建 → 拷贝 → 静态块拼接 → 图片块注入 → 各分支末尾追加。
- 确认：`hoistSystemMessages` 只提真实 system（`inject_*` 保留 DB 原位）；`appendToFirstSystem`
  只拼真实 system；图片块 `file_id` 取 DB 持久化值、base64 由文件内容确定，跨轮稳定；
  `OutboundMessageNormalizer.reorder` 只重排字段不改列表顺序；14 处工具循环递归全部传同一
  `messages` 引用。未再发现顺序型破坏点。

### 🔢 版本号同步
- `pom.xml`（项目版本 → 4.1.6，产物 `code-craft-4.1.6.jar`）
- `frontend-v3/package.json`（`version`）
- `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.6.jar` 路径）
- `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.6
- 9 个文档头、4 个打包命令示例、FAQ 版本示例同步

### ⬆️ 升级说明
- 无数据库结构变更、无配置变更，覆盖安装即可；
- 需重启后端生效（修复的是上下文落库与重建链路）；
- 历史会话无需迁移：已落库的消息不受影响，缺失的注入类消息只影响其所在轮次，
  新一轮对话起前缀恢复连续。

---

## [4.1.5] - 2026-12-01

> **一次「带图消息跨轮重建丢块」的前缀缓存修复**：普通用户消息上传图片后，发送时 content 是
> 「text + file」多模态数组，下一轮从 DB 重建却只还原纯文本，导致该条起整段历史按未命中重算。
> 实测会话 933 某轮：17 次请求、输入 573 万 token，首条请求只命中 9.18%（29,440 / 320,655），
> 后续 16 次均为 98.5%~99.9%，整轮命中率被拖到 **94.62%**；修复后首条应与后续一致。
> 另修复「未到压缩水位线也提示正在整理上下文」的运行态误报。

### 🔧 修复：带上传图片的用户消息，跨轮重建丢失多模态块

- **真因**：`ContextBuilder.buildHistoryUserContent()` 只对 `message_type=TYPE_DESKTOP_INJECT`
  （桌面截图注入）重建多模态块；普通用户消息带图片时，落库只在 `file_reference` 记录资产引用，
  content 仅存纯文本。发送时 `FileVisionService.injectBlocksIntoLastUserMessage` 把它拼成
  「text + file」数组，跨轮重建却直接返回纯文本 —— 同一条消息两种形态，前缀缓存从该条起全部失效。
- **实测证据**：`ContextFingerprint` 报「会话=933 轮次=0 首条不一致 index=6，role: user → user，
  长度 405 → 317（差 -88）」；index=6 即会话第一条用户消息（带 `file_asset_id=1187` 的 PNG）。
  该条之后 291,215 token 全部按未命中重新 prefill，首条请求命中率仅 9.18%。
- **做法**：
  - `buildMessagesFromHistory` 新增会话级一次性加载 `file_reference` → `Map<messageId, assetIds>`，
    避免长会话逐条查库；
  - `buildHistoryUserContent` 不再限定 `TYPE_DESKTOP_INJECT`，**任何带资产引用的 user 消息**都按
    `buildFileBlocks` 重建同样的块（内部仍只接受受支持的图片 MIME，文档资产自动过滤）；
  - 文本块改用 `LinkedHashMap`，保证 `type → text` 的键顺序与发送侧完全一致，避免 JSON 字节差异。
- **效果**：历史中的带图消息在重建后与发送态逐字节一致，跨轮首枪不再从该条断裂；图片资产失效 /
  本地副本缺失时仍回退纯文本，不影响主流程。

### 🔧 修复：未到压缩水位线也显示「正在整理上下文」

- **真因**：`CompactionService` 在提交异步预压缩任务前就调用 `markCompacting`，而
  `getRuntimeStatus` 又用 `precompressingConversations`（会话锁）判断运行态。会话锁在阈值判断前
  就已加上，前端轮询会读到 `compacting=true`，表现为「没到水位线也在整理上下文，几秒就结束」。
- **做法**：会话锁保留在提交前（防并发重复提交）；`markCompacting` 延后到「读完 DB、确认达到阈值、
  真正要压缩」之后再执行；`getRuntimeStatus` 改为判断 `compactingStartedAt`，仅判断不压缩时保持 idle。
- **效果**：未达水位线时前端不再误显示整理中、不锁输入框；真正开始压缩时状态仍正常展示。

### 🔢 版本号同步
- `pom.xml`（项目版本 → 4.1.5，产物 `code-craft-4.1.5.jar`）
- `frontend-v3/package.json`（`version`）
- `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.5.jar` 路径）
- `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.5
- 9 个文档头、4 个打包命令示例、FAQ 版本示例同步

### ⬆️ 升级说明
- 无数据库变更、无配置变更，覆盖安装即可；
- 需重启后端生效（修复的是上下文重建与压缩运行态）；
- 历史会话无需迁移：已落库的带图消息会在下次重建时自动补回图片块。

---

## [4.1.4] - 2026-12-01

> **一次「跨轮上下文前缀断裂」的根治**：把「当轮内存态」与「跨轮 DB 重建态」收敛到同一个消息构造入口，
> 保证出站请求体逐字节一致。修复前实测跨轮第一枪命中率仅 18.29% / 49.44%（miss 132,624 / 164,815 token），
> 且 miss 量恰好等于上一整轮工具循环产生的内容量；同一轮内 `iteration>=1` 始终 99.7%+（复用同一内存列表）。
> 修复后两条链路统一经 `reorder` 收口，并配套 15 项自检断言。

### 🔧 修复：跨轮上下文前缀断裂

- **真因**：DeepSeek 上下文缓存按「请求前缀」命中。同一条消息在「当轮工具循环写入内存」与「下一轮从 DB 重建」两条链路上形态不一致 —— TOOL 消息多一个 `tool_name` 字段、字段顺序不同、`content` 存在性判定不同、`tool_calls` 序列化格式不同。前缀缓存按最长公共前缀命中，**第一条差异消息之后全部按未命中重新 prefill**。
- **做法**：新增 `OutboundMessageNormalizer` 作为出站消息形态的唯一构造 / 规范化入口：
  - `assistantWithToolCalls` / `toolResult`：当轮与重建两条链路共用同一构造，字段顺序固定为 `role → content? → tool_calls → reasoning_content` 与 `role → tool_call_id → content`；
  - `reorder`：发送前对每条消息做最后收敛 —— 按角色固定字段顺序、丢弃 `tool_name` / `_xxx` 等非协议字段、null / NullNode 归一空串、`tool_calls` 做 JSON 规范化（消除当轮累积态与 DB 反序列化态的格式差异）；
  - `stripInternalMessageFields`（无工具链路与工具循环共用的唯一出站口）改为对全部消息调用 `reorder`，任何来源的消息在发请求前都被收敛为同一形态。
- **重建侧**：`ContextBuilder` 的 assistant / tool 重建改用同一构造入口，不再各自拼装；`tool_name` 不再进入请求体。
- **自检**：新增 `OutboundMessageNormalizerTest`，覆盖 assistant / tool / user / system、NullNode、幂等共 15 项断言，全部通过。

### 🔢 版本号同步
- `pom.xml`（项目版本 → 4.1.4，产物 `code-craft-4.1.4.jar`）
- `frontend-v3/package.json`（`version`）
- `frontend-v3/package-lock.json`（头部 2 处）
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.4.jar` 路径）
- `electron/package-lock.json`（头部 2 处）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.4

### ⬆️ 升级说明
- 无数据库变更、无配置变更，覆盖安装即可；
- 需重启后端生效（修复的是请求出站形态）；
- 历史会话无需迁移：旧的已落库消息经统一 `reorder` 收敛后仍可正常恢复。

---

## [4.1.3] - 2026-12-01

> **一次「注入块位置漂移」的前缀缓存修复**：把真实系统提示词的落库时机提前到注入块与用户消息之前，
> 并禁止 compact 说明写入 `inject_*` 注入块 —— 保证「落库顺序 = 模型看到的顺序」。
> 排查依据：同一会话纯问答轮次首请求缓存命中仅 25.39%，而长轮次为 99%+；
> 根因是注入块/系统提示在消息序列前部发生位移，导致其后约 8.7 万 token 全部重新 prefill。

### 🔧 修复：首次会话 system 落库晚于 user，导致每轮重排

- 真因：`prepareConversationContext` 先落 user、再补存 system，DB 中 `id(system) > id(首条 user)`；
- 重建时只能靠 `hoistSystemMessages` 把 system 提到最前，模型顺序与 DB 顺序天然不一致；
- 改法：`handleChat` 在注入块和 user 落库之前检查 `hasRealSystemMessage`，首次会话先写 system；
- 效果：新会话天然是 `SYSTEM → inject_* → USER`，hoist 对新会话为 no-op。

### 🔧 修复：compact 说明可能写进 inject_* 注入块

- 真因：`appendToFirstSystem` 只按 `role=system` 找第一条，头部若为注入块会被追加内容；
- 改法：仅允许 `message_type` 为空或 `base_system` 的真实 system，跳过 `inject_*` 与旧 `[动态运行时注入]` 块。

### 🧭 原则：注入块是历史消息，不是 system

- `inject_detour` / `inject_skill_catalog` / `inject_exec_mode` / `inject_agents` / `inject_lesson`
  一律按落库 id 原位重构，不参与任何 system 重排或合并；
- `hoistSystemMessages` 仅保留给 2026-12-01 之前「先 user 后 system」的旧会话兼容。

### ✅ 验证

- `mvn -q -DskipTests compile` 通过；
- 复查版本号残留仅剩第三方依赖（chalk / compress-commons）与历史 CHANGELOG。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.1.3，产物 `code-craft-4.1.3.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.3.jar` 路径）
- `electron/package-lock.json`（仅头部项目版本，依赖版本未动）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.3
- README 中英徽章 + 9 个文档头（版本号与更新日期）

### ⬆️ 升级说明

- 无数据库变更；直接覆盖安装即可；
- 需重启后端使 Java 改动生效；
- 旧会话仍按兼容逻辑重排真实 system，不影响继续对话。

## [4.1.2] - 2026-11-30

> **一次技能导入导出的可靠性修复**：修掉了「导出的 SKILL.md 第 1、2 行出现两个 `---`」——
> 这会让标准客户端读到空 frontmatter、技能直接加载失败；同时补齐附件覆盖、超长字段截断、
> 超大文件拦截三个边界，以及置信度、描述在「导出 → 导入」往返中的两处数据丢失。
> **含数据库列扩容（skill.description → VARCHAR(1024)），重启后端自动迁移，可直接覆盖安装。**

### 🐛 修复：导出的 SKILL.md frontmatter 是空的

导出文件第 1、2 行连续出现两个 `---`，而标准解析器取「第一个 `---` 到下一个 `---` 之间」的内容 —— 正好是空，`name` / `description` 全部丢失，技能在 Claude Code 等客户端里加载失败。

- 真因：Jackson YAML（SnakeYAML 内核）默认开启 `WRITE_DOC_START_MARKER`，序列化时会自己先写一行 `---`；而 `buildSkillMarkdown()` 外层又手动补了一行 frontmatter 起始线，两层叠加；
- 改法：给 frontmatter 专用的 `ObjectMapper` 关掉该 Feature，分隔线只由外层写一次；
- 取舍：没有反过来「不手动写、直接用序列化器的 `---`」—— 收尾那行仍要自己补，两边各写一半更容易再次错位；
- 回归：新增 B0 组 6 条断言，按标准「逐行找闭合线」的方式解析；旧测试用的宽松切法恰好会漏掉这个 bug。

### 🐛 修复：导出附件会覆盖刚生成的 SKILL.md

技能附件目录（`skills/<id>/`）根下如果被用户放过一份 `SKILL.md`，`copyAssets` 会带 `REPLACE_EXISTING` 把它复制到导出目录，正好顶掉第 5 步刚生成的标准文件 —— 目录名对了，内容却是来路不明的旧文件，还会被算进附件数。

- 改法：复制时过滤「根目录下的 SKILL.md」（大小写不敏感）；`references/SKILL.md` 属于普通参考资料，仍然正常复制；
- 与导入侧对齐：导入本来就会跳过 SKILL.md，现在两边规则对称。

### 🐛 修复：超长 license / compatibility 会让整次导入失败

- 数据库列是 `VARCHAR(100)` / `VARCHAR(500)`，别人写的 SKILL.md 却不受这个约束 —— 一个 200 字符的 license 插入时直接 `Value too long`，用户只看到一串 SQL 报错；
- 改法：导入侧统一走 `truncateOrNull()`，超长截断并写进 warnings；
- 同类边界：重名后缀先给 `" (2)"` 留位置再截 base，避免「名字正好 100 字符 + 重名」变成 104 字符。

### 🐛 修复：超大 SKILL.md 可能把后端读 OOM

- `Files.readString` 之前没有任何体积检查，误选目录里一个几百 MB 的同名文件会把内存打满；
- 改法：先 `Files.size` 卡 5MB 上限再读，超限返回可读错误而不是让进程 OOM。

### ✨ 改进：置信度「有值就还原」

- 导出时一直有写 `metadata.codecraft.confidence`，但导入侧固定 0.5 —— 一个用了几十次练到 0.96 的技能，导出再导入直接归零；
- 改法：有值原样还原（校验 0~1，非法值回落 0.5 并提示），没有这个键才用 0.5 起步；
- 取舍：不从 `usage_count` 等统计字段反推 —— 那些是使用量，不该冒充训练结果。

### ✨ 改进：description 导出 / 导入统一按 1024 字符

- 导出按 Agent Skills 标准写满 1024，但数据库列只有 500、导入侧也只能收 500 —— 一个 800 字的描述往返一次少一半；
- 改法：`skill.description` 扩到 `VARCHAR(1024)`（老库由 schema.sql 末尾 ALTER 自动迁移），导入上限同步 1024，前端技能编辑抽屉的输入上限也从 200 提到 1024；
- 现在「导出 → 数据库 → 导入 → 手动编辑」四个环节都是 1024，任何一环都不再砍内容。

### ✅ 验证

- `SkillExportServiceTest`：60 项全过（新增 E4：源目录旧 SKILL.md 不混入、不计入附件数）；
- `SkillImportServiceTest`：56 项全过（新增 C6/C7/C8/C9/C10：超长字段截断、重名不破列宽、超大文件拦截、置信度三态、900 字描述完整保留）；
- `mvn test-compile` 通过；H2 2.3.232 实测 `ALTER COLUMN ... SET DATA TYPE VARCHAR(1024)` 生效且 `NOT NULL` 保留。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.1.2，产物 `code-craft-4.1.2.jar`）
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.2.jar` 路径）
- `electron/package-lock.json`（仅头部项目版本，依赖版本未动）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.2
- README 中英徽章 + 9 个文档头（版本号与更新日期）

### ⬆️ 升级说明

- **含数据库变更**：`skill.description` 由 `VARCHAR(500)` 扩到 `VARCHAR(1024)`，属于**只扩不缩**的兼容变更，历史数据不受影响；
- 迁移由 `schema.sql` 在启动时执行（`spring.sql.init.mode=always`），**重启后端即生效，无需手工执行 SQL**；
- 旧版本导出的 SKILL.md（带重复 `---`）仍可正常导入（导入侧解析是宽松的），重新导出即可得到标准格式；
- 可直接覆盖安装，无需卸载旧版本。

## [4.1.1] - 2026-11-29

> **一次前端体验打磨**：编辑器语法高亮换成 VSCode 配色并补齐十几种语言，
> 文件树获得根目录节点 / 当前文件高亮 / 未保存小点 / 定位按钮。
> **无后端接口、数据库与配置变更**，可直接覆盖安装。

### ✨ 新增：文件树「定位到当前打开的文件」

对应 IDEA 的 *Scroll from Source*，工具栏新增准星按钮：

- 点击后**逐层展开**从根到目标文件的全部祖先目录（单链压缩层也能正确展开），
  滚动到目标行居中，并把键盘操作目标切过去（定位完 `Ctrl+C` 就作用在这个文件上）；
- 目标不在当前项目下 / 文件已被删除时给出明确提示，而不是「点了没反应」；
- 没有打开的文件时按钮显示为禁用态（新增 `.cc-icon-btn:disabled` 通用样式，含 `:hover` 覆盖）。

### 🎨 优化：编辑器语法高亮改为 VSCode 风格

- 替换 CodeMirror 默认的 `defaultHighlightStyle`（那是**浅色背景**设计：关键字 `#708` 紫、
  字符串 `#a11` 深红、类型 `#085` 墨绿，放到 `#1e1e1e` 深色底上呈高饱和荧光）；
- 换成 VSCode 官方主题取值：深色 **Dark+**、浅色 **Light+** 各一套，
  色相收敛到 7 个（关键字蓝 / 控制流紫红 / 类型青 / 字符串橙 / 数字浅绿 / 函数黄 / 变量浅蓝），
  **标点与运算符不再上色**；
- 高亮样式放进 `Compartment`：切深/浅主题只重配高亮项，不重建编辑器 ——
  undo 历史、光标位置、滚动位置全部保留；
- `auto` 模式监听 `prefers-color-scheme` 实时跟随系统，监听器在组件卸载时解绑。

### ✨ 新增：多语言语法高亮（脚本 / 配置 / 前端）

修复「只有 Java 有高亮」的问题，根因有两条：

1. **语言映射串了**：`.vue` / `.html` 在映射表里被写成 `xml`，而 `languageExtension()`
   的 `switch` 里是 `case 'vue'` / `case 'html'` —— 这两个分支**永远命中不了**，
   前端文件全部落到 `default: return []`（纯文本）；
2. **switch 只覆盖 8 种语言**，其余（`bash` / `powershell` / `yaml` / `ini` / `dockerfile` /
   `diff` / `c` / `cpp` / `go` / `rust` …）没有分支。

改动：

- 新增依赖 `@codemirror/lang-xml`（真 XML / SVG）与 `@codemirror/legacy-modes`
  （CodeMirror 6 没有独立包的脚本 / 配置类语言，用 `StreamLanguage` 包一层）；
- `language-detect.ts`：`vue → 'vue'`、`html/htm → 'html'`，XML / SVG 保持 `'xml'`，
  展示名补 `HTML` / `Vue` / `XML`；
- 语言分支从 8 种扩到 20+：官方包覆盖 js/ts/json/vue/html/xml/css/scss/less/md/py/java/sql；
  legacy-modes 覆盖 **bash / powershell / yaml / ini / dockerfile / diff / c / cpp / csharp /
  kotlin / go / ruby / swift / groovy**；Rust 暂用 C-like 近似（两者都没有 Rust 语法包）；
- 配色表补 `tagName` / `attributeValue` —— 否则 HTML / Vue / XML 的标签名与属性值仍然不上色，
  「解析了但看起来像没高亮」；同时补 markdown 的标题 / 强调 / 链接 / 删除线 / 引用。

> 体积代价：编辑器 chunk `662 KB → 740 KB`（gzip `238 → 264 KB`），换来十几种语言的高亮。

### 🎨 优化：标签栏选中态与文件树「当前文件」高亮

- **标签栏**：原选中态用 `--card` 作底色，而深色主题下它比标签栏底 `--card-2` 更暗 ——
  选中标签看起来是「凹」进去的，这正是「选中效果不明显」的根因。改为 accent 淡底 +
  accent 边框 + 顶部 2px 标识条（对齐活动栏 `is-on` 的视觉语言）；
- **文件树当前文件**：`ProjectFileTree` 改为**直接读取 workspace store 的激活标签**，
  抽屉 / 代码视角侧栏 / 工作区「文件树」标签三个使用点自动一致（此前只有抽屉内嵌编辑器有该状态，
  代码视角下永远不会高亮）；整行淡紫底 + 左侧 accent 竖条，文字保持正文色；
- **未保存小点**：文件树行尾新增橙色 6px 圆点（目录不显示），搜索结果行同样支持。

### ✨ 新增：文件树根目录节点

- 根目录本身作为 **level 0** 的一行（与 IDEA / VS Code 一致），可折叠；
  子项从 level 1 起，缩进自然多一层；
- 折叠时不加载子项（省一次目录请求）；换根目录 / 刷新时默认展开新根
  （否则刷新后树只剩孤零零一行根目录）；
- 右键根节点即可对项目根新建 / 粘贴（右键菜单的新建项本就只对目录行显示）。

### 🗑️ 移除：文件树工具栏的「新建文件 / 新建文件夹」

根目录成为真实一行后，右键它就能对项目根新建，工具栏再放一遍属于重复入口
（右键菜单里的两个入口保留）。同时清理了只为工具栏服务的 `createTargetDir` /
`askNewFileHere` / `askNewFolderHere` 三个无调用方的函数。

### 🐛 修复

- **撤销修改后未保存标记不复位**：`WorkspaceFileView` 监听 `computed(dirty)` 时，
  `Ctrl+Z` 让 `content` / `original` 几乎同时变化，中间态被合并，`true → false` 的跳变会漏掉 →
  改为直接监听源数组 `[content, original]`；
- **刷新后脏标记残留**：workspace 持久化的 `tab.dirty=true` 在「加载完成、内容没变」时
  watch 不触发，橙色小点与状态栏「未保存」永久残留 → 在 `load()` 的 `finally` 中无条件同步一次；
- **根目录行可被重命名 / 删除**：根节点成为真实行后，右键菜单原本没有行级过滤 ——
  对根重命名会把工作目录搬走、删除会把整个项目送进回收站。
  菜单入口加 `v-if="!isRootRow(row)"`，`askRename` / `doDelete` 内再做一道防御；
- **路径分隔符不一致导致高亮 / 小点 / 定位漏判**：workspace 标签的 `payload.path` 来自聊天文件链接时
  是正斜杠（`E:/a/b`），而树里的 `row.path` 由后端拼成反斜杠（`E:\a\b`），
  严格 `===` 会把同一个文件判成两个 → 新增模块级 `normPath()`（只用于比较），
  行高亮 / 小点 / 定位后的选中全部走归一化比较；
- **打开「文件树 / Git / 终端」标签后定位按钮变灰**：这些面板标签没有 `path`，
  直接取激活标签会让 `highlightPath` 变空 → 激活标签不是文件时回退到同栏最后一个带路径的文件标签。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.1.1，产物 `code-craft-4.1.1.jar`）
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.1.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.1
- `README` / `README_EN` 版本徽章

---

## [4.1.0] - 2026-11-29

> **一次形态升级**：新增「代码视角」四区工作台（活动栏 / 侧边面板 / 编辑器 / 聊天面板），
> 并**移除经典版前端** —— v3 从此是唯一前端，根路径 `/` 会 302 跳转到 `/v3/`。

### ✨ 新增：代码视角（IDE 四区工作台）

聊天页头部新增「对话 / 代码」分段控件（两视角共用同一个控件、同一套图标），切到代码视角后：

```
活动栏 48px → 侧边面板(可调宽) → 编辑区(多标签/分屏/终端) → 聊天面板(可调宽)
```

- **活动栏**：项目 / 源代码管理 / 会话 / 智能体四个面板入口 + 设置 + 账号，二次点击当前项收起；
  有后台任务运行时「会话」图标亮角标；
- **侧边面板**：复用项目已有组件 —— 项目 = `ProjectFileTree`、Git = `GitChangePanel`、
  会话 = 简化列表（搜索 / 切换 / 新建 / 状态徽章）、智能体 = `ChatAgentPicker`；
  完整会话管理（重命名 / 导出 / 删除）仍在对话视角，功能没有减少；
- **编辑区**：多标签 + 分屏 + CodeMirror 6 + 面包屑 + 底部终端（按需挂载 xterm）+ 真实 Git 分支状态栏；
- **聊天面板**：复用同一个 `.cc-chat` DOM（切视角不丢滚动位置、草稿与折叠状态），
  从「主列」变成右侧固定宽面板。

**拖拽调宽（两侧对称）**：

| 面板 | 拖拽边 | 范围 | 双击复位 | 保护 |
|---|---|---|---|---|
| 侧边面板（文件树） | 右边缘 | 190~520px | 260 | 编辑区最小保留 420px |
| 聊天面板 | 左边缘 | 340~720px | 400 | 同上；侧栏折叠时上限自动放宽 |

宽度与折叠状态存 `ideLayout` store（`v3.ide-layout`），重启保持；
恢复时走一次幂等的 `normalize()` 收敛（持久化值绕过 setter 的 clamp，坏值会被拉回合法区间）。

**编辑器全屏（zen）**：只留编辑区，Esc 或浮层按钮退出（不持久化，刷新回正常布局）。

**快捷键**（除切换视角外均只在代码视角生效）：

| 快捷键 | 作用 |
|---|---|
| `Ctrl+Shift+L` | 对话 / 代码视角互切（对话视角也可用） |
| `Ctrl+B` | 侧边面板折叠 / 展开 |
| `Ctrl+J` | 底部终端折叠 / 展开 |
| `Ctrl+Alt+F` | 编辑器全屏 |
| `Ctrl+Alt+C` | 聊天面板折叠 / 展开 |

> 输入框与代码编辑器里打字时，`Ctrl+B` / `Ctrl+J` 不抢键
> （否则聊天输入框按 `Ctrl+B` 会把侧栏折起来）。

### 🗑️ 移除：经典版前端（v3 成为唯一入口）

- 删除 `frontend/`（经典版源码）与 `src/main/resources/static/`（经典版产物）；
- **根路径 `/` 与旧 SPA 路由统一 302 到 `/v3/`**（`SpaConfig`）。
  用重定向而不是 forward：v3 的 Vite `base: './'` 依赖「URL 以目录结尾」解析相对路径，
  forward 会让 `./assets/` 解析成 `/assets/` → 全 404 白屏；
- `pom.xml` 只构建 `frontend-v3`（`install-node-and-npm` 的 workingDirectory 改指向 v3）；
- **Electron 探活兼容 302**：`httpProbe` 返回值新增 `location`，「是否自家后端」的判断改为
  「页面特征 **或** 3xx 且 location 指向 `/v3/`」—— 否则根路径改 302 后 body 为空，
  会被误判成「端口被第三方程序占用」而拒绝启动后端；
- 删除账号菜单的「切换到经典版」按钮、`utils/ui-version.ts`、`cc.uiVersion` 版本偏好；
- `scripts/sync-version.sh` 清理 `frontend/` 旧路径（CI 打包会执行它）。

### ✨ 新增：文件树单链压缩

- 目录满足「只有一个子项，且子项也是目录」时并成一行（如 `java/com/example/agentdeepseek`），
  遇到兄弟目录 / 文件 / 空目录 / 6 段深即停止；
- 合并行的身份取**链最深处**那个目录：展开、右键新建、拖拽落点都在最深层生效；
- 保护：单层最多探测 60 个目录（**按目录计数**，前面一堆文件不占探测名额）、
  结果按起始目录缓存、`refresh()` 与换根目录时清空缓存、单次请求失败按当前层收手降级。

### 🐛 修复

- **持久化宽度不经过 clamp**：`v3.ide-layout` 反序列化后直接覆写 ref，存了 0 / null 等坏值时
  表现为「刷新后面板宽度 0、拖拽也救不回来」→ 新增幂等 `normalize()`，进入聊天页时收敛一次；
- **三处拖拽在组件卸载时不释放 window 监听**（侧边面板 / 终端 / 聊天面板）：
  拖拽中切视角会继续改写已经看不见的面板宽度、`col-resize` 光标卡住 →
  保存清理函数 + `onBeforeUnmount` 兜底，`pointerup / pointercancel / 卸载` 三路共用；
- **`Ctrl+B` / `Ctrl+J` 在输入框里抢键**：聊天输入框按 `Ctrl+B` 会把侧栏折起来 → 加输入态判断；
- **文件树并发 rebuild 互相覆盖**：压缩预取让单次 rebuild 变慢，快速展开多个目录时
  旧结果会盖掉新结果（少展开一层）→ 加 `rebuildSeq`，过期结果直接丢弃；
- **AppShell 卸载未清理 `cc-code-layout`**：退出登录后登录页的标题栏会误用单列布局。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.1.0，产物 `code-craft-4.1.0.jar`）
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.1.0.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.0
- README / README_EN 徽章、docs 头部版本标注

### ⚠️ 升级须知

- 必须**重新打包**（`mvn clean package` 会同时构建 v3 前端）；
- 旧书签（`/chat-assistant` 等）不会 404，会 302 落到 v3 首页；
- 桌面端无需改动启动地址（仍加载根路径，由 `loadURL` 自动跟随 302）；
- 用 `-DskipFrontend=true` 打包时**必须先手动构建过前端**，否则 jar 里没有 `/v3/` 资源。

## [4.0.3] - 2026-11-29

> **⚠️ 本版本已重发**。首次发布的 4.0.3 因主进程 IPC 通道重复注册
> （`shell:showItemInFolder` 被注册了两次，而项目里原本就已有该 handler），
> `ipcMain.handle` 重复注册会让 Electron 在**加载主进程代码时**直接抛错，
> 表现为**应用启动即崩溃**。
> 现已删除该重复 handler 并重新发布同一个版本号 —— 如果你装过崩溃的那版，
> 请重新下载覆盖安装。功能与本文其余描述一致，无其他改动。

> **修好「拖拽到桌面无反应」和「桌面复制粘不进来」**，并补上「在资源管理器中显示」
> 作为「把文件取到桌面」的实际路径。
> 4.0.1 / 4.0.2 的拖拽导出其实一直没生效——漏了 Electron 要求的 `preventDefault()`。

### 🐛 修复：拖拽到桌面完全没反应（4.0.1 起一直存在）

- **根因**：Electron 官方的 `startDrag` 示例里，`dragstart` 处理器**必须先调
  `event.preventDefault()`**。不阻止默认行为，Chromium 会继续走自己的 HTML5 拖拽流程，
  主进程的 `webContents.startDrag` 被完全忽略——前端 `ipcRenderer.send` 返回成功、
  主进程也确实执行了，但系统层面根本没启动原生拖拽；
- 表现就是「拖出去，拖影飘回原位，桌面上什么都没有」，且**没有任何报错**；
- 4.0.1（当时还要求按 Alt）和 4.0.2（去掉 Alt 后）都漏了这一步；
- **已修**：`onDragStart` 调 `startDrag` 前加上 `ev.preventDefault()`。
  浏览器环境走不到这行（前面有 `if (!api?.startDrag) return` 提前返回），HTML5 拖拽不受影响。

### 🐛 修复：桌面复制文件 → 文件树粘贴报「剪贴板里没有文件」

- **根因**：4.0.2 只读了 `FileNameW` 一种剪贴板格式。不同 Electron / Windows 版本下，
  同一个「复制文件」动作写入的格式名不一样——`CF_HDROP` 是系统标准名，
  `FileNameW` 是 Chromium 内部名，某些环境只有其中一个能读到内容；
- **已修**：依次尝试 `CF_HDROP` → `FileNameW` → `FileName`，任一读到即返回；
- 同时兼容**两种数据布局**：DROPFILES 结构（首 4 字节是文件列表偏移）与裸路径列表
  （直接是 UTF-16LE 路径串，无头部）——判断依据是首 4 字节解出的偏移是否落在 buffer 内；
- 全部读不到时把 `clipboard.availableFormats()` 打到主进程日志，
  下次报同样问题时能直接看到该试哪个格式名；
- 前端错误提示拆成两种情形（「真的没复制」vs「在文件树里复制但没选中行」），
  原来只说了第一种，用户会以为软件坏了。

### ✨ 新增：在资源管理器中显示

- 文件树右键菜单新增「**在资源管理器中显示**」（仅桌面端可见），
  打开文件所在文件夹并**高亮选中**它；
- **为什么需要它**：浏览器内核禁止向系统剪贴板写入**文件**（只允许文本 / HTML / 图片），
  所以「文件树 `Ctrl+C` → 桌面 `Ctrl+V`」**在技术上不可能实现**，不是没做。
  这个菜单项是那条路径的替代——打开所在文件夹后用户自己复制一次就完成了意图；
- 主进程用 `shell.showItemInFolder` 而不是 `openPath`：前者会高亮选中目标文件，
  源目录有几百个文件时用户不用再找一遍。

### 🔄 文案修正

- 文件树右键菜单底部提示原为「拖文件到目录上可移动；**按住 Alt** 拖出到系统」——
  4.0.2 已经去掉了 Alt 修饰键，这句一直没同步。现改为
  「桌面端：直接拖出即可导出到桌面 / 资源管理器；树内移动请用剪切 → 粘贴」。

### 📌 三条路径的完整状态

| 需求 | 状态 |
|---|---|
| 桌面 → 文件树（拖拽） | ✅ 容器级 drop，落点可为目录行或空白（根目录） |
| 桌面 → 文件树（Ctrl+C / Ctrl+V） | ✅ 本版修复（多格式读取） |
| 文件树 → 桌面（拖拽） | ✅ 本版修复（补 `preventDefault`） |
| 文件树 → 桌面（Ctrl+C / Ctrl+V） | ❌ **技术上不可能**，用「在资源管理器中显示」替代 |
| 文件树内部移动 | ✅ 右键剪切 → 粘贴（桌面端拖拽被 startDrag 接管，是明确取舍） |

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.0.3，产物 `code-craft-4.0.3.jar`）
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `frontend/package.json` / `frontend/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.0.3.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.0.3
- README / README_EN 徽章、13 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- 无数据库结构变更，无需迁移；覆盖安装即可；
- **Electron 侧有改动**（`main.js` / `preload.js`），**必须重新打包**才生效，
  `npm run dev` 不会热更新主进程代码；
- 升级后建议实测三条路径：拖出到桌面、从桌面拖入、从桌面复制后粘贴；
- 系统剪贴板**读取**仍只支持 Windows（`FileNameW` / `CF_HDROP` 是 Windows 格式）。

---

## [4.0.2] - 2026-11-28

> **文件图标换成真图形 + 补全手动模式 + 快捷键说明页 + 系统剪贴板粘贴**。
> 上一版的文字徽章换成 vscode-icons 的真实图形图标；FIM 补全新增 `Alt+Q` 手动触发
> 与自动/手动切换；新增快捷键说明页；支持从资源管理器复制文件后直接粘进文件树。

### ✨ 文件类型图标：文字徽章 → 真图形

- 从 Iconify 的 **`vscode-icons`** 图标集取回 **14 个真实图标**（Java 咖啡杯、Vue 三段 V、
  TypeScript 的 T 方块、Markdown 的 M↓ 框…），替换上一版的「淡底 + 缩写」文字徽章；
- **为什么内联而不装 `@iconify-json/vscode-icons`**：那是约 3 MB 的全量 JSON，
  `import` 后 Rollup 无法按属性访问做 tree-shaking；只取用到的 14 个约 8 KB；
- **为什么必须 `addIcon` 离线注册**：`@iconify/vue` 默认会去 `api.iconify.design` 实时拉图标，
  Electron 打包后离线环境会一个都不显示。内联 body 后完全本地化；
- **三层兜底**：图形图标 → 文字徽章 → 通用文档图标，任何文件名都不会渲染成空白格；
- 图标集覆盖：`java / ts,tsx / js,jsx / vue / json / yml,yaml / md / xml / html / css,scss,less /
  py / sql / sh,bat,ps1 / 图片 / txt / 配置(.env,.ini,.toml,.lock)`；
- **体积代价**：主 chunk gzip +13.87 kB（含 `@iconify/vue` 运行时约 6 kB + 图标数据约 8 kB）。

### ✨ FIM 补全支持手动模式

- 新增 **`Alt+Q`** 手动触发。选它的理由是**单手键位**：左拇指按 Alt + 左无名指按 Q，
  高频操作不用换手（`Ctrl+I` 需要左右手配合，`Ctrl+Space` 会被中文输入法抢占）；
- **两种模式下都生效**：自动模式下按它可跳过 350ms 防抖等待、立即请求；
- 编辑器头部新增「**自动 / 手动**」切换按钮。用文字而非图标——
  用户按 `Alt+Q` 没反应时，第一件要确认的就是「我是不是在手动模式」，一个 ⚡ 图标说不清这件事；
- **手动模式输入时完全不发请求**，只有按 `Alt+Q` 才请求。切到手动时弹一次提示说明按键组合；
- 手动模式下按 `Alt+Q` 先在光标处显示 **`…` 占位**：
  从按键到拿到结果有 200~1500ms，屏幕上若毫无变化，用户会以为没生效并反复按；
- 模式存在 `settings` store 的 `fimMode`，随 `persist: true` 跨会话记忆，默认 `auto`。

### ✨ 快捷键说明页

- 新增 **设置 → 系统配置 → 快捷键**（`/shortcuts`），**5 组共 24 条**键位，
  每条包含上下文说明（如「文件树面板获得焦点时」）与边界行为备注（如「未选中行时粘到项目根目录」）；
- **单一真相源**：数据全部来自新增的 `utils/shortcuts.ts`，页面只负责渲染。
  快捷键文档最常见的失败方式是「代码改了文档没改，用户按了没反应」——
  沿用项目里 `menu.config.ts` 是唯一权威的同一原则；
- 键位清单来自**全项目代码扫描**（`CodeEditor` / `ProjectFileTree` / `ChatComposer` /
  `ImageLightbox` / 各弹层的键盘处理），不是凭记忆编写；
- 新增 `i-keyboard` 图标（sprite 里原本没有这个图标）。

### ✨ 从系统剪贴板粘贴文件

- 支持「在资源管理器 / 桌面 `Ctrl+C` 复制文件 → 文件树 `Ctrl+V` 粘贴」；
- **为什么必须在主进程做**：Windows 剪贴板里存的是 `CF_HDROP` 格式，
  Chromium 出于安全考虑**不会**把它暴露成 `clipboardData.files`，
  渲染进程的 paste 事件里文件列表是空的——这不是 bug，是浏览器沙箱的硬限制；
- 主进程按 `FileNameW` 读取原始 Buffer 并解析 DROPFILES 结构：
  首 4 字节是文件列表相对结构起点的偏移，之后是一串以 `\0` 结尾的 UTF-16LE 路径，整个列表以双 `\0` 结束；
- `preload.js` 暴露 `readClipboardFiles`，前端拿到绝对路径后复用现有 `fsOperation('copy')`；
- 目标目录规则与内部粘贴一致：选中目录 → 粘进去；选中文件 → 粘它旁边；未选中 → 根目录。

### 🐛 修复

- **`Ctrl+V` 完全失效**：粘贴逻辑被挡在 `if (!row) return` **之后** —— 没有选中行时按 Ctrl+V
  直接返回，**且没有任何报错**。用户复制文件后点一下空白处取消选中，再粘就完全没反应；
- **拖拽覆盖框出现两个框**：`.cc-composer` 的 `outline` 和 `.cc-composer-drop` 的 `border`
  同时在画框，后者盖住整个 `cc-composer-wrap`（比输入框大一圈）。
  已删除后者的边框与底色，只保留居中提示文字，现在只有一个框且正好是输入框边界；
- **Git 面板徽章样式错乱**（4.0.1 遗留）：文件树改用内联样式注入颜色后，
  Git 面板仍传实色 `background`，变成「实色底 + 继承来的深灰字」，比改动前更难读。
  现两处统一走 `fileBadgeStyle()`。

### 🔄 交互调整

- **移除 4.0.1 新增的「粘贴到根」按钮**：那个按钮是为「根目录不是一行、右键菜单够不着它」加的，
  但摆在工具栏上像个体外功能。改为更自然的规则——**`Ctrl+V` 时若没有选中行，直接粘到根目录**。
  按钮是多余的。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.0.2，产物 `code-craft-4.0.2.jar`）
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `frontend/package.json` / `frontend/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.0.2.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.0.2
- README / README_EN 徽章、13 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- 无数据库结构变更，无需迁移；覆盖安装即可；
- **Electron 侧有改动**（`main.js` / `preload.js` 新增剪贴板读取 IPC），
  **必须重新打包**才生效，`npm run dev` 不足以让主进程代码热更新；
- **系统剪贴板粘贴目前只支持 Windows**：`FileNameW` 是 Windows 专用剪贴板格式，
  macOS / Linux 上读取会返回空数组（前端有明确提示）；
- 行为变化：文件树 `Ctrl+V` 在未选中任何行时粘到项目根目录
  （4.0.1 需要先选中某一行才能粘，否则毫无反应）；
- 行为变化：文件图标从文字徽章换成图形图标，视觉变化较大。

---

## [4.0.1] - 2026-11-28

> **文件树交互修正 + 拖拽到系统打通 + 右侧面板出口补齐**。
> 单击改双击（终于能选中文件按 Ctrl+C 了）、补上「粘贴到根目录」入口、
> 修掉粘贴后整棵树收起的问题；打通「把文件/文件夹拖到桌面」——根因是
> 相对路径被主进程静默丢弃；抽屉模式补上切回标签的出口。

### ✨ 文件树交互

- **单击改双击打开**：此前点一下就打开文件，用户根本没机会选中它去 `Ctrl+C`。
  现在文件**单击只选中、双击才打开**；目录保持单击展开/收起（资源管理器习惯，双击反而会「点两下又关上了」）。
- **新增「粘贴到根目录」入口**：右键菜单的粘贴必须依托某一行，而根目录不是一行——
  复制文件后想粘到项目根，此前只能先随便粘到某个子目录、或者先建个子目录再粘进去。
  工具栏新增「粘贴到根」按钮，**仅在剪贴板非空时显示**（没复制东西时摆一个永远灰着的按钮只会让人困惑）。
- **拖入文件到列表空白区域**：此前只有每一行有拖放 handler，
  把桌面文件拖到树的空白处（最自然的位置）时浏览器不给任何反馈，表现为「拖进去什么都没发生」。
  现在容器级接管，**落点 = 当前根目录**，并有整块虚线高亮。

### ✨ 拖拽到桌面 / 资源管理器

- **去掉 Alt 修饰键，直接拖即可**，文件和文件夹都支持。
  此前要求按住 Alt 才触发原生拖拽，理由是 `startDrag` 会接管整次拖拽、导致树内拖放失效——
  但用一个用户不可能知道的隐藏按键去换这点好处是错的，实际表现就是「拖出去没反应」。
- **根因修复：相对路径被静默丢弃**。文件树里的 `row.path` 是**相对项目根**的路径
  （后端用 `resolveInside(root, path)` 拼，对 HTTP 接口完全够用），
  而主进程 `fs:startDrag` 里有 `if (!path.isAbsolute(filePath)) return` ——
  相对路径直接被丢掉，且 `ipcRenderer.send` 是单向的，前端完全无从得知。
  现在前端在调用前统一转成绝对路径（**按格式判断**，如果后端将来改成返回绝对路径也不会拼出畸形结果）。
- **代价（必须知道）**：桌面端「拖到另一个目录移动」不再可用，改用右键「剪切 → 粘贴」；
  浏览器端没有 `startDrag`，仍走标准 HTML5 拖拽，树内移动照常可用。

### ✨ 右侧面板

- **抽屉补上「标签模式」切回按钮**：`workspaceMode` 是持久化设置（`persist: true`），
  而切到抽屉后唯一的切回入口在外观设置页里。用户找不到它，退出重进仍然是抽屉——**等于卡死回不去**。
  现在抽屉头部右侧有「标签模式」按钮，一键切回并自动展开工作区
  （`workspaceMode` 只管「哪种形态」，工作区自身还有 `open` 状态，两个必须一起设置）。

### 🐛 修复

- **粘贴后整棵树收起**：`refresh()` 里硬编码了 `expanded.value = new Set()`，
  而新建 / 粘贴 / 删除 / 恢复 / 重命名 **5 个操作全调它**。用户刚往某个深层目录粘贴一个文件，
  整棵树立刻全部收起，还得重新一层层点开。改为**默认保留展开状态**，只有「切换根目录」时清空
  （那时旧路径已失效）。顺带把模板的 `@click="refresh"` 改成 `@click="refresh()"`——
  否则按钮会把 `MouseEvent` 当参数传进去（恰好 truthy 不出错，但不该靠巧合）。
- **文件类型徽章在 Git 面板样式错乱**：上一版把 `.cc-ftree__badge` 的白字改成内联注入，
  但 Git 面板仍传实色 `background`，结果变成「实色底 + 继承来的深灰字」，比改动前更难读。
  现在两处统一走 `fileBadgeStyle()`，`.cc-git__type` 尺寸同步调成 18×15 / 7px。
- **`dragSource` 残留导致拖入永久失效**：`startDrag` 接管后 DOM 的 `dragend` 可能不再派发，
  拖拽态清不掉，而拖入判断靠它区分来源（`if (dragSource.value) return`）。
  结果是**拖出一次文件之后，从桌面往里拖再也不响应**，且症状完全联想不到上一次拖拽。
  现在 `startDrag` 之后立即清理拖拽态。

### 🎨 视觉

- **文件类型徽章重做**：高饱和实色块 + 6.5px 白字 → **同色 14% 淡底 + 主色文字 + 38% 细边框**，
  尺寸 18×16 → 20×16，圆角 3px → 4px，字号 6.5px → 7.5px。
  一排「彩色色纸」变成一排淡色小标签，与周围的淡紫/灰白色阶同属一个体系，
  文字对比度反而更高，深色主题下也不会变成刺眼亮块。
- **拖拽覆盖框与输入框对齐**：`.cc-composer-drop` 用 `inset: 0` 铺满 `.cc-composer-wrap` 的**全宽**，
  而真正的输入框是 `max-width: var(--content-max)` 居中的——宽屏下遮罩比输入框大出一整圈，
  看起来像「覆盖了整个聊天面板」。加 `max-width` + `margin: auto` 后严丝合缝。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.0.1，产物 `code-craft-4.0.1.jar`）
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `frontend/package.json` / `frontend/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.0.1.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.0.1
- README / README_EN 徽章、13 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- 无数据库结构变更，无需迁移；覆盖安装即可；
- 纯前端改动（5 个文件），**必须重新 `npm run build` 并重新打包**才生效；
- 行为变化：文件树**单击不再打开文件**，改为双击；
- 行为变化：桌面端**拖拽 = 导出到系统**，树内移动请用右键「剪切 → 粘贴」。

---

## [4.0.0] - 2026-11-28

> **编辑器内核换代 + AI 代码补全**：代码编辑器从自研伪富文本（`pre` + 透明 `textarea` 叠加）
> 换成 **CodeMirror 6**，文件树与 Git 面板补上文件类型识别与层级引导线；
> 新增 **FIM（Fill-In-the-Middle）灰字补全**，光标处直接预测你接下来要打的代码，
> `Tab` 接受、`Esc` 取消。补全复用聊天已配置的 DeepSeek 密钥，无需额外配置。

### ✨ 代码编辑器换成 CodeMirror 6

- **为什么换**：原实现是 `pre` 高亮层 + 透明 `textarea` 输入层，约 800 行代码，
  每加一项编辑器基本功（行号、当前行高亮、查找、滚动同步）都要自己实现；
  且下一步的灰字补全需要**像素级光标测量**（镜像 span 测宽度），
  要处理 tab / 全角 / 折行 / 滚动四种边界，是最容易出 bug 的部分；
- **关键取舍**：没有选 Monaco。项目用 Vite 8，Monaco 依赖 worker + 构建插件，
  那类插件普遍滞后于 mainline Vite；CM6 是纯 ESM，Vite 原生支持，零构建配置；
- `CodeEditor.vue` 重写，**净减 153 行**，同时白得语法高亮、括号匹配、
  自动缩进、撤销栈、查找面板、选区绘制；
- **接缝零改动**：`modelValue` / `original` / `save` / `close` 全部保持原样，
  `ProjectFileTree`（抽屉内嵌）和 `WorkspaceFileView`（标签页）一行未改；
- **主题走 CSS 变量**：`.cm-activeLine` → `var(--card-2)`、选区 → `var(--accent-lt)`，
  深浅色自动跟随，不维护两套配色；
- **首屏体积减半**：`CodeEditor` 改为 `defineAsyncComponent` 异步引入，
  CM6 全家桶（660 kB）单独成 chunk，**主 chunk gzip 331.55 → 188.22 kB（-43.6%）**。

### ✨ FIM 灰字补全（新增）

- 新增 `FimService` + `POST /api/code/complete`，走 DeepSeek 的 `/beta/completions`
  独立端点（不是 `chat/completions`——FIM 传的是 `prompt` + `suffix`，模型只填中间那段）；
- **凭据复用聊天配置**：`api_key` / `base_url` / `model` 全部从 `llm_provider` 表读取，
  不新增任何 yml 配置项，也不会出现「聊天能通、补全 401」的双份密钥错位；
- `base_url` 自动归一化：`https://api.deepseek.com` / `.../v1` /
  `.../v1/chat/completions` 统一改写为 `.../beta`（12 个用例覆盖，含幂等与网关路径保护）；
- **灰字用 `Decoration.widget`**：挂在文档位置上，位置由 CM6 自己算，不做任何像素测量；
- 三个易错点已处理：`ghostKeymap` 必须排在 `indentWithTab` 之前（否则 `Tab` 被缩进吃掉）；
  文档或选区一变灰字立即失效；过期响应按序号丢弃；
- 前端防抖 350ms + 后端 30 秒 Provider 缓存 + 结果 LRU，
  未配置时收到一次「没配好」就本会话停手，不会每敲一个字发一次注定失败的请求。

### ✨ 文件树与 Git 面板可读性

- **文件类型徽章**：新增 `file-icon.ts`，约 60 个扩展名 + 12 个特殊文件名映射成
  彩色缩写块（`TS` 蓝、`VUE` 绿、`JSON` 灰），替换原来「所有文件同一个灰图标」；
  不引 `@iconify-json/*`（全量 JSON 约 3 MB，无法 tree-shake），
  改为 18×16 固定宽度色块，文件名起始位置完全对齐；
- **缩进引导线**：每层一条 1px 竖线，条数 = 层级。
  实现上让模板把 `level` 写成 CSS 变量 `--depth`，再用
  `width: calc(var(--depth) * 14px)` 限制渐变重复范围；
- 选中态加左侧 2px 竖条，扫描时比整块淡紫底更好定位；
- Git 变更行补上类型徽章 + **父目录**（原来只显示 `baseName`，
  `src/api/user.ts` 和 `src/model/user.ts` 会显示成两行一样的 `user.ts`）。

### 🐛 修复

- **切换文件时灰字残留**：`watch(path)` 只重配语言、不改文档内容，
  触发不到「文档变了就失效」的保护，导致文件 A 的补全原样出现在文件 B 上；
- **打开文件时多发一次补全请求**：外部回写也是 `docChanged`，
  改用 CM6 `Annotation`（`ExternalSync`）标记，跟着 transaction 走，不依赖布尔标志；
- **补全缓存 key 位污染**：原写法 `((long) prefix.hashCode() << 32) ^ suffix.hashCode()`
  中 `int` 会符号扩展，负数的 `0xFFFFFFFF` 把高 32 位的 prefix hash 全部污染，
  不同 prefix 可能命中同一缓存项、返回别人的补全；改为标准 64 位滚动 hash；
- **每次补全查一次数据库**：Provider 配置加 30 秒缓存（`null` 结果同样缓存）；
- **占位符 API Key 被当成真 Key**：`__MUST_CONFIGURE_API_KEY__` 会通过判空检查，
  拿假 Key 发请求得 401，用户看不出是「没配」还是「配错」；
- **`.env.local` 没有徽章**：扩展名取到 `local` 查不到，补 `.env.*` 前缀判断；
- **组件卸载后定时器仍在跑**：`onBeforeUnmount` 补 `clearTimeout` + 序号自增。

### ✨ 项目文件面板从只读变可写

- 新增 `ProjectFsController`（`/api/project/fs/*`），七个写操作端点：
  `copy` / `move` / `delete` / `restore` / `rename` / `mkdir` / `touch`。
  原先右侧文件面板只能浏览和打开，想把文件挪到别的目录只能去资源管理器；
- **`delete` 配 `restore`**：删除走可恢复机制而不是直接抹掉磁盘，误删能拉回来；
- **刻意与只读查询分开控制器**：`ProjectController` 里全是树/读文件/搜索这类安全操作，
  写操作独立一个 Controller，将来加权限拦截时按控制器粒度加比按方法粒度加可靠得多；
- `ProjectFileTree.vue` 大幅扩展（+747）：右键菜单（新建/重命名/复制/剪切/粘贴/删除）、
  拖拽移动、就地重命名、搜索命中列表；
- `api/project.ts` 新增 `fsOperation()` 统一入口。

### 🔄 代码地图替换为任务台账（架构级变更，净删 3062 行）

**这是 4.0.0 最大的架构调整。**

- **移除**「目录知识库 / 代码地图」整套子系统：
  `ProjectMapService`（1872 行）、`ModuleResolver`（403 行）、
  `SymbolScanner`（504 行）、`ProjectMapTool`（283 行）全部删除；
- **新增** `TaskLedgerService`（832 行）承接：落成三个磁盘文件，供长任务跨会话恢复——
  | 文件 | 写什么 | 更新方式 |
  |---|---|---|
  | `task_plan.md` | 阶段清单 + 关键决策 | 改写（勾选、追加阶段） |
  | `progress.md` | 每轮做了什么、改了什么 | **只追加** |
  | `findings.md` | 查到的结论、踩的错 | **只追加** |
- **为什么换**：代码地图记录「有哪些文件」——模型用 `glob`/`grep`/`tree` 自己就能查到，
  每轮注入 1100 token 属于**净亏损**；任务台账记录「这件事做到哪一步了」——
  **模型查不到**，只能靠文件承载；
- `progress` / `findings` 坚持「只追加不重写」：重写必然丢信息（模型总结时总会漏），
  追加是幂等安全的，多写一条的代价远小于写丢一条；
- 连带改动：`ProjectContextProvider`（注入段落重构）、`ProjectContextConfig`、
  `DeepSeekServiceImpl`（注入落库顺序）、`TaskManagerTool`（+212，与台账联动）、
  `ContextFingerprint`（指纹判定同步）。

### ✨ AGENTS.md / CLAUDE.md 项目说明书兼容

- 新增 `AgentsDocService`（424 行）：把「每次开新会话重复交代项目规矩」
  变成「项目里放一个文件，Agent 自己照着做」；
- **AGENTS.md 优先**：文件名清单按顺序匹配，第一个存在即命中；
- **超长约 4000 字降级**：只给 Markdown 章节标题清单（跳过代码块围栏内的 `#`），
  并告知模型需要细节自行用 `file_explorer` 读，**不截断成半句话**；
- **去重注入**：内容一字未变 → 不注入也不落库；内容变了或已被压缩覆盖 → 注入全文并落库。
  判断依据是 `conversation_message` 里的实际内容 + 压缩水位线，**不依赖内存状态**（重启不丢）；
- **子 Agent 自动继承**：不走落库，拼进自身 system prompt，位置在「工作目录」之后；
- **Agent 不得自行修改**：注入文本写死「只有用户明确要求时才可修改」，
  改到说明书时 `FileWriterTool` 会在结果里追加留痕提醒，用户在对话里直接看得见；
- 前端新增 `notice` 消息角色（居中胶囊「已读取项目说明书 AGENTS.md（1.2 KB）」），全会话只出现一次；
- `.gitignore` 移除对 `CLAUDE.md` 的排除（与兼容目标自相矛盾）。

### ✨ SKILL.md 技能互操作（导入 / 导出 / 附件）

按 Agent Skills 规范打通双向互操作：

- **`SkillExportService`（510 行）**：把本项目技能导出为标准 `SKILL.md` + 目录结构。
  三个关键取舍——
  frontmatter 用 Jackson YAML 序列化而不是手拼字符串（description 里一个冒号或引号就能产出坏 YAML）；
  导出目录名必须等于 `name`（标准要求 "must match the parent directory name exactly"）；
  目标目录已存在就拒绝、不覆盖（覆盖会删掉用户自己放进去的东西）；
- **`SkillImportService`（553 行）**：读取标准 `SKILL.md` 导入为本地技能。
  两个安全边界——只复制三个标准子目录（`scripts` / `references` / `assets`）+ 技能根目录的普通文件，
  **不递归根目录下的其他子目录**（用户误选项目目录时会去抄 `node_modules`）；
  跳过 `.env` / `.npmrc` / 私钥等隐藏文件；
  `name` 不合标准时规范化并把原名塞进 description 保留，避免导入失败；
- **`SkillAssetService`（288 行）**：技能附件落在用户数据区 `skills/<技能ID>/{scripts,references,assets}`。
  目录名用 ID 而不是技能名（名字可改、可重名、可含中文空格）；
  **不把附件清单存数据库，每次实时扫磁盘**——用户直接往目录里拖文件就能生效，
  代价只是一次目录遍历；
- `SkillAssetsDrawer.vue`（+170）附件管理界面；
- 连带：`SkillController`（+146）、`SkillMapper`（+69）、`Skill` 实体（+18）、
  `SkillService` / `SkillServiceImpl`（+108）、`SkillTool`（+199，供 Agent 侧调用导入导出）、
  `api/skill.ts`（+97）、`SkillEditDrawer` / `SkillRow` / `SkillListView`。

### ⚡ 配置与建表

- `application.yml`：配合 FIM / 任务台账 / 技能目录的配置项调整；
- `schema.sql`：`skill` 表新增列（附件/导入来源相关），无破坏性迁移；
- `.gitignore`：调整生成物与用户数据目录的排除规则。

### 🧪 测试

新增 7 个测试类，覆盖本轮所有新增逻辑：

| 测试 | 覆盖 |
|---|---|
| `AgentsDocServiceTest` | 优先级确定 / 超长不截断 / 不越界 / 可关闭 / 缓存失效（22 项） |
| `AgentsDocDedupeTest` | 内容未变不重复注入、已压缩覆盖必须重注、会话隔离 |
| `TaskLedgerServiceTest` | 三文件读写、只追加语义、跨会话恢复 |
| `SkillImportServiceTest` | 标准目录复制、不递归、跳过隐藏文件、name 规范化 |
| `SkillExportServiceTest` | YAML 序列化、目录名约束、已存在拒绝覆盖 |
| `SkillAssetServiceTest` | 目录用 ID、实时扫描、分类截断 |
| `FimServiceBaseUrlTest` | base_url 归一化 12 用例（幂等、网关路径、空值） |

### ⚡ Electron 与前端其他改动

- `electron/main.js` / `preload.js`：配合新增的 `-Dapp.userdata` 用户数据目录传递；
- `electron/update-manager.js`：更新检查相关调整；
- `App.vue`（+211）：布局与路由调整；
- `ChatComposer.vue`（+63）、`WorkspaceDiffView.vue`（+53）：交互细节。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 4.0.0，产物 `code-craft-4.0.0.jar`）
- `frontend-v3/package.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-4.0.0.jar` 路径）
- `CodeCraftMcpServer.SERVER_VERSION` → 4.0.0

### ⬆️ 升级说明

- 无数据库结构变更，无需迁移；覆盖安装即可；
- 必须重启后端（新增 `FimService` Bean 与 `/api/code/complete` 端点）；
- **前端新增 14 个 CodeMirror 依赖**，开发模式必须重启 `npm run dev`
  （Vite 需重新预构建），打包版需重新 `npm run build`；
- 代码补全默认可用，前提是设置页里有一条启用中、已填 API Key 的 DeepSeek Provider；
  未配置时编辑器表现与升级前完全一致，只是没有灰字；
- **FIM 目前只支持 DeepSeek**：`/beta/completions` 端点目前只有 DeepSeek 提供，
  OpenAI / 豆包 / 通义等 Provider 配置了也不会触发补全。

---

## [3.6.2] - 2026-11-26

> **修复 3.6.1 安装版发送消息 400（unknown language）**：安装包内置 JRE 由 jlink 裁剪，
> 模块清单缺少 `jdk.localedata`，除英文外的语言名全部回退英文名（`zh → Chinese`），
> 被 DeepSeek `latest_reminder` 的 language 枚举校验拒绝。现改为内置官方白名单，
> 彻底不依赖运行时 locale 数据；历史落库的非法值在重建上下文时自动丢弃。

### 🔧 latest_reminder 语言值改为官方白名单

- **真因**：3.6.1 用 `Locale.getDisplayLanguage()` 现算语言名。开发机是完整 JDK（返回
  `中文`），安装包内置 JRE 缺 `jdk.localedata`（返回 `Chinese`）；而 DeepSeek 要求
  `language` 必须是「用该语言自身书写」的官方值，枚举校验不通过直接 400：
  `Invalid 'messages[x].content': unknown language 'Chinese'`；
- `LatestReminderService` 新增 `LANGUAGE_LABELS` 白名单映射（严格照抄官方 69 个值），
  中文按地区细分 `中文` / `中文繁體` / `中文香港`，不在白名单的语言统一回退 `English`；
- `weekday` 改为内置中英文星期表，避免裁剪 JRE 下出现 `language=中文` 却配 `Thu` 的错配；
- 新增 `sanitizeForSend()`：对历史落库值做段数、日期与 language 白名单校验，非法值丢弃；
- `ContextBuilder` 合成 reminder 前调用该校验——官方允许省略历史 reminder（仅降低
  上下文缓存命中率），绝不再把脏值发给 API。

### 📦 打包流程补 jdk.localedata（治本）

- `.github/workflows/release.yml`（Windows / macOS / Linux 三处）、`scripts/build.bat`、
  `scripts/build.sh`：jlink `--add-modules` 追加 `jdk.localedata`，并增加
  `--include-locales=zh,en` 控制产物体积；
- `BUILD_AND_RUN.md`、`docs/RELEASE_CHECKLIST.md` / `RELEASE_CHECKLIST_EN.md` 同步更新
  jlink 命令；
- 构建脚本检测到 `electron/jre` 已存在会跳过裁剪，升级后必须删除该目录重新裁剪。

### ✅ 验证

- 同一段 Locale 代码实测：完整 JDK 输出 `中文 / 中国 / 星期四`，jlink 裁剪 JRE（无
  `jdk.localedata`）输出 `Chinese / China / Thu`，与线上报错完全一致；
- `LatestReminderServiceCheck` 22/22 PASS（中文三变体、德语、挪威语回退 English、
  `Chinese` / `Korean` 脏值拦截）；`ContextBuilderTrimTest` 5/5 PASS；
  `mvn -DskipTests test-compile` 通过。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.6.2，产物 `code-craft-3.6.2.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.6.2.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.2
- README / README_EN 徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、
  FAQ 版本示例

### ⬆️ 升级说明

- 无数据库结构变更，无需迁移；覆盖安装即可；
- 必须重启后端；
- 3.6.1 期间产生的历史会话里 `latest_reminder` 是脏值（`...,App,Chinese`），升级后重建
  上下文时会被自动丢弃，请勿手动改库；
- 自行打包时务必先删除 `electron/jre` 再裁剪，否则脚本跳过裁剪、旧 JRE 仍然缺 locale 数据。

---

## [3.6.1] - 2026-11-26

> **DeepSeek 用户元信息 + 截图上下文缓存修复**：接入 DeepSeek Chat Completions 的
> `latest_reminder` 角色，每轮用户消息前注入一条 App 端日期/星期/位置/平台/语言元信息，
> 并随用户消息入库、历史重建时稳定回传；仅 DeepSeek 适配器下发，其他 Provider 在历史
> 构建与发送出口双层剔除。同时修复桌面截图注入消息内存态（text+file）与 DB 重建态
> （纯文本）不一致导致的跨轮前缀断裂。必须重启后端；新增
> `conversation_message.latest_reminder` 列，启动时自动迁移。

### 🧭 DeepSeek latest_reminder 用户元信息

- 新增 `LatestReminderService`：日期取 App 时区（缺省系统时区）的 `LocalDate.now()`，
  位置由 IANA 时区映射到国家/地区，语言由位置决定，平台固定 `App`；星期按目标语言本地化；
- 元信息格式严格按官方 `<date>,<weekday>,<location>,<platform>,<language>`，例如
  `2026-11-26,星期四,中国,App,中文`；
- 不做 IP 地理定位，避免把代理出口机房误当成用户真实位置；App 端通过
  `Intl.DateTimeFormat().resolvedOptions().timeZone` 与 `navigator.language` 上报时区/locale；
- 旧消息不补写：无法还原当时的位置/语言，升级后新消息开始生效；文档允许历史不回传。

### 🧩 适配器统一入口与双层过滤

- `LLMClient` 新增 `supportsLatestReminder()` 能力开关与 `prepareMessages()` 统一清洗入口；
- `DeepSeekClient` 仅在 `ProviderRegistry` 判定 adapterType=DEEPSEEK 时打开；未登记模板
  回退成 DeepSeekClient 时显式关闭，避免非 DeepSeek 网关收到不支持的角色；
- `ContextBuilder` 在历史构建阶段先解析当前 Provider；不支持则不合成 reminder；
- 主链路、工具循环发送前再次按适配器能力清洗；`AbstractLLMClient.buildRequestBody()`
  出口兜底；裁剪/压缩后 reminder 后面不是 user 时自动剔除，避免 DeepSeek 400。

### 🗄️ 入库与历史重建

- `conversation_message` 新增 `latest_reminder` 列（LONGTEXT，可空），启动时
  `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` 自动迁移；
- 普通用户消息、中途补充需求消息保存时各生成一条 reminder 入库；桌面截图注入不是用户
  轮次，不生成；
- `ContextBuilder` 重建时在该 user 消息前合成 `role=latest_reminder` 的独立消息，不新增
  DB 行、不改变 3.6.0 的注入块顺序与前端气泡聚合；
- 历史每轮的 reminder 内容随 user 行固定，跨轮前缀稳定，避免每轮变化导致缓存全量失效。

### 🛠️ Provider 解析边界修复

- `entryProviderCode` 对齐主链路优先级：`providerCode` 不可用时按 `providerId` 反查真实
  Provider，修复仅配置 providerId 的 Agent 在历史构建/压缩选型时回退到第一个 Provider；
- `DeepSeekClient` 增加 `latestReminderSupported` 构造参数，协议兜底与真实 DeepSeek 平台
  能力分离。

### 🖼️ 桌面截图上下文前缀修复

- 新增 `FileReferenceMapper.selectAssetIdsByMessageId()`，按注入消息查截图资产；
- `ContextBuilder` 重建 `desktop_inject` 消息时补回内存态一致的 text+file 块，修复
  `index=390 role=user 759→671（差 -88）` 的跨轮前缀断裂；
- 资产缺失/构建失败回退纯文本，不影响主链路；长会话多截图场景仍有重复文件 IO 开销，
  后续可加 messageId 级缓存。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.6.1，产物 `code-craft-3.6.1.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.6.1.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.1
- README / README_EN 徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、
  FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动）；新增 `conversation_message.latest_reminder` 列，启动时
  自动迁移，可覆盖安装；
- 旧消息的 `latest_reminder` 为空，不回填；新消息开始写入；
- 非 DeepSeek Provider 不会收到该角色；切换 Provider 时前缀会按预期重建一次；
- 若使用未登记模板的第三方网关，仍按既有逻辑回退 DeepSeekClient，但不会下发该角色。

---

## [3.6.0] - 2026-11-26

> **上下文注入落库与压缩适配**：此前弯路预警、技能目录、执行模式、目录知识库等
> 以 SYSTEM 消息临时拼在请求里，不落库、位置随工具迭代漂移，压缩时又无法与真实
> 系统提示词区分。本版把这些注入块按「轮次 + 类型」落库，顺序固定在本轮用户消息
> 之前；真实系统提示词单独标记、首次会话写入、永不压缩；压缩水位线可覆盖旧注入块。
> 同时修复首次会话系统提示词误判、压缩后旧注入块残留、前端上下文大小不刷新等问题。
> 必须重启后端；复用现有 `message_type` 字段，**无数据库结构变更**。

### 🧩 上下文注入落库（真实系统提示词与注入块分离）

- 新增注入类型：`base_system` / `inject_detour` / `inject_skill_catalog` /
  `inject_exec_mode` / `inject_kb` / `inject_lesson`，复用
  `conversation_message.message_type`，不需要新增字段；
- 首次会话判断改为 `countRealSystemMessages`，只认真实系统提示词；注入块不再被误判为
  「已有系统提示词」，修复真实系统提示词永远不落库的 P0；
- `hoistSystemMessages` 只把真实系统提示词提到最前；弯路预警/技能目录/执行模式/
  目录知识库保留数据库 id 顺序，固定在本轮用户消息之前；
- 真实系统提示词首次会话保存，永不压缩；注入块随压缩水位线覆盖，旧动态块保留兼容。

### 📌 每轮注入顺序固定

- 顺序：弯路预警 → 技能目录 → 执行模式 → 目录知识库 → 用户消息
  （附件提示 + 原文 + 图片引用占位）；
- 注入块先于用户消息落库，按 `turnId + message_type` 幂等；无 turnId 时每轮落库并
  记录 WARN，避免内容相同被误跳过；
- 工具失败经验提示改为落库 `inject_lesson`，失败后追加、只消费一次；内存消息补
  `_messageType`，压缩时能识别为注入块；
- 附件提示、图片引用占位随用户消息落库；图片二进制仍走独立通道，不写入上下文；
- 工具定义继续走请求体 `tools` 字段，不落库、不按消息注入。

### 🗜️ 压缩规则适配

- `selectForContext` 只保留真实系统提示词 + 水位线之后的消息；旧注入块和旧动态块
  随水位线被覆盖；
- `applyCompactionRecords` / `insertSummaryBefore` 用 `message_type` 区分真实系统提示词
  与注入块；摘要插在真实系统提示词之后、注入块之前；
- `replaceInMemory` 压缩区间内丢弃旧 `inject_*` 注入块与旧动态块，保留真实系统提示词
  和本轮保护带注入块；修复「压缩后当前请求还带旧注入块、下一轮重建却消失」导致的
  估值不降、前后请求体不一致；
- 压缩输入仍只发送用户正文与助手正文，注入块和工具结果不进摘要。

### 🖥️ 前端展示与上下文大小刷新

- 两套前端跳过 `inject_` 注入块，不渲染为聊天消息，也不打断助手消息聚合；
- 用户气泡剥离附件提示和图片引用占位；token 按剥离后的正文估算，不再把提示文本
  算进上下文显示；
- 新前端新增 `refreshRealContextTokens`，在每轮完成/用户中止/报错中止、守卫压缩完成、
  异步压缩完成后调用 `/conversation/{id}/context-stats`，压缩后数字会立刻下降；
- 经典版前端仍是前端字符估算，未接后端真实上下文接口。

### 🧹 遗留清理与 P2 修复

- 删除语言强制指令及其两处调用，模型按用户语言习惯回复；
- 删除 `sessionLessonHintCache`、`takeLessonHintOnce`、`placeDynamicBlocksAtTail`、
  `dynamicBlockMessage`、`injectDetourHintAtTaskStart`、按内容去重等不再使用的遗留代码；
- `stripInternalMessageFields` 只复制含内部 `_` 字段的消息，其余原样引用，降低长会话
  请求出口的内存/CPU 开销；
- 修复无 turnId 时按内容去重导致后续轮次不落库的问题，改为每轮落库 + WARN。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.6.0，产物 `code-craft-3.6.0.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.6.0.jar` 路径）/
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.0
- README / README_EN 徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、
  FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动）；复用现有 `message_type` 字段，**无数据库结构变更**，
  可覆盖安装；
- 旧会话首次升级后，真实系统提示词会按「只认真实系统提示词」重新判定并补存；
- 旧动态块（`[动态运行时注入]`）保留兼容，压缩时随水位线覆盖；
- 注入块落库后历史会多出 SYSTEM 消息，前端已过滤，不会显示为用户/助手气泡；
- 8084 端口需正常退出/重启软件后新代码才生效。

---

## [3.5.0] - 2026-11-26

> **上下文压缩「输入瘦身 + 状态可见」**：压缩请求此前会把 reasoning、tool 结果、system
> 全部拼进 prompt，单批 15 万字符里很大一部分是真实请求早已剥离的思考链与工具输出，
> 既拖慢压缩又容易撞 45 秒超时。本版压缩只发送「用户提问正文 + 助手正文回复」，
> 空批直接跳过 LLM 调用；同时新增 `compaction_status` 事件与异步压缩状态接口，
> 前端可以感知压缩进度并锁定会话输入，守卫压缩的 15 秒心跳也从 reasoning 累加
> 改为「最新状态覆盖」。必须重启后端；**无数据库结构变更**。

### 🔧 压缩输入瘦身（异步 + 守卫共用同一路径）

- `formatMessagesForCompaction` 只输出 USER / ASSISTANT 的 `content`；
  `reasoning`、`TOOL`、`SYSTEM` 全部跳过，不再进入压缩 prompt；
- 某批过滤后没有正文 → **不再调用 LLM**（避免发空 prompt 白等超时），
  直接返回上一版摘要并继续推进水位线；
- 新增 `EMPTY_BATCH_SUMMARY` 占位摘要，避免空批返回 `null` 被上层判定失败、
  导致整次压缩放弃、水位线不动；
- 压缩 prompt 增加硬约束：只整理用户提问与助手正文，工具过程与思考过程已省略，
  不要臆测、不要编造。

### ✨ 压缩状态可见（compaction_status）

- 守卫压缩新增 `compaction_status` SSE 事件：起始 `running`、每 15 秒 `running`
  （`elapsedSec` 递增）、结束 `done`；不再把心跳塞进 `reasoning_content` 通道；
- 前端按会话只保留最新一条状态 →「已用 15s / 已用 30s」不再累加，
  新状态直接顶掉旧状态；
- 新增 `GET /api/deepseek/compaction/status`，返回 `compacting / elapsedSec / phase`
  （`guard` = 守卫压缩，`async` = 异步预压缩）；
- 异步预压缩在请求结束之后才开始，SSE 已经关闭；前端改为轮询该接口
  （2 秒/次，连续 3 次 false 才解锁，覆盖「流刚结束、后端任务还没挂锁」的窗口）。

### ⏸️ 压缩期间会话输入锁定

- 新前端：`ChatComposer` 新增 `compactionRunning / compactionElapsed`，
  输入区展示状态条，`textarea`、附件、优化、发送全部禁用；
- 旧前端：复用 `stream-indicator` 状态条，输入框 / 附件 / 优化按钮加 `isCompacting`，
  `sendMessage` 增加双保险；
- 两套前端均在请求 `finally`、页面刷新 / 切换会话（`checkChatActiveTask` /
  `checkAndReconnect`）时恢复轮询；
- 删除会话、草稿 key 转正时同步清理 / 迁移压缩状态与轮询定时器，
  避免状态残留、提前解锁和定时器空转。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.5.0，产物 `code-craft-3.5.0.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.5.0.jar` 路径）/ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.5.0
- README / README_EN 徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动）；**无数据库结构变更**，可覆盖安装；
- 压缩摘要不再包含工具结果（报错、文件路径、命令输出），历史还原度可能下降；
  若发现「失忆」变多，后续可改为「工具结果折叠摘要」（保留关键行）而不是完全排除；
- 异步压缩期间该会话输入框会锁定，压缩结束自动解锁；状态查询失败按「未压缩」处理，
  不会把输入永久锁死；
- 首次升级后历史会话的旧摘要仍然保留，新口径从下一次压缩触发开始生效。

---

## [3.4.9] - 2026-11-25

> **跨轮首枪前缀断裂（72 字符）根因修复 + LLM 请求上下文转储取证工具**：
> v3.4.8 修掉「落库正文为 NULL」后，会话仍被观察到跨轮首枪整段重算 ——
> 日志实测两次告警：`index=59 长度 119→191（差 72）`、`index=104 长度 99→171（差 72）`。
> 元凶是「把 72 字符语言强制指令拼进 user 消息内容」的那次注入：它只改内存、不落库，
> 且工具循环中**动态新增**的 user 消息（中途补充需求 / 桌面注入）错过了注入时机，
> 下一轮从 DB 重建时被补注入 → 同一 index 形态改变 → 其后约 1.4 万 token 全部按未命中重算。
> 本版**彻底移除该注入**，语言强制统一由唯一一条 system 指令承担；
> 同时新增「LLM 请求上下文转储」：把每轮真正出站的消息按轮落盘（保留最近 3 轮），
> 用于逐字节确认「正文有没有带上」「上下文有没有断裂」。必须重启后端；**无数据库结构变更**。

### 🔍 问题：跨轮首枪每次都断，断点固定落在一条 user 消息上（+72 字符）

同一会话、两次跨轮首枪，日志各报一条告警：

```
20:12:53 WARN ContextFingerprint [缓存告警] 消息前缀断裂 —— 会话=353 轮次=0
  首条不一致 index=104 role: user → user，长度: 99 → 171（差 72）
19:50:07 WARN ContextFingerprint [缓存告警] 消息前缀断裂 —— 会话=353 轮次=0
  首条不一致 index=59  role: user → user，长度: 119 → 191（差 72）
```

两次差值都恰好 **72 字符**，与 `ContextBuilder.injectLanguageIntoUserMessages` 里的常量
「`\n\n【系统强制】你接下来必须用中文思考…`」长度完全吻合。

### 🧩 根因：注入只改内存，而「工具循环中途新增的 user 消息」错过了注入时机

该方法在**请求准备阶段**遍历 messages，给每条 user 消息拼一次指令（带标记幂等），
只改内存、**不落库** —— 因此要求「同一条消息在内存态与 DB 重建态逐字一致」，
这正是前缀缓存的前提。

但工具循环里**动态新增**的 user 消息（`supplement_inject` 中途补充需求、`desktop_inject` 桌面注入）
是在请求发出之后才 `messages.add()` 的，早已错过注入时机：

```
turn N   ：请求准备（注入一次）→ 发请求 → … → 用户发「中途补充需求」→ add 进内存（未注入）
turn N+1 ：从 DB 重建 → 再注入一次 → 同一条消息 content 凭空多出 72 字符
         → 该 index 之后全部按未命中重新 prefill（实测约 1.4 万 token）
```

v3.4.8 之前还叠加「正文落库为 NULL」，两个断裂源同时存在。

### 🔧 修复：彻底移除 user 消息语言指令注入

- 删除 `ContextBuilder#injectLanguageIntoUserMessages` 与兼容入口
  `injectLanguageIntoLastUserMessage`（含 Javadoc），原位置保留说明注释；
- 删除两处调用：
  - `DeepSeekServiceImpl#handleStreamingPhase`（无工具路径）
  - `DeepSeekServiceImpl#prepareConversationContext`（工具循环路径）
- 语言强制改由**唯一一条 system 指令**承担（`buildLanguageInstruction()`，插在列表头部，
  位置恒定、内容为常量）；user 消息一律保持 DB 原文，**不在内存里做任何改写**。

### ✨ 新增：LLM 请求上下文转储（排查「正文缺失 / 前缀断裂」的取证工具）

日志只能给长度与 token，无法回答「这一轮到底发了什么」。新增 `util/LlmContextDumper`，
把**净化后真正出站**的 `requestBody.messages` 落盘：

| 项 | 规则 |
|---|---|
| 文件粒度 | 一轮用户消息一个文件（同一 turnId 下所有工具循环迭代追加到同一文件） |
| 文件名 | `turn-<yyyyMMdd-HHmmss>-c<会话号>-<turnId>.txt` |
| 保留数量 | **只保留最近 3 个**，超出按文件名时间戳从旧到新删除 |
| 输出策略 | 当轮首次迭代**全量**；后续迭代只输出「新增」与「与上次不同」的消息，并标 `⚠️与上次不同(上次指纹: …)` |
| 每条内容 | `role / content_len / content 原文 / reasoning_len / tool_calls / tool_call_id` |
| 汇总行 | `system / user / assistant（有正文 X / 无正文 Y）/ tool` |
| 目录 | `<LOG_PATH>/context-dumps`（桌面端 `runtime/logs/context-dumps`） |
| 开关 | `-Dllm.context-dump.enabled=false` 可整体关闭（默认开启） |
| 性能 | 单字段超 2 万字符截断并标注总长；任何异常只 WARN，绝不阻断主链路 |

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.4.9，产物 `code-craft-3.4.9.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.4.9.jar` 路径）/ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.9
- README / README_EN 徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动）；**无数据库结构变更**，可覆盖安装；
- **升级后所有现存会话第一轮会断一次**：之前发出的 user 消息带 72 字符指令、现在不带，
  前缀整体改变，属一次性代价，第二轮起恢复稳定；
- 转储目录首次使用自动创建；不需要排查时加 `-Dllm.context-dump.enabled=false` 关闭；
- 历史会话中的 user 消息在 DB 里始终是原文，本次修复是让**发送侧**回到原文。

---

## [3.4.8] - 2026-11-25

> **「会话不停复述初始任务」的根因修复**：不是上下文膨胀、也不是压缩没触发，
> 而是 **assistant 消息的正文（content）被写成了 NULL**。
> 实测会话 644：252 条 assistant 消息里 74 条（29%）正文为空 ——
> 重建历史时这些消息只剩 `tool_calls`，模型看不到自己上一轮说过什么，
> 只能每轮重新陈述任务目标。
> 本版修正正文收集时机与落库变量，三种上下文模式（full / balanced / compact）
> 的「回答正文」均不再丢失。必须重启后端；**无数据库结构变更**。

### 🔍 问题：0 上下文新会话也会「复述」，与历史长度无关

用户反馈「会话不停复述初始任务」。最初怀疑是上下文膨胀导致注意力涣散，
但实测推翻了这一假设：

- 会话 644（507 条消息 / 60.8 万字符 reasoning）复述明显；
- 会话 676（**全新 0 上下文**，仅 1 条 user 消息起步）同样出现复述。

0 上下文也复述，说明问题不在「历史累积」，而在**每轮请求拼出来的内容本身**。

继续查数据库，找到硬证据：

```
会话 644 的 assistant 消息：252 条
其中 content 为 NULL：      74 条（29%）
对应 reasoning 均有内容    → 思考过程完整，正文却被吞了
```

而 content 为空的消息在重建历史时是这样处理的：

```java
String content = msg.getContent();
if (content != null && !content.isEmpty()) {
    messageMap.put("content", content);   // NULL → 直接不放 content 字段
}
```

于是模型看到的历史是「一串没有正文的 assistant + 工具结果」，
**完全不知道自己上一轮说了什么、进度到哪**，只能每轮重新组织语言、重新陈述任务目标 ——
这就是用户侧看到的「不停复述」。

### 🔧 修复一：正文收集提前到 tool_calls 判断之前

旧顺序是「先判 `tool_calls`，完整就 `return`，之后才收集正文」：

```java
// 旧
JsonNode toolCalls = delta.path("tool_calls");
if (完整) { ...保存消息...; return ...; }                 // ← 直接返回
String extractedContent = ...; contentCollector.append(...);  // ← 永远不执行
```

DeepSeek 在并行工具调用时会把**正文与 `tool_calls` 放进同一帧**，
那一帧的正文永远进不了 `contentCollector`。

本版把收集提前：

```java
// 新
String chunkContent = ctxClient.extractContentFromStreamChunk(data);
if (chunkContent != null && !chunkContent.isEmpty()) {
    contentCollector.append(chunkContent);
}

// 检查是否有tool_calls（此后才可能提前 return）
JsonNode toolCalls = delta.path("tool_calls");
```

### 🔧 修复二：落库改用真正算出的 content（核心 bug）

旧实现算出了带三级兜底的 `content`，落库却用了另一个变量：

```java
// 旧：算出来又被丢弃
String content = extracted.get("content");
if (content == null || content.isEmpty()) {
    content = contentCollector.toString();
    if (content.isEmpty()) content = fullResponseSoFar;
}
...
String collectedContent = contentCollector.toString();   // ← 用的却是这个
saveConversationMessage(..., collectedContent, ...);
```

`contentCollector` 只装「不含 `tool_calls` 的帧」，正文与 `tool_calls` 同帧时它必然为空
→ 正文存成 NULL。

本版改为 `String collectedContent = content;`，让兜底真正生效。

**同时去掉 `content = fullResponseSoFar` 这个兜底**：那是原始 SSE 协议文本
（`data: {...}` 拼接），写进正文会污染历史。两者都为空说明模型本轮确实只调工具没说话，
走 `saveAssistantReasoning` 才是正确语义。

### 🔧 修复三：内存态与落库同源

`collectedContentStr` 用于**当轮内存**里的 assistant 消息，同样取自裸 `contentCollector`：

```java
// 旧
String collectedContentStr = contentCollector != null ? contentCollector.toString() : "";
// 新
String collectedContentStr = content != null ? content : "";
```

重要性在于：同一轮工具循环内 `messages` 是内存累积的 ——
若内存里这条消息缺正文，模型在**下一次迭代立刻**就失忆，不用等到下一轮对话。

### 🔧 修复四：删除重复的正文收集

修复一把收集提前后，原位置那段必须同步删除，否则同一帧会被 `append` 两次、正文直接翻倍。

### 🔢 版本号同步

- `pom.xml`（项目版本 → 3.4.8，产物 `code-craft-3.4.8.jar`）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `extraResources` 的 `code-craft-3.4.8.jar` 路径）/ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.8
- README / README_EN 版本徽章、8 个 docs 头部、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **后端有改动，必须重启**（或重新打包安装）；
- **无数据库结构变更**，无需迁移；可覆盖安装，历史会话与设置不受影响；
- 历史会话里已经存成 NULL 的正文**不会自动恢复**（库里就是空的），
  新逻辑只保证从今往后的正文不再丢；
- 三种上下文模式本次语义确认：三者都保留「用户消息 + 工具调用 + 回答正文」，
  差异只在「历史思考链是否回传」与「历史工具结果是否摘要化」。

---

## [3.4.7] - 2026-11-25

> **「压缩永不触发 → 上下文撞 1M 窗口返回 400」的根因修复**：
> 同一份请求，发送前估算 115,847 token 而 API 真实 1,229,069 token（**差 10.6 倍**）——
> 守卫全程认为「才 11 万，远没到 85% 阈值」，压缩一次都没触发，
> 会话一路涨到 1,048,576 上限后被 DeepSeek 拒绝；而前端「上下文 56.3K」
> 只统计已分页加载的最近 5 轮，用户完全看不出危险。
> 本版把估算改成「校准口径 + 字符口径取最大」、解开校准死锁，
> 并让前端显示后端真实值、按 full / balanced / compact 三种模式分别计算。
> 必须重启后端；**无数据库结构变更**。

### 🔍 问题：同一个会话，三个数字互相矛盾

以「数据应用托管」会话（1635 条消息）实测，三个地方给出三个完全不同量级的数字：

```
前端「上下文」显示        56.3K        ← 只统计已分页加载的最近 5 轮
发送前估算（守卫用）      115,847      ← CL100K 分词 × 校准比率
API 返回的真实 prompt     1,229,069    ← usage.prompt_tokens（已超 1M 上限）
实际请求体                2,891,302 字符
```

由此引发两个故障：

1. **压缩永不触发**：守卫阈值是「上限 1M × 85% = 85 万」，而它看到的是 11.6 万 ——
   该会话在 `conversation_compaction` 表里**全库 0 行**，从头到尾没有压过；
2. **用户无法判断危险**：界面显示 5.6 万、实际 122.9 万，直到收到
   `This model's maximum context length is 1048576 tokens` 才知道已经爆了。

### 🔧 修复一：估算改「双口径取最大」，不再单点依赖校准比率

新增字符口径估算（完全不依赖任何比率）：

```java
estimateMessagesChars(messages)   // content + reasoning_content + tool_calls + tool_call_id + 结构开销
estimateToolsChars(tools)         // tools 定义字符数
estimateTotalByChars(...)         // (上述之和) × 0.425
```

守卫统一改为 `max(applyRatio(raw), estimateTotalByChars(...))`，共 5 处：
请求前预判、`enforceContextGuard` 主守卫、压缩后重估、工具循环守卫、工具循环压缩后重估；
`CompactionService` 的异步预压缩同样对齐口径。

**为什么这样不会「让正常会话更容易压缩」**：

- 中文密集会话：CL100K 虚高约 3.4 倍，`max` 会取原值，行为完全不变；
- 代码密集会话：两口径实测只差 0.1%（1,228,000 vs 1,229,069），几乎无影响；
- 只有「校准失真导致低估」时字符口径才接管 —— 正是本版要修的场景。

### 🔧 修复二：校准死锁解除（三个缺陷叠加）

原实现有三个叠加缺陷，导致比率一旦失真就永久卡死：

| 缺陷 | 原实现 | 本版 |
|---|---|---|
| 异常观测一律丢弃 | `observed ∉ [0.10, 2.00]` 直接扔 | 单次仍丢弃；**连续 2 次同向**按 `oldRatio × observed`（= actual/raw）反推重建 |
| 边界太窄 | `[0.10, 2.00]` | `[0.03, 3.00]`（实测正确值可低至 0.073、高至 2.0 以上） |
| 跨 provider 污染 | 每个 provider 的观测同步写进全局 key | **不再同步**，各 provider 独立 |

实测死锁形态：比率被拖到 `0.10` 下限 → 估算恒为真实值的 9.4% → 每次观测比值都是 10.6 →
被判定「异常」丢弃 → 比率永不修正。反推后 `0.10 × 10.6 = 1.06`（正好是真值）。

另加一道保护：单次反推最多允许相对当前比率 ±20 倍，防止 usage 帧错乱把比率一步顶到上限、
反而演变成「估算虚高 → 反复压缩 → 前缀缓存反复推翻」。

### 🔧 修复三：前端显示真实上下文，并按上下文模式区分

**后端**：`GET /conversation/{id}/messages/page` 新增可选参数 `contextMode`，
回传 `contextTokens`（按模式现算）+ `lastPromptTokens`（最近一次真实值）+ `contextMode`；
新增轻量接口 `GET /conversation/{id}/context-stats`，切换模式时只算不返消息。

**按模式计算的规则**（与真实重建严格对齐）：

| 内容 | full | balanced | compact |
|---|---|---|---|
| SYSTEM / USER / ASSISTANT 正文 | ✅ | ✅ | ✅ |
| ASSISTANT `tool_calls` | ✅ | ✅ | ✅ |
| ASSISTANT 思考链 | ✅ 计入 | ❌ 空串占位 | ❌ 空串占位 |
| TOOL 工具结果 | ✅ 原文 | ✅ 原文 | 历史→摘要（60 字符），本轮→原文 |

再补 `60,000` token 的 tools 定义地板（20~31 个工具 schema 的固定开销，压不掉也删不得）。

同一会话三种模式的估算差异（实测）：**full ≈ 1.26M / balanced ≈ 92 万 / compact ≈ 36 万**。

**前端**：`refreshContextTokens` 优先后端值，缺省回退原字符估算（兼容旧后端）；
新增 `watch(chatContextMode)`，切换模式时走 `/context-stats` 即时刷新 ——
不重载消息、不重置翻页游标。

### 🔧 修复四：审查阶段补的三处

1. **翻页跳过上下文重算**：向上翻页不改变「会发给模型的上下文总量」，
   但每次都要全量读会话消息（实测长会话 1635 条 / 2.8MB 文本），改为只在首页计算；
2. **切模式乱序响应保护**：快速连点会有多个请求并发，先发的响应可能后到 ——
   响应回来时校验「模式与会话是否仍是当前值」，不匹配直接丢弃，避免界面被旧数据覆盖；
3. **校准反推倍数保护**：见修复二的 ±20 倍上限。

### 🔢 版本号同步

- `pom.xml`（项目版本）
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json`（含 `extraResources` 的 `code-craft-3.4.7.jar` 路径）/ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- `README` / `README_EN` 徽章、8 个 docs 头部（版本 + 更新日期）、
  4 个打包命令示例（DEV_QUICKREF / RELEASE_CHECKLIST 中英）、FAQ 版本示例

### ⬆️ 升级说明

- **后端有改动，必须重启**（或重新打包安装）；
- **无数据库结构变更**，无需迁移；
- 覆盖安装即可，历史会话与设置不受影响；
- 升级后打开长会话，界面「上下文」会从虚低的数字变成真实值（例如 5.6 万 → 122.9 万）；
  切换到「精简」模式可见数字立刻下降。

---

## [3.4.6] - 2026-11-25

> **首 token 偶发卡 10 秒的根因修复**：真正原因不是缓存、不是上下文、也不是服务端排队，
> 而是** TCP SYN 被丢弃 + 内核 SYN 重传**（Windows 退避 1s→2s→4s→8s，丢几个包就是 1~11 秒），
> 且建连最终成功、不抛异常 —— 所以日志里一条重试记录都没有。
> 本版新增「IP 健康优选」：提前探活出坏 IP 并排除，让 Netty 只用能秒连的 IP。
> 必须重启后端；**无数据库结构变更**。

### 🔍 问题：为什么是 10 秒，为什么日志里没有任何报错

**实测方法**：对 `api.deepseek.com:443` 连续做 20 次**全新** TCP 建连，同时 ping 同域名 20 次。

```
TCP 建连耗时（ms）：
  48,48,49,49,49,49,49,49,50,50,50,50,50,50,50,51,56   ← 17 次正常（约 50ms）
  1057                                                 ← 1 次卡 1 秒
  11073                                                ← 1 次卡 11 秒

ping 同域名 20 次：0% 丢包、7~9ms
Windows TCP 参数：Initial RTO = 1000ms、Max SYN Retransmissions = 4
```

**结论**：
- **ICMP 不丢包，丢的是 TCP SYN**（两条路径的队列/优先级不同）
- 丢 SYN 后由**内核**重传，退避为 `1s → 2s → 4s → 8s`（累计 1/3/7/15 秒）
- 建连**最终成功**，不抛 `ConnectTimeoutException` → 应用层不会重试、不会报错
- 业务侧只看到「首 token 卡 10 秒」（本版埋点实测：`TTFB=10550ms`，
  其中**本地准备仅 9ms**、**网络+服务端 10541ms**）

**为什么是「偶发」而不是「一直慢」**：

```
DNS 对同一域名返回多个 CDN IP，且顺序会轮换（实测两次解析顺序相反）：
  103.220.64.100, 171.214.25.232
  171.214.25.232, 103.220.64.100

Netty 的 DefaultNameResolver → InetAddress.getByName() → 只取【第一个】IP，无 Happy Eyeballs
```

于是「DNS 恰好把坏 IP 排第一」时必然卡满重传窗口，「排第一是好 IP」时只要 50ms。

**已被实测排除的怀疑**（避免以后重复排查）：
DNS（9~563ms）、端口耗尽（动态端口 16384 个）、TIME_WAIT 堆积（全局仅 9 个）、
IPv6（无 AAAA 记录）、hosts / 系统代理（直连）、限流（`maxWaitMs=5s` 且超时会抛异常）、
请求体体积（673K 字符仍 308ms）、缓存命中率（慢的那几次 hit 达 99.0~99.2%）。

### 🔧 修复：IP 健康优选（不缩短超时、不硬编码 IP）

1. **新增 `LlmEndpointHealthRegistry`**：按 host 维护「全部 IP / 健康 IP」，
   健康的按**探活耗时升序**排列（最快的排第一）；
2. **新增 `LlmEndpointHealthChecker`**：`@Scheduled` 每 60 秒对每个已跟踪 host 的**所有** IP
   做并发 TCP 探活（单 IP 超时 1.5 秒，独立 `llm-ip-probe-*` 线程池，不占 Reactor 线程）；
3. **新增 `HealthyAddressResolverGroup`**：自定义 Netty resolver，`doResolve` 优先返回健康 IP；
   **无探测记录时原样回退默认解析**（行为与未引入时完全一致）；
4. **`LLMWebClientManager`**：WebClient 创建时登记 `host:port`，并挂载
   `.resolver(new HealthyAddressResolverGroup(...))`；
5. **一键回退**：`llm.resolver.prefer-healthy=false`（重启生效，无需回滚代码）。

### ⚠️ 明确不改的两个参数（这也是重要结论）

| 参数 | 保持原值 | 原因 |
|---|---|---|
| `maxIdleTime` | **20s** | 缩短超时/改回收窗口都只是改变「撞上坏 IP 的频率」，不解决「为什么坏」 |
| `CONNECT_TIMEOUT_MILLIS` | **10000** | **不能调小**：建连最坏需要 15 秒（`1+2+4+8`），调到 3 秒会**打断正在重传的 SYN**，把「偶发慢 11 秒」变成「大概率连不上」 |

> 曾短暂把 `CONNECT_TIMEOUT` 调成 3000ms 并已回退 —— 这一点写进代码注释，防止后人重犯。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.4.6（产物 `code-craft-3.4.6.jar`）
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.4.6.jar` 引用）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.6
- README / README_EN 版本徽章、8 个 docs 文件头、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **无数据库结构变更**，可覆盖安装
- 必须**重启后端**才生效（探活任务在启动 8 秒后跑首轮，之后每 60 秒一轮）
- 启动后可在日志中搜索 `[LLM-IP]` 确认效果：
  - `host=api.deepseek.com 探测完成：健康 2/2，首选=xxx` → 两个 IP 都健康
  - `健康 1/2，首选=xxx` → **探测出一个坏 IP 并已排除**（这正是本版的价值）
- 若出现异常，设 `llm.resolver.prefer-healthy=false` 重启即可回退到默认解析

---

## [3.4.5] - 2026-11-24

> ⚠️ **v3.4.4 未发布**：首次 tag 因 electron/package-lock.json 中 jackspeak 依赖被误改（PowerShell 正则重载歧义）导致 CI 打包失败；本版为修复后重发，功能内容与 3.4.4 一致。

> **跨轮首 token 缓存断裂修复**：用户「中途补充需求」的消息只进内存不落库，
> 下一轮重建上下文时它消失，导致其后**所有消息整体前移一位**，从该位置起
> 全部按未命中重新 prefill —— 实测首 token 10.3~10.7 秒，而同轮内后续请求仅
> 226~412ms。本版改为「落库 + 前端不渲染气泡」，并补上 TTFB 分段埋点。
> 必须重启后端；**无数据库结构变更**（沿用已有 `message_type` 列）。

### 🔍 问题：一条不落库的 user 消息毁掉跨轮缓存前缀

`/deepseek/supplement`（生成过程中补充需求）的旧实现是：

- `SupplementStore` 入队 → 工具循环下一轮 `poll` 取出；
- 拼成 `role=user` 的「【用户中途补充需求】…」消息，`messages.add()` **只加进内存**；
- 本轮内位置稳定，缓存正常（`iteration≥1` 命中 93~98.6%）；
- 但下一轮 `buildMessagesFromHistory` 从 DB 重建时**这条不存在**，
  其后所有消息整体前移一位 → 从该 index 起全部失配。

**实测证据**（会话 321，同一会话两次复现）：

| 断裂点 | 命中率 | TTFB |
|---|---|---|
| `index=11` `role: user → assistant` | 74.3%（hit 38272 / miss 13194） | **10321ms** |
| `index=77` `role: user → assistant` | — | **10676ms** |
| 同轮内 `iteration≥1` | 93~98.6% | 226~412ms |

`index` 从 11 涨到 77，是因为中间跑了一整轮 35 次工具迭代 —— 断裂点始终跟着那条补充需求走。

### 🔧 修复

1. 新增 `MessagePersister.TYPE_SUPPLEMENT_INJECT`（`supplement_inject`）
   + `saveSupplementUserMessage(conversationId, content, turnId)`：**先落库、再注入内存**；
2. 落库失败不阻断主链路（补充需求本轮仍生效），仅 WARN 留痕便于排查；
3. `ConversationMessageMapper.selectNthUserMessageIdFromTail` 分页 SQL 同步排除
   `supplement_inject` —— 否则补充需求会被当成「一轮的起点」，导致向上翻页出现空轮；
4. **前端不渲染气泡**（与 `desktop_inject` 同一机制）：
   `frontend/src/api/conversation.ts` 与 `frontend-v3/src/api/conversation.ts`
   的 `processMessageGroups` 在 `role === 'user'` 分支提前 `continue`。
   落库只为「重建时位置固定」，不作为用户发言展示。

### 📊 TTFB 分段埋点

`[Perf]` 日志从单一 TTFB 扩展为分段：

```
[Perf] conversationId=321, iteration=0, LLM首字节到达, TTFB=10352ms
  | 本地准备=45ms[动态块=2 净化序列化=18 指纹=12 兜底=13]
  | 网络+服务端=10307ms  ⚠️ 网络段异常(...)
```

5 个打点：动态块重排后 / 净化+序列化后 / 前缀指纹后 / reasoning 兜底后 /
`doOnSubscribe`（真正开始发送）。网络段 ≥5000ms 自动加 ⚠️ 标记，
用于区分「卡在建连」与「卡在服务端」，避免下次再靠时间间隔反推。

### ⚠️ 一处已定位但本版未调整的问题

10.3 秒 TTFB 还有**第二个独立成因**，与缓存无关：连接池 `maxIdleTime=20s`
回收连接后需重建，而 `CONNECT_TIMEOUT_MILLIS=10000`。已实测排除
DNS(9~563ms)、TCP(10~90ms)、IPv6(无 AAAA)、hosts、系统代理、
限流(5s 且超时会抛异常)、请求体体积(673K 字符仍 308ms)。
等分段埋点数据确认「建连 vs 服务端」后再调参，本版只观测、不改行为。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.4.5（产物 `code-craft-3.4.5.jar`）
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.4.5.jar` 引用）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.5
- README / README_EN 版本徽章、8 个 docs 文件头、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **无数据库结构变更**（沿用 3.4.3 已有的 `message_type` 列）
- 必须**重启后端**才生效；前端需重新构建（两套前端均有改动）
- 可覆盖安装；修复后「补充需求那一轮的下一枪」不再全量重算

---

## [3.4.3] - 2026-11-24

> **踩坑提示重复注入修复**：上一版把提示挪到列表末尾，解决了「前缀断裂」；但缓存只写不删，
> 同一条提示会在**后续每一轮**都被重新拼进请求，模型被迫每轮表态
> 「该经验与本次任务无关，跳过」，形成明显复读噪声。本版改为
> 「一次性消费 + TTL 兜底」，并弱化提示措辞。必须重启后端；无数据库结构变更。

### 🔍 问题：一条过时提示污染后续所有轮次

v3.4.2 引入 `sessionLessonHintCache`（conversationId → 提示正文）后：

- `injectLessonHint` 只做 `put`，**全流程没有任何 `remove`**；
- `placeDynamicBlocksAtTail` 每次请求都 `get()` 并拼到消息末尾。

于是某轮某工具失败命中经验 X 后，这条提示永久驻留，之后**每一轮请求**都携带它。
而提示原文是「请判断是否适用当前场景后参考执行」——对模型属于强制指令，
一旦该经验与当前任务无关，模型就会专门输出一段
「该经验描述的是 X 问题，与本次任务无关，跳过」，纯噪声且逐轮重复。

### 🔧 修复

1. 新增 `sessionLessonHintAt`（conversationId → 写入时间）+ `LESSON_HINT_TTL_MS`（10 分钟）；
2. 新增 `takeLessonHintOnce(conversationId)`：**取出即删除**，超时条目直接丢弃；
3. 请求出口改用 `takeLessonHintOnce`，提示只在命中它的那一轮携带；
4. 措辞弱化为「历史经验参考……无关则直接忽略，不要在回复中说明是否采用」，
   去掉「请判断是否适用」这类强制表态要求，同时保留 `lesson action=feedback` 引导。

### 📊 不破坏前缀缓存

动态块位置不变（仍由 `placeDynamicBlocksAtTail` 追加到列表**绝对末尾**），
本次只改变「是否携带」与「措辞」，不触碰历史消息顺序，
不新增前缀断点；`ContextFingerprint` 继续按 `[动态运行时注入]` 标记跳过。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.4.3（产物 `code-craft-3.4.3.jar`）
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.4.3.jar` 引用）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.3
- README / README_EN 版本徽章、8 个 docs 文件头、DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- 仅后端注入逻辑改动，**无数据库结构变更**、无 API 行为变化
- 必须**重启后端**才生效（运行中的实例仍持有旧缓存与旧提示文案）
- 可覆盖安装；重启后首轮即不再出现无关经验提示

---

## [3.4.2] - 2026-11-24

> **踩坑提示注入修复版**：工具失败后注入的经验提示，从「插到消息列表中前部」改为
> 「每次请求前重排到列表绝对末尾」。这是第 13 个、也是最后一个已知的前缀断裂源。
> 必须重启后端；无数据库结构变更；无 API 行为变化；可覆盖安装。
> ⚠️ 升级后第一轮会断一次（提示位置变了），之后稳定。

### 🔍 问题：一次工具失败的代价是十几万字符重算

`injectLessonHint` 在工具执行失败后会检索经验库并注入一条 system 提示。旧实现：

```java
int insertIdx = 0;
for (int i = 0; i < messages.size(); i++) {
    if (!"system".equals(messages.get(i).get("role"))) { insertIdx = i; break; }
    insertIdx = i + 1;
}
messages.add(insertIdx, hintMsg);   // 插在「system 之后、第一条非 system 之前」
```

三个致命点：

1. **是插入不是追加** —— 把后面所有消息（含当前 user 的 11772 字符）整体挤后 1 位；
2. **不落库** —— 下一轮重建时这条 system 消失，位置又缩回去；
3. 于是「插入那一轮」与「下一轮」在插入点完全错位。

实测（会话 550，v3.4.1）：

```
12:57:17.856  踩坑经验被动注入: tool=file_explorer, lessonId=1731, type=SOLUTION
12:57:18.256  [缓存告警] 系统提示词前缀变更 5bdca545 → 1500fafb
12:57:18.258  [缓存告警] 消息前缀断裂 index=2  role: user → system，长度 11772 → 362（差 -11410）
```

一次读文件失败，就让 index=2 之后的全部历史重新 prefill。

### 🔧 修复：并入「动态块」机制

- 新增会话级 `sessionLessonHintCache`（conversationId → 提示正文），注入时**只写缓存**，不再自己挑位置；
- `placeDynamicBlocksAtTail` 增加第三个动态块：执行模式 → 知识库摘要 → 踩坑提示，
  **顺序固定、位置永远是列表最后一条**；
- 复用 `[动态运行时注入]` 标记，`ContextFingerprint` 自动跳过，不会误报；
- 跨轮时从缓存取回同一份文本，位置恒定 → 前缀不再被切。

### 📊 至此所有「不落库的运行时注入」已收敛为两条规则

| 类型 | 位置 | 成员 |
|---|---|---|
| 静态块 | 拼第一条 system / add(0) 到头部 | compact 说明、技能目录、弯路预警、语言指令 |
| 动态块 | 每次请求前重排到列表绝对末尾 | 执行模式、知识库摘要、踩坑提示 |

### 🔇 顺带修复

`ContextFingerprint.checkMessages` 的 Javadoc 在 v3.4.1 被新增常量挤到了常量头上，
导致方法本身失去文档注释。本次已把注释归位（纯注释调整，无行为变化）。

### ⬆️ 升级说明

- 必须重启后端；无数据库结构变更；无 API 行为变化；可覆盖安装。
- **⚠️ 升级后第一轮会断一次**：踩坑提示从「列表中前部」移到末尾，位置改变。
- 之后若同一会话再次触发新的踩坑提示，只影响末尾几百字符。

## [3.4.1] - 2026-11-24

> **注入链路修复版**：把「执行模式指令 / compact 模式说明 / 项目知识库摘要」三项
> 真正接入实际发请求的路径（此前它们只拼在一条从不发送的消息列表上）。
> 同时按「静态 / 动态」分流注入位置：静态块拼第一条 system，动态块每次请求前放到列表末尾。
> 必须重启后端；无数据库结构变更；无 API 行为变化；可覆盖安装。
> ⚠️ 升级后第一轮会断一次（system 头新增模式与知识库段），之后稳定。

### 🔍 问题：三项注入从未发送给 LLM

`handleChat` 构建阶段（1000~1187 行）会往 `historyMessages` 里拼：
执行模式指令、compact 模式说明、项目知识库摘要（`injectBootstrap`）。

但该列表**没有进入 `apiRequest`** —— 真正发请求的是 `executeSemiStreamingToolCycle`，
它内部从 DB 重新构建 messages 并自行注入。于是这三项实际效果是：

- 执行模式：模型不知道当前是手动还是自动；
- compact 说明：模型不知道历史工具结果已被摘要，也不知道可用 `query_tool_history` 查详情；
- 项目知识库：模型看不到 `.codecraft/INDEX.md` 的模块索引。

（此前 `historyMessages` 仅用于 token 估算。）

### 🔧 修复：统一在请求路径注入，并按静态/动态分流位置

**静态块（位置绝对固定，拼第一条 system；顺序恒定）**

1. compact 模式说明（含 conversationId，会话内恒定）
2. 技能目录（v3.3.10 已静态化）
3. 弯路预警（会话级缓存 + 落盘，2026-11-17 已加固）
4. 语言指令（常量，`add(0)` 到头部）

**动态块（每次请求前重排到消息列表绝对末尾）**

1. 执行模式指令（手动/自动可切换）
2. 项目知识库摘要（`INDEX.md` 会被 `maintainAfterTask` 异步维护）

动态块的处理方式：

- 新增 `placeDynamicBlocksAtTail()`，在请求出口（每次迭代）先**按标记移除旧块**，再按固定顺序
  **追加到列表末尾**；
- 为什么不能插在「最后一条 user 之前」：动态块不落库，跨轮重建后历史里没有它，插在中间会让
  两轮位置完全错开，断裂点落到上一轮中段（弯路预警 2026-11-17 实测：其后 14 次工具结果
  ≈14 万字符作废，TTFB 14~25 秒）；
- 只有「绝对末尾」在跨轮与轮内两种场景下位置都稳定：变化时只影响「动态块 + 本轮新 user」；
- 代价：每次请求多 prefill 这一小段（模式约 100 字符、知识库摘要通常 1~3K），
  远低于「偶发一次全断」。

**知识库额外加会话级快照**：`resolveKbSectionSnapshot()` 按会话缓存首次取到的摘要文本，
因为 `INDEX.md` 会在任务结束后异步更新 —— 内容一变就会让 system 头变化。快照保证同一会话内
逐字节恒定，知识库更新对新会话自然生效。

### 🔇 监控适配

`ContextFingerprint.checkMessages` 增加对 `[动态运行时注入]` 块的跳过：
该块固定在末尾、位置每轮后移，计入会让监控每轮必报，噪音淹没真正的断裂点。

### ⬆️ 升级说明

- 必须重启后端（Java 改动）。
- 无数据库结构变更，无需迁移。
- 无 API 行为变化，前端无需改动。
- **⚠️ 升级后第一轮会断一次**：system 头新增「模式 + 知识库」段，前缀整体改变；之后稳定。
- 知识库更新策略：同一会话内使用首次快照；新会话自动取最新版本。

## [3.3.10] - 2026-11-24

> **技能目录静态化版**：把技能目录里会变化的统计数字与排序键去掉，让这段拼在 system 头部的
> 文本**逐字节恒定**，system 前缀不再因 `skill report` 而失效。
> 必须重启后端；无数据库结构变更；可覆盖安装。
> ⚠️ 升级后第一轮仍会断一次（目录格式变了），之后只要技能不增删就长期稳定。

### 🔍 问题：技能目录是 system 头部唯一的动态源

`SkillCatalogBuilder` 渲染的目录行原本形如：

```
- 【技能名】(ID:15 | 置信度 96% | 用 22 次) 触发: ... | ...
```

且列表**按置信度降序**排列。而这份目录拼接在**第一条 system 末尾**，位于上下文缓存前缀的最前端：

- 只要本轮调用过一次 `skill action=report`，下一轮置信度与使用次数就会变；
- 置信度变化还可能让两个技能的**排序互换**，整段目录文本跟着重排。

旧版本日志佐证：2026-11-17 会话 389 连续出现 8 次
`[缓存告警] 系统提示词前缀变更`，全部落在 `轮次=0` 的跨轮第一枪。

### 🔧 修复：只渲染稳定字段 + 确定性排序

- 目录行不再输出「置信度 xx%」与「用 n 次」，只保留 名称 / ID / 触发词 / 描述。
- 列表排序从「置信度降序」改为 **id 升序** —— 即使数字去掉，排序若仍依赖置信度，
  一次 report 让两个技能换位，整段文本照样变。
- 预算截断提示从「按置信度列出前 N 个」改为「列出前 N 个」，相关注释同步更新。
- **未改动**：淘汰机制（置信度低于 10% 不进目录）、3500 字符预算、
  `skill action=list` 全量查询能力，全部保持原样。

### 📉 代价与收益

- 代价：LLM 不再看到「这个技能用过 22 次、置信度 96%」。统计信息对选技能的边际价值，
  远小于它带来的缓存代价（一次全断等于十几万 token 按未命中计价）。
- 收益：技能集合不变时 system 头部逐字节恒定，跨轮第一枪可长期命中。

### ⬆️ 升级说明

- 必须重启后端（Java 改动，无配置格式变化）。
- 无数据库结构变更，历史数据无需迁移。
- 无 API 行为变化；技能管理页面的置信度展示不受影响（页面读的是 DB 原值）。
- **⚠️ 升级后第一轮会断一次**：目录格式从含统计变为纯清单，system 头整体改变；之后稳定。
- 保留监控：`[缓存告警] 系统提示词前缀变更` 继续用于捕捉未来任何新的头部动态源。

## [3.3.9] - 2026-11-24

> **跨轮首枪缓存断裂修复版**：修掉「同一条 TOOL 消息在内存态与重建态存在两种形态」导致的
> 前缀失效。实测证据（会话 550，安装版 v3.3.8）：跨轮第一条请求 585017 字符，
> 逐消息指纹报 `index=190 role: tool → tool，长度 210 → 336（差 126）`，
> 与 `formatToolResult` 的包装长度「113 + 工具名长度」完全吻合（`file_explorer` = 13 → 126）。
> 修复后重建历史下发的就是当轮真正发给模型的原始工具结果，跨轮前缀不再因展示包装而翻转。
> ⚠️ **上线后所有现存会话的前缀会再断一次**（发送内容变了），属一次性代价；
> 必须重启后端；无数据库结构变更；可覆盖安装。

### 🔍 根因：同一条 TOOL 消息存在两种形态

- **当轮发给模型的**：`ToolExecutor#buildToolMessages` 写入 `content`，内容是
  `ToolResultBudget` 裁剪后的**原始工具结果**，不含任何包装。
- **落库的**：`DeepSeekServiceImpl#appendToolResultMessages` 调用
  `saveToolMessage(formatToolResult(toolContent, toolName))`，而
  `MessagePersister#saveToolMessage` 把它写进 **reasoning 列**（content 恒为 null）。
  `formatToolResult` 会加上 `\n\n` + 48 个 `-` + `工具调用:` + 48 个 `-` + `\n`
  + `> **工具名**\n` 的头部，以及末尾两个换行。
- **重建时取的**：`ContextBuilder` 的 TOOL 分支 `msg.getReasoning() != null ? ...`
  —— 取到的正是**包装版**。
- **后果**：同一轮内（iteration≥1）消息在内存里自增、从不过 DB，所以命中率 95%+；
  一旦跨轮重建，从「上一轮新增的第一条 TOOL 消息」开始字节不同，
  该位置之后全部按未命中重新 prefill。

### 🔧 修复：重建时剥离展示包装（DB 与前端零改动）

- 新增常量 `TOOL_RESULT_WRAPPER_PREFIX`，与 `ToolLoopManager#formatToolResult`
  的固定头逐字节一致。
- TOOL 分支重建时调用 `stripToolResultWrapper(content)`：跳过固定头与
  `> **工具名**` 整行，末尾等量剥回两个换行。
- **可逆性**：包装是「固定头 + 原始内容 + 固定两个换行」的纯拼接，
  因此剥离可逐字节还原（空结果场景剥完为 `""`）；不以包装头开头的消息
  （旧数据 / 非本路径写入）原样返回，绝不误伤。
- **取舍**：没有采用「落库改存原始内容」方案 —— 那需要改表结构、迁移历史数据、
  调整前端展示，风险与成本都远高于「只在重建侧剥离一次字符串」。
  DB 中的包装文本继续保留，前端工具卡片照常显示虚线框与工具名。

### 📊 实测数据（会话 550）

- 跨轮首枪请求体：494041 → 585017 字符（上一轮新增约 9 万字符）
- 断裂点：`index=190`（从 0 计），即上一轮新增的第一条 TOOL 消息
  （DB `id=91423`，`created_at=11:36:02`）
- 该条：内存态长度 210（原始 content 162 字符）→ 重建态长度 336（reasoning 288 字符），
  差 **126** = `2 + 101 + 1 + (4 + 13 + 3) + 2`
- 断裂点之前的 190 条消息完全一致（全部来自更早轮次的 DB 重建）

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.9
- `frontend/package.json` + `frontend-v3/package.json` + 两个 `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.9.jar`）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.9
- README / README_EN 徽章、8 个 docs 文件头（版本 → 3.3.9，日期保持 2026-11-24）
- DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动，无配置文件格式变化）。
- **无数据库结构变更**：不新增表、不新增列、不改任何持久化字段；历史数据无需迁移。
- **无 API 行为变化**：响应体不变，前端无需改动。
- **可覆盖安装**：Electron 安装包直接覆盖即可。
- **⚠️ 首次启动后的第一轮请求仍会未命中一次**：历史 TOOL 消息的下发内容从
  「包装版」变为「原始版」，前缀整体改变；从第二轮起恢复稳定命中。
- **保留监控**：`[缓存告警] 消息前缀断裂` 继续保留，用于监测未来任何新的前缀翻转来源。

## [3.3.8] - 2026-11-24

> **缓存前缀断裂可定位版本**：本版**不改任何发送内容**，只补观测能力。
> 背景现象：同一轮工具循环内 `iteration≥1` 的缓存命中率稳定在 95%+，
> 但**每轮第一条请求**只剩 16.5%（实测 186379 prompt_tokens 仅命中 30720，
> 155659 全额按未命中 prefill，首 token 18 秒）。
> 排查确认头部（system / 工具定义）都没有变化，而现有监控对
> 「历史消息在重建时被改写」这一类断裂完全无感 —— 本版把逐条消息的前缀指纹补上，
> 让日志直接点名「第几条、什么 role、长度差多少」。
> 本版**必须重启后端**；无数据库结构变更；可覆盖安装。

### 🔍 新增：逐消息前缀指纹（直接定位「哪条历史被改写」）

- **旧监控的两个盲区**：`extractSystemPromptForFingerprint` 只取**第一条** system 就
  `return`；`tools` 走独立指纹；而**历史消息完全没有参与任何指纹**。
  于是出现「system 没变、tools 没变、日志一条告警都没有，缓存却从历史前段整段断掉」——
  旧监控对此类断裂是瞎的。
- **做法**：每次请求前，把每条消息的 `role + content + tool_call_id + tool_calls +
  reasoning_content` 压成 `(role, 长度, 哈希)` 三元组，存进会话级列表；
  下次请求逐条比对：前缀全一致视为正常增长（不打日志），
  出现第一条不一致就 WARN 打印 `index / role / 长度差 / hash`。
- **为什么按「上一次请求」而不是「轮次边界」比对**：工具循环里每次迭代都会经过这一处，
  相邻两次天然是「前缀 + 追加」关系；一旦跨轮重建改写了历史，
  第一个撞上的就是那条被改写的消息 —— 不需要额外维护轮次边界，也不会漏掉轮内断裂。
- **告警长这样**（长度差是判据，可直接反推改写来源）：
  `[缓存告警] 消息前缀断裂 —— 会话=549 轮次=0 首条不一致 index=112（从 0 计）
  role: tool → tool，长度: 16126 → 16251（差 +125）`。
- **开销与边界**：只读观测、异常全部吞掉，绝不影响主流程；
  单会话最多追踪 4000 条、最多 800 个会话，超限整体清理，避免长跑进程内存膨胀。
  300 条消息的一次比对约 1~2ms，相对单次请求耗时可忽略。

### 🔧 修复：system 段指纹只取第一条 → 扩展为「开头连续的所有 system」

- **旧行为**：`extractSystemPromptForFingerprint` 遍历到第一个 `role=system` 就返回。
  核对注入链路后发现：技能目录、执行模式指令、compact 指令**都是拼在第一条 system 上**的
  （`prepareConversationContext` 里遍历到第一条 system 后 `break`），
  而项目知识库摘要与语言强制指令是**追加到消息列表末尾**的。
- **新行为**：拼接「开头连续的所有 system 消息」作为指纹输入，遇到第一条非 system 即停止。
  这样既覆盖真正的头部内容，又不会被每轮追加在尾部的语言指令 / 知识库摘要制造假告警。
- **取舍**：没有采用「所有 system 全部纳入」的方案 —— 那样每轮都会因尾部注入告警一次，
  真正有价值的头部变更会被噪音淹掉。

### 📌 说明：本版不含行为变更

- 新增的全部是观测能力：不修改消息内容、不修改注入顺序、不影响请求体字节。
- 排查过程中同时确认了两个**非元凶**，记录在此避免后续重复走弯路：
  ① 工作目录注入（知识库摘要追加在列表末尾，只会让末尾小段未命中，毫秒级）；
  ② 上下文压缩（实测会话 549 的 `conversation_compaction` 记录为 0 条，
  请求前守卫未触发压缩，不存在摘要漂移）。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.8
- `frontend/package.json` + `frontend-v3/package.json` + 两个 `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.8.jar`）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.8
- README / README_EN 徽章、8 个 docs 文件头（版本 + 更新日期 2026-11-24）
- DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动，无配置文件格式变化）。
- **无数据库结构变更**：不新增表、不新增列、不改任何持久化字段。
- **无 API 行为变化**：请求体与响应体字节级不变，前端无需改动。
- **可覆盖安装**：Electron 安装包直接覆盖即可。
- **日志变化**：跨轮首条请求若存在历史改写，会新增一条 `[缓存告警] 消息前缀断裂` WARN；
  正常会话只在消息数缩减（压缩/裁剪）时打 DEBUG，默认日志级别下无感。

## [3.3.7] - 2026-11-23

> **上下文压缩守卫收敛版本**：修掉「压缩永远压不动、但每次请求都重试」与
> 「压缩器认为没超、真正请求却超限」两个问题。
> 根因有三条：① `loadState` 会把旧版区间式记录全部拼接（实测某会话 **236 条 active、
> 摘要合计 86.7 万字符**），这段文本被整段拼进压缩 prompt，45 秒内 prefill 必超时
> → 失败即零变更 → 水位线不动 → 下次继续触发，形成死循环；② 压缩判断分散在三个位置、
> 三套口径（是否含 tools / 是否含动态注入各不相同）；③ 上下文重建每次请求都**全量读库**
> （实测 31426 条 / 4412 万字符），压缩只减小了发给模型的内容，没减少 DB 读取量。
> 本版**必须重启后端**；无数据库结构变更；可覆盖安装。

### 🔧 修复：压缩「永远压不动但每次都重试」的死循环

- **根因**：`CompactionService.loadState` 为兼容旧版「区间式」记录，把同一会话所有
  `superseded=0` 的摘要拼接且**没有体积上限**。实测某会话 236 条 active 记录拼出
  **86.7 万字符**摘要，每次压缩都把它整段拼进 prompt（再叠加单批 15 万字符），
  45 秒超时必然失败；失败不写记录、水位线不推进 → 下次请求继续触发 → 白等几十秒。
  巨型摘要本身也把上下文顶在阈值附近，形成「越压越大」的观感。
- **旧摘要分批归并**：`doCompact` 增加体积预检——摘要超过 3 万字符时，先按
  15 万字符/批把它自己归并成一份精简摘要，再压历史；归并结果随本次一起落库，
  旧记录被 `markSupersededExcept` 废弃。
- **摘要硬上限兜底**：每批产出都过一遍 `enforceSummaryLimit`（3 万字符，截断保留
  较晚事实、对齐换行）。这一步是必需的：归并本身**不推进水位线**，若只做「超了就归并」，
  按「水位线之后新增字符」计算的冷却永远不生效，会退化成「每次请求都归并一次」。
- **失败熔断**：同一会话连续 3 次压缩失败后熔断 10 分钟（视为「刚压缩过」），
  不再每次请求都白等一次 LLM 超时。
- **同会话压缩互斥**：同步压缩与异步预压缩共用会话级锁，避免两条请求从同一水位线
  出发、重复调用 LLM 并互相 superdede。

### 🔧 修复：三套压缩口径不一致（压缩器认为没超、真实请求已超限）

- **旧实现的三套口径**：异步预压缩（不含 tools、不含动态注入）／`ContextBuilder`
  构建阶段（不含 tools、不含注入，且发生在所有注入之前）／工具循环守卫（含 tools + 注入）。
  本项目 tools schema 恒占约 6 万 token、技能目录/知识库/附件注入另有数万字符，
  前两处系统性低估 —— 于是出现「压缩器认为还能跑、守卫判定已超限」，反之估算偏高时
  又会「刚压完又被判超限、反复改前缀」。
- **统一为「请求前守卫」**：在 `prepareConversationContext` 末尾、所有注入完成、
  `tools` 构建之后，用 `estimateTotalRaw(messages, tools)` + provider 校准比率判断；
  `ContextBuilder` 从此不再自行压缩（只保留 `compaction=false` 时的裁剪兜底）。
- **异步预压缩补齐口径**：新增 `toolsRawTokens` 与**会话实际 contextMode** 两个入参。
  此前用全局 `isStripHistoryReasoning()` 估算，而真实请求按「请求参数 > sys_config >
  全局」解析出的 mode 构建 —— 两者不一致时会高估或低估整段 reasoning。
- **compact 模式专用**：预压缩估算只把「最后一条 user 之前」的工具结果按摘要长度计
  （与 `ContextBuilder#compactHistoryMessages` 同一边界），本轮对话的工具结果仍按原文计。

### ✨ 新增：压缩过程可见 + SSE 心跳保活

- **先推事件再压缩**：`prepare` 阶段只判断「是否需要整理」，真正压缩移到 Flux 首部 ——
  先推「🧹 上下文接近上限，正在整理历史上下文…」，再在 `boundedElastic` 线程执行压缩。
  此前压缩阻塞在 SSE 建立之前，用户点发送后只能长时间干等，体感是卡死。
- **每 15 秒心跳**：长压缩期间推「⏳ 仍在整理上下文…（已用 N 秒）」，防止被反向代理的
  60 秒读超时判定为空闲连接而断开；压缩结束（正常/异常/取消）心跳立即停止，不泄漏定时器。
- **压缩后再次净化消息序列**：压缩可能切断 `assistant(tool_calls)` 与 `tool` 的配对，
  发送前统一走 `ToolCallSequenceSanitizer.sanitize`（幂等）。

### ⚡ 性能：上下文重建改为按水位线增量读取

- **根因**：`buildMessagesFromHistory` 每次请求都 `selectByConversationId` 全量加载整个
  会话（实测某会话 31426 条消息 / 4412 万字符），再在内存里把 id ≤ 水位线的部分丢弃 ——
  压缩只减少了发给模型的内容，DB 读取量完全没变，长会话每个请求都白读几十 MB。
- **新增 `selectForContext`**：SQL 层过滤 `role='SYSTEM' OR id > 水位线`（SYSTEM 永不参与
  压缩），命中 `idx_conversation_id` + 主键；`ContextBuilder` 与 `asyncPrecompress` 都改走
  增量查询，摘要再插回「第一条非 SYSTEM 之前」——最终序列与全量路径完全一致：
  `system + 摘要 + 水位线之后的对话`。
- **构建阶段不再重复分词**：开启压缩时只保留请求前的一次估算（此前同一请求会分词两遍，
  几十万 token 的 CL100K 分词是百毫秒级开销）。

### 🔧 修复：最小收益闸门（不再「压 2 条消息就改一次前缀」）

- **现象**：压缩上界是「倒数第 2 条 user」，它会随用户每次新提问前移。没有收益判断时，
  只要上下文仍在阈值附近，用户每发一句就会「压掉刚空出来的一小段」——实测出现过一条
  记录 `start=81030, end=81031` 只覆盖 **2 条消息**却生成 1308 字摘要，
  改前缀的成本远大于省下的 token，模型侧表现为「上下文被打乱、反复失忆」。
- **动态阈值**：`max(3 万字符, 生效上限 × 5% ÷ 0.425)` —— 1M 窗口约 11.8 万字符，
  128K 中转站降到 3 万字符，避免小窗口套用大窗口的绝对阈值导致「攒不够就一直不压」。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.7
- `frontend/package.json` + `frontend-v3/package.json` + 两个 `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.7.jar`）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.7
- README / README_EN 徽章、8 个 docs 文件头（版本 + 更新日期 2026-11-23）
- DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动，无配置文件格式变化）。
- **无数据库结构变更**：`conversation_compaction` 表字段不变；旧的多条 active 记录会在
  首次压缩时自动分批归并成一条（该次压缩可能多花几十秒，属一次性自愈成本）。
- **可覆盖安装**：Electron 安装包直接覆盖即可。
- **API 行为变化**：压缩从「SSE 建立前」移到「首 token 之前」，前端会先收到一条
  `reasoning` 事件（整理提示）与若干心跳事件；不影响正文与工具事件顺序。

---

## [3.3.6] - 2026-11-19

> **上下文压缩重构版本（写法B）**：修掉「长上下文下模型反复输出『好。执行。』」与
> 「压缩后模型忘记本轮任务、继续做历史任务」两个问题。
> 根因是**压缩一直在失败**：旧实现把整个可压区间一次性塞进一个 LLM 请求，
> 上下文到 60 万 token 时待压历史已有几十万 token，prefill 就要几十秒，
> 20 秒超时必然失败 —— 实测 11-19 某会话 122 次请求**一次都没压成功**，
> 上下文从 54 万一路涨到 92 万，模型在超长上下文里开始 token 级重复
> （一条 1288 字符的思考里出现 77 个「好。」）。
> 本版**必须重启后端**；无数据库结构变更；压缩记录格式向后兼容（旧多条记录会自动拼接）。

### 🔧 修复：上下文压缩「压不动」导致模型退化循环

- **根因**：`CompactionService.compact` 把「水位线 → 保护带」整个区间一次性拼成一个
  压缩 prompt。11-19 实测该区间达 174 万字符，压缩请求本身就有 40~50 万 token，
  在 20 秒超时窗口内 prefill 根本跑不完 → 每次都超时 → 异常被 catch 后返回 -1
  → 不写记录 → 下一轮又重试 → **永远失败**，上下文只能一路涨。
- **改为分批压缩（写法B）**：内部按 15 万字符/批切分（同时受 `batch-size` 轮数约束），
  逐批生成摘要并**累进**（旧摘要作为下一批的输入）。
  关键约束：**全部批次成功后才一次性落库** —— 对模型来说前缀只变一次，
  因此只产生一次缓存未命中（而不是每批一次）。
  任何一批失败则整体放弃，数据库零变更，下次重试。
- **累进不丢历史**：旧实现 `toCompress` 排除旧摘要（负 id），但旧记录又被标记
  `superseded` 废弃 —— 40 天历史被折成 2500 字符摘要后，旧摘要承载的信息全部蒸发
  （实测某会话一次压缩声称覆盖 17055 条消息，实际只读到约 25 条）。
  新实现把旧摘要一起压进新摘要，只增不减。
- **边界全部改用 message id**：旧实现先用 API 消息列表的下标算 `compressStart/compressEnd`，
  再拿这两个下标去遍历 DB 消息列表。两个列表条数天生不等长（TOOL 消息会被跳过、
  sanitizer 会丢消息），因此区间必然错位，而且**静默写错、不报错**。
  新实现只用「`id > 水位线` 且 `id < 倒数第 N 条 user`」定位，不存在下标对齐问题。
- **修正 off-by-one**：`selectNthUserMessageIdFromTail` 的 `OFFSET 0` 是「最新一条 user」，
  而区间用 `id <`（不含上界），直接传 `protectRounds` 会多保护一轮。改为 `protectRounds-1`。
- **系统提示词不再参与压缩**：压缩时显式排除 SYSTEM 消息，重建时也原样保留 ——
  身份 / 工具规范 / 工作目录永远不会进摘要。

### 🔧 修复：压缩摘要被当成「当前指令」执行

- **摘要角色从 `system` 改为 `user`**：旧实现把摘要作为 SYSTEM 消息注入，
  `hoistSystemMessages` 又把它提到系统提示词正下方 —— 模型把它当系统级要求执行，
  表现就是「忘了本轮问题，继续做历史任务」。
- **加降权声明**：摘要正文前固定注入「历史对话摘要 · 仅供背景参考 / 与当前这轮任务无关 /
  其中的计划待办都是过去时，一律不要执行 / 与最新提问冲突时以最新提问为准」。
- **压缩 prompt 去掉现在时措辞**：旧 prompt 要求输出「## 进行中」「## 待办事项」，
  等于把历史状态写成当前指令。新 prompt 只允许客观事实记录（过去时、禁祈使句、
  禁计划建议），保留文件路径 / IP / 命令 / 配置值 / 报错 / 结论等关键事实。

### 🔧 修复：压缩冷却可能把上下文拖到 400

- **冷却条件从「轮数」改为「字符量」**：一轮工具循环可能只有几条消息，也可能上百条。
  按轮数冷却会让大轮次会话在冷却期内暴涨到窗口上限；改为
  「水位线之后累计新增 40 万字符（约 17 万 token）」才允许下一次压缩。
- **冷却只约束异步预压缩**：同步 / 紧急路径（上下文已越过压缩阈值）必须无视冷却 ——
  否则刚压完进入冷却期，上下文又涨到 85% 时会被跳过，直接冲 100% 报错。
- **把 `batch-size` 真正用起来**：该配置项此前只定义未使用（全项目零引用），
  现在作为「单批最多合并几轮」的上限生效。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.6
- `frontend/package.json` + `frontend-v3/package.json` + 两个 `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.6.jar`）+ `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.6
- README / README_EN 徽章、8 个 docs 文件头（版本 + 更新日期 2026-11-19）
- DEV_QUICKREF / RELEASE_CHECKLIST 打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **必须重启后端**（Java 改动 + `application.yml` 配置调整）。
- **无数据库结构变更**：`conversation_compaction` 表字段不变；
  旧的多条 active 记录会被自动拼接成一份摘要读取（不丢内容），
  新压缩产出一条记录并废弃其余记录。
- **可覆盖安装**：Electron 安装包直接覆盖即可。
- **历史会话提示**：旧逻辑压坏的摘要（覆盖范围很大但内容很少）不会自动修复，
  新逻辑只保证从今往后的压缩不再丢内容。

---

## [3.3.5] - 2026-11-18

> **计费精度版本（DeepSeek 官网峰谷计价）**：修掉「成本看板估算金额比实际账单少很多」的问题。
> 根因两条：① 单价表停在旧价（`deepseek-flash` 输出价只有官网空闲价的 50%，
> `deepseek-v4-pro` 三项全部大幅偏低）；② 项目完全没有「峰谷时段」概念 ——
> DeepSeek 官网按**北京时间工作日 09:00–12:00、14:00–18:00（高峰）**与其余时段（空闲）
> 两套单价计费，空闲价仅为高峰价的 50%。
> 本版**必须重启后端**；新增 3 个数据库列（启动自动迁移，可覆盖安装）；
> **只影响 DeepSeek 官网**，其他 Provider（含火山方舟）行为完全不变。

### ✨ 新增：DeepSeek 官网峰谷计价（空闲价 / 高峰价双价）

- **价格表按官网现价修正**（`application.yml` → `llm.pricing.models`，2026-11-18 抓取）：

  | 模型 | 计费项 | 旧配置 | 空闲价（新） | 高峰价（新） |
  |---|---:|---:|---:|---:|
  | deepseek-flash | 命中 / 未命中 / 输出 | 0.02 / 1.0 / **2.0** | 0.02 / 1.0 / **4.0** | 0.04 / 2.0 / 8.0 |
  | deepseek-v4-pro | 命中 / 未命中 / 输出 | **0.025 / 3.0 / 6.0** | **0.15 / 4.5 / 13.5** | 0.30 / 9.0 / 27.0 |
  | deepseek-v4-flash（旧模型名兜底） | 命中 / 未命中 / 输出 | — | 0.02 / 1.0 / 4.0 | 0.04 / 2.0 / 8.0 |

- **时段判定**（`PeakPeriodPolicy`）：北京时间（`Asia/Shanghai`，**强制显式时区，不依赖 JVM 默认**），
  周一至周五 09:00–12:00、14:00–18:00 为高峰（**左闭右开**：12:00 整算空闲），
  周末与法定节假日全天空闲。
- **节假日自动判断**（`HolidayCalendar`）：三层数据源
  ① 内置表 `resources/holidays/cn-holidays.json`（2026 年官方安排，离线永久兜底）；
  ② 本地缓存 `data/holiday-cache/cn-<year>.json`；
  ③ 远端 `holiday-cn`（启动预热 + 每日 03:00 异步刷新，**计费主链路绝不联网**）。
  另支持 `extra-holidays` / `extra-workdays` 手工覆盖；调休上班日口径由平台档案
  `honorMakeupWorkdays` 声明，默认**严格按官网字面**（周末一律空闲）。
- **计价快照落库**：`llm_token_usage` 新增 `pricing_period`（peak / off-peak）、
  `pricing_version`（口径版本）、`unit_price_snapshot`（当时生效单价，审计用）；
  **历史数据一律不回算**（改历史等于篡改当时的账），靠 `pricing_version` 区分两批记录。
- **费用结构按 (模型, 时段) 分组拆分**：`TokenUsageService.enrichSummary` 改为按
  `(model, pricing_period)` 取真实 token 量、各用该时段单价算三段后累加，
  避免「单一参照价」把高峰与空闲混算导致结构失真。
- **平台档案化（可扩展，不散落）**：峰谷规则挂在 `ProviderProfile.PeakPricingSpec`，
  与 `pricingMode` / `usageProtocol` 同源注册；计价链路统一入口
  `TokenUsageParser.resolveProviderContext(provider)` → `PeakPeriodPolicy.isPeak()` →
  `TokenPricingConfig.resolveFor(model, isPeak)`。
  **其他 Provider 将来要支持峰谷，只需在 `ProviderRegistry` 补几行档案 + 配置 `peak-*` 单价，
  计价代码无需改动。**
- **新接口** `GET /api/token-usage/pricing-context`：返回当前时段、下次切换时刻、
  高峰窗口与各模型两档单价（只读内存，不查库不联网）。
- **前端（经典版 + v3 双端）**：成本看板「估算费用」卡片新增
  「当前：高峰时段 · 18:00 后转空闲」提示；时间按平台时区展示
  （不做本地时区换算，避免海外用户看到与规则不符的时间）。

### 🛡️ 兼容与回滚

- **不影响其他 Provider**：档案未声明峰谷的平台 `enabled=false`；模型未开 `peak-pricing` 时
  `PriceItem.effective()` 直接返回原对象 → 金额**逐位不变**（火山方舟 QUOTA 套餐制仍不估算金额）。
- **既有测试零改动**：`TokenUsageParser` 保留 3 参兼容构造器（内部使用「总开关关闭」策略）。
- **两级回滚开关**（均无需改代码）：
  `llm.pricing.peak-period.enabled: false`（全局按空闲价）/ 模型级 `peak-pricing: false`。
- **老库迁移双保险**：`schema.sql` 与启动期 `DeepSeekServiceImpl` 都会尝试
  `ADD COLUMN IF NOT EXISTS`；即使迁移失败也不影响对话主流程。

### 🧪 验证

- `PeakPricingTest`：**37 通过 / 0 失败**（时段 7 个边界、周末、国庆/春节/清明、调休两种口径、
  UTC 时区换算、总开关、双价与倍率、`cacheWrite` 不双重放大、下次切换、全局配置继承）。
- `mvn -DskipTests compile`：Java 378 文件 + 经典版 + v3 双前端 **BUILD SUCCESS**。

### ⚠️ 已知限制

- 历史记录不回算（设计选择：不篡改当时的账）。
- 聊天页（`ChatComposer` / `CodeAssistantView`）暂未加时段标签，仅成本看板展示。
- 工具调用轮的 `usage` 帧漏记（`takeWhile` 提前取消订阅导致）为**独立问题**，本版未修改。
- 内置节假日表仅含 2026 年；2027 年依赖远端或 `extra-holidays` 手工补充。

### 🔁 版本号同步

- `pom.xml` 项目版本 → 3.3.5
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.5.jar`）+ `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- `README.md` 版本徽章

## [3.3.3] - 2026-11-17

> **性能回归修复版本**：修掉长上下文会话「首 token 从 10 秒退化到 30~60 秒」的 P0 回归，
> 并修复「编辑文件工具偶发卡死」「内容输出完会话不结束」「多 Provider 扣错账户」三个高频故障。
> 核心是一条**前缀缓存全断**的连锁反应：token 估算虚高 3.4 倍 → 每轮误判超限 → 误压缩/裁剪
> → 请求前缀每轮重组 → DeepSeek 上下文缓存 100% miss。
> 本版**必须重启后端**（前端改动需重新加载页面）；未改数据库结构，
> 新增 1 个可自动创建的缓存文件，可覆盖安装。

### 🔥 修复：长上下文首 token 从 10 秒退化到 30~60 秒（用户报告，P0）

- **症状**：同一会话聊到 10 万 token 以上后，每轮第一条请求（`iteration=0`）首字节要 24~41 秒，
  而同轮内工具迭代（`iteration>=1`）只要 1~3 秒。数据库实测
  `llm_token_usage` 中 `iteration=0` 的 `cache_hit_tokens` 从 98.8% 直接掉到 **0**。
- **根因（四条链路叠加）**：
  1. **token 估算虚高 3.4 倍**：`TokenEstimator` 用固定字符系数估算中文 + 代码，
     实测估算 438,225 vs 真实 130,290（3.36 倍）；
  2. **估算虚高 → 每轮误判超限 → 误触发压缩/裁剪**：`ContextBuilder` 在 85% 阈值就压缩，
     且裁剪只改内存不回写 DB，下一轮重建出的前缀必然断裂；
  3. **弯路预警注入位置每轮漂移**：注入到「最后一条 user 消息」或新增 system 消息，
     导致插入点之后的历史全部不再是上次请求的真前缀；
  4. **SYSTEM 消息顺序错乱**：历史重建时 system 散布在中间，与上次请求的排列不同。
- **修复（四层）**：
  1. `TokenEstimator` 新增**按 Provider 在线校准**：用真实 `usage.prompt_tokens` 反推比率
     （滑动平均 α=0.3，观测区间 [0.10, 2.00]），挂载在唯一能拿到真值的
     `persistTokenUsageSafely`；估算口径统一为「messages + tools」
     （工具 schema 约 6 万 token 的固定地板必须计入）；`usage` 帧丢失时用
     「请求体字符数 × 0.425」兜底校准；
  2. **废除裁剪、改为纯压缩落库**：超 85% 触发压缩、超 95% 强制压缩，
     压缩写入 `conversation_compaction` 后统一由 DB 重建前缀，保证跨轮一致；
     压缩范围跳过开头连续 system，并保留区间内真实 system 消息；
  3. 弯路预警改为**注入第一条 system 消息**（文本按会话缓存一字不差 + 位置固定），
     并把这份文本**跨进程持久化**到 `<userData>/runtime/detour-hint-cache.json`（24h TTL），
     消除「重启后重新检索 → 文本不同 → 全量 miss」；
  4. `ContextBuilder` 新增 `hoistSystemMessages()`，把全部 system 提到最前（保持相对顺序）。
- **验证（同一会话实测对比）**：
  - 修复前：`iteration=0` 全量 miss（`输入=154490(命中0/未命中154490)`、费用 ¥0.155），
    同轮 `iteration>=1` 命中 99.7%（费用 ¥0.007/次），相差 **21 倍**；
  - 修复后：`ContextFingerprint` 零告警（system/tools 指纹全程稳定），
    `iteration=0` 的 TTFB 回落至 **357~443ms**，上下文规模单调增长无跳变；
  - 自检用例 `TokenEstimatorTest` **25 通过 / 0 失败**。

### 🔥 修复：编辑文件工具偶发卡死（用户报告）

- **症状**：`file_writer` 调用后长时间无响应（数十秒到数分钟）；命中缓存时 222ms 完成。
- **根因**：编辑后处理无条件执行 `mvn spotless:apply` 与 `mvn javaformat:format`，
  但本项目 `pom.xml` 从未声明这两个插件 → 命令必然失败，而 Maven 启动 + 解析 pom +
  尝试解析插件坐标（本地无缓存 / 网络抖动时）可耗十几秒到数分钟，两次叠加 → 卡死。
  同类风险：`npx --yes prettier` 在本地无 prettier 时会自动联网下载。
- **修复**：
  - `Formatter.formatJavaFile` 先读 `pom.xml` 文本，未声明插件则完全跳过 Maven；
  - `Formatter.formatWithPrettier` 的 `npx --yes` → `npx --no-install`（禁止联网下载）；
  - `Diagnostic.execCommandWithOutput` 输出改由独立守护线程读取，主线程只
    `waitFor(timeoutMs)`，让超时机制真正生效（原先输出读取阻塞导致超时形同虚设）。
- **验证**：替换 jar 后连续两次 `file_writer` 调用均秒回成功。

### 🔥 修复：内容输出完但会话不结束（用户报告）

- **症状**：模型内容已完整输出，前端仍显示「生成中」，需手动点停止。
- **定位**：后端日志 `后台任务完成` 与 `流式响应完成` 均正常触发（比用户手动结束早 35 秒）
  → **后端无 bug，问题在前端读取层**。
- **根因**：前端 `await reader.read()` 无超时保护，HTTP/2 / Electron 下服务端已关闭连接
  但 `read()` 长期 pending → 生成器挂住 → `finally` 收尾不执行。
- **修复**：两套前端（`frontend-v3` 与 `frontend`）的 `sse-client.ts` 各加 **90 秒空闲超时兜底**
  （`Promise.race` + `reader.cancel()` + 正常 `yield complete`）；
  用户主动停止走 `signal.aborted` 分支，不受影响。

### 🔥 修复：多 Provider 场景辅助调用扣错账户（用户报告）

- **症状**：Agent 绑定火山方舟（`huoshan`）时，压缩 / 评审 / 子 Agent / 复盘等**辅助调用**
  却打到 DeepSeek 官方账户 → 扣错账户、模型行为不一致。
- **根因**：默认 Provider 选择依赖 `sort_order`，而 `deepseek` 与 `huoshan` 的 `sort_order` 相同；
  辅助调用链路未强制透传当前会话的 `providerCode`，为空时静默回退到默认 Provider。
- **修复**：7 处辅助调用链路（压缩 / 评审 / 子 Agent / 复盘 / 弯路提炼 / 归一化 / 提示词优化）
  在 `providerCode` 为空时**拒绝回退默认 Provider**并抛出明确异常，强制上游透传真实 provider。

### ⚙️ 变更：上下文上限提升至 1M（按用户偏好）

- `application.yml` 的 `provider-max-context-tokens.huoshan`：`400000` → **`1000000`**，
  压缩触发水位因此变为 **850K**（`compact-threshold=0.85`），目标是「尽量少压缩、保住前缀缓存」。
  > 权衡提示：85 万 token 一次全量 prefill 约 105 秒，34 万约 15 秒。
  > 若希望更快的恢复速度，可把该值调回 `400000`。

### 🔧 其它修复

- **会话消息分页接口**新增 `compactedUpToMessageId` / `compactedSummaryTokens` 两个字段，
  两套前端据此**排除已压缩消息**并叠加摘要 token，前后端上下文用量口径统一
  （此前前端显示 171K 而后端真实约 5 万，偏高约 3.4 倍）。
- **空回合重试上限从 3 降到 1**：空回复成因是模型在超长上下文下「思考完直接 stop」
  （`finish_reason=stop`，`completion_tokens=1850` / `reasoning_tokens=1817`，content 全空），
  非 `max_tokens` 截断，重试不保证成功；而每次重试都改动前缀 → 必然 miss → 每轮白等 41 秒。
- **压缩服务 LLM 调用超时**从 60 秒收紧到 20 秒，避免压缩本身成为新的卡顿源。
- **压缩间隔防抖**（`MIN_COMPACT_INTERVAL_MS=120s`）修复重复压缩。
- **子 Agent 面板**只显示 `running` 状态的条目，不再堆叠已完成记录。

### ⚠️ 升级提示

- **必须重启后端**（token 校准、压缩策略、弯路预警持久化缓存均在启动时初始化）。
- **前后端需一起更新**（SSE 空闲超时与压缩边界字段在前端侧）。
- 未改数据库结构；首次启动会按需自动创建
  `<userData>/runtime/detour-hint-cache.json`（可安全删除，删除后下一次请求自动重建）。
- **本版会经历一次「重启后首次 miss」**：升级后的第一次请求需要重新建立缓存基线，
  之后的重启不再产生 miss（文本已落盘；仅 24h TTL 到期时会再产生一次）。

---

## [3.3.2] - 2026-11-16

> **单点修复版本**：修掉「设备互联 → Agent 授权」接口必现的 HTTP 500。
> 根因是一列**历史遗留的窄列定义**：`agent_avatar VARCHAR(20)` 装不下图片头像的 URL。
> 本版**需要重启后端**；含老库自动扩容迁移，无需手工执行 SQL，可覆盖安装。

### 🔥 修复：设备互联「Agent 授权」必现 HTTP 500（用户报告，P0）

- **症状**：v3 前端「设备互联」页面勾选 Agent 点授权，弹出
  「服务异常 HTTP 500 Internal Server Error」，接口为
  `POST /api/p2p/agent-auth/grant/{peerId}`。取消授权、查询授权列表都正常，
  **只有「授权」这一步失败**。
- **根因（一列宽度不够，全链路雪崩）**：
  - `p2p_agent_authorization.agent_avatar` 定义为 **`VARCHAR(20)`**，
    而 `agent_config.avatar` 与 `sys_user.avatar` 都是 **`VARCHAR(255)`**——
    这张表是当初只按「emoji 头像」设计时留下的，后来没人同步放宽。
  - 用户把 Agent 头像换成了**图片**，存的是 URL：
    `/api/avatar/file/f4fe889fb991454496e272fbc6ede39b.jpg`，长 **53 字符**。
  - 授权时 `grantAuthorization` 把该头像 URL 作为冗余字段写进 `agent_avatar`，
    数据库直接抛 `Value too long for column "agent_avatar CHARACTER VARYING(20)"`
    （H2 错误码 `22001-232`），未被捕获 → 冒泡成 HTTP 500。
  - **为什么其它接口没事**：`getMyAuthToPeer` / `getPeerAuthToMe` 只**读**不写，
    `cancelAgentAuth` 只做 `UPDATE status='cancelled'`（不碰头像列），
    所以只有「授权」这条写入路径会踩到列宽。
  - **为什么日志里查不到线索**：`app.log` 只有启动记录、`trace.db` 中
    `MERGE INTO p2p_agent` 一条都没有——说明异常发生在应用层之前就被截断，
    实际证据需要直接对数据库复现才能拿到。
- **修复（三处 + 一处兜底）**：
  1. `P2pAgentAuthorizationMapper.createTableIfNotExists` —
     建表时 `agent_avatar` 改为 `VARCHAR(255)`，与 `agent_config.avatar` / `sys_user.avatar` 对齐；
  2. 新增 `widenAgentAvatar()` — 幂等 ALTER：
     `ALTER TABLE p2p_agent_authorization ALTER COLUMN agent_avatar VARCHAR(255)`；
  3. `P2pAgentService.init()` 中调用该迁移（包 try-catch，失败仅 warn 不阻断启动）。
     **这一步是老用户能修好的关键**——`CREATE TABLE IF NOT EXISTS` 对已存在的表不生效，
     没有这段显式扩容，老库升级后仍是 `VARCHAR(20)`，500 会继续发生；
  4. 同步修正两处同源的错误定义，避免「新建库又被写成窄列」：
     - `P2pAgentService.migrateAuthTable()` 中的 `agent_avatar VARCHAR(20)` → `VARCHAR(255)`；
     - `DeepSeekServiceImpl` 建 `agent_config` 时的 `avatar VARCHAR(20)` → `VARCHAR(255)`。
- **验证（修复前后对比，均在同一数据库实测）**：
  - 修复前，用真实的 53 字符头像 URL 执行同一条 MERGE：
    `Value too long for column "agent_avatar CHARACTER VARYING(20)": "...jpg" (53)` ❌
  - 扩容后同一条 SQL：**执行成功，影响 1 行** ✅
  - 幂等性：重复执行 `ALTER COLUMN ... VARCHAR(255)` 不报错 ✅
  - 列宽复查：`INFORMATION_SCHEMA` 中 `agent_avatar` = **255** ✅
  - `mvn -DskipTests compile` → `BUILD SUCCESS` ✅
- **影响面确认**：全库扫描 `avatar` 列，仅此一处为 20，
  `agent_config.avatar`(255)、`sys_user.avatar`(255) 均正常。
  同表其它列 `agent_name VARCHAR(100)`、`agent_description VARCHAR(500)`
  与源表 `agent_config` 的上限一致，无溢出风险。

### ⚠️ 升级提示

- **必须重启后端**才生效（迁移在 `@PostConstruct init()` 中执行）。
- 老库会自动扩容，**无需手工执行 SQL**；若部署环境限制 DDL，
  可手工执行一次：
  `ALTER TABLE p2p_agent_authorization ALTER COLUMN agent_avatar VARCHAR(255)`
- 未改其它表结构，无数据迁移，可覆盖安装。

---

## [3.3.1] - 2026-11-16

> **稳定性修复版本**：集中修复前两轮代码审查发现的 20 处功能性缺陷，其中 2 处是
> **用户可见的直接故障**（聊天输入框异常变高、删除会话后侧栏不刷新），
> 4 处是静默的**状态泄漏 / 数据错位**，3 处是**参数未钳制**导致的溢出与 DoS 面。
> 本版**需要重启后端 + 重新加载前端**；未改数据库结构，无数据迁移，可覆盖安装。

### 🔥 修复：聊天输入框发送后异常变高，要再敲字才恢复（用户报告，P0）

- **症状**：在 v3 聊天页输入较长内容（超过 200px 高度）并发送后，输入框**一直停在最高**，
  须再输入任意字符才恢复正常高度。
- **根因（Vue 响应式时序）**：`ChatComposer.vue` 里 `watch(() => props.modelValue, () => autoResize())`
  使用默认的 `flush: 'pre'`，回调在 **DOM 更新之前**执行。发送时 `ChatView` 先
  `emit('send')` 再 `draft.value = ''`，watch 立刻执行 `autoResize()`，此时 textarea 的
  **DOM value 仍是刚才那段长文本**，于是 `el.style.height = min(scrollHeight, 200) = 200px` 被写死；
  紧接着 DOM 被清空，但 `autoResize` 已经跑完，**没人再纠正** → 输入框保持 200px。
  短文本时算出来是 54px，所以表现为「有时」才出现。
- **修复**：
  - `watch` 改为 `{ flush: 'post' }`，确保在 DOM 更新后读取真实 `scrollHeight`；
  - 回调内再套 `nextTick(autoResize)`，兜住「同一 tick 内多次改值」的极端情况；
  - 新增 `onMounted(() => autoResize())`：组件在带初始草稿的情况下被创建时也算一次；
  - 新增 `watch(() => props.rows, ...)`：空态（rows=3）与会话中（rows=2）切换时重算高度。

### 🔥 修复：删除会话后侧栏列表不刷新，要刷新浏览器才消失（用户报告，P0）

- **症状**：删除某个会话后，被删的会话**仍留在侧栏**，点进去才发现已 404；
  刷新一次浏览器后才消失。
- **根因（并发去重把「旧结果」当成「新结果」）**：`App.vue` 的 `loadConversations()`
  只要 `conversationsInFlight` 非空就**无条件返回那笔旧请求的 Promise**。
  删除会话时这个时序很容易踩中——流式收尾、后台轮询、切会话都可能正在飞一次
  `loadConversations`，于是删除后调用的 `await loadConversations()` 拿到的是
  **删除之前**那笔请求的结果，被删的会话原样写回列表。
- **修复**：新增 `force` 参数，写操作后的刷新可**穿透去重**：
  - `force=true` 时先 `await` 旧请求落地（吞掉其错误），再发起一笔新请求；
  - 等待期间若已有更新的请求在飞，直接复用它（它必然比旧的更新）；
  - 已为 7 处写路径传 `force=true`：删除会话、一轮对话结束（影响排序）、
    新会话拿到真实 id、切 Agent（3 处）、委托跳转需确认会话存在；
  - 3 处**首屏加载**保持不带 `force`（此时列表为空，保留「并发只发一次请求」的收益）。

### 🔥 修复：`file_writer` 必填校验字段名错位，按 schema 调用必被拦截（P0）

- **症状**：模型按工具 schema 规范传 `{"action":"write","file_path":"...","content":"..."}`
  时，必然收到「缺少必填参数：path」，工具根本没被执行。
- **根因**：`ToolExecutor.REQUIRED_PARAMS` 里 `write`/`edit` 登记为 `path`，
  而 `FileWriterTool` 实际读的是 `args.path("file_path")`（schema 里也是 `file_path`）；
  `isNonEmpty` 无别名处理，两边不一致就直接拦截。只有 `delete` 真的读 `path`。
- **修复**：校验表 `write` → `["file_path","content"]`、`edit` → `["file_path","old_text","new_text"]`，
  `delete` 保持 `["path"]`。已当场实证：修复前自身调用被拦截，修复后正常执行。

### 🔥 修复：`iteration` 未递增，`maxIterations` 守卫失效可无限递归（P0）

- **症状**：截断续写 / 补充需求注入 / `concatWith` 兜底补充三条路径重新进入工具循环时，
  迭代计数不增加，长任务可能无限递归下去。
- **根因**：`DeepSeekServiceImpl` 这三处递归调用传的是 `iteration` 而非 `iteration + 1`
  （正常工具执行路径的 5 处都是 `+1`）。
- **修复**：三处（补充需求注入、`finish_reason=length` 截断续写、`concatWith` 兜底补充）
  统一改为 `iteration + 1`。评委扩容分支（传 `iteration` + 提高 `newMaxIterations`）属正确设计，未改。

### 🐛 修复：`AbortError` 被无差别当成「请求超时」，误导用户排查后端

- **症状**：用户主动取消请求（或组件卸载、请求被抢占）时，界面提示
  「请求超时，请检查后端服务是否正常」，把排查方向完全指错。
- **根因**：两套前端的 `http-client` 都把**任何** `AbortError` 映射成「超时」。
  实际上 `AbortError` 有两种来源：①本模块的超时定时器触发；②调用方自己的
  `AbortController`（取消 / 卸载 / 抢占）——后者与后端毫无关系。
- **修复**：
  - `frontend-v3`：`rawFetch` 在 catch 中用「外部 signal 是否已 aborted」判定来源，
    标记到 `WeakSet`；`normalizeError` 据此返回「请求已取消」而非「请求超时」。
    用 signal 状态而非给 error 打属性，是因为 fetch 抛出的 `DOMException`
    在不同宿主下不保证同一对象引用。
  - `frontend`（经典版）：catch 中判断 `options.signal?.aborted`，区分两种取消语义。

### 🐛 修复：会话分片状态漏清 / 漏迁移，导致徽章残留与分页错乱

- **症状**：删除会话后状态栏仍显示「N 轮可回滚」徽章；草稿会话转正后
  「AI 浏览器」入口消失、首次上滑可能加载出重复/空的更早历史。
- **根因**：`App.vue` 的 `dropConversationState` 漏清 7 个按会话分片的状态，
  `migrateConversationKey` 漏迁 5 个。两者是同一病根——
  **「集合类状态只有 add/set，没有 delete/migrate」**。
- **修复**：
  - `dropConversationState` 补清 `snapshotCountMap`、`snapshotHintMap`、`cursorMap`、
    `hasMoreMap`、`browserTabsMap`、`conversationAgentMap`、`conversationTitleMap`；
  - `migrateConversationKey` 补迁前 5 个（后两个由 `loadConversations` 按真实 id 直接写入，
    草稿 key 上本无有效值，刻意不迁）；
  - 在两处函数的注释里写明「新增任何按会话 key 分片的 ref 必须同步加进这两个函数」，
    避免同类遗漏再次发生。

### 🐛 修复：AI 浏览器标签轮询定时器卸载时未清理

- **症状**：热更新（HMR）反复重建组件时，每轮残留一个 4 秒轮询，累积后持续空转打后端。
- **根因**：`App.vue` 的 `onBeforeUnmount` 只清了 `delegateClock` 与 `subAgentTimers`，
  漏了 `browserPollTimer`（上一轮修复「子Agent浮层不消失」时的同类遗漏）。
- **修复**：`onBeforeUnmount` 补 `stopBrowserPoll()`，并在注释中列出三类定时器清单。

### 🐛 修复：用户列表分页 `offset` 整数溢出

- **症状**：`page` 传大值时列表返回异常结果或数据库报错。
- **根因**：`UserServiceImpl.listUsers` 用 `int offset = (page - 1) * pageSize`，
  而 `UserController` 的 `page`/`pageSize` 都直接取自 `@RequestParam`、**无任何上限校验**。
  `page=2147483647, pageSize=100` 时乘积溢出为负数 → `LIMIT -214748..., 100`。
- **修复**：`pageSize` 夹到 `[1, 200]`、`page` 至少 1，`offset` 用 `long` 计算后
  收敛到 `Integer.MAX_VALUE`（越界页返回空页 + 正确 total，不抛异常以保持分页契约稳定）。
- **备注**：同项目的 `FileAssetService`（上限 200）与 `LessonService`（上限 100）
  本就有钳制，本次是补齐唯一遗漏的入口。

### 🐛 修复：P2P 历史消息分页无上限

- **症状**：`limit` 传极大值可一次拉空整张聊天记录表。
- **根因**：`P2pController.getHistory` 的 `offset`/`limit` 直接透传，
  经 `P2pChatService` 原样进 SQL，无任何钳制。Peer 通道是可连入的入口，构成内存/带宽放大面。
- **修复**：在 Service 层统一收敛——`offset` 至少 0，`limit` 夹到 `[1, 200]`
  （放在 Service 而非 Controller，使未来的其他调用方同样受保护）。

### 🐛 修复：7 个线程池缺少 `@PreDestroy`，上下文重建时累积泄漏

- **症状**：热部署 / 多次 `@SpringBootTest` 刷新后，空闲线程与排队任务持续累积。
- **根因**：线程虽为 daemon（JVM 退出不阻塞），但 Spring 上下文重建时旧池无人关闭。
  上一轮只为 `CompactionService` 补了关闭，其余遗漏。
- **修复**：补齐 6 处 `@PreDestroy`：
  - `DeepSeekServiceImpl` — `bg-task-` 池；先 `dispose` 在途任务订阅再关池，
    并清空 `taskSubscriptions` / `judgeGrantedIterations`；
  - `AgentForkManager` — `sub-agent-` 池（`corePoolSize=20` 常驻不回收，累积最明显）；
    并清空 4 个跟踪表；
  - `LessonRecorder` / `LessonReviewService` / `LessonDetourService` / `LessonNormalizerService` — 4 个单线程池。
  统一模式：`shutdownNow()` + `awaitTermination`（3~5 秒）+ 中断标志恢复。

### 🐛 修复：更新包选择忽略 Windows 架构

- **症状**：若发布同时含 x64 与 arm64 的 exe，ARM 设备会拿到 x64 安装包
  （能装上但性能异常或无法运行），且是静默选错、用户无从判断。
- **根因**：`electron/update-utils.js` 的 `pickAsset` 在 `win32` 分支**完全不看 arch**，
  只取「第一个名字像 setup 的 exe」。且 `update-manager` 调用时未传 `platform`/`arch`（靠默认值）。
- **修复**：
  - `platform`/`arch` 参数补默认值（`process.platform` / `process.arch`）；
  - Windows 分支新增三级匹配：架构后缀精确匹配 → 无架构后缀的通用包（兼容现有命名）→ 兜底第一个；
  - Linux 分支同步支持架构后缀匹配。
  - 已实测 7 种场景（含双架构 x64/arm64 设备、单通用包、mac、linux），全部选对。
- **备注**：当前发布仅单一架构（走「通用包」分支），本改动为将来多架构发布预先兜底。

### 🐛 修复：极小预算下工具结果仍会超预算

- **症状**：预算设为 300 时实际输出 304 字节，末尾兜底还会把结果顶超预算。
- **根因**：极小预算分支漏算两处 `SEP` 分隔符开销；末尾 `Math.max(MIN_HEAD, ...)`
  在极端情况下把已压缩的头部重新顶回最小值，导致总量超限。
- **修复**：改为精确 clamp，实测预算 300 → 实际输出 300。

### 🐛 修复：历史摘要标记与 compact 前缀撞车，精简过的消息被永久跳过

- **症状**：被 `compactHistoryMessages` 精简过的历史消息会被误判为「已摘要」而永久跳过，
  导致后续裁剪失效。
- **根因**：`ContextBuilder.TRIM_SUMMARY_MARK` 为 `"[工具 "`，而 `compactHistoryMessages`
  生成的摘要前缀同样是 `"[工具 ..."`，两者撞车。
- **修复**：标记改为 `"[CC-TRIM][工具 "`（带唯一前缀），并修正生成处重复拼接「工具」的瑕疵。

### 🐛 修复：`tool_calls` 固定按 15 token 估算，严重低估写大文件场景

- **症状**：写大文件的工具调用被低估约 1400 倍（实测 15 vs 21028），裁剪决策失效导致 API 400。
- **根因**：`TokenEstimator` 对 `tool_calls` 一律按固定 15 token 计，不看实际 arguments 大小。
- **修复**：新增 `estimateToolCalls()`，按实际 JSON 长度估算。已补 `TokenEstimatorTest`
  6 个用例，并做反向验证（临时回退到固定 15 → 3 条断言失败，证明测试有效）。

### 🐛 修复：日志搜索分页 `int` 溢出

- **症状**：大页码时静默返回空页（不报错，最难排查）。
- **根因**：`page * size` 与 `(page - 1) * size` 在 int 上溢出为负数，
  滑动窗口的「超限即丢弃」条件恒成立，窗口永远为空。
- **修复**：两处改用 `long` 计算并 clamp 到合理上限，不改变正常分页语义。

### 🐛 修复：`provider-max-context-tokens` 大小写不一致时静默回落

- **症状**：yml 里写 `huoshan: 400000` 但代码查 `huoshan` 小写键，
  若 yml 写成 `HuoShan` 则静默回落到全局 300000，无任何提示。
- **根因**：`DeepSeekConfig.resolveMaxContextTokens` 直接用
  `providerMaxContextTokens.get(providerCode.trim().toLowerCase())`，而 yml key 原样保留。
- **修复**：增加忽略大小写的兜底匹配 + `warn` 日志，配置不匹配时不再静默。

### 🐛 修复：`validateToken` 的 `Long.parseLong` 未捕获异常

- **症状**：非法 token 传入时抛 `NumberFormatException` 导致 500，而非按未登录处理。
- **修复**：加 `try-catch`，非法时返回 `null`。

### 🐛 修复：`msgTokenCache` 溢出时整表清空，造成周期性卡顿

- **症状**：长会话滚动到一定规模会出现一次明显卡顿，之后周期性复现。
- **根因**：`msgTokenCache` 超过 4000 条时 `clear()` 整表，瞬间所有消息估算失效，
  下一次刷新会把整个已加载列表全部重算。
- **修复**：改为**按插入序淘汰最旧的 1/4**（Map 保持插入序），容量上限不变但淘汰是渐进小批量，
  不再有整表重建的尖峰。

### 🐛 修复：登录随机码使用可预测的 `java.util.Random`

- **症状**：登录挑战码理论上可被反推。
- **根因**：`RandomCodeUtil` 用共享 `java.util.Random`——线性同余伪随机，
  连续少量输出即可反推内部状态；本类生成的是 `MD5(MD5(密码) + 随机码)` 的挑战码，
  可预测意味着摘要可被预先计算。另外多线程并发 `nextInt` 存在种子更新丢失。
- **修复**：改用 `SecureRandom`（线程安全 + 密码学安全），仍保持静态单例复用
  （避免每次初始化熵源的开销），并对 `length <= 0` 做防御。

### 🐛 修复：`WorkspacePane` 在 setup 顶层挂载 document 监听

- **症状**：现行功能正常，但属脆弱写法：SSR 环境直接抛错；若组件将来被 `<KeepAlive>`
  或 `v-if` 复用，`setup` 只执行一次而 `onBeforeUnmount` 每次都移除，监听会永久丢失。
- **修复**：移到 `onMounted`，与 `onBeforeUnmount` 的移除严格配对。

### ✅ 顺带确认无问题的部分

本轮同时交叉核对了以下模块，确认**实现正确**，未做改动：

- `ToolExecutor.REQUIRED_PARAMS` 全表（`file_explorer`/`file_writer`/`command`/`desktop`/`git`
  六类工具）逐一与实际读取字段名对照，`file_writer` 是唯一错位处；
- `ConversationController` 消息分页契约（`beforeId`/`rounds` 字段名一致，`rounds` 上限 50 有保护）；
- `getMessagesPage` 的轮次游标算法（`${offset}` 由 Service 限定 0~49，无注入风险）；
- `execute_sql` 的三重保护（单语句 + 类型白名单 + 长度限制）；
- 全部 `*Drawer.vue` 的 `watch` 回填与 `submit` 的 `finally` 复位；
- `P2pChatDrawer` 生命周期（keydown 监听与轮询均严格配对）；
- Electron `before-quit` 的三层清理链路（PTY 会话 / 浏览器桥 / 后端进程）；
- Electron 下载完整性校验与「已下载态」双重校验。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.1
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.1.jar`）+ `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- README 中英徽章、13 个 docs 文档头与打包命令示例

### 📋 验证记录

本次发布前已完成以下验证，全部通过：

- `mvn -DskipTests compile` → `BUILD SUCCESS`
- 5 个 `main` 方法自检程序全部通过，**共 57 项断言，0 失败**：
  `TokenEstimatorTest`（6）、`ToolResultBudgetTest`（34）、`LogServiceSearchTest`（6）、
  `ContextBuilderTrimTest`（5）、`SnapshotDirGuardTest`（6）
- `frontend-v3` typecheck + build：0 error
- `frontend`（经典版）typecheck + build：0 error
- `pickAsset` 7 种平台/架构组合实测，全部选对

### ⚠️ 升级提示

- **必须重启后端**，并重新加载前端（后端 embed 前端产物到 `static/`，需重新打包才生效）。
- 未改数据库结构，**无数据迁移**，可直接覆盖安装。
- 「输入框异常变高」与「删除会话后列表不刷新」两个用户可见故障，建议升级后实测确认：
  前者输入 10 行以上文字→发送→观察是否恢复默认高度；
  后者令某会话在后台流式生成时删除另一会话→观察侧栏是否立即移除。

---

## [3.3.0] - 2026-11-16

> **上下文与日志可见性版本**：修掉「工具循环裁剪把历史工具结果抹成空壳、并每轮重复改写」
> 导致的模型失忆现象，同时让被截断的输出不再被误判成「任务完成」（改为自动续写）；
> 另修掉「日志页永远看不到最新日志」与「快照把目录当文件读」两个长期缺陷。
> 本版**需要重启后端**；未改数据库结构，无数据迁移，可覆盖安装。

### 🔥 修复：工具循环裁剪把历史抹成空壳，导致模型反复失忆（P0）

- **症状**：长任务里模型「干到一半忘了自己在干什么」，反复输出同一句开场白
  （例如连续多轮都是「我不再验证了，直接动手修复」），然后重复执行已经做过的操作；
  同一任务在「精简 / 全量」上下文模式下正常，**只有「均衡」模式明显**。
- **根因（三处叠加）**：
  1. **信息归零**：成功工具结果被整体替换成
     `[工具 xxx 调用成功 - 上下文超限已裁剪，完整结果请用 query_tool_history 查询]`——
     这是一句不含任何内容的空壳。工具循环里模型靠「工具结果」判断进度，
     结果全被抹成同样的空串后，它不知道「读过哪个文件、发现了什么、改到第几步」。
  2. **覆盖不足 → 每轮重复改写**：旧实现只摘要化 `[0, summaryEnd)`（保留最近 2 轮），
     而 token 大头常压在尾部；一次摘要降不到上限，于是**每一轮**都判定「仍超限 → 再裁一次」。
     实测日志可见 `估算 438225 → 438096 tokens`（只降 **129**，几乎等于没裁），
     历史被反复改写导致前缀缓存持续失效（实测 TTFB 从 1.4s 退化到 20s）。
  3. **保护窗口过窄**：旧实现只保留最近 **2** 轮工具调用完整，工具结果是按轮次滑动的——
     第 N 轮时 t(N-1)/tN 完整，到第 N+1 轮 t(N-1) 就退化成「倒数第三条」被立刻摘要掉。
     于是每个工具结果只完整存活 2 轮，模型永远只看得到「刚刚这两步」。
- **修复**：
  - 摘要**保留结果首部**：成功保留 400 字符、失败保留 300 字符（失败信息对避免重复踩坑价值极高），
    模型据此能认出「这一步做过、结果大意是什么」；
  - 新增幂等标记 `[工具 `：已摘要的消息后续轮次**原样跳过**，
    保证「第一次裁完就稳定」，不再每轮改写历史；
  - 新增 `findNextSummaryCursor` 逐级扩展：摘要后重新估算，仍超限就把下一条
    `assistant(tool_calls)` 纳入可摘要区，直到降到上限或无处可扩；
  - 保护窗口由硬编码 2 轮提升为常量 `PROTECT_RECENT_TOOL_ROUNDS = 8`：
    8 轮 ≈ 2 万~2.4 万 tokens，仅占 30 万预算的 8%，换来 8 步连续视野；
  - **底线**：最后一条 `assistant(tool_calls)` 及其之后（当前正在进行的轮次）永不摘要，
    否则模型连「刚刚这一步的结果」都看不到，会立刻重复同一次工具调用。
- **三种模式为何只有均衡出问题**：全量模式回传真实 `reasoning_content`，靠思考链兜住连续性；
  精简模式在构建阶段就把工具结果确定性摘要化（短），token 降下来后**根本不会走到**
  这条兜底裁剪路径；只有均衡模式既丢了 reasoning、又保留原始长结果，必然触发裁剪。

### 🔥 修复：`finish_reason=length` 被误判为「任务完成」，长任务十几轮就收工（P0）

- **症状**：模型输出一句「开始。」后就没有下文，任务被标记完成；日志里每一轮都以
  `[DONE]` 漂亮收尾，没有任何 `IOException` / `timeout` / `connection reset`，
  用常规「网络断连」思路完全查不出问题。同一任务在 DeepSeek 官方能跑到
  `iteration=125`，在火山方舟只到 `iteration≈18~19`。
- **根因**：判断「任务是否结束」的依据是**这一轮有没有 `tool_calls`**，
  而全库**从不解析 `finish_reason`**。OpenAI 协议里 `length` 表示**输出被 max_tokens 截断**——
  此时模型话没说完、`tool_calls` 也没来得及吐出来，代码却当成「无工具调用 → 自然结束」，
  保存半截回复并收尾任务。火山更易触发，是因为 `deepseek-v4.1-flash` 走思考模式，
  `reasoning_content` 同样消耗输出额度，思考链一长就把额度吃光。
- **修复**：
  - 流式解析中捕获 `choices[0].finish_reason`（`AtomicReference`，仅非空时覆盖，
    避免中间帧把已拿到的值冲成空）；
  - `length` 时**不**判定任务完成：不结算成长体系追踪、不触发对话复盘
    （内容不完整，复盘结论会失真），并标记 `_finishReason=length`；
  - 已输出的半截内容作为**中间 assistant 消息**入上下文（模型下轮才能接着写），
    而不是当成任务结果落库；
  - 外层 `concatWith` 检测到截断标记后注入
    `【系统自动续写】上次输出因长度上限被截断，请从中断处继续…` 并**重新进入工具循环**，
    前端可见 `✂️ 输出达到长度上限，正在自动续写...`；续写仍受 `maxIterations` 与既有守卫约束，不会死循环。

### 🐛 修复：日志页永远看不到最新日志（分页方向反了）

- **症状**：日志页面查不到近期日志（例如 09:55 之后的记录全部看不到）。
- **根因**：`LogService.search()` 用 `maxCollect = page * size` 从**文件头**开始收集，
  `page=1` 只返回**最旧**的 500 行。实测 `app.log` 13018 行，09:55 在第 383 行，
  之后 12564 行全部落在窗口之外——越新的日志越看不到。
- **修复**：
  - 后端改为**滑动窗口**收集（`ArrayDeque` + `addLast` / `removeFirst`），
    只保留最新 `maxCollect` 条，`page=1` 返回**最新一页**，与 tail 模式语义对齐；
  - 前端 `App.vue` 新增 `LOG_SEARCH_PAGE_SIZE=200`、`logSearchPage`、`logLastQuery`，
    搜索模式支持 `page+1` 翻更早的一页；
  - `LogListView.vue` 解除「只有 tail 模式才显示加载更早按钮」的 UI 限制，
    并在 `panelMeta` / `statusText` 中补上搜索模式的已加载量与翻页提示。

### 🐛 修复：快照把目录当文件读，抛 `AccessDeniedException`

- **症状**：`computeDiffStats` 抛出 `java.nio.file.AccessDeniedException`，
  报错路径以包名 `sso` 结尾——那是**目录**，不是 `.java` 文件。
  Windows 上对目录调 `Files.readAllBytes` 必然抛该异常（目录不是可读流）。
- **根因**：`file_writer` 执行 `action=delete` 且 `path` 指向目录时，
  `ToolExecutor.resolveFilePath` 把目录当成「待修改文件」传进快照链；
  备份阶段 `Files.copy(目录)` 只建出空目录，后续 diff 统计或回滚读它就会炸。
  由于 `SnapshotService` 相关方法是 `synchronized`，反复抛异常还会拖慢整条快照链。
- **修复（三处防线）**：
  - `SnapshotService.createSnapshot` 入口拦截：存在且非普通文件直接返回 `null`，
    不建快照目录、不写 metadata 与索引；
  - `SnapshotService.computeDiffStats` 全部改用 `Files.isRegularFile`，
    并为历史脏数据（旧版本已落盘的目录条目）加 warn 跳过分支；
  - `ToolExecutor.resolveFilePath` 对「存在且非普通文件」返回 `null`，从源头拦住。

### ✅ 自检

- 新增 `LogServiceSearchTest`（6 用例）：page=1 返回最新一页、total 为真实命中数、
  page=2 比 page=1 更旧、相邻页首尾衔接无重叠无缺口、大页尺寸窗口完整、小窗口仍取最新。
- 新增 `SnapshotDirGuardTest`（6 用例）：目录不建快照、不留快照子目录、不写索引、
  普通文件正常建快照（防误伤）、`computeDiffStats` 传目录不抛异常、
  目录内普通文件仍可正常建快照。
- `ContextBuilderTrimTest`（5 用例）全绿，工具循环裁剪 396191 → 114601 tokens（降 71%，一次到位）。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.3.0
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json`（`version` + `code-craft-3.3.0.jar`）+ `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- README 中英徽章、8 个文档头、4 个打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **需要重启后端**（Java 侧改动涉及流式解析、上下文裁剪、日志搜索、快照服务）。
- **未改数据库结构**，无数据迁移，可直接覆盖安装。
- 前端有改动，建议强刷（`Ctrl+F5`）避免旧资源缓存。

---

## [3.2.0] - 2026-11-16

> **长任务稳定性版本**：修复「长任务跑到中途莫名其妙断连」的根因（SSE 静默期没有心跳，
> 被链路中间层按空闲连接回收），并修掉上下文裁剪的两处静默失效——线上曾出现
> 「估算 429388 tokens 超限、执行裁剪、结果移除了 0 条消息」的死循环形态。
> 同时引入 **Provider 级上下文上限**，火山方舟这类「窗口远大于全局配置」的平台不再被
> 全局 30 万阈值误裁。
> 本版**需要重启后端 + 强刷前端**；未改数据库结构，无数据迁移，可覆盖安装。

### 🔥 修复：SSE 全链路无心跳，长任务静默期被中间层掐断（P0，断连根因）

- **症状**：长任务跑到一半突然「断连」，前端不报任何错误、后端 `agent_task`
  全部 `status=completed`、`error_message` 全为 `null`；同一会话在 DeepSeek 官方偶尔出现，
  在火山方舟上明显更频繁。
- **根因链**：
  1. SSE 是「上游有事件才有字节流动」的推模型。工具执行期间（跑构建、读大文件、
     等子 Agent）上游可能长时间无事件，`SseBatchUtil.batch()` 下游**一个字节都不发**；
  2. 实测轮内静默间隔可达 **125.8 / 96.1 / 90.4 秒**，静默 ≥30 秒的占比 **59 / 525**；
  3. 链路中间层（代理 / 防火墙 / 反代 / 系统连接跟踪表）普遍有 **30~60 秒**的空闲连接
     判定，越过即把连接当死连接回收；
  4. 前端 `reader.read()` 直接拿到 `done`，`readSseStream` 按正常收尾 `yield complete`。
     于是表现为「流悄悄结束了」，既不报错也无提示；
  5. 火山更频繁，是因为其首字节延迟更长（实测 TTFB 最大 23.5s、均 1146ms），
     静默窗口更容易触顶。
- **修复**：`SseBatchUtil` 增加静默期心跳保活：
  - 独立 `Flux.interval` 分支与事件流 **merge**，不并入 50ms 批窗口——
    并入会在静默期被攒住（`bufferTimeout` 靠「首元素到达」启动计时，
    静默期没有事件唤醒它，心跳反而发不出去）；
  - 静默超过 **15 秒**才补发一次心跳，密集输出期不产生多余帧；
  - 用「1 秒轻量 tick + 静默判定」而非直接 `interval(15s)`：
    后者会让上游正常结束后的收尾最长拖满一个 15 秒周期、连接悬挂不关；
  - 心跳载荷取单键 JSON `{"event":"heartbeat"}` 而**非 SSE 注释行**：
    输出会经 `ServerSentEvent.builder` 编码，Spring 给 payload 每个换行补 `data: ` 前缀，
    注释行会被编码成 `data: : keepalive`——非合法 JSON，前端会走「非 JSON 当正文」
    分支把文字渲染进界面。
- **前端配套**：`sse-client.ts` 显式丢弃心跳帧。虽然后端载荷已能自然落到
  `return null`，但那是「单键 JSON 恰好无 sessionId」的**巧合**；
  将来若给心跳加 `ts` / `seq` 字段，巧合会破、心跳就可能被当正文渲染。
  显式判断把这件事变成契约。

### 🔥 修复：上下文裁剪删 0 条的死循环（P0，与断连叠加放大）

- **症状**：日志中连续出现
  `上下文滑动窗口丢弃：估算 429388 tokens (上限 300000)` →
  `上下文丢弃完成：移除了 0 条消息，剩余 273 条，估算 429388 tokens`，
  10:57 前后连续重复 10 次无进展；请求体一路涨到 **74 万字符**。
- **根因**：`findProtectStart` 在「user 轮次不足 `protectRounds`」时返回 `1`
  （工具循环里常见只有 1 条 user 消息）。而裁剪循环 `idx` 固定从 `1` 起跳、
  条件为 `idx < lastIdx`（`lastIdx = 1`）——**恒不成立，一条都删不掉**。
  这不是"裁了但没效果"，是裁剪压根没执行。
- **修复**：`trimToTokenBudget` 增加**降级链**——保护带裁完仍超限则逐级缩小
  （`protectRounds` → `1` → `0`），每级复用同一套裁剪循环并打印降级日志。
- **同时加固（重要）**：降级到 0 轮时**绝不能删掉最后一条 user 提问及其之后的当前轮次**。
  可裁区上界改为同时满足两个约束并取**较严**的那个：
  `min(保护带起点, 最后一条 user 的下标)`。
  初版实现取 `max`，自检实测出「62 条裁到 2 条且 user 提问消失」——模型会失去回答对象，
  比上下文超限严重得多。该约束已固化为自检用例。

### ✨ 新增：Provider 级上下文上限（避免「一刀切」误裁）

- **背景**：此前 `max-context-tokens` 是全局单值，所有 Provider 共用。
  但实际窗口差异很大：DeepSeek 官方 1M、火山方舟 Coding Plan **1049K**、
  部分中转站 / 小模型仅 128K~256K。用全局 30 万管火山会「提前误裁」——
  裁剪本身会改变消息前缀导致缓存失效（单价差约 50 倍），还让请求体反复变大、拉长 prefill。
- **实现**：`DeepSeekConfig` 新增 `providerMaxContextTokens` 覆盖表与
  `resolveMaxContextTokens(providerCode)`；未配置的 Provider 回落全局值（保持既有行为）。
  三处「按上限做压缩/裁剪决策」的位置全部改为走该方法：
  `ContextBuilder.trimToTokenBudget`、`CompactionService.decide / asyncPrecompress`、
  `DeepSeekServiceImpl` 工具循环守卫（`resolveProviderCode` 从请求体 `_llmClient` 取实际 Provider）。
- **配置**（`application.yml`）：

```yaml
deepseek:
  max-context-tokens: 300000
  provider-max-context-tokens:
    huoshan: 400000
```

- **取值原则（不要用满）**：请求体越大 → prefill 越久 → 首字节延迟越长 →
  长任务静默窗口越长 → 越容易被中间层掐断。火山只用到窗口的约 38%，属刻意保守。
  实测请求体撑到 74 万字符时首字节延迟已到 17~23 秒。

### 🔧 文档补充：火山费用中心 V4 签名两个易错点

- `docs/LLM_PROVIDER_SYSTEM.md` 新增 4.5.1 节：
  - **`content-type` 不参与签名**：官方 `@volcengine/openapi` 把它列入 `unsignableHeaders`
    （该头可能被 HTTP 客户端改写，参与签名会出现「本地算的签名 ≠ 实际发出的请求」）。
    本项目 `SignedHeaders` 为 `host;x-content-sha256;x-date`；
  - **凭证缺失与凭证错误必须分清**：附 `InvalidAccessKey` / `SignatureDoesNotMatch` /
    `InvalidSecretToken` / `InvalidCredential` 四个返回码的语义对照表。
    关键判据：`SignatureDoesNotMatch` 意味着 **AK 存在**、错在 SK 或签名头。

### 🧪 新增自检（防止这两类"静默失效"回归）

- `SseBatchUtilHeartbeatTest`（4 用例）：静默期必须发心跳 / 密集期不发心跳 /
  上游结束快速收敛（实测 108ms）/ 心跳载荷可被前端安全忽略；
- `ContextBuilderTrimTest`（5 用例）：多轮超限必须真正裁剪 / 2 轮边界降级裁剪 /
  单 user 工具循环**必须保留 user 提问** / 未超限不裁剪 /
  工具循环裁剪必须显著降 token（实测 `396191 → 108945`，从"截断 0 条"变为"摘要化 28 条、截断 2 条"）。
- 回归：`VolcengineAdapterTest` **46 passed, 0 failed**；`mvn compile` 通过；
  两套前端 `typecheck` 0 error。

### 🔢 版本号同步

- `pom.xml` 项目版本 → 3.2.0
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json`（版本 + `code-craft-3.2.0.jar` 引用）
- `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- 8 个技术文档头（版本 + 更新日期）、README 双徽章、4 处打包命令示例、FAQ 版本示例

### ⬆️ 升级说明

- **后端需重启**（`SseBatchUtil` / `ContextBuilder` / `DeepSeekConfig` / `CompactionService` /
  `DeepSeekServiceImpl` 均有改动）；
- **前端需强刷**（`sse-client.ts` 改动）；
- **无数据库结构变更**，无需数据迁移，可直接覆盖安装；
- 新增配置项 `deepseek.provider-max-context-tokens` **可选**：
  不配置则全部回落 `max-context-tokens`（与 3.1.7 行为一致）。

---

## [3.1.7] - 2026-11-15

> **TTFT 性能回归修复版**：修掉「开启均衡（balanced）上下文模式后，长会话首个 token
> 从 ≤10 秒退化到 20~30 秒」的根因。同时修复 v3 前端重新登录后部分页面仍显示「未登录」
> 的问题，以及若干裸 `fetch` 通道的 401 无出口问题。
> 本版**需要重启后端 + 强刷前端**；未改数据库结构，无数据迁移。
> ⚠️ **行为变更**：`balanced / compact` 下模型在本轮工具循环中不再看到自己的历史思考文字
> （`tool_calls` 与工具结果仍在上下文里）；若需要最强推理衔接，请把上下文模式切到 `full`。

### 🔥 修复：跨轮前缀缓存全量失效导致首 token 变慢（P0，TTFT 回归根因）

- **症状**：`context-mode` 切到 `balanced` 之后，长会话里首个 token 等待时间从 10 秒以内
  涨到 20~30 秒。`llm_token_usage` 中可见同一 `turn` 内相邻请求缓存命中 97%+，
  但**跨轮的第一条请求反复出现 `cache_hit_tokens = 0`**，未命中量约等于上一整轮工具循环
  产生的内容量。
- **根因**：DeepSeek 的上下文缓存按「请求前缀」命中 —— 本次 prompt 必须是某次已缓存请求
  prompt 的**真前缀**才能复用。而 assistant 消息的 `reasoning_content` 被两条路径给出了
  **不同取值**：
  - 生成它的那一轮 → `ReasoningPassback.putCurrentTurn()` **无条件真实思考链**；
  - 下一轮从 DB 重建 → `putHistory(balanced)` **空串占位**。

  同一条消息两种形态 → 下一次请求不再以上一次为前缀 → 从差异点起全部按「未命中输入」
  重新 prefill。历史越长、工具循环内容越多，重新 prefill 的量就越大。
  多个 `turn` 首条命中 96%~99% 而非 0%，是因为那些轮模型没返回思考内容（DB 中
  `reasoning` 为空），两条路径恰好都写空串。
- **修复**：确立唯一口径 —— **同一条消息在任何一次请求里必须得到相同的
  `reasoning_content` 值**：
  - `putCurrentTurn` 增加 `ContextMode` 参数，与 `putHistory` 共用同一套判定
    （`full` → 真实值；`balanced` / `compact` → 空串占位）；
  - 新增 `ReasoningPassback.modeOf(apiRequest)`，从请求内部字段 `_contextMode` 解析
    **本次请求实际生效**的模式（优先级：请求参数 > `sys_config` > 全局配置 > 默认）；
    旧实现有一处用全局配置默认值，与历史组装用的请求生效值不一致，会产出第三种形态；
  - `DeepSeekServiceImpl` 中 5 处 `putCurrentTurn` 与 1 处 `putHistory` 全部改为传入
    请求生效模式；原两参 `putCurrentTurn` 标记 `@Deprecated`（等价 `full`，仅供既有测试
    与显式 full 语义使用）。
- **验证方法**：按 `turn_id` 分组取 `MIN(id)` 作为该轮首条请求，
  修复前会出现 `cache_hit_tokens = 0`，修复后应稳定在 90%+。

### 🔥 修复：同步压缩阻塞在首 token 之前（P0，叠加放大器）

- **症状**：上下文长度刚好卡在压缩阈值附近时，每一条请求都先卡十几秒才发出。
- **根因**：`max-context-tokens` 从 100 万降到 30 万后，压缩阈值 0.85 对应 **25.5 万 token**；
  而 `ContextBuilder` 里的**同步**压缩路径没有任何防抖（`asyncPrecompress` 有 120 秒防抖，
  同步路径没有）。于是「每轮每条请求」都会先阻塞调一次 LLM（`blockingChat` 最长 60 秒）
  去做一次「压缩收益为负」的无用压缩。
- **修复**：`CompactionService.isRecentlyCompacted()` 改为 public，同步压缩前先过同一道防抖；
  刚压缩过就跳过，直接使用现有上下文。两条压缩路径共用同一个间隔常量，避免互相踩踏。

### 🐛 修复：v3 重新登录后部分页面仍显示「未登录」（P1）

- **症状**：后端重启导致 token 失效 → 跳登录页 → 重新登录成功后进入「模型配置」页，
  列表处一直写着「加载失败：未登录，请先登录」，必须手点页面「刷新」才恢复。
  技能 / MCP / 定时任务 / 文件 / 数据库 / P2P / 用户 / 菜单权限等页面同样会卡住。
- **根因**：各页数据加载闸门是「列表为空 **且没有 error** 才请求」，把 `error` 当成了
  「已加载」标记；而 `App.vue`（SPA 根组件）从不卸载，各页 `error` 是长生命周期 ref。
  一次 401 写入「未登录 / 登录已过期」后，**重新登录成功没有任何人清它**，
  闸门便永久跳过加载。
- **修复**：`http-client` 新增 `onLoginSuccess()` 事件（判定「拿到非空且与上次不同的新
  token」触发，重复写入同一 token 不触发），并在会话切换时重置 401 去重窗口；
  `App.vue` 订阅后统一清空 16 个页面残留的鉴权类错误（**保留列表数据**，避免闪空态），
  下次进入页面即自动重新拉取。

### 🐛 修复：裸 fetch 通道的 401 没有统一出口（P2）

- 上传附件（`/deepseek/upload`）、补充需求（`/deepseek/supplement`）、
  文件上传 / 云端列表 / 预览 / 下载（`/files*`）、项目原文件读取（`/project/raw`）
  使用原生 `fetch`（FormData 与二进制流必须如此），绕过了 `request` / `authFetch`
  的自动 401 处理。token 过期时只报「上传失败」/「文件加载失败（401）」，
  既不提示重新登录也不跳登录页。
- 新增 `reportUnauthorizedOn401(response)` 作为裸 fetch 通道的 401 统一出口
  （行为与 `request` 内部一致：清 token → 提示 → 跳登录页），6 处调用点全覆盖。

### ✅ 测试

- `ReasoningPassbackTest`：28 项 → **36 项**（新增 8 项），专门锁死
  「同一消息在当前轮与历史两条路径下的取值必须一致」这一缓存命中前提，
  以及 `modeOf` 的解析与缺省回落。
- `mvn compile` / `mvn test-compile` 通过，36 项断言全绿。

---

## [3.1.6] - 2026-11-15

> **重构复查版**：对 v3.1.5 的 Provider 能力档案统一重构做三轮系统复查，
> 修掉 **18 处**遗留缺陷 —— 共同特征是「**编译不报错、测试不失败、只在用户那儿暴露**」。
> 其中 6 处属于同一病根：**同一个判定被写了多份**。
> 本版**需要重启后端**；未改数据库结构，无数据迁移。

### 🔥 修复：解析入口系统性遗漏（P0，8 个消费方全中）

- **症状**：Provider 的 `code` 起成 `volcengine-custom` / `deepseek-official`
  这类「平台名在前缀」的名字后，出现一串连锁故障：
  适配器回退 `DeepSeekClient`（对话 400）、认证头退回 `Authorization+Bearer`
  （mimo / anthropic 必然 401）、计费判成 `TOKEN`（套餐制被估出虚假金额）、
  视觉拿不到模型级规则（纯文本模型发图被**静默丢弃**）。
- **根因**：8 个消费方各自照抄同一段逻辑
  `if (template == null) template = code;` + `findByTemplate(template)`，
  **全都只做精确匹配**。而后端创建 Provider 时会把 `requestTemplate` 自动填成 `code`，
  于是这类命名必然落空。
- **修复**：新增 `ProviderRegistry.resolveFor(template, code, baseUrl)` 作为**唯一解析入口**，
  优先级：① template 精确 → ② template 前缀 → ③ code 前缀 → ④ baseUrl 域名兜底。
  8 个消费方（`LLMClientManager` / `LLMWebClientManager` / `TokenUsageParser` /
  `ProviderCapabilityService` / `ProviderBalanceService` / 两个搜索客户端 /
  `DeepSeekServiceImpl`）全部改用。

### 🔥 修复：展示层与执行层「各算一遍」（P0，3 处）

界面上说「能查余额 / 能发图 / 上传云端」，点下去却是另一回事 ——
两边都"正常"，只是算的不是同一件事：

| 能力 | 展示层原用 | 执行层实际用 | 分歧后果 |
|---|---|---|---|
| 余额 | `profile.getBalance()`（名字优先） | `balanceCandidateFor`（平台顺序优先） | `template=deepseek` + 火山域名：界面说查 DeepSeek，实际查**火山账户** |
| 视觉 | `config.getRequestTemplate()` 原始串 | 档案主名 | `code=my-gateway` + 火山域名：界面说能发图，一发被**拦截** |
| Files API | `resolveFor`（带前缀兜底） | `findByTemplate`（严格） | `deepseek-custom`：界面说**上传云端**，实际只存本地 |

- **修复**：展示层不再自己算，直接调用执行层的函数。
  Files API 那处**刻意保持严格**——它决定「文件是否外发到第三方云端」，
  口径必须更严：宁可显示「仅本地」（保守但真实），
  也不显示一个不会发生的数据外发承诺。

### 🔥 修复：`default ->` 把「代码没写完」伪装成「正常结论」（2 处）

- **症状**：新增 `SearchProvider` / `BalanceProvider` 枚举值后，界面显示
  「平台官方接口暂未接入判断」—— 既不报错、也不像故障，没人会去查。
- **修复**：删掉 `default`、显式写 `case NONE`、末尾加 `throw IllegalStateException`
  并附带确切枚举名。漏补 case 从「静默降级」变为「立刻抛异常」。
- **配套**：`FilesApiClientManager` / `LLMClientManager` 的 `switch` 本就无 `default`，
  新增枚举直接**编译报错**；`AdapterType` 用枚举而非字符串类名，拼错编译期就挂。

### 🔥 修复：前端能力缓存串台 + 降级丢数据

- **串台**：实例级与模板级档案塞进同一个 `Map`，实例档案同时按 `code` 与 `template` 建索引。
  同一模板下有多个 Provider 时，`template` 键被**最后写入的实例覆盖** ——
  新建 Provider（只拿得到 template）会显示**别人那台实例的凭证状态**。
  已拆成两个 Map：实例级只按 `code`、模板级只按 `template`，串台在结构上不可能发生。
- **丢数据**：`refreshCapabilities` 用 `Promise.all`，旧后端缺 `/templates` 时
  连 `/capabilities` 的**成功数据也一起丢弃**。已改为两个请求分别 try。

### 🐛 其他修复

- **`NullPointerException`**：`LLMClientManager` 里纯日志分支
  `"custom".equalsIgnoreCase(template.trim())`，当 `template` 为 null 时
  **打挂整个对话链路**。已改为判档案。
- **`Map.copyOf` 丢失插入顺序**：`ModelCapabilityRules.configure` 用 `Map.copyOf` 存 yml 规则，
  返回无序 Map，而 `findVisionRule` 的前缀匹配**依赖遍历顺序**（注释里写了「顺序必须保持」）。
  当前平台名无互相为前缀，尚未触发；已改为 `LinkedHashMap`。
- **`matches()` 大小写不一致**：`allNames()` 会 `toLowerCase`，`matches()` 却没有。
  已对齐。
- **前端本地兜底 4 处与后端不一致**（自称「逐条对齐」）：
  火山缺 Key 判 `off`（应为 `warn`，否则用户以为「火山不能搜索」）、
  AK/SK 用「任一存在」而非「成对」（只配 AK 显示可查询、点下去必失败）、
  身份判定全用精确匹配（`volcengine-custom` 漏掉火山规则 → `v4-pro` 显示可发图）、
  MiniMax 少认 `searchApiKey`。
- **`searchHint` 文案 bug**：`warn` 分支无条件说「Base URL 不是 api.deepseek.com」。
  火山 / 千问 / MiniMax 缺 Key 也走 `warn` 后，火山用户会莫名看到一段 DeepSeek 的说明。
  已改为按平台给文案。
- **前端 `label` / `iconTone` 未用后端返回值**：后端档案已返回 `display.label` / `display.iconTone`，
  前端却用本地硬编码 map → 新增平台显示英文 template 名、配色为空。
  已改为「后端优先，本地兜底」。

### 🛡️ 为「方便新增适配器」加的守卫

- **`stripImageDetail` / `blockFormat` 是「描述性声明」**：这两个档案字段**不驱动运行时**
  （实际转换在各适配器内），原先赋值 11 次却零读取 —— 新人照文档设置后以为生效，
  实际发图 400。已在字段注释写清原因，并新增**双向包含断言**
  （`AdapterVisionMatrixTest.declaredVsActualStripDetail`）：
  档案声明集合 ⇄ 已实际验证集合，不一致即测试失败。
- **`matchesAnyPrefix` 统一前缀语义**：前端身份判定原先全是精确比较，
  后端却是 `startsWith`。已统一。

### 📚 文档

- `docs/LLM_PROVIDER_SYSTEM.md` 新增 **9.1-H 节「新增 Provider 到底要改几处」**（实测清单）：
  仅加平台 = **1 个文件**；加搜索 / 余额 = 4 个；全新适配器 = 再加 2 个；**前端恒为 0**。
  并逐项标注「漏了会怎样」（编译报错 / 测试失败 / 异常 / 静默降级）。
- `LLMClient` 类头 A5 补「解析入口只允许一处」，新增 A6 条。
- `SearchTool` 类头修正已过时的前端判据位置，补「配套还要改两处」。
- `ProviderRegistry` 为 7 个模板级便捷方法加**职责边界警告**：
  它们是精确匹配（不带兜底），生产代码必须用 `resolveFor`。

### ✅ 验证

```
mvn compile / test-compile          ✓
npm run typecheck                   ✓
npm run build                       ✓

ProviderRegistrySelfCheck          237
ProviderResolveConsistencyTest      67  ← 新增（含 F 组「展示==执行」19 项）
ProviderCapabilityServiceTest      132
AuthHeaderEquivalenceTest          107
AdapterVisionMatrixTest             55  ← +2（交叉守卫）
BalanceDispatchEquivalenceTest      46
PricingModeGuardTest                27
TokenUsageMultiProtocolTest         40
DeepSeekToolsApiClientTest          26
SearchToolLogicTest                 16
──────────────────────────────────────
合计                               753 项，0 失败
```

---

## [3.1.5] - 2026-11-15

> **架构级重构**：把「一个 Provider 有哪些能力」从**散落 4 处的副本**收敛为**后端唯一真相源**，
> 并顺带修掉 3 个一直在悄悄生效的 Bug。
> 本版**需要重启后端**；未改数据库结构，无数据迁移。

### 🔥 修复：视觉拦截对自定义 code 完全失效（P0，真 Bug）

- **症状**：把火山方舟配成 `code=huoshan` + `requestTemplate=volcengine`
  后，默认模型换成 `deepseek-v4-pro` / `v4-flash`（纯文本）**再发图不会被拦截**，
  图片被**静默丢弃**，日志里没有任何痕迹。
- **根因**：视觉规则按**平台名**注册（`deepseek` / `volcengine,ark,doubao` / `qwen,dashscope,tongyi`），
  但拦截点 `DeepSeekServiceImpl` 传的是**用户自起的 `providerCode`**：
  `findVisionRule("huoshan")` 精确不中、前缀也不中 → 返回 `null`
  → 落到全局 `defaultAllowVision=true` → 判定「支持」→ 放行。
- **修复**：改为「**模板优先、编码兜底、双键取严**」。
  `requestTemplate` 是平台真相源，`code` 反映拦截点的实际入参，两者任一判不支持即拦截 ——
  宁可多拦一次并提示换模型，也不要让图片被无声丢弃。

### 🔥 修复：套餐制 Provider 被按 token 估出「不存在的花费」（P0，真 Bug）

- **症状**：火山 Coding Plan（`/api/coding/v3`）按**次数套餐**计费，
  但成本看板按 DeepSeek 的 token 单价算出金额 —— 实测 267 次请求 / 5396 万 token
  被估出 **7.595619 元**从未真实发生的花费。
- **根因**：计费模型里**只有「按 token」一种形态**，没有「套餐 / 次数制」的概念，
  「没配单价」与「不该按 token 估价」被混为一谈。
- **修复**：新增 `PricingMode`（`TOKEN` / `QUOTA` / `FREE`）：
  - `QUOTA`（火山 `/api/coding`、MiniMax Coding Plan）→ **永不估算金额**，只展示 token 与缓存命中率；
  - `FREE`（Ollama 本地）→ 无费用；
  - `TOKEN` → 才按单价估算。
  闸门**优先级高于全局兜底价**：兜底价是「未知模型按此价估算」，不是「连套餐制也要估」的授权。

### 🔥 修复：4 条适配器漂移（配了别名 → 对话走错协议）

- **症状**：Provider 配 `template=xiaomi-mimo` / `minimax-cn` / `minimax-intl` / `minimax-global` 时，
  能力按档案判（说能发图、能查余额），**对话却跑 DeepSeek 协议**。
- **根因**：`ProviderRegistry` 声明了这些别名，但 `LLMClientManager.createClient` 的 `switch`
  只写了 `case "mimo"` / `case "minimax"`，别名**掉进 `default` 被当成 `DeepSeekClient`**。
  编译通过、测试通过，只在用户那儿暴露。
- **修复**：把**适配器类型收进档案**（`ProviderProfile.adapterType`），
  `createClient` 改为查表分派 —— 「别名」与「实现」同源，**这类漂移在结构上不可能再发生**。
  自检项 `A2 适配器漂移条数` 从 4 变成 **0**，并新增断言「曾漂移的 4 个别名必须解析到正确适配器」。
  顺带修掉 `xiaomi-mimo` 的认证头错误：旧实现给它 `Authorization: Bearer`，
  而 MiMo 要求 `api-key: <裸 key>`。

### ✨ 新增：Provider 能力接口（前端从「推导者」降级为「展示者」）

| 接口 | 用途 |
|------|------|
| `GET /api/llm-providers/capabilities` | 全部 Provider 的批量能力（含**凭证成对判定**） |
| `GET /api/llm-providers/templates` | 全部内置模板档案（新建下拉 + 无凭证预览） |
| `GET /api/llm-providers/{code}/capabilities` | 单个 Provider（精确到「缺 secretKey」） |

- 返回 `state`（`on` / `warn` / `off`）+ `label` + `hint` + `platformSupported` + `missingKeys` + `pricingMode`。
- **刻意不做 admin 校验**：返回内容不含任何密钥值（`missingKeys` 只给**字段名**），
  而聊天页也需要它判断「当前 Provider 能否发图」；若加 admin 校验，
  非管理员会看到「能力未知」，反而退化成前端猜 —— 那正是本版要消灭的第四份副本。
- 前端 `provider-capability.ts` 的 350 行推导（`VISION_TEMPLATES` + 5 段正则 + `deriveCapabilities`）
  降级为**离线兜底**（后端不可达时才用），`ProviderEditDrawer` 的 `TEMPLATE_OPTIONS`
  改为从 `/templates` 拉取 —— **新增模板时前端无需改动**。

### ♻️ 重构：能力规则 4 份副本 → 1 份

| 能力 | 重构前散落在 | 现在 |
|------|--------------|------|
| 视觉 | ① `ModelCapabilityConfig` 代码默认值 ② `application.yml` 的 `vision-rules` ③ `ModelCapabilityRules` 的 if 链 ④ 前端 `VISION_TEMPLATES` + `visionStateOf()` | `ProviderRegistry` 的 `vision`（yml 降为**可选覆盖层**） |
| Files API | `FilesApiClientManager.createClient` 的 switch | 档案的 `filesApi` |
| 联网搜索 | `SearchTool` 的 if 优先级链 + 3 个 ApiClient 各自的身份判定 | 档案的 `search` |
| 余额 | `ProviderBalanceService` 的 5 个 `isXxx` + baseUrl host 兜底猜测 | 档案的 `balance` + `BALANCE_DETECTION_ORDER` |
| 适配器选型 / 认证头 | `LLMClientManager.createClient` 的 switch + `LLMWebClientManager` 的**两个** switch | 档案的 `adapterType` + `auth` |

- **认证头两个 switch 合并为一个 `auth` 声明**：旧实现里「改头名没改前缀」会发出
  `x-api-key: Bearer sk-xxx`（多一个 Bearer），「改前缀没改头名」会发出
  `Authorization: sk-xxx`（少 Bearer），两者都表现为 401 但看不出原因。
  合并后一处声明两个字段必须成对出现，结构上不可能只改一半。
- 刻意保留一处历史行为：`ollama` / `custom` 前缀为 null 时**发送裸 key**（不是不发送）。
  旧注释写的是「跳过认证头」，但代码实际是发裸 key —— 本版按**代码行为**固化，
  并写进 `AuthHeaderEquivalenceTest` 断言，避免有人「按注释修 bug」造成行为变更。

### 🧪 测试

新增/更新 9 个 main 方法式测试，共 **681 项断言全绿**：

| 测试 | 断言数 |
|------|--------|
| `ProviderRegistrySelfCheck` | 237 |
| `ProviderCapabilityServiceTest`（新） | 129 |
| `AuthHeaderEquivalenceTest`（新） | 107 |
| `AdapterVisionMatrixTest` | 53 |
| `BalanceDispatchEquivalenceTest`（新） | 46 |
| `TokenUsageMultiProtocolTest` | 40 |
| `PricingModeGuardTest`（新） | 27 |
| `DeepSeekToolsApiClientTest` | 26 |
| `SearchToolLogicTest` | 16 |

其中 `BalanceDispatchEquivalenceTest` 的「顺序陷阱」组保留了 6 个反直觉的既成事实
（如 `template=deepseek` + 火山域名 → 走火山余额），确保迁移不「顺手优化」。

### 📄 文档

- `LLMClient` 类头 A/B/C/D 四组清单重写：A5 从「加 `case`」改为「在 `ProviderRegistry` 登记档案」，
  C 组从「副本必须同步」改为「唯一真相源对照表」。
- `docs/LLM_PROVIDER_SYSTEM.md` 第 9.1 节（新增 Provider SOP）同步改写，
  并明确标注：**不要再**在 `createClient` 加 `case`、**不要**在 `LLMWebClientManager` 加认证头分支 ——
  两处已改为查表分派，加了不生效，只会让「声明」与「行为」重新分裂成两份。

### ⚠️ 升级提示

- **必须重启后端**：`ProviderRegistry` 是纯静态类，运行中的 JVM 不会重新加载。
- 旧版前端（`frontend/`）的 `BALANCE_TEMPLATES` 等遗留副本**已标注废弃**，未做改造 ——
  旧版没有能力接口消费层，改了也只是又多一份必然漂移的副本。

---

## [3.1.4] - 2026-11-14

> **3.1.3 的补丁版**：修复上一版**降级分支写了却永远不生效**的严重缺陷。
> 3.1.3 号称「火山等未适配 Files API 的 Provider 也能传图、不上传云端」，
> 但因前置的 `getFirstProviderCode()` 兜底猜测未删除，`client == null` 这个分支**从未被执行**——
> 用户在火山方舟下粘贴的图片，实际仍被静默上传到 **DeepSeek 官网云端文件库**。
> 本版把「猜 Provider」这一模式从全部 5 个入口彻底移除，并修复余额显示的「张冠李戴」。
> 纯后端 + 前端逻辑修复，**需重启后端**；未改数据库结构。

### 🔥 图片上传：删掉「猜 Provider」（P0，真 Bug）

- **症状**：用户在火山方舟（`volcengine`）下粘贴图片，数据库记录为
  `provider_code=deepseek`、`storage_type=cloud`、`file_id=file-api-xxx` ——
  图片被送进了**用户并未选择的平台**的云端文件库，既消耗别家额度，也是数据外发。
- **根因（3.1.3 的实际漏洞）**：降级逻辑的**前置条件**没处理干净。3.1.3 的代码是：

  ```java
  // 3.1.3 —— 降级分支写了，但永远进不去
  String code = (providerCode == null || providerCode.isBlank())
          ? llmClientManager.getFirstProviderCode()   // ← 猜成 id 最小的 Provider（deepseek）
          : providerCode;
  FilesApiClient client = filesApiClientManager.resolveClientByCode(code);
  if (client == null) {                 // ← resolve("deepseek") 返回非 null，此分支死代码
      return uploadLocalImage(...);
  }
  ```

  前端 `uploadFileAsset()` 当时**没有传 `providerCode`**，于是后端一路猜到 `deepseek`，
  `resolveClientByCode("deepseek")` 返回可用的 DeepSeek 客户端，降级分支形同虚设。
- **修复原则**：「**用户没选，就不许替他选**」。上传图片是把用户文件送出本机的操作，
  口径必须比对话更严。
  - `upload`：未指定 Provider → **直接本地存储**（`storage_type=local`、`file_id=null`），不触碰任何云端；
  - `uploadLocalBytes`（截图工具等内部入口）：同样不再猜，未指定即本地存储；
  - 明确指定但未适配 Files API（如火山 `volcengine`）→ 仍是本地存储 + base64 注入。
- **顺带修掉 3 处同类隐患**（这几个更危险，都是「猜错 Provider」直接作用在账户级数据上）：
  - `listCloudFiles`：云端文件是**账号级视图**，猜错会把别家平台的文件当成自己的列出来。
    现要求必须显式指定 Provider，否则明确报错而不是默默查错账号；
  - `deleteCloudFile`：**删除不可逆**，猜错 Provider 会删到别家平台的文件。同样要求显式指定；
  - `supported()`：能力判断兜底成 `deepseek` 时界面显示「支持 Files API」，
    而用户实际在用火山（不支持）—— 这正是「界面说能传、实际传不了/传错平台」的源头。
    未指定时返回 `supported=false` + `providerCode=null`。
- **前端配套**（`frontend-v3/src/App.vue`）：
  - 新增 `chatUploadProviderCode`，只取「用户明确切换过的」或「Agent 明确绑定的 Provider」，
    **不含 `isDefault` / 列表首个兜底**（本项目两个 Provider 的 `is_default` 都是 0，
    兜底结果就是 id 最小的 deepseek）；
  - 粘贴（`source: 'paste'`）与上传（`source: 'upload'`）两处都补传该值；
  - 云端文件查询同样改为显式传 Provider，未确定时提示「请先选择 Provider」。
- **验证要点**：重启后粘贴图片，`file_asset` 应出现 `storage_type=local`、`file_id=null`。

### 💰 余额显示：切换 Provider 后不再「张冠李戴」

- **症状**：切到火山方舟后，界面上显示的仍是 **DeepSeek 官网的余额**。
- **两个独立原因，缺一不可**：
  1. **火山余额本身查不到**：`huoshan` 的扩展配置为空（`extra_config={}`），
     而火山余额走费用中心 `QueryBalanceAcct`，需要**账号级 AccessKey/SecretKey + V4 签名**
     （与方舟 API Key 是两套凭据）→ 必然抛异常；
  2. **前端把旧值留在了界面上**：原逻辑 `catch` 后一律「保留上一次成功值」，
     于是切 Provider + 查询失败 = 界面一直挂着一个**属于另一个 Provider** 的数字。
- **修复**：区分两种情况——
  - 同一个 Provider 查询失败（网络抖动 / 后端临时不可用）→ **保留旧值**，避免余额凭空消失；
  - **切换了 Provider 之后失败** → **清空**，绝不显示别家的数字。
- **注意**：该接口查的是**账户资金余额**，不是 Coding Plan 套餐剩余次数；
  想看套餐额度请到火山控制台。缺 AK/SK 时正确行为是「显示为空」而非报错弹窗。

### 🔧 升级说明

- **需重启后端**（配置与逻辑变更）；未改数据库结构，无需迁移。
- 桌面端需重新打包（jar 内含新逻辑与新前端 `v3-static`）。
- 存量脏数据：此前被传到 DeepSeek 云端的图片（`file_asset` 中 `storage_type=cloud`
  且 `provider_code=deepseek` 的记录）不会自动迁移，如不需要可在文件页删除。
- 想看到火山余额需自行配置：Provider「扩展配置」填入账号级 `accessKey` / `secretKey`。

---

## [3.1.3] - 2026-11-14

> 视觉与稳定性修复版：修掉三处**「界面与后端都说不行、其实早就行」**的能力误判
>（火山方舟的 `deepseek-v4.1-flash` 明明是原生多模态，却被 `deepseek` 前缀一刀切拦下），
> 打通「Provider 没适配 Files API 就完全不能传图」的死路，并针对**长上下文场景的两个断连根因**
> 动刀：响应头超时 120s 太短、上下文上限配成 100 万导致压缩永不触发。
> 后端 + 两套前端 + Electron 均有改动，**需重启后端**；未改数据库结构。

### 🖼️ 视觉能力判定：三处误判修复（核心）

- **火山方舟（真 Bug，用户可感知）**：旧规则 `exclude-prefixes: ["deepseek"]` 把**所有** `deepseek*` 模型
  一刀切判为不支持图像。但方舟上的 deepseek 系早已分化 —— 实测（直接向 `/api/coding/v3` 发 `image_url` 块）：

  | 模型 | `prompt_tokens` | 结论 |
  |---|---|---|
  | `deepseek-v4.1-flash` | 35 → **224**（图片真实计入） | ✅ 支持 |
  | `deepseek-v4.1-flash-economy` | **218**（图片真实计入） | ✅ 支持 |
  | `deepseek-v4-pro` | 仅 **86**，模型自称「没有图片提供」 | ❌ 纯文本 |
  | `deepseek-v4-flash` | 图片被静默丢弃 | ❌ 纯文本 |

  改为「版本号 include + 纯文本支 exclude」：`include: ["vision","-vl","vlm","v4.1"]`、
  `exclude: ["v4-pro","v4-flash"]`。⚠️ `excludeKeywords` **优先于** `includeKeywords`，
  且 `v4.1-flash` 不含连续子串 `v4-flash`，因此 economy 版不会被误伤。
- **通义千问**：旧规则「`qwen-plus` / `qwen-max` 一律纯文本」已随模型换代失效 ——
  百炼文档明确写「推荐模型：`qwen3.7-plus`（**支持图片理解**）、`qwen3.6-plus`（**支持图片理解**）」。
  补 `plus` 关键词；`qwen-max` 各代差异大，**不确认就不放行**，避免「界面说能发图、实际图片被丢弃」。
- **小米 MiMo**：补 `omni` 关键词（全模态系列此前被漏判为纯文本）。
- **前后端双重防线同步**：`ModelCapabilityConfig`（后端拦截，`DeepSeekServiceImpl` 抛
  `IllegalStateException`）与 `frontend-v3/src/utils/provider-capability.ts`（界面三态）
  必须逐条对齐，任一侧漏改都会出现「界面显示可发图、后端直接报错」或反之。本次两处同步修改。

### 📤 图片上传：Provider 未适配 Files API 时不再死路

- **背景**：`FileAssetService.upload` 与 `uploadLocalBytes` 在 `FilesApiClientManager` 返回 `null` 时
  **直接抛异常**（「当前 Provider 不支持 Files API，无法上传」）。而 Files API 只适配了
  `deepseek` / `anthropic` 两个模板 —— 也就是说用**火山方舟**（`volcengine`）或第三方兼容中转时，
  **图片根本传不上去**，多模态能力形同虚设。
- **修复**：新增 `uploadLocalImage`，两个上传入口在 `client == null` 时降级为**仅本地存储**
  （`storage_type=local`、`file_id=null`），**不向任何平台的云端文件库上传用户图片**。
  注入阶段由 `FileVisionService.buildFileBlocks` 的 `supportsFiles=false` 分支读取本地副本转
  base64 `image_url` 块（沿用原有 32MB 总大小上限与块缓存）。
- **删除安全**：`delete()` 已有 `isLocalStorage` 分支，local 资产跳过远端调用，不会产生孤儿远端文件。
- **`uploadLocalBytes` 同步改造**：`remote` 改为可空，补偿删除、`storageType` 判定、日志均按
  是否真正上传过云端分支处理（截图工具等内部入口同样受益）。

### ⏱️ 长上下文断连修复（两条根因）

- **根因一：`responseTimeout` 120s 太短**（`LLMWebClientManager`）。该参数管的是
  **「发出请求 → 收到响应头」**，不是流式整体时长。上下文涨到十几万～几十万 token 时，
  共享套餐池（如火山 Coding Plan）仅 prefill + 排队就常超过 2 分钟，Netty 直接掐断连接，
  前端表现为「莫名其妙断连」（日志多为 `PrematureCloseException` / `ReadTimeout`）。改为 **300s**，
  与 `AbstractLLMClient.DEFAULT_STREAM_TIMEOUT` 对齐；响应头到达后由业务层流式超时接管。
- **根因二：`max-context-tokens: 1000000` 让压缩永不触发**。压缩阈值是按本值算百分比的
  （`0.7` / `0.85` / `0.95`），配 100 万意味着 **70 万 token 才预警、85 万才压缩**。
  实际表现是上下文一路涨、压缩机制从未启动，直到每次请求都要上传数 MB JSON 而次次断开。
  改为 **300000**（约 21 万预警 / 25.5 万压缩 / 28.5 万丢弃），与主流编码 Agent 单请求的
  实际承载能力匹配。⚠️ 该值是「**可稳定跑通的上限**」，不是模型窗口上限。

### 🔧 升级说明

- **需重启后端**（配置项与常量变更）；未改数据库结构，无需迁移。
- 桌面端需重新打包（jar 内含新逻辑）。
- 若此前因图片上传报错而改用别家 Provider，升级后可切回火山方舟并正常发图。
- 长上下文场景建议**开新会话**验证：旧会话已积累的超大上下文不会因上限下调而自动缩水。

---

## [3.1.2] - 2026-11-14

> 成本治理版本（二）：上一版把成本变成看得见的数字，这一版是对着数字动刀。
> 用真实用量定位到两个**纯浪费**来源：**压缩口径错误导致每轮都重写前缀**（缓存反复全量失效），
> 以及**工具结果体积失控**（单条上限 3 万字符，且历史组装期还在回溯改写）。
> 后端改动，**需重启后端**；桌面端需重新打包。未改数据库结构。

### 🔥 缓存失效根因修复（P0）

- **背景**：实测 6 轮对话 777 次请求，累计输入 1.158 亿 token、成本 ¥5.62，命中率 97.87% 看似很高，
  但其中 **15 次压缩里有 9 次造成全量未命中**，约 130 万 miss token（≈¥1.3）纯属浪费。
- **根因**：异步预压缩的 token 估算**直接累加 DB 全量原文，忽略已落库的压缩记录**。
  历史压缩后原文仍留在库里，于是估算值只增不减（实测 ratio≈1.65 恒定超过 0.60 阈值），
  每次请求返回都触发一次压缩 → `replaceWithCompaction` 把 `messages[1..N]` 整段换掉 → 前缀全变 → 缓存全失效。
- **修复**：估算改为「应用压缩记录 → 转 API 消息 → 估算」三步，与实际请求口径对齐（ratio 从 1.65 降到 0.05）。
- **配套四条硬约束**：
  - TOOL 消息的 API `content` 取自 `reasoning` 字段（工具结果），**不受 `stripHistoryReasoning` 影响** ——
    把它当思考链剥掉会严重低估上下文（工具结果才是大头）；
  - 传给 `compact()` 的列表必须与内部「重查库 + 应用压缩记录」的列表**逐条对齐**，否则会压错区间；
  - 压缩收益为负（摘要 ≥ 原文）直接跳过，不落库、不改前缀；
  - 新增最小压缩间隔 **120 秒**，保证压缩后至少几轮能吃到缓存。
- **验证**：`CompactionEstimateTest` 25 项断言，含用真实数据形态复现「ratio 恒超阈值」。

### 📉 工具结果体积预算（P1）

- **背景**：实测 1624 条工具结果共 466 万字符，是上下文增量的绝对大头。原实现单条上限 3 万字符，
  且阈值在 `ToolExecutor` 与 `ContextBuilder` 各写一套 —— 规则一旦漂移就变成「落库 A 形态、发给 LLM B 形态」。
- **统一收口**：新增 `util/ToolResultBudget` + `tool.result-budget.*` 配置，**按工具分级**设预算
  （`file_explorer` / `web_fetch` / `browser` 16000 字符；`command` / `web_search` / `execute_sql` / `http_request` 10000；
  其余 12000，`<= 0` 表示不限制）。分级依据是**信息密度**：日志 90% 是噪声，代码是刚需，用同一把尺子裁等于两头都错。
- **写入前执行一次**：由 `ToolExecutor#buildToolMessages` 调用，**落库与发 LLM 是同一份内容**；
  `ContextBuilder` 的超限兜底复用同一实例，只对存量超预算数据生效一次，不做二次改写。
- **幂等**：截断文本带 `…[CC-TRUNC]` 标记，已带标记的内容原样返回 —— 这是「前缀缓存可持续命中」的前提。
- **带续读指引**：截断处附「如何取回被省略部分」（`file_explorer` 的 `start_line`/`end_line`、
  `command` 的 `action=logs`、`execute_sql` 的 `WHERE`/`LIMIT`）。**静默砍掉一半内容**
  会让模型基于残缺信息下结论或盲目重跑同一工具，那比不截断更贵。
- **应急开关**：`tool.result-budget.enabled: false` 一键回退全部行为。

### 🔍 grep 输出：修 Bug + 窗口合并

- **行号 Bug（真 Bug）**：旧实现给 `contextBefore` / `contextAfter` 的**每一行都写同一个行号**，
  输出形如「5 - A / 5 - B / 5 - C」。模型按行号去读文件会读到**错的位置**，
  而输出看起来又像「大量重复内容」，掩盖了真实原因。现改为逐行递增的真实行号。
- **窗口重叠合并**：每个命中都带 `context_lines` 行上下文，命中密集时相邻窗口大量重叠，
  同一行被重复输出 2~5 次。实测 `file_explorer` 结果占总量的 68%，其中 grep 类 **286 条共 149 万字符**，
  超过一半是窗口重叠造成的重复。现按文件分组用「行号 → 内容」去重后输出，不连续处插 `...`。
- **收益特点**：在**源头**减半且**不丢信息**（被去掉的本就是重复行），因此不会增加轮次 ——
  这正是它比「事后截断」更划算的原因。

### 📊 预期效果与观测方式

- 工具结果体积：存量数据按新预算可再省约 **28 万字符（6%）**；新产生的 grep 结果因窗口合并可再降 **30~50%**，
  综合约 **10~15%** 的上下文输入。
- 更关键的是**停止失血**：压缩不再每轮触发，缓存命中率从「反复全量失效」回到「稳定命中」。
- 观测：成本看板看 `cache_miss_tokens` 是否从「每次几万~十几万」降到「几百~几千」；
  日志出现 `工具结果超预算已裁剪: tool=...` 即为预算生效。
- **验证**：新增 `ToolResultBudgetTest`（34 项断言）、`GrepMergeTest`（20 项断言），覆盖幂等性、分工具预算、
  续读指引、行号正确性与窗口合并边界。

### 🔧 升级说明

- **需重启后端**（新增配置项与 Bean）；未改数据库结构，无需迁移。
- 桌面端需重新打包（jar 内含新逻辑）。

---

## [3.1.1] - 2026-11-14

> 计量与定位版本：把「成本可见」从 DeepSeek 一家扩展到**全部 Provider**（三套 usage 协议 + 按 Provider 精确开启），
> 未配单价的模型一律**不估算**（显示「—」，而不是错误的 ¥0）；给「新增 Provider」立了一份 A/B/C/D 四组适配清单，
> 把「能聊天但成本全空 / 发图 400 / 余额按钮灰掉」这类**静默缺功能**挡在合并之前；聊天里的文件路径与网址改为
> **可点击直达**，右侧文件树与 Git 面板新增搜索框。后端 + 两套前端 + Electron 均有改动，**需重启后端**；
> 桌面端需重新打包（新增两个系统打开相关 IPC）。

### 💱 多 Provider 用量采集与计价（核心）

- **背景**：v3.0.9 的成本看板其实只对 DeepSeek 真实可用——其他 Provider 的流式响应里根本没有 usage，
  于是「成本可见」在最需要它的地方（按量计费更贵的第三方模型）反而是空白。根因是**协议不同**：
  有的在单帧返回、有的必须请求时开启开关、有的把输入输出拆在两帧里。
- **协议分派**：`LLMClient` 新增 `getUsageProtocol()`（`openai` / `anthropic` / `ollama`）与 `getRequestHeaders()`；
  `AbstractLLMClient` 新增 `requiresStreamUsageOption()` + `buildIncludeUsageOption()`；`TokenUsageParser` 重写为
  `parseFrame(previous, sseData, protocol)`，支持**跨帧合并**（返回 `UsageSnapshot`，新增 `cacheCreationTokens`、
  `protocol` 字段）。
- **各 Provider 实测行为与对策**：
  - DeepSeek：默认返回 usage（含 `prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`），行为不变；
  - OpenAI 官方（`gpt` 模板）：早已开启 `stream_options.include_usage`，本次改为走统一钩子，不再在适配器里重复拼装；
  - 千问 / 百炼、火山方舟、MiniMax、MiMo：**默认都不返回**，必须显式开启 `stream_options.include_usage` —— 四处全部补齐；
  - Anthropic：格式完全不同（`message_start` 只给输入侧、`message_delta` 给输出侧），走 `anthropic` 协议跨帧合并；
  - Ollama：NDJSON 收尾行 `done=true` 携带 `prompt_eval_count` / `eval_count`，走 `ollama` 协议；
  - `openai` 通用模板（第三方中转站 / vLLM）：**刻意不下发** `stream_options` —— 严格校验未知字段的网关会直接 400，
    代价是这类服务多数拿不到 usage。**宁可没有数字，也不能把主链路打挂**。
- **计价策略（行为变更，重要）**：未在 `llm.pricing.models` 配单价的模型**一律不估算**，不再回退到默认价。
  历史实现给 GPT / Claude 按 DeepSeek 的价算，**错误的成本比没有成本更危险**——它会让人误以为「换个模型也不贵」。
  - `TokenPricingConfig.resolve()` 未匹配返回 `null`；`PriceItem` 新增 `cacheWriteInput`（Anthropic 缓存写入）。
  - `LlmTokenUsage.costEstimate` 改为可空 `Double`；三个汇总 VO 新增 `pricedRequestCount`，
    `TokenUsageSummaryVO` 新增 `breakdownAvailable`；Mapper 聚合 SQL 统一补 `COUNT(cost_estimate)`。
  - 前端新增 `isCostAvailable()`：无定价时金额段整块不渲染（显示「—」），费用结构三段条按 `breakdownAvailable` 隐藏。
- **Anthropic 语义修正**：`input_tokens` **不含**缓存读写，总输入 = `input_tokens` + `cache_read` + `cache_creation`；
  缓存写入单独按 `cache-write-input` 计价。顺带补上主链路缺失的 `anthropic-version` 请求头（缺了直接 400）。
- **采集补全**：**无工具纯聊天路径**原先完全没有 usage 采集（只有工具循环在记账），本次补齐采集 + `doFinally` 落库。
- **验证**：新增 `TokenUsageMultiProtocolTest`（40 项断言），覆盖三套协议的帧解析、跨帧合并、缓存字段语义、缺价返回 null。

### 📘 新增 Provider 适配清单（可维护性）

- **背景**：每接一个 Provider 要改的地方散在十几处，最坑的是**漏了不报错**——对话能跑通，但成本看板没金额、
  发图 400、余额按钮灰掉、联网只剩 Bing。这类问题不会在开发时暴露，只会在用户那里暴露。
- **`LLMClient` 类头重写为「适配唯一总入口」**，按后果分四组：A 必写（不做跑不通）、B 能力开关（不做不报错、
  静默缺功能）、C 散点速查（真正要改的代码在另外 4 个类里）、D 前端与测试（决定用户看不看得到）。
- **`AbstractLLMClient` 类头**补「钩子总表」（默认值 / 何时覆写 / 漏了会怎样）+ 9 个适配器 × 6 个钩子的现状矩阵。
- **`LLMClientManager.createClient`** 加「注册三件事」注释（case 分支、选型表补行并写清「不要用于」、前端下拉）。
- **反向引用到散点**：`FilesApiClientManager`（B6 文件上传）、`SearchTool`（B7 联网搜索）、
  `ProviderBalanceService`（B8 余额查询）、`ModelCapabilityRules`（B5 图片 / B9 输出上限）各自类头标注所属清单项。
- **前端**：`provider-capability.ts` 头部列出「必同步 5 处」；`ProviderEditDrawer.vue` 的模板下拉补上遗漏的 **MiMo**。
- **文档**：`docs/LLM_PROVIDER_SYSTEM(_EN).md` 第 9.1 节重写为完整 SOP（含提交前 9 项自检清单）。
  **代码注释与文档不一致时以代码为准**——注释在改代码的人眼前，文档不在。

### 🔍 文件搜索与路径直达

- **后端新增 `GET /api/project/search`**（`root` / `keyword` / `limit`）：忽略大小写匹配文件名或相对路径，
  排序四档优先级（文件名全等 > 文件名前缀 > 文件名包含 > 仅路径包含），同级按路径长度升序；
  复用既有排除规则（`node_modules` / `target` / `.git` / 静态资源前缀等），扫描上限 50000 文件，
  默认返回 100 条（最多 300），关键字超 200 字符截断。
- **两套前端文件树都加了搜索框**：v3 为 250ms 防抖 + 递增序号丢弃过期响应 + Esc 清空，结果显示「文件名 + 所在目录」，
  点击后**先退出搜索再打开**（否则搜索视图会一直盖住文件树，表现为「点了没反应」）；
  经典版走后端全量搜索，点击复用既有 `openLocalFileTab` 链路。
- **为什么不前端过滤**：v3 文件树按目录懒加载、经典版树深上限 10 层，本地过滤必然漏掉深层文件，
  表现为「有时搜得到、有时搜不到」——这比搜不到更糟。
- **Git 面板用本地过滤**：变更数量通常几十个，无需请求，且不能改变「全部暂存 / 取消暂存」的全量语义
  （显示 `N/M` 计数区分「工作区干净」与「无匹配」）。
- **路径可点击**：v3 `utils/file-path.ts` 重写为**三级解析**——绝对路径直接读 → `/project/resolve` 后缀匹配
  （容忍 LLM 只给出路径片段）→ `/project/search` 按文件名兜底；兼容去行号 `:12`、包裹引号 / 反引号 / 尖括号、
  `.../` 与 `…/` 省略前缀、`file://`。
- **Markdown 渲染**：`renderFileList` 给「看起来像路径」的行加 `data-cc-path` 可点击链接（清单里的说明文字不套链接，
  避免点到不存在的文件）；行内代码中的 http(s) 网址还原为外链。
- **Electron 新增 IPC**：`shell:openPath` / `shell:showItemInFolder`，主进程校验**必须是已存在的绝对路径**，
  `shell.openPath` 返回空串才算成功；渲染进程新增 `utils/shell.ts` 统一封装；`CodeEditor` 增加 `actions` 具名插槽，
  文件视图接入「用默认程序打开」「在文件夹中显示」（带失败 toast 兜底）。
  **安全边界**：路径来自 LLM 输出，不能把 `shell.openPath` 当万能打开器。
- **验证**：新增 `ProjectSearchTest`（15 项断言），覆盖四档优先级、大小写、三类排除目录、空 / null / 根不存在、limit 收敛。

### 🎨 成本看板可发现性与主题适配

- **经典版菜单点不到（Bug）**：`sys_menu` id=19 写成 `menu_type='SETTING'`，而经典版侧栏只请求
  `LINK / AI / TOOL / SYSTEM / MANAGE` 五组 —— 页面和路由都在，分组却永远不渲染。
  `schema.sql` 改为 `SYSTEM`，并附**幂等迁移 UPDATE**（带 `name='成本看板'` 条件，避免 id 被复用或管理员手工调整被覆盖）；
  旧版 `Layout.vue` 的 `iconMap` 补 `BarChartOutlined`。
- **暗色 / 背景图下配色错乱（Bug）**：两套页面都引用了**不存在的变量**（`--bg-1` / `--bg-2` / `--primary`），
  永远走 fallback 写死色。v3 改用 `--card` / `--bg-sub` / `--card-2` / `--border-strong` / `--accent` / `--ok` / `--warn` / `--danger`，
  骨架统一为 `.cc-page-scroll → .cc-page-inner → .cc-page-head`；经典版改用 `--bg-card` / `--bg-hover` / `--text-*` / `--border` / `--accent`，
  并补 `html.has-app-bg` 下的毛玻璃与暗色覆盖。
- v3 新增 `i-chart` 图标，成本看板菜单图标由 `i-log` 改为 `i-chart`（原来用的是日志图标，语义不符）。

### 🧹 输入区信息分层（体验调整）

- 经典版聊天输入区：余额 / 上下文 / 会话用量从 footer 移到输入框上方**独立一行**——原来与发送、附件等 5 个控件
  挤在 `flex-wrap: nowrap` 的行里，窗口一窄就被压变形。
- 两套前端统一为「**上下文 → 余额 → 消耗 ¥x · N tokens → 缓存 x%**」，11px、圆点分隔、数值加粗。
- 术语由「会话」改为「**消耗**」：会话是范围，消耗是金额，前者容易被理解成「会话数」。
- 余额标签保留按 Provider 区分（额度 / 余额），避免 MiniMax 这类 quota 型 Provider 显示错误文案。
- 清理 `.balance-chip` / `.context-tokens` / `.session-usage` 三套已无引用的遗留样式。

### ✅ 验证

- 后端 `mvn -q compile -DskipTests` 通过。
- v3 `npx vue-tsc --noEmit -p tsconfig.app.json` 零错误、`npm run build` 通过。
- 经典版 typecheck 无新增错误、`npm run build` 通过。
- 单测：`TokenUsageMultiProtocolTest` 40/40、`ProjectSearchTest` 15/15。

### 📚 文档与版本号

- 版本号同步：`pom.xml`（产物 `code-craft-3.1.1.jar`）、经典版 / v3 前端 `package.json` + lock、
  Electron `version` 与 `extraResources` jar 路径、MCP Server 握手版本 `CodeCraftMcpServer.SERVER_VERSION`。
- `ARCHITECTURE(_EN)` 第 15 条扩展为「usage 三协议 + 未配单价不估算」；
  `LLM_PROVIDER_SYSTEM(_EN)` 第 9.1 节重写为新增 Provider 完整 SOP。
- 8 份深度文档版本头、`DEV_QUICKREF` / `RELEASE_CHECKLIST(_EN)` 打包命令示例、`FAQ` 版本示例、
  `README(_EN)` 徽章 —— 统一到 v3.1.1。
- 顺手清理 `ARCHITECTURE(_EN).md` 首部累积的 73 / 66 个重复 BOM（历史编辑残留，不影响渲染但污染 diff）。

### ⬆️ 升级说明

- **后端需重启**：新增 `/api/project/search` 接口；成本采集与计价逻辑变更。
- **桌面端需重新打包 / 重新安装**：新增两个系统打开相关 IPC（旧包上对应按钮自动隐藏，不会报错）。
- **金额显示变化（预期内）**：只有 DeepSeek 内置了单价。切到 GPT / Claude / 千问 / 火山 / MiniMax 等 Provider 时，
  聊天页与成本看板金额显示「—」属**设计行为**（不是采集失败）。需要看金额就按 `application.yml → llm.pricing.models`
  里的注释模板填写实际单价；**不要**为了「让数字显示出来」而填一个 `default` 兜底价。
- **老库无需手工改表**：成本看板菜单类型由启动时执行的 `schema.sql` 幂等 UPDATE 自动修正。
- 无破坏性配置变更。

---

## [3.1.0] - 2026-11-14

> 成本可见性版本：v3.0.9 让成本「事后可查」，本版让它「边用边可见」——每条 AI 回复下方**常显**
> 本轮成本 / 缓存命中率 / token，输入区底部显示整会话累计。配套后端 `turn_id` 按轮归并、
> 删除会话级联清理账单，并把「上下文模式」入口从设置页收敛到聊天页模型选择器。
> 后端 + 两套前端均有改动，**需重启后端**（新增 `turn_id` 列与 `/api/token-usage/turns` 接口）；桌面端需重新打包。

### 💰 每轮对话成本展示（新增）

- **背景**：v3.0.9 的成本看板是「事后查阅」——聊天过程中看不到本轮花了多少，也就谈不上「边用边省」。
  更关键的是，工具循环会把**一次提问**拆成多次 API 请求（编译失败自动重试、多步文件编辑常见 5~10 次），
  只按 `iteration` 记录时用户看到的是一串碎片数字，而不是直觉里的「这一轮多少钱」。
- **归并口径**：前端每次提问生成 `turnId`（与代码快照、「重新生成」的删除范围复用同一个 id），随
  `ChatRequest.turnId` 下发 → 后端存入 `llm_token_usage.turn_id` → 按 `turn_id` 聚合工具循环内的多次请求。
  **存量数据不参与**：v3.0.9 及更早的记录没有 `turn_id`，硬塞进某一轮会让该轮成本虚高，故只计入会话 / 时间维度汇总。
- **后端实现**：
  - `schema.sql`：`llm_token_usage` 新增 `turn_id VARCHAR(64)` 与 `idx_usage_turn (conversation_id, turn_id)`；
    附 H2 `ADD COLUMN IF NOT EXISTS` 与 MySQL 兜底两条迁移语句（老库自动升级，无需手工改表）。
  - `LlmTokenUsageMapper`：新增 `summarizeByTurn`（`GROUP BY turn_id`，`ORDER BY MIN(id)` 保证按发生顺序返回）、
    `deleteByConversationId`、`insertWithoutTurn`。
  - `TokenUsageParser.toEntity()` 增加 `turnId` 参数；`DeepSeekServiceImpl.persistTokenUsageSafely()` 取其
    `apiRequest._turnId`（与快照 / 重新生成同源），启动时补一次 `turn_id` 列兜底。
  - **降级路径**：带 `turn_id` 的 insert 失败会自动改为不带该列写入——老库迁移失败时宁可失去「按轮展示」，
    也不能让整条成本记账静默中断（成本看板会变成空表）。
  - 新增 `TokenUsageTurnVO` + `TokenUsageService.turnUsage()`（含 `cacheHitRate` 计算）+
    `GET /api/token-usage/turns?conversationId=`。
- **前端（两套同步：`frontend/`、`frontend-v3/`）**：
  - 每条 AI 回复底部**常显**「本轮 ¥x · 缓存 x% · x tokens」；工具循环发起多次请求时追加轮次徽章
    （hover 可见「共发起 N 次请求，已合并计入本轮」）。刻意不做 hover 显隐——成本要能被看见才会被优化。
  - 输入区底部新增「会话 ¥x · 缓存 x% · x tokens」，与既有「上下文 X」并排但**语义不同**：
    前者是「这个会话历史累计烧了多少」，后者是「这一屏要送多少」。
  - 布局上用量在左、操作按钮在右：按钮 hover 渐显时只向右挤占空白，不会把数字来回推动；
    外层 `min-height` 预留行高，避免有无用量时消息高度抖动。
  - `App.vue` 统一拉取与分发（`sessionUsageMap` / `turnUsageMap`），加载历史消息与每轮结束后各刷一次；
    删除会话、草稿转正式会话时同步清理与迁移缓存，避免数字张冠李戴。
  - 匹配不到 `turnId` 时整块用量不渲染（而不是显示「¥0」），不给用户假信息。
- **写入时序处理**：后端在 Flux `doFinally` 里才落库，前端收到 done 事件时该记录可能还没写入 →
  采用「立即拉一次 + 800ms 延时补拉一次」，补拉仅在「这一轮仍无数据」时触发，不产生无谓请求。

### 🗑️ 删除会话时级联清理成本记录（行为变更）

- **背景**：成本看板按会话分组，原设计「刻意不加外键，会话删除后历史账单仍应保留」用于长期核算；
  但实际使用中，删除会话后看板会留下 `会话#N` 幽灵条目——点不进去（会话已不存在），也无从判断是谁的。
- **变更**：`ConversationServiceImpl.deleteConversation()` 显式调用 `deleteByConversationId()`
  （独立 try/catch，清理失败不影响会话删除本身）；`SystemController` 的「重置所有数据」表清单
  加入 `llm_token_usage`。
- **影响**：删除会话 = 同时删除该会话的成本明细，跨会话的时间 / 模型维度汇总不再包含已删除会话的消耗。
  需要长期成本审计的话，请在删除前先导出。

### ⚙️ 上下文模式入口收敛（体验调整）

- 设置页移除「本机偏好 → 上下文模式」整块——它与聊天页模型选择器写的是同一份 `settingsStore.contextMode`，
  两处入口容易让人误以为可以按页分别设置，实际互相覆盖。
- 唯一入口改为聊天页「模型选择」弹层（`ChatModelPicker.vue`），三档 `full` / `balanced` / `compact` 与后端
  `ContextMode` 枚举同源；聊天页底部的「⚡ 精简」徽章仍随 `compact` 显示，口径不变。

### ✅ 验证

- 后端 `mvn -q compile -DskipTests` 通过。
- v3 `npx vue-tsc --noEmit -p tsconfig.app.json` 零错误；经典版 typecheck 无新增错误。
- H2 实测 `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` 可用；开发库确认 `turn_id` 列已就绪。

### 📚 文档与版本号

- 版本号同步：后端 `pom.xml`（产物 `code-craft-3.1.0.jar`）、经典版 / v3 前端 `package.json` + lock、
  Electron `version` 与 `extraResources` jar 路径、MCP Server 握手版本 `CodeCraftMcpServer.SERVER_VERSION`。
- 文档：README(_EN) 版本徽章；ARCHITECTURE(_EN) 新增「按轮成本归并」关键约定；TOOL_SYSTEM(_EN) /
  DEEPSEEK_SERVICE_IMPL(_EN) / LLM_PROVIDER_SYSTEM(_EN) 版本标注；DEV_QUICKREF / RELEASE_CHECKLIST(_EN)
  打包命令示例；FAQ 版本示例 —— 统一到 v3.1.0。

### ⬆️ 升级说明

- **后端需重启**：启动时会自动为老库补 `turn_id` 列（失败则降级为不按轮展示，不影响对话）。
- **桌面端需重新打包 / 重新安装**：安装包内嵌的 jar 已更新（新增接口与 DDL）。
- **存量会话**：v3.0.9 及更早产生的成本记录没有 `turn_id`，历史消息下方不会出现「本轮」用量，
  但会话级汇总（输入区底部）仍会包含它们。
- 无配置项变更，无需迁移 `application.yml`。

---

## [3.0.9] - 2026-11-13（2026-11-14 重新构建）

> 成本治理 + 长任务体验双主线版：四项成本/上下文治理（上下文模式三档、思考档位归一、能力声明配置化、Token 成本看板）+
> 一项架构级执行模型改造（长耗时命令后台化，编译/装依赖/下载不再被超时砍断）+
> 真终端 PTY（Electron 端从「模拟终端」升级为真实 PTY）+ 两个用户可感知问题修复（下载无法取消、v3 登录态失效）+ 工具合并瘦身。
> 后端 + 两套前端 + Electron 均有改动，**需重启后端**；桌面端需重新打包（新增 node-pty 原生依赖）。
>
> ⚠️ **2026-11-14 重新构建**：修复本版引入的 **thinking 模式 400 回归**
> （`The reasoning_content in the thinking mode must be passed back to the API.`）—— 任意上下文模式
> （full / balanced / compact）下只要触发工具调用，续跑请求即失败，新建会话亦无法规避；详见下方「紧急修复」小节。
> 安装包已按修复后代码重新产出，**版本号保持 3.0.9**，请下载本页最新资产。

### 🐛 紧急修复：thinking 模式 reasoning_content 缺失导致 400

- **现象**：v3.0.9 起，DeepSeek thinking 模式下只要模型发起工具调用（`tool_calls`），
  续跑请求即返回 400：`The reasoning_content in the thinking mode must be passed back to the API.`；
  切换 full / compact 模式、新建会话均无法规避。
- **根因（三层叠加，解释了「切模式 / 换 UI / 新窗口 / 关思考都不管用」）**：
  1. **认知错误**：v3.0.9 依据「官方文档称该字段属 Beta、仅用于 Chat Prefix Completion」判定
     「普通多轮无需回传」，于是 `balanced` 直接**不下发该字段**。但 DeepSeek 对该字段是**强校验**：
     任一 assistant 消息缺少 `reasoning_content` 即 400 —— **且不看思考开关**，因为模型本身是思考模型。
  2. **逻辑错误**：原判定写成 `reasoning != null && !reasoning.isEmpty() && !strip`（**与**关系），
     因此即使 `full` 模式，只要某轮模型没返回思考内容（长工具链后段模型常只返回裸 `tool_call`），
     字段依旧被跳过 → 同样 400；`compact` 模式更是直接 `remove("reasoning_content")` 无条件删除 →
     必然复发。
  3. **关闭思考场景必炸**：关闭思考时模型天然产不出思考内容，字段永远是空的。
     v3.0.8 靠「回传历史 reasoning」还能给字段兜住，v3.0.9 一旦剥离就露馅；
     新会话没有历史可回传，于是「新旧会话、开关思考、切换模式」四种组合全部报错。
- **修复（关键认知：字段必存在，只有「值」可优化）**：
  - 新增 `util/ReasoningPassback` 全局收口回传规则：**字段始终下发**，只按场景决定值 ——
    本轮工具循环内用**真实思考内容**（保持思维链连续），历史消息按模式取
    **真实值（full）/ 空串占位（balanced、compact）**。
  - 实测与业界实现一致：**空串可通过校验**，token 成本仅 3~5 个，比回传整段思考链便宜三个数量级。
  - `ContextBuilder` 历史组装与 `compactHistoryMessages` 改为「置空不删字段」。
  - `DeepSeekServiceImpl` 6 处、`AgentForkManager` 1 处工具循环消息统一改走 `ReasoningPassback`。
  - **发送出口兜底（本次真正生效的关键）**：`LLMClient` 新增
    `ensureReasoningContent(requestBody)`，`AbstractLLMClient` 实现为「按 Provider 能力补齐空串、
    copy-on-write 不覆盖真实值」。DeepSeek / MiniMax / Qwen / Volcengine / MiMo 开启；
    OpenAI 官方 / Anthropic / Ollama 不注入未知字段。
    > ⚠️ 踩坑点：主链路与工具循环续跑都是 `webClient.post().bodyValue(requestBody)` **直接发送**，
    > **不经过** `buildRequestBody` / `streamChat`。只把兜底挂在适配器基类上等于没生效，
    > 必须在 `DeepSeekServiceImpl` 的两处真实发送点显式调用（无工具路径 + 工具循环 `handleStreamingPhase`）。
  - `ContextBuilder` 返回前增加兜底扫描：压缩 / 裁剪 / 摘要化等路径漏写也不会再触发 400。
  - `LLMErrorFormatter` 对含 `reasoning_content` 的 400 给出精准提示（不再笼统显示「请求体格式错误」）。
- **验证**：`ReasoningPassbackTest`（28 项断言）+ `ReasoningPaddingTest`（25 项断言）全绿；
  `mvn compile` 通过。

### 🧩 上下文模式三档（新增）

- **背景**：此前上下文治理只有「是否剔除历史 reasoning」一个布尔开关，无法在「省 token」与「保前缀缓存」之间取舍——粗暴压缩历史会让前缀缓存 O(历史) 全量失效（实测缓存命中 98% 时，压缩带来的回本周期长达 100~150 轮）。
- **新机制**：`ContextMode` 枚举三档——`full`（全量，调试用）/ `balanced`（默认：只剔 reasoning，工具结果原样保留）/ `compact`（激进：摘要工具结果，会致一次缓存失效，适合超长会话）。
- **关键设计**：`balanced` 在**构建阶段就不写 reasoning**，而非事后裁剪——前缀天然稳定，每轮零额外失效；`compact` 才改写工具结果（明确告知会触发一次缓存重建）。
- **实现**：`ContextBuilder` 按模式分流；`DeepSeekServiceImpl` / `AgentForkManager` / `CompactionService` 统一走枚举；`DeepSeekConfig.resolveContextMode()` 兼容旧的 `stripHistoryReasoning` 配置（自动映射到 full / balanced），老配置无需迁移。

### 💰 Token 成本可观测（新增）

- **背景**：此前只有「感觉费 token」，没有任何量化依据——不知道钱花在哪个模型、哪类任务、输入还是输出。
- **新机制**：`llm_token_usage` 表记录每次调用的 prompt / completion / cached / reasoning token，配合 `llm.pricing` 计价配置算出金额；两套前端各增「成本看板」页（按月/按模型/按会话聚合）。
- **采集精度**：SSE 采集点放在 `doOnNext`（**避开 `takeWhile` 截断**，否则末尾 usage 帧会被吞），落库放在 `doFinally`（正常结束/异常/取消都能落账）。
- **配置化计价**：`TokenPricingConfig` 管理各模型单价（含缓存命中价），新增模型只改 `application.yml`。
- **实测结论**：缓存命中率 98% 时，缓存命中单价仅 0.025 元/百万，只占总成本约 13%——真正的成本大头在**输出侧**（reasoning 双重计费 9 元/百万）与**新增侧**（工具结果体积），据此定下了本版的方向。

### 🧠 思考档位统一归一化（修复 + 重构）

- **真 Bug**：MiniMax 适配器把 `thinking_low` 误判为 disabled——`startsWith("thinking")` 粗判 + 大小写敏感的档位匹配，导致低档位思考被静默关闭。
- **根因**：各适配器各自解析档位字符串，每新增一档就得改一批适配器，漏一个就是静默降级。
- **重构**：`AbstractLLMClient.normalizeThinkingMode()` 统一归一为 `none / low / medium / high / max` 五档，8 个适配器（DeepSeek / MiniMax / Gpt / Anthropic / MiMo / Qwen / Volcengine / Ollama）只处理规范值；未知档位回退到 `medium` 并 WARN，不再静默变 disabled。

### ⚙️ 模型能力声明配置化（重构）

- **根因**：推理模型前缀、effort 支持、输出上限、视觉能力此前硬编码在 `GptClient` / `OpenAIClient` / `FileVisionService` 里，新增模型必须改代码发版。
- **重构**：新增 `ModelCapabilityRules` + `ModelCapabilityConfig`，`llm.model-capabilities` 配置推理模型前缀（含 `gpt-6`）、`effort-none/minimal` 支持、输出 token 上限、视觉能力规则；三处调用方改为查规则表。
- **收益**：新增模型只改 `application.yml`，不动代码。

### 🔒 前缀缓存保护（新增）

- **背景**：DeepSeek 前缀缓存命中价仅为未命中的 1/40，但**任何 system 或 tools 定义的变化都会让整个前缀失效**——这类回退没有报错、只有账单变贵，极难察觉。
- **新机制**：`ContextFingerprint` 在每轮请求前比对 `system + tools` 的哈希指纹，一旦变化立即 WARN 并打印差异摘要，把「静默变贵」变成「日志可见」。

### 🧰 工具定义瘦身（重构）

- **GitTool**：`git_status` / `git_diff` / `git_log` / `git_add` / `git_commit` / `git_push` 六个工具合并为 `git`（按 action 分发，纯委托不改行为），`normalizeToolNames()` 兼容旧工具名，历史会话与自定义 Agent 无需迁移。
- **DesktopTool**：`screenshot` + `desktop_control` 合并为 `desktop`（2→1）。
- **收益**：工具定义（每轮都进 system prompt）体积下降，且不与缓存前缀打架。
- **配套**：`ToolExecutor.validateRequiredParams()` 必填参数前置校验（缺参直接返回可读错误，不再把参数错误当业务异常烧一轮 token）；系统提示词新增 15 行「工具选择边界表」，明确同类工具的分工。

### 🖥 真终端 PTY（新增，Electron）

- **背景**：此前终端是「模拟终端」——每次回车都走一次 `/project/exec` 同步 HTTP，无法跑交互式程序（vim / top / 脚手架向导），输出靠轮询拼接。
- **新机制**：`electron/pty-manager.js` 基于 `node-pty` 实现真实伪终端（会话池上限 8、create / write / resize / kill 全生命周期、**输出只回推创建者**避免多窗口串流、渲染进程销毁自动回收、cwd 路径 clamp 校验）。
- **链路**：`preload.js` 暴露 `electronAPI.pty`；`main.js` 接入 `initPtyManager()` 并在 `before-quit` 调 `disposeAllSessions()`（否则残留 shell 会拖住退出）；`package.json` 补 `node-pty` 依赖 + `files` + `asarUnpack`（原生模块不能进 asar）。
- **前端**：两套 `TerminalPanel.vue` 双模式——Electron 走 PTY（含 `fit` 同步 resize、切目录 kill 重开、退出后按键重连），浏览器降级回 `/project/exec`（PTY 不可用不白屏）。
- **验证**：Electron 33 实测 `PTY_RESULT:OK pid=9980`；`node-pty` 1.1.0 走 N-API，**无需 electron-rebuild**。
- **注意**：`node-pty` 自带 win32 / darwin prebuilds，**无 linux prebuild**——Linux 打包机需具备 node-gyp 工具链。

### ⏳ 长耗时命令后台化（新增，执行模型改造）

- **背景**：`command(action=exec)` 此前是「同步阻塞直到超时被杀」——`mvn package` 这类命令默认 120s 上限，跑到第 2 分钟被强制终止，**前面几分钟的依赖下载/编译全部白费**；期间整个 Agent 停摆，模型不能读文件、不能分析代码；失败后只能从头再跑一次。
- **新执行模型**：exec 启动进程后**前台最多等 20 秒**（编译/依赖/构建类命令识别为 10 秒），超时**不杀进程**，转后台任务继续跑，立刻把控制权还给模型：
  ```
  命令耗时超过 10 秒，已转后台继续执行（进程不会中断）
  任务 ID：7　已运行：10s　状态：运行中
  当前输出（最后 15 行）：...
  【下一步】logs 看进度 / wait 阻塞等 / stop 中止
  ```
- **新增 `action=wait`**：阻塞等待任务结束（默认 300s / 最大 600s），结束返回完整输出 + 退出码，未结束返回尾部并可再次 wait——长构建可分多段等，中间穿插别的活。
- **去重保护**：同工作目录 + 同命令已在运行时不重复启动，直接返回「已在运行（任务 #N，已运行 45s），不要重复执行」——否则模型会重复下发，两个 mvn 抢 `.m2` 锁 / 爆内存 / 产物互相覆盖。
- **任务池分离**：一次性长任务（上限 10）与长期服务（上限 5）分开计数，20 分钟的 mvn 不再占掉 `npm run dev` 的槽位。
- **输出治理**：转后台只给尾部 15 行；`logs` 默认尾部 50 行（`tail=0` 取全量）；**失败时自动抽取关键错误行**（`[ERROR]` / `Caused by` / `BUILD FAILURE` / `npm ERR` 等）再附尾部 30 行——避免 1MB 截断恰好切掉中间的关键报错。
- **结果可回看**：任务结束后输出**保留 30 分钟**（原为 5 分钟，且会被 `cleanupFinishedServices()` 直接删掉），期间随时可 logs / wait 回看。
- **可回退**：`command.exec.background-after-seconds`（默认 20）设为 `0` 或负数即完整回退旧的「同步阻塞 + 超时终止」行为。
- **配套**：`CommandTool.getDescription()` 重写（讲清「转后台不是失败」「不要重复执行」「用 wait/logs 跟进」）；系统提示词新增《长耗时命令（编译/装依赖/下载/构建）》7 条规则。
- **验证**：`CommandToolBackgroundTest` 13 项断言全绿（短命令零变化 / 长命令转后台不杀进程 / 去重拦截 / wait 拿到退出码 / list 可见）。

### 🖱 下载无法取消（修复）

- **现象**：点击「取消下载」后 UI 显示已取消，但后台仍在重试下载，重试耗尽后才真正停下——期间网络与磁盘持续被占用。
- **真因**：`update-manager.js` 的取消只是置了一个标记，`for` 重试循环从不检查它，只有全部重试失败后才退出。
- **修复**：引入 `cancelRequested` 令牌 + `CANCELLED` 错误码，重试循环每轮先检查令牌、命中立即终止且**不再重试**；`VersionCard.vue` 把「成功 / 失败 / 已取消」三终态分开提示（此前取消被渲染成失败）；经典版 `SystemSettingView.vue` 同步补 `cancelled` 分支与 loading 兜底。

### 🔐 v3 登录态失效（修复）

- **现象**：v3 在 token 被服务端吊销后，页面仍停留在业务界面，接口持续 401 但没有任何跳转。
- **真因**：`http-client.ts` 的 `fireUnauthorized()` 依赖外部注册的 handler，handler 尚未注册（如页面初始化早期）时直接 return，401 被静默吞掉；且路由 `afterEach` 没有兜底复查。
- **修复**：`fireUnauthorized` 在 handler 缺失时改为 `location.hash` 兜底跳转登录；`router/index.ts` 的 `afterEach` 增加漏网校验（`isTokenRevoked()` 仍为真且处在业务页则强制回登录）。

### 🏗️ CI 构建失败（修复）

- **现象**：v3.0.9 推送 tag 后 `build-windows` 与两个 `build-macos` job 均在「Electron 打包」步骤失败（`build-linux` 正常），`create-release` 被跳过，没有产出任何安装包。
- **真因**：`electron-builder` 默认开启 `npmRebuild`，会对生产依赖里的原生模块执行 `@electron/rebuild`。本轮新增的 `node-pty` 因此被 `node-gyp` 强制重编译，而构建机没有可用的 Visual Studio / 编译链，直接失败：
  `preparing moduleName=node-pty arch=x64` → `Error: Could not find any Visual Studio installation to use` → `node-gyp failed to rebuild '.../node_modules/node-pty'`。
- **修复**：`electron/package.json` 的 `build` 字段新增 `"npmRebuild": false`。`node-pty` 1.1.0 基于 N-API（ABI 跨 Electron 版本稳定），且自带 `prebuilds/win32-x64`、`prebuilds/win32-arm64`、`prebuilds/darwin-x64`、`prebuilds/darwin-arm64` 预编译产物，**无需针对 Electron 重建**；Linux 无 prebuild，仍由 `npm install` 阶段的 node-gyp 就地编译。
- **加固**：workflow 的 Linux 依赖步骤显式安装 `build-essential` + `python3`（node-pty 无 linux prebuild，必须依赖本机编译工具链）；Windows / macOS 打包步骤改为 `set -o pipefail` + `tee` 落日志，并新增 `if: failure()` 的日志 artifact 上传——GitHub Actions 的日志页未登录不可见，避免后续排查再次受阻。
- **验证**：把 v3.0.9 tag 干净克隆到临时目录，补入 Maven 产物与 jlink JRE 后按 CI 原命令复跑：日志显示 `skipped dependencies rebuild  reason=npmRebuild is set to false`，成功产出 `CodeCraft Setup 3.0.9.exe`，且 `app.asar.unpacked/node_modules/node-pty/prebuilds/win32-x64/pty.node` 已正确解包。

### 🔢 版本号同步

- 后端：`3.0.8` → `3.0.9`（`pom.xml`，产物 `code-craft-3.0.9.jar`）
- 经典版前端：`3.0.8` → `3.0.9`（`frontend/package.json` + lock）
- v3 前端：`3.0.8` → `3.0.9`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.9` / `code-craft-3.0.9.jar`
- MCP Server 握手版本：`3.0.8` → `3.0.9`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注与更新日期（内容同步本轮变更）、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例，统一到 v3.0.9

### ⬆️ 升级说明

- **含后端改动**：需重启后端服务（上下文构建、LLM 适配器、工具层、成本采集均有变更）；两套前端 dev 模式热更新即生效，打包版需重新构建。
- **新增数据库表**：`llm_token_usage`（`schema.sql` 已含建表语句，启动自动创建）；`sys_menu` 新增成本看板菜单（id=19）。
- **桌面端需重新打包**：新增 `node-pty` 原生依赖并配置了 `asarUnpack`，旧安装包不包含该模块；Electron 33 + node-pty 1.1.0（N-API）无需 electron-rebuild。
- **配置项变更**（全部有默认值，不配也能跑）：
  - `deepseek.context-mode`：`full` / `balanced`（默认）/ `compact`；旧 `stripHistoryReasoning` 自动映射
  - `llm.pricing.*`：各模型单价（含缓存命中价）
  - `llm.model-capabilities.*`：推理模型前缀、effort 支持、输出上限、视觉能力
  - `command.exec.background-after-seconds`（默认 20）/ `background-after-build-seconds`（默认 10）：设为 `0` 可回退旧的超时终止行为
- **行为变化提醒**：`command(action=exec)` 超时**不再杀进程**，而是转后台；`exec` 的 `timeout` 参数语义改为「仅对 wait 生效」。依赖「超时即中止」的脚本请显式改用 `command action=stop`。

---

## [3.0.8] - 2026-11-11

> 修复与自动化版：四个用户可感知的问题修复（v3 切换供应商无效、v3 新会话附件失效、会话列表不按活跃排序、任务清单编号跨轮续号）+
> 一项自动化增强（项目知识库任务结束自动维护，`.codecraft/` 从「要模型主动建」变为「写盘任务结束自动建/更新」）。
> 后端 + v3 前端改动，需重启后端生效；v3 前端打包版需重新构建。

### 🔧 v3 切换模型供应商无效（修复）

- **现象与真因**：v3 聊天页切换 Provider 后，请求仍发往旧端点（DeepSeek 报 `The supported API model names are deepseek-flash, deepseek-v4-pro, but you passed GLM-5.3-Flash`）——模型名切过去了、端点没切。根因是「前端只写 code、后端只认 id」的字段错位：v3 的 `onChatModelApply` 应用时只写回 `providerCode` 漏传 `providerId`，写回成功后请求不再携带动态 code，后端 `DeepSeekServiceImpl` 解析链的 Agent 绑定层**只认 `providerId`**，于是按残留的旧 providerId 选中旧端点、配上新模型名。
- **修复一（前端）**：`frontend-v3/src/App.vue` 的 `onChatModelApply` 按 code 反查 Provider id，与 `providerCode` 成对写回（对齐经典版 `saveRuntime` 与 `onAgentSave` 的既有约定）。
- **修复二（写入侧）**：`AgentConfigServiceImpl.updateRuntime()` 收到 `providerCode` 时以它为语义源同步 `providerId`——只传 code 按 code 反查 id（查不到清空绑定），空串视为「跟随默认」清空 providerId，从根上杜绝两字段错位。
- **修复三（读取侧兜底）**：`DeepSeekServiceImpl` Agent 绑定解析改为 **providerCode 优先（须已启用）> providerId > 第一个可用**——code 是 UI 每次切换都写的语义源，优先按 code 选型可自动纠正历史脏数据，此前切换「失败」的 Agent 无需重新配置即自愈。

### 🖼 v3 新会话输入框附件失效（修复）

- **现象**：新会话页面上传文件无任何反馈、粘贴截图完全无效；但会话进行中一切正常。
- **真因**：`ChatView.vue` 存在两个 `ChatComposer` 实例（空状态分支 / 会话中分支），空状态分支漏绑三个绑定——`@paste`（粘贴事件根本到不了处理函数）、`:attachments`（上传成功后附件 chips 永不渲染，看起来像失败）、`@remove-attachment`。上传链路本身（隐藏 file input → Files API）是通的且不依赖会话 id。
- **修复**：空状态 `ChatComposer` 补齐三个绑定，与会话中分支完全对齐；纯模板层修复（props/emits 原本就已声明）。

### 📚 项目知识库任务结束自动维护（新增）

- **背景**：v3.0.7 的设计铁律是「绝不自动创建任何目录」，`.codecraft/` 完全依赖模型显式调用 `project_map action=bootstrap`——而系统提示写的是「默认不建」，绝大多数任务都不会触发，知识库形同虚设。
- **新机制**：本轮对话出现写类工具（`file_writer` / `execute_sql`）时，工具循环结束后**异步执行一次增量 bootstrap**——`.codecraft/` 不存在则自动创建，已存在则只更新变化模块（幂等：无变化零写入，保留 annotate 手工区）。纯聊天轮次零开销。
- **实现**：`ProjectContextProvider` 新增脏标记（按会话）与 `maintainAfterTask()`（boundedElastic 异步、同 root 防重入、全链路 try-catch 不影响对话）；`DeepSeekServiceImpl` 两处挂钩——工具结果汇聚点 `appendToolResultMessages` 检测写类工具置脏，工具循环结束 defer 触发维护；子 Agent 收集分支因独立会话 ID 不置脏而强制维护一次。
- **开关**：`codecraft.project-context.auto-maintain`（默认开），关闭后回退「仅模型显式调用才落盘」的旧行为。

### 📋 会话列表按最新活跃排序（修复）

- **真因**：`ConversationMapper` 四个列表查询全按 `ORDER BY created_at DESC`（创建时间）——老会话刚聊完也停在创建时的位置；且 v3 前端只在**新建会话首轮**结束后刷新侧栏，老会话每轮结束根本不刷新。
- **修复**：四个查询改为 `ORDER BY updated_at DESC`（每轮对话开始 `ContextBuilder` 都会刷新 updated_at，数据源本就正确）；前端放宽为**每轮对话结束后都刷新**侧栏，最新活跃会话实时置顶（对齐经典版行为）；顺带清理 `wasNewSession` 死变量。

### 🔢 任务清单编号规范（修复）

- **现象**：每轮对话新建任务清单时编号接着上一轮编（T1-T4 → T5-T8 → T9-T11），看似「续上」旧清单。
- **真因**：数据本就按会话隔离、`create` 是整体替换（每轮一个新清单成立），但任务 id 由模型自行填写、工具端不校验——上一轮完成后模型参考上下文里的历史编号接着编。
- **修复**：`TaskManagerTool` 新增 `validateTaskIds` 强制编号恰好为 `T1..Tn` 连续（不缺号、不重号——顺带补上此前缺失的重复 id 校验，重号会导致 `complete` 误标记；乱序允许，分组与依赖才决定顺序），不合规返回带纠正示例的错误引导模型重置 id 与 `depends_on` 后重试；工具描述与参数说明同步注明「每次 create 都是全新清单，编号从 T1 开始」。

### 🔢 版本号同步

- 后端：`3.0.7` → `3.0.8`（`pom.xml`，产物 `code-craft-3.0.8.jar`）
- 经典版前端：`3.0.7` → `3.0.8`（`frontend/package.json` + lock）
- v3 前端：`3.0.7` → `3.0.8`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.8` / `code-craft-3.0.8.jar`
- MCP Server 握手版本：`3.0.7` → `3.0.8`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注与更新日期（内容同步本轮五项变更）、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例，统一到 v3.0.8

### ⬆️ 升级说明

- **含后端改动**：需重启后端服务（`AgentConfigServiceImpl` / `DeepSeekServiceImpl` / `TaskManagerTool` / `ConversationMapper` 均有变更）；v3 前端打包版需重新构建，dev 模式热更新即生效。
- **无数据库结构变更**：`llm_provider` / `agent_config` / `conversation` 表结构不变；此前切换供应商「失败」的 Agent 无需重新配置——providerCode 优先的选型会自动纠正 providerId 残留。
- 项目知识库自动维护默认开启，不想让 AI 自动建库可在 `application.yml` 把 `codecraft.project-context.auto-maintain` 置 `false`。

---

## [3.0.7] - 2026-10-21

> 能力扩张版：三项「让模型真会干活」的能力同时上线 —— 项目知识库（模型能读懂项目结构与团队约定）、
> 浏览器自动化（模型能真的操作网页，而不只是截屏猜坐标）、踩坑经验检索重构（踩过的坑真能被召回）。
> 工具总数 27 → 29，新增 `project_map` 与 `browser` 两个工具，含后端、Electron 主进程与两套前端改动，
> 需覆盖安装并让后端随客户端一起重启。

### 🗺 项目知识库 .codecraft/（新增）

- **解决的问题**：模型进新项目要从零 grep 摸索「代码在哪、这模块干什么」，十几轮工具调用才能定位；团队约定（构建命令、禁区）散落在对话里，换会话就丢。
- **目录契约**：项目根新增 `.codecraft/`，只有 4 类文件 —— `INDEX.md`（模块索引，给人看）、`map/<slug>.md`（模块详情：职责 + 代表符号 + 依赖方）、`rules.md`（团队约定，key-value 条目）、`.state.json`（机读状态：git head、文件指纹、stale 标记、规则命中数）。整目录进 `.gitignore`，定位为**本地会话加速层**，不产生 diff 噪音。
- **双模式自适应**：代码文件占比 ≥10% 走**代码模式**（按文件数阈值聚类出模块，抽模块内代表符号）；低于 10% 走**文档模式**（按 Markdown 标题层级输出文件清单 + 章节），纯需求 / 文档目录同样能建库。
- **5 个动作**：`project_map` 提供 `status`（HEAD 变了没、哪些模块 stale）/ `bootstrap`（建库或增量重建）/ `read`（按模块或关键词取详情）/ `annotate`（模型给模块写一句话职责）/ `rule`（团队约定的增删改查）。
- **增量重建**：二次 `bootstrap` 先比对文件指纹，**无变化零写入**（不重写 map / INDEX / state，避免在 Git 仓库里刷无意义 diff）；有变化只重建 stale 模块（文件数变化 / mtime 更新 / 新增 / 详情缺失），复用旧模块状态，并清理已消失模块的详情文件。
- **3 个注入点**（统一在 `ProjectContextProvider`，只读、绝不自动建目录）：① 会话常驻摘要 ≤1100 字符（技术栈 + 构建命令 + 模块目录表）；② 写文件成功后按所属模块追加 ≤120 字符提示；③ 技能加载时追加 `skill.*` 项目专属规则 ≤800 字符。
- **规则有闸门**：key 前缀白名单 16 类（`build.` / `style.` / `arch.` / `avoid.` / `flow.` / `domain.` / `link.` / `know.` / `risk.` / `test.` / `deploy.` / `ops.` / `req.` / `doc.` / `skill.`），非白名单拒写；单条 ≤400 字符、活跃规则 ≤60 条；`update` 不传 `evidence` 时自动沿用旧证据、命中数不清零。
- **实测**（CodeCraft 自身 718 个文件）：聚出 30 个模块，常驻摘要 669 字符，全量建库 2.7s；文档模式 4 篇需求文档 253ms 出清单。19/19 验证用例通过（首次建库、二次零写入且 mtime 全未变、改 1 个文件只重建 1 个模块、annotate 语义在增量后保留、规则证据与命中数保留、技能规则按预算截断）。

### 🌐 浏览器自动化 browser（新增）

- **补齐能力断层**：原有 `screen_capture` / `desktop_control` 是 AWT Robot 像素级操作（截图 + 猜坐标），`web_fetch` / `web_search` 只读正文，三者之间缺「DOM 语义级」这一层 —— 网页交互只能靠数格子点坐标。
- **驱动通道**：新增 `electron/browser-bridge.js`（约 900 行），在 Electron 主进程起一个只绑 `127.0.0.1` 的 HTTP 服务，把 Java 侧的 `{method, params}` 直接转发给 `webContents.debugger.sendCommand`。**这是关键取舍**：`webContents.debugger` 本身就是 CDP 客户端，Java 侧只需一个 HTTP 转发，不必自己实现 WebSocket（省约 300 行）；也不引入 Playwright / Selenium —— 那要额外下载浏览器，与 214MB 安装包的体积约束冲突。
- **握手发现**：bridge 启动后写 `<userData>/runtime/browser-bridge.json`（port + token + pid），Java 侧按三级候选探测（`-Dapp.userdata`、其父目录、项目根），请求带 `x-cc-token` 鉴权；`BrowserBridgeClient` 对回环地址强制 `NO_PROXY`（否则全局代理会把 `127.0.0.1` 请求吞掉）。
- **19 个动作**：`open` / `navigate` / `snapshot` / `click` / `fill` / `select` / `press` / `hover` / `scroll` / `wait` / `screenshot` / `console` / `eval` / `tab` / `show` / `hide` / `close` / `status` / `list`。
- **`snapshot` 是省 token 的核心**：不返回 HTML，而是注入采集脚本（`resources/browser/snapshot.js`，约 435 行）输出紧凑文本，按「可交互 + 可见 + 有语义文本」过滤，通常 20~60 个元素 + `e1..eN` 引用号 —— 比截图省一个数量级，模型也不用猜坐标。
- **穿透与降级**：递归遍历 open shadowRoot（4 层）与同源 iframe（3 层），iframe 内元素标 `[iframe内]`，坐标按执行时的 `frameElement` **动态**累加（用快照旧值会点偏，因为点击前会滚动宿主）；跨域 iframe 读不到内部 DOM，则把 iframe 本身作为占位元素输出，支持 `click ref=e5 rx=0.7 ry=0.3` 按比例点进去。
- **真实事件而非模拟赋值**：`click` 走 `Input.dispatchMouseEvent` 两段式（先 `scrollIntoViewIfNeeded`，失败回退 `el.click()`）；`fill` 走 `focus` + `select` + `Input.insertText` 三段式，校验 `value` 不符再回退原生 setter + `input` / `change` 事件；`press` 用 `dispatchKeyEvent` 而非 `insertText`（后者不触发 keydown，站点收不到回车提交）。
- **多标签**：同一会话下每个标签是一个独立窗口、共享同一 session partition（登录态按项目根走），`/cdp` `/show` `/close` `/events` 均支持 `tabId`；事件游标按 `conversationId::tabId` 隔离，否则新标签的报错会被旧标签的游标整段吞掉。
- **权限与安全**：新增 `OperationCategory.BROWSER`，`@ToolPermission(highRisk = true)`，首次授权后按会话级「全部同意」免打扰；`snapshot` / `status` / `list` / `console` / `wait` / `screenshot` 与 `tab op=list` 走 `SideEffectFreePreflight` 免授权。安全兜底保留 5 条：密码框值恒输出 `***`、只放行 http/https（`file:` 能绕开 `PathSecurityChecker`）、下载默认 deny、`eval` 默认拒绝需显式开启、全量审计。

### 🖥 浏览器状态可视化（两套前端）

- 新增 `BrowserSessionController` 三个接口：`GET /api/browser/sessions`（标签列表 + 活跃标签 + 可用性）、`POST .../show`（显示 / 隐藏）、`POST .../close`（单关或全关）；bridge 不可用时返回 `available=false` 而不报错。
- v3：聊天页顶栏新增地球图标入口（仅有标签时渲染 —— 常驻空按钮会让人以为功能坏了）+ 下拉面板（标签列表 / 显示 / 关闭 / 全部关闭）。
- 经典版：聊天区顶部新增 `.ai-browser-bar` 状态条 + 展开面板，走普通流布局不遮挡消息，含暗色主题适配。
- 轮询策略：4 秒一次，仅在本会话有标签时运行，标签归零即停，非 `/chat` 路由跳过；`tool_call_start` 出现 `browser` 时立即刷新一次，不等下一次轮询。

### 🔎 踩坑经验检索重构

- **先体检再动手**：通读整条链路（`doSearch` → 精确码 / 模糊召回 → 参数过滤 → 排序 → 输出）后定位到 4 个结构性缺陷，而不是按清单逐点修补。
- **缺陷 1：环境兼容分压过相关度**。原 `sortByEnvCompat` 把环境兼容（3 档离散分）当最终排序键，一条「同环境但完全不相关」的经验能压掉「异环境但高度相关」的经验。改为**加权总分**：错误码精确 3.0 / 参数一致 2.0 / 相关度 2.5 / 环境兼容 0.8 / 历史有效率 0.5 / 本项目 0.4 / 新鲜度 0.3 / 命中量 0.2 —— 环境从「一票否决」降为轻量加分。
- **缺陷 2：五字段平权、无词频抑制**。原 `countMatchedWords` 对 symptom / root_cause / solution / keywords / goal 一视同仁，`失败` `error` 这类高频词能把无关条目拉上来。改为**字段权重 × IDF × 覆盖率**：symptom 3.0 / keywords 2.5 / goal 2.0 / root_cause 1.5 / solution 1.0；IDF 用**候选集内部统计**（候选通常 1~20 条，零额外 SQL，压制效果与全库 IDF 同量级）。
- **缺陷 3：查询侧无同义扩展**。中文描述查英文经验（「端口占用」vs `address already in use`）直接漏召。新增 `QueryAliasExpander` + `application.yml` 约 50 组人工白名单别名，在拆词后做查询侧扩展；用人工表而非 LLM 生成，是为了同一查询每次扩展出同一批词，可复现、可 A/B。
- **缺陷 4：精确码命中即短路**。命中 1 条就停，结果数不足 Top3 也不再补。改为命中数 < 3 时用 symptom 前 N 词补跑模糊，按 id 合并去重。
- **可解释性**：`LessonRanker` 输出 `reasons`，每条结果附「为何召回」（最多 4 项，如「错误码精确命中」「symptom 命中 3 个词」「参数一致」），让模型能判断这条经验到底适不适用。
- **可回滚**：`lesson.ranker.enabled` / `lesson.query-alias.enabled` 两个开关关闭后行为与改造前完全等价。
- **实测**：对照集排序由 `[502, 503, 501]` 变为 `[501, 502, 503]`；20 条候选排序 < 3ms、200 条 < 30ms、20 条 × 6 万字解法 < 20ms；30/30 验证用例通过。

### 🧩 工具注册与提示词

- 工具总数 27 → 29：新增 `project_map`（`@ToolPermission(category = READ, isPathSensitive = true)`）与 `browser`（`BROWSER` / `highRisk`）；`OperationCategory` 新增 `BROWSER`，`ToolRegistryController` 补中文分类标签。
- `application.yml` 新增两块配置：`codecraft.project-context.*`（约 30 项：注入预算 / 扫描限制 / 模块划分阈值 / 注入开关）与 `codecraft.browser.*`（域名白名单 / 视口 / 超时 / 截图 / 控制台事件上限）。
- `prompts/code_agent_prompt.txt` 新增「项目知识库」「浏览器自动化」两段及对应工具白名单，`deepseek.tool-groups` 同步加 `project_map` / `browser`；经验检索段补「为何召回必须读」的约定。
- `docs/TOOL_SYSTEM.md` 新增 8.6 浏览器自动化、8.7 项目知识库、8.5.4 经验排序三节；`docs/LESSON_GROWTH_OPTIMIZATION.md` 新增 5.5.4 节；README / ARCHITECTURE / MCP_SYSTEM / BUILD_AND_RUN 的工具数量与目录树同步更新。

### 🩹 审查阶段修正

- `BrowserBridgeClient.handshakeCandidates()` 从 2 个候选扩到 3 个（补 `-Dapp.userdata` 父目录），修掉 dev 模式下 bridge 写 `<项目根>/runtime/`、Java 却找 `<target>/runtime/` 的路径不一致；打包模式零回归。
- `ProjectMapService.rule()` 的 `update` 分支新增 `evidenceGiven` / `evidenceInherited` 判定，修掉「模型自己填了 evidence 也提示沿用原证据」的错误文案。
- `ProjectMapTool` 的 `module` / `op` 参数描述纠正为实际必填关系；`BrowserTool` 的 `ref` 描述改为「click / fill / select / hover 必填，scroll 可选」。
- `application.yml` 补 `budget-doc-list` 与 `doc-mode-code-ratio` 两个漏声明的配置项；握手文件注释补 dev / 打包双路径与 Java 三级探测顺序。

### 🔢 版本号同步

- 后端：`3.0.6` → `3.0.7`（`pom.xml`，产物 `code-craft-3.0.7.jar`）
- 经典版前端：`3.0.6` → `3.0.7`（`frontend/package.json` + lock）
- v3 前端：`3.0.6` → `3.0.7`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.7` / `code-craft-3.0.7.jar`
- MCP Server 握手版本：`3.0.6` → `3.0.7`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注与更新日期、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例，统一到 v3.0.7

### ⬆️ 升级说明

- 本版**含后端与 Electron 主进程改动**：仅替换前端静态文件不够，需覆盖安装；安装后请**完全退出客户端再启动**（`Ctrl+R` 加载不到 `browser-bridge.js`），并让后端随客户端一起重启。
- 升级后首次使用 `browser` 工具会自动拉起受控浏览器窗口；若 `action=status` 报「未检测到客户端」，说明当前是纯 Web 访问，或后端未随之重启。
- 项目知识库**不会自动创建**：需模型在任务中主动调用 `project_map action=bootstrap`（也可以直接在对话里说「先把项目索引建一下」）。建库后 `.codecraft/` 出现在项目根，已默认 gitignore。
- 经验检索的两个开关默认开启；若排序异常，可在 `application.yml` 把 `lesson.ranker.enabled` / `lesson.query-alias.enabled` 置 `false` 回退旧行为。

## [3.0.6] - 2026-10-20

> 稳定版：把三个「坏起来很难受」的缺陷修掉（登录过期却不跳登录页、技能命中标签显示字面 `xxx`、聊天正文层次感缺失），
> 并新增全站统一动效层 `motion.css`，让 v3 的动效回到旧版水准且可集中调参。纯前端改动，无后端逻辑与数据库变更。

### 🔐 登录过期不跳登录页（修复）

- **真因是两层叠加**：① `getStoredToken()` 在自身 token 为空时会回退读经典版（v2）的 `localStorage.user.token` —— 两版共用同一 `origin`（`http://localhost:8084`），`clearAuthToken()` 只清了 `codecraft.token`，路由守卫 `hasToken()` 又读到旧 token，把用户从 `/login` 弹回 `/chat`，形成死循环；② `router.replace()` 在并发导航被取消时是 **resolve 一个 `NavigationFailure`** 而非 reject，原来的 `.catch()` 根本接不到。
- **判废标记**：`http-client.ts` 新增 `codecraft.token.revoked` 标记与内存副本 `revokedToken`，`clearAuthToken()` 写入、`setAuthToken(非空)` 清除；`getStoredToken()` / `readLegacyToken()` 一旦判废直接返回空串，彻底斩断跨版本兜底读取。标记写 `localStorage` 而非仅内存，刷新页面后依然生效。
- **导航兜底**：`router/index.ts` 的未授权回调改为 `router.replace(target).then(failure => { if (failure) fallback() }).catch(fallback)`，`fallback()` 直接改 `window.location.hash`；`notifyUnauthorized()` 在 handler 尚未注册时也走 hash 兜底。另加 800ms 去重，避免并发 401 连发多次跳转。
- **主动触发**：`App.vue` 的 `consumeChatStream` catch 命中 `HTTP 401` / `登录已过期` 时主动调用 `notifyUnauthorized()`，不再只是静默中断。

### 🏷 技能命中标签显示字面 xxx（修复）

- **真因**：`parseSkillHitFromToolOutput()` 对所有工具输出无条件扫正则，而本项目源码、文档里到处是示例文本 `【技能详情】xxx (ID:12)`。AI 读源码 / 文档时被误判成真实命中，标签就显示成了 `xxx`。
- **四道闸门**：① 新增 `isPlausibleSkillName()` 白名单校验，挡掉 `xxx` / `技能名` / `示例` / 文件名 / 路径 / 代码片段，放行 `#数字` 形式；② `parseSkillHitFromToolOutput` 改用行首锚定正则 `LINE_RE`（`^【技能详情】...$`，兼容全角括号与截断），不再全文任意位置命中；③ 调用侧先按 `tr.toolName` 过滤（为空或 `skill` 才解析）；④ 展示层 `ChatMessage.vue` 再兜底过滤一次。
- **配套**：`parseSkillHitsFromSummaries` 同样加白名单校验；`chat-mapper.ts` 的 `skillTexts` 先按工具名过滤再 `collectSkillHits`。

### 🎨 聊天正文层次感对齐旧版

- `.cc-md` 正文 `color` 由 `--text-1` 改为 `--text-2`，`h1`~`h6`、`strong`、`em` 提亮到 `--text-1`，恢复旧版「标题近白、正文白灰」的层次。
- 段落间距 `--sp-3` → `--sp-2`，`li::marker` 由 `--text-3` 提到 `--text-2`；引用块左边框改为 accent 55% 混合色，引用内 `strong` 提亮。
- 表格表头 `color: --text-1` + `font-weight: 700` + `--border-strong` 下边框；行内 `code` 去掉 1px 边框，暗色下底色 `--border-strong`、文字 `#b7a6ff`。
- 用户气泡正文改 `--text-1`，并新增 `.cc-msg-me__bubble .cc-md / strong / h1..h4` 全量提亮；新增 `.cc-msg-ai__name`（`--text-2` / 600）与 `.cc-msg-ai__status`（`--text-3`），替换 `ChatMessage.vue` 里原先的内联 style。

### ✨ 全站动效统一层（新增 motion.css）

- 旧版 `frontend/` 有 28+ 个 `@keyframes`，v3 改造前只有 9 个且散落在 `app.css` 6 个章节，几乎没有页面切换、浮层弹出、卡片入场、hover 反馈。
- 新增 `frontend-v3/assets/motion.css`（约 575 行）作为**全站动画唯一真相源**：§1 动效 Token（`--dur-1..4` = 120/200/260/340ms、`--ease-out` / `--ease-in-out` / `--ease-spring`、`--stagger-step: 26ms`）；§2 22 个统一 `cc-` 前缀的 keyframes 库；§12 一组可复用工具类 `.cc-anim-fade / up / down / pop / rise` 与 `.cc-anim-stagger`（容器级自动错峰前 8 项）。
- `app.css` 原有 9 个 `@keyframes` 全部迁入 `motion.css`（原位置留指针注释），`app.css` 现在 `@keyframes` 数量为 0；两处分散的 `prefers-reduced-motion` 降级块合并到 `motion.css §11`。引入顺序：`tokens.css` → `app.css` → `motion.css`。
- **已挂载**：路由页面淡入上浮 8px（`.cc-chat` 仅淡入不位移，内含 fixed 抽屉避免错位）；侧栏 `grid-template-columns` 260ms 平滑收放；一级导航左滑进、会话列表淡入上浮且前 8 项错峰 26ms；管理页 7 类卡片入场 + 前 6 张错峰 + hover 抬升 2px；12 类列表行淡入；技能命中标签回弹；思考折叠体 / 工具卡展开体 4px 上浮；审批停靠区滑入；附件菜单 / 优化状态条 / 6 处下拉浮层 / 任务面板 / 子 Agent 面板缩放弹出（按触发方向设 `transform-origin`）；灯箱、空状态 logo 浮动 + 主色光晕、下载进度条流光、按钮按下 `scale(.96)`、开关 spring 缓动。
- **刻意不加**：聊天消息项位移动画（虚拟滚动下消息项被复用时动画会反复重播、视觉错位，沿用旧版结论）；列表行 hover 抬升（密集列表视觉噪点）。
- **降级双入口**：`prefers-reduced-motion` 与 `html[data-motion="reduced"]` 统一把时长压到 0.01ms，为后续外观页开关预留钩子。
- **收益**：调手感只需改 `motion.css §1` 的 6 个 token，不必再翻 `app.css` 55 个 section。

### 🔢 版本号同步

- 后端：`3.0.5` → `3.0.6`（`pom.xml`，产物 `code-craft-3.0.6.jar`）
- 经典版前端：`3.0.5` → `3.0.6`（`frontend/package.json` + lock）
- v3 前端：`3.0.5` → `3.0.6`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.6` / `code-craft-3.0.6.jar`
- MCP Server 握手版本：`3.0.5` → `3.0.6`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例统一到 v3.0.6

### ⬆️ 升级说明

- 本版**无后端逻辑变更、无数据库结构变更**，全部为 v3 前端（Vue / CSS）修复与动效增强：覆盖安装后重载窗口（`Ctrl+R`）即可生效。
- 动效若觉得过快 / 过慢，改 `frontend-v3/assets/motion.css` 顶部 §1 的 `--dur-*` 与 `--stagger-step` 即可全局生效。
- 系统「减少动态效果」偏好已自动尊重；也可手动给 `<html>` 加 `data-motion="reduced"` 全局关闭动画。

## [3.0.5] - 2026-10-20

> 细节打磨版：把上一版遗留的四项「看着别扭、点不开」的界面问题逐个修掉 ——
> 会话列表「⋯」菜单终于能点开（含开了窗口背景图的情况），
> 审批 / 询问停靠区不再整行泛黄，暗色模式下停止按钮不再是刺眼纯白，
> 聊天正文换回与旧版一致的字体、字号与行高。纯前端改动，无后端逻辑与数据库变更。

### 🖱 会话「⋯」菜单点不开（修复）

- **两个叠加原因**：① 开启「窗口背景图」后 `.cc-shell.has-bg .cc-sidebar` 的 `backdrop-filter` 会让 `position: fixed` 的后代以侧栏为包含块，菜单坐标错乱后被裁掉；② 列表底部的会话向下展开时会超出视口。
- **单例 + Teleport**：菜单从「每个会话各挂一份」改为整个列表共用一个实例，并用 `<Teleport to="body">` 挂到 `body`，彻底脱离侧栏的 `filter` / `backdrop-filter` 包含块。之所以不做逐项 Teleport，是为了避免上百条会话各挂一个容器。
- **视口翻转与边界夹取**：`toggleConvMenu` 按 `CONV_MENU_W = 132` / `CONV_MENU_H = 118` 计算，空间不足时向上翻转，左右越界自动夹取；`onMounted` 监听 `window resize` 自动收起，避免菜单悬空留在原地。

### 🎨 审批 / 询问停靠区去黄

- `.cc-approval-dock` 背景由 `linear-gradient(..., var(--warn-lt))` 改为 `transparent`，`border-top` 改为 `var(--border)`；`.is-clarification` 同步改为中性色。
- 语义色收进卡片内部（`.cc-approval`）与脉冲圆点：整条停靠栏不再泛黄压住对话区，权限 / 询问的区别仍一眼可辨。

### 🌙 暗色模式下停止按钮不再是纯白

- `.cc-stop-btn` 补上 `border` 与过渡；新增 `html[data-theme="dark"] .cc-stop-btn` 覆盖（`background: var(--card-2)`、`color: var(--text-1)`、`border-color: var(--border-strong)`），hover 仍切 `--danger`。
- `ChatComposer.vue` 的停止图标 `stroke: #fff` 改为 `stroke: currentColor`，跟随按钮文字色，暗色下不再是硬编码白块。

### ✍ 聊天字体对齐旧版

- `tokens.css` 新增 `--font-chat` / `--fs-chat: 14px` / `--lh-chat: 1.75`（`Avenir, Helvetica, Arial, "Microsoft YaHei", "PingFang SC", sans-serif`），`.cc-msg-ai__body` / `.cc-msg-me__bubble` / `.cc-md` 三处改用该 token（原为 14.5px / 1.78）。
- 改动只作用于消息区，不动全站 `--font` / `--fs-md`，避免影响管理页表格与表单的可读性；思考区 `.cc-proc__text.cc-md` 因选择器更具体仍保持 12.5px，字体族跟随统一。

### 🔢 版本号同步

- 后端：`3.0.4` → `3.0.5`（`pom.xml`，产物 `code-craft-3.0.5.jar`）
- 经典版前端：`3.0.4` → `3.0.5`（`frontend/package.json` + lock）
- v3 前端：`3.0.4` → `3.0.5`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.5` / `code-craft-3.0.5.jar`
- MCP Server 握手版本：`3.0.4` → `3.0.5`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例统一到 v3.0.5

### ⬆️ 升级说明

- 本版**无后端逻辑变更、无数据库结构变更**，全部为前端样式与交互修复：覆盖安装后重载窗口即可生效。
- 若侧栏菜单仍点不开，请确认旧进程已完全退出（含托盘）后再启动，避免 Electron 复用旧的静态资源缓存。

## [3.0.4] - 2026-10-20

> 体验修复版：把「检测到新版本却提示安装旧包」和「回复里的文件链接点了没反应」两个老大难挖到根上，
> 给提示词优化补上加载反馈与撤销，审批 / 询问卡片改为固定停靠不再被长会话顶出视野，
> 询问支持直接点选 1./2./3. 方向，技能标签显示真实技能名，
> 发版流程的 Release 正文改为自动带上本版变更。版本号统一到 3.0.4，无数据库结构变更。

### 🔄 自动更新：彻底修掉「装旧包」

- **主进程兜底**：新增 `invalidateStaleDownload(targetVersion)`，`checkForUpdates()` 检测到最新版本后、以及 `publicState()` 输出前核对 `downloadState.version`，与最新版本不一致即作废并 `emitDownloadState()` 广播。此前 `downloadState` 跨检查保留，先下过 3.0.1 再发布 3.0.2 时，「安装」按钮仍指向旧包。
- **启动恢复加闸门**：`initUpdateManager()` 原先只判断「安装包文件存在」就恢复「已下载」，现在必须同时满足 `compareVersion(latestInfo.version, app.getVersion()) > 0` 且文件大小匹配。
- **安装前再校验**：`installDownloaded()` 增加版本闸门，本地包版本与最新版本不一致时直接抛错「请重新下载」，宁可让用户重下也不装错包。
- **前端双保险**：`VersionCard` 新增 `versionFromFileName()`（正则 `/(\d+\.\d+\.\d+)/`，避免把 `.exe` 当成预发布后缀）、`downloadVersion`、`staleDownload`，按钮文案改为「重新下载 vX」，并在下方提示版本不一致。

### 🔗 文件链接打不开（修复）

- **根因**：v3 工作区标签把消息里的**相对路径**原样传给 `GET /api/project/read`，后端按 `user.dir`（Electron 下为 jar 所在目录）拼接，读到的自然不是用户期望的文件；旧版 `openLocalFileTab` 是「先拼绝对路径 + 失败后走 `/api/project/resolve` 后缀匹配兜底」，v3 迁移时丢了这一层。
- **新增 `utils/file-path.ts`**：`normalizeFsPath` / `isAbsoluteFsPath` / `joinFsPath` / `absolutizePath` / `resolveFileTarget` / `describeMissingFile`。`resolveFileTarget()` 返回 `{ raw, path, found, candidates, viaResolve }`，先按工作目录拼绝对路径，读不到再走后端 resolve 兜底并回传候选列表。
- **点击时解析**：`ChatView.onStreamClick` 改为 async，先解析再把结果交给 `workspace.openTab` / `openFilePreview`；`openFilePreview` 签名放宽为 `(target: string | ResolvedFileTarget, kind)`。解析放在点击时而非标签内部，避免同一文件的相对 / 绝对路径开成两个标签（`tabKeyOf` 以 `payload.path` 为 key）。
- **工作区视图**：`WorkspaceFileView` 新增 `root` prop 与 `resolvedPath`，读写都用解析后的路径；`WorkspaceTabView` 透传 `:root="root"`，图片 `loadImage` 同样解析。
- **纯文件名链接**：`markdown.ts` 的 `isLocalFilePath(p, allowBareName = false)` 支持识别纯文件名（命中 `FILE_EXT_STRICT_RE`），仅在显式链接 / 图片场景放开（`allowBareName=true`），正文扫描仍要求含路径分隔符，避免误伤普通文字。
- **错误可读**：读取失败的提示带上「工作目录 + 候选路径 + 后端原始 message」；`app.css` 的 `.cc-wsv__state-text` / `.cc-fileview__state.is-error` 加 `white-space: pre-line; word-break: break-all`，长路径不再被截成一行。

### ✨ 提示词优化：加载反馈 + 可撤销

- **前端请求层**：`api/chat.ts` 的 `optimizePrompt` 返回结构化 `OptimizePromptResult { ok, optimized, error, elapsedMs, model }`，不再静默回落原文；加 30 秒 `AbortController` 兜底（后端 15 秒 + 传输余量）；401 走 `notifyUnauthorized` 跳登录；区分「非 JSON 响应（后端版本过旧）/ 网络断开 / 超时」三类文案。
- **加载反馈**：✨ 按钮变旋转圆环 spinner（`aria-busy`）并禁用防连点；输入框上方新增状态条「AI 正在优化提示词 · 已等待 Ns」，每秒 +1、60 秒停止累加；优化期间 textarea 用 `readonly` 且禁止发送（用 `readonly` 而非 `disabled`，保留正常配色）。
- **可撤销**：`ChatView` 持有 `optimizeUndo` 快照，`optimizeUndoAvailable` 仅在「当前草稿仍等于优化结果」时为真；`applyOptimizedDraft()` / `undoOptimize()` 通过 `defineExpose` 暴露；发送或切换会话即清空快照，避免把旧会话的撤销串到新会话。
- **结局细分**：`App.vue` 的 `onOptimize` 重写为防重入 + `toast.loading` → success / error / info / warning 四态，带耗时与字数统计；检测到会话已切换或草稿被改动就不覆盖；草稿超过 `OPTIMIZE_MAX_INPUT = 6000` 直接引导拆段（模型 `max_tokens` 装不下，等 10 秒只会拿到被截断的更差结果）。
- **后端**：`PromptOptimizeService` 新增 `OptimizeResult` record，失败原因细分（模板缺失 / 无 Provider / 超时 / 空结果 / 调用异常）；`MAX_TOKENS` 500 → 800（默认模型可能是推理模型，500 容易被思考 token 吃满导致 content 为空）；`PromptOptimizeController` 改用 `LinkedHashMap` 输出（`Map.of` 不允许 null 值），保持裸结构向后兼容旧前端。

### 📌 审批 / 询问卡片固定停靠

- 卡片原先内联在消息列表末尾，长会话里要一路下拉才能看到 —— 等于「AI 停了在等你，你却不知道」。改为从消息流移出，固定在输入框上方的 `.cc-approval-dock`：`flex: 0 1 auto` + `min-height: 0` + `overflow: hidden`，小窗口下可收缩，不顶掉输入框。
- 停靠条按 `askType` 显示「等你授权 / 等你回答 / 等你确认继续」并带脉冲指示；卡片主体 `max-height: min(46vh, 460px)` 内部滚动，长 diff 也能看全。
- 新增 `watch(() => props.approval)`：用户本来就在底部时自动滚到最新（不打断正在翻历史的人），并提供「回到最新上下文」按钮。

### 🗂 询问支持直接点选方向

- 新增 `utils/ask-options.ts`：`parseAskOptions(markdown)` 从问题文本解析 `1. / 2. / 1、/ (1)`、`A.`、`-` 三类编号项，剔除围栏代码块、归一化字面量 `\n`、去掉 markdown 装饰。
- **误判防护**：至少 2 项、最多 6 项、平均长度 ≤90 字、原始块 ≤400 字才启用；解析失败自动退化为原来的文本框。
- `ChatApproval` 的 clarification 分支新增选项按钮区，点一下即以原编号作答（`${mark}. ${plain}`），`picking` 防重复提交。
- 后端 `AskClarificationTool` 的问题参数说明强化：多方向时必须用 `1./2./3.` 编号逐行列出 —— 前端零协议变更，只提升命中率。

### 🎯 技能命中显示真实技能名

- 标签文案由 `🎯 {name}` 改为 `🎯 命中技能：{name}`；`hitSkills` 展示前清洗 `**`、前导符号，`#12` 这类裸 ID 转成「技能 #12」并去重。
- `utils/skill-hit.ts`：新增 `cleanSkillName()`；`parseSkillHitsFromSummaries` 的正则由 `(.+)$` 改为 `/🎯\s*命中技能\s*[:：]?\s*\*{0,2}\s*([^\n]+)/` —— 原来摘要尾部带 `\n\n` 会导致整条匹配失败，这正是「标签只显示 XXX」的直接原因。
- `App.vue` 新增 `skillNameMap` / `ensureSkillNameMap()`：按需拉一次技能列表建立 `#id → name` 映射（失败不重试），`setConvMessages()` 套用 `withSkillNames()`，`watch(skillNameMap)` 回填已渲染的历史消息；映射不到时显示「技能 #12」而非裸数字。

### 📝 发版流程：Release 正文自动带变更

- `.github/workflows/release.yml` 的 Release 正文此前是写死的模板，只有下载说明和 macOS 提示，**不含本版实际改动**（Release 页面看起来「没有更新说明」就是这里）。现在 create-release 阶段 checkout 代码并用 `awk` 从 `CHANGELOG.md` 抽取当前版本段落拼进正文；抽取失败时回退为指向 CHANGELOG 的链接。
- 顺手修掉 Windows 安装包文件名写错的问题：正文写的是 `CodeCraft-Setup-x.y.z.exe`，实际资产是 `CodeCraft.Setup.x.y.z.exe`。

### 🧾 版本号同步

- 后端：`3.0.3` → `3.0.4`（`pom.xml`，产物 `code-craft-3.0.4.jar`）
- 经典版前端：`3.0.3` → `3.0.4`（`frontend/package.json` + lock）
- v3 前端：`3.0.3` → `3.0.4`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.4` / `code-craft-3.0.4.jar`
- MCP Server 握手版本：`3.0.3` → `3.0.4`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例统一到 v3.0.4

### ⚠️ 升级说明

- 此版本**无数据库结构变更**，但有后端改动（提示词优化返回结构、询问提示词），需**覆盖安装**新包；仅替换前端静态文件不够。
- 自动更新的主进程修复必须随安装包更新才生效：3.0.3 及更早版本的主进程仍是旧逻辑，若本地躺着一个旧安装包，仍可能提示安装旧包 —— 升级到 3.0.4 后恢复正常。
- 文件链接解析依赖后端 `/api/project/read` 与 `/api/project/resolve`，工作目录以当前设置为准（会话覆盖 > Agent 工作目录 > 全局设置）；若链接仍打不开，请把提示里的候选路径一起反馈。

---

## [3.0.3] - 2026-10-20

> 稳定性修复版：定位并解决「展开长思考直接卡死」的真凶（markdown 本地路径识别正则的 O(n²) 回溯），
> 补齐聊天记录分页加载的加载中 / 失败 / 滚动锚点反馈，登录态失效改为直接跳登录页，
> 用户消息补上附件气泡，并修掉自动更新「装错旧包」的版本比对缺陷。
> 版本号统一到 3.0.3，无后端接口与数据结构变更。

### ⚡ 长思考展开卡死（真因修复：正则回溯）

上一版把卡死归因于「渲染频率过高」，只加了节流与长度上限 —— 治标。本轮定位到真凶并彻底修掉：

- **真因**：`utils/markdown.ts` 的本地路径识别正则 `PATH_RE` 用 `[^...]*[\\/]` 匹配「任意长度前缀 + 斜杠」，遇到**一整段没有斜杠的长文本**（大段中文思考几乎不出现路径）会在每个位置反复回溯，退化成 O(n²)。实测纯中文文本：2 千字 51ms、8 千字 774ms、1.6 万字 2721ms、3.2 万字 **10697ms**，6 万字约 40 秒 —— 这就是「一点展开就死」的观感来源。
- **为什么只在展开时炸**：历史思考默认懒渲染（`p.html` 为空），展开瞬间才走 `processHtml` 同步跑 markdown + 路径识别，卡顿全部集中在点击展开那一刻。
- **修复**：改为两段式线性匹配 —— `PATH_CANDIDATE_RE` 按空白切词（O(n)），再用 `^` 锚定的 `PATH_WORD_RE` 校验单个片段；`splitTextByFilePath` 增加「不含 `\` 或 `/` 直接跳过」预检。修复后 3.2 万字 **1ms**、16 万字 5ms、7.6 万字含 6000 条路径 46ms；10 组行为一致性用例（Windows 绝对路径 / 相对路径 / 多路径同行 / URL 排除 / 纯文件名不误判 / 尾部标点）全部通过。
- **高亮降级**：`highlight.js` 是同步 CPU 活（3000 行 Java 实测 328ms），新增 2 万字阈值 —— 思考区 `PROC_HIGHLIGHT_LIMIT`、历史正文 `HISTORY_HIGHLIGHT_LIMIT` 超限即跳过高亮；流式渲染上限 `FLUSH_RENDER_LIMIT` 由 12 万字收紧到 2 万字。
- 上一版的优化继续保留：历史思考懒渲染、折叠态零 DOM（`v-if`）、流式 1.5 万字 / 单条 6 万字分段、Token 估算按消息指纹缓存。

### 🐞 聊天记录分页加载

- **加载态与失败态**：`ChatView` 新增 `loading` / `loadingMore` / `loadError` 三个 prop。切换会话时不再先闪一下「开始新对话」空态（分页请求未返回，被误判成空会话）；加载失败也不再伪装成空会话，改为错误图标 + 原因 + 「重试」按钮（`reload` 事件）。
- **顶部加载反馈**：滚动到顶触发的更早历史请求，占位块由「上方还有 N 条消息」换成「正在加载更早的聊天记录…」，不再出现「滚到顶没反应」。
- **滚动锚点补偿**：`requestMore()` 先记录 `scrollHeight` / `scrollTop`，数据到达后在 `nextTick` 用高度差回算 `scrollTop`，把视口钉回用户正在看的那条消息；再用 `requestAnimationFrame` 二次校正（markdown / 代码高亮会在下一帧继续撑高，只补一次会偏几十像素）。本地窗口展开 `showEarlier()` 同样补第二帧，且仅在偏离 >2px 时修正，避免抖动。`prependAnchor` 声明提前到 watch 之前，规避 TDZ 报错。
- 分页游标按会话隔离（`cursorMap` / `hasMoreMap`），快速切会话时旧请求不再覆盖新会话游标；`chatLoadError` 与 `chatError` 拆开，前者专用于分页失败，后者承载发送失败 / 任务中断。

### 🔐 登录态失效直接跳登录

- `utils/http-client.ts` 新增 `notifyUnauthorized(reason)`：清 token 并触发路由注册的未授权回调，统一跳登录页。
- `utils/sse-client.ts` 的 401 分支原先只 `clearAuthToken()`（界面停在原地、后续请求继续 401），改为调用 `notifyUnauthorized('登录已过期，请重新登录')`。
- `App.vue` 的流式消费 `catch` 识别到 `HTTP 401` / `登录已过期` 时直接返回，不再额外弹「发送失败」，避免登录页上残留红色错误提示。

### 📎 用户消息附件展示

- 用户气泡新增附件区：图片显示 48×48 缩略图（点击开灯箱放大），文档显示文件 chip（点击下载；`id=0` 的旧临时通道附件给出「无法下载」提示）。
- `ChatMessage` 导出 `MessageFileAsset` 类型，`ChatMessageModel` 增加 `fileAssets`；`App.vue` 新增 `loadMessageFileRefs()` —— 走 `GET /api/files?conversationId=X&withRefs=true`，按 `file_reference.messageId` 分组挂到对应消息，图片再异步取 `preview` blob 补缩略图；发送时直接挂载本轮附件，无需等下一次刷新。

### 🔄 自动更新：安装包版本比对

- `VersionCard` 的 `downloadReady` 不再只看 `status === 'done'`，改为比对「已下载包版本 === 检测到的最新版本」（比较前去掉 `v` 前缀）。
- 检测到新版本时若本地躺着**另一个版本**的安装包，直接作废下载状态并提示「发现新版本，需要重新下载」。修掉「先下过 3.0.1、之后发布 3.0.2，界面却把『安装 3.0.1』摆在最前面」的坑。
- 老版本主进程不回 `download.version` 时按「不匹配」处理，宁可让用户重下，也不装错包。

### 🧾 版本号同步

- 后端：`3.0.2` → `3.0.3`（`pom.xml`，产物 `code-craft-3.0.3.jar`）
- 经典版前端：`3.0.2` → `3.0.3`（`frontend/package.json` + lock）
- v3 前端：`3.0.2` → `3.0.3`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.3` / `code-craft-3.0.3.jar`
- MCP Server 握手版本：`3.0.2` → `3.0.3`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例统一到 v3.0.3

### ⚠️ 升级说明

- 此版本**无后端接口与数据库结构变更**，替换安装包即可；已装 3.0.2 的用户可直接覆盖安装。
- 卡死修复与附件展示都是前端改动，需随包更新：桌面端加载的是 jar 内 `v3-static/` 构建产物，仅刷新页面不一定生效。

---

## [3.0.2] - 2026-10-20

> 修复版：集中处理 v3 聊天页的一批体验缺陷（顶部配色割裂、余额不刷新、切换工作目录无效、
> 长思考卡死页面），补齐经典版已有、v3 缺失的「技能命中标签」与「Git 提交历史」，
> 并修掉 Provider 切换的语义漂移。版本号统一到 3.0.2，无后端接口与数据结构变更。

### 🔧 v3 聊天页修复

- **余额每轮刷新**：此前只在进入聊天页 / 切 Provider 时查询，一轮对话结束不刷新，数字永远停在上一次。现在 `onSend` 的 `finally` 里强制重查（含后台会话与手动停止）；查询失败时**保留上一次成功值**，不再把余额清空成空白。
- **切换工作目录真正生效**：文件树里换目录原先只改面板自己的 `localRoot`（注释还写着「不改 Agent 配置」），聊天请求仍用旧 `workDir`。现在切目录会弹确认框：
  - 「设为工作目录」→ 写入会话级覆盖 + `settingsStore.projectRoot`，并 `PUT /agent-configs/{id}/runtime` 写回 Agent，随后刷新列表 —— AI 文件操作、Git、终端、消息内相对路径解析全部跟随；
  - 「仅浏览」→ 只改文件树范围。
  - `chatProjectRoot` 的优先级同时改为「会话覆盖 ＞ Agent 配置 ＞ settingsStore 持久化兜底」，与经典版一致。
- **顶部区域与主区颜色统一**：壁纸模式下 `.cc-header`（含「文件 / Git / 终端」那条）从 62% 卡色改为透明，直接复用主列纸面；Electron 顶部 32px 标题栏右段复刻页面的两层叠加（`--bg-solid` 50% + 纸面 40%）。此前深色主题下 62% 卡色叠纸面比主区暗约 30%，顶部看起来是一条割裂的深色横带。
- **设置补全生效**：
  - 窗口整体透明度接入 `electronAPI.setWindowOpacity`（此前只改 store 数字，窗口纹丝不动）；
  - 界面密度写入 `<html data-density>` 并在 `tokens.css` 覆盖 `--sp-*` / `--header-h`（此前是只改本地 ref 的「演示控件」）；
  - 切主题时补上 `electronAPI.setTheme`，右上角窗口按钮配色跟随切换。
- **Provider 切换语义修正**：只在用户确实改了绑定时才写回 `providerCode`。此前只改执行模式也会把「跟随默认 Provider」固化成某个具体 code，之后换默认 Provider 不再跟随。

### ⚡ 聊天记录加载优化（长思考不再卡死）

- **历史思考懒渲染**：`chat-mapper` 不再对每条消息跑 `renderMarkdown(thinking)`（一条几万字 × 十几条 = 几十万字同步解析，是「打开老会话卡死」的主因），只保留原文，由 `ChatMessage` 在展开时按需渲染并按原文缓存。
- **折叠态零 DOM**：思考区从「内容常驻 DOM + CSS `display:none`」改为 `v-if="procOpen"`，与经典版 `getThinkingVisible` 行为对齐，折叠时不再挂几千个隐藏节点。
- **超长思考分段**：单条思考默认只渲染尾部 6 万字，更早内容由「渲染完整思考（共 N 字）」按钮显式加载；流式期间超过 3 万字不再逐帧渲染，收尾超过 12 万字跳过完整渲染（省掉 highlight.js 的秒级开销）。
- **上下文 Token 估算缓存**：按「消息 id + 内容长度指纹」缓存单条估算值，翻页 / 切会话只重算变化的消息，不再每次遍历全部已加载消息的全文。

### 🎯 新增：技能命中标签

- AI 消息的思考区横栏显示 `🎯 技能名` 胶囊，标识**本轮真正执行过**的技能（只认 `skill action=load`，不是「技能目录里匹配到」）；即使没有思考过程也能单独显示。
- 数据来自两条通道：`tool_call_start.summaries` 的「🎯 命中技能：xxx」（主通道）＋ 工具输出里的「【技能详情】xxx (ID:n)」（兜底通道）。
- **历史回放**：刷新 / 切换会话后从工具输出原文反解，老会话里执行过的技能同样能显示。
- 解析规则集中在新增的 `frontend-v3/src/utils/skill-hit.ts`，实时流与历史回放共用。

### 📜 新增：Git 提交历史面板

- Git 面板折叠区新增「提交历史」：解析 `GET /api/git/log` 返回的 `git log --oneline` 文本，展示「短哈希（等宽主色）+ 提交信息」。
- 点击整行复制完整 40 位哈希；「加载更多」每次 +20 条；**提交成功后自动展开并刷新**，刚提交的那条立刻可见；面板刷新（提交 / 拉取 / 回滚）时历史区若展开会一起更新。

### 🧾 版本号同步

- 后端：`3.0.1` → `3.0.2`（`pom.xml`，产物 `code-craft-3.0.2.jar`）
- 经典版前端：`3.0.1` → `3.0.2`（`frontend/package.json` + lock）
- v3 前端：`3.0.1` → `3.0.2`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.2` / `code-craft-3.0.2.jar`
- MCP Server 握手版本：`3.0.1` → `3.0.2`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例、FAQ 版本示例统一到 v3.0.2

### ⚠️ 升级说明

- 此版本**无后端接口与数据库结构变更**，替换安装包即可；已装 3.0.1 的用户可直接覆盖安装。
- 前端改动需随包更新：桌面端加载的是 jar 内 `v3-static/` 的构建产物，仅刷新页面不一定生效。

---

## [3.0.1] - 2026-10-19

> 修订版：v3 前端的「背景图」从只作用于三个外壳容器，扩展为**全站透明化**（L21）；
> 桌面端顶部 32px 让位区改为与页面同色自绘（L22）；版本号统一到 3.0.1，
> 并修复 `scripts/sync-version.sh` 的版本提取缺陷。此版本无后端接口与数据结构变更。

### 🖼 背景图全站透明（v3）

- **问题**：开启「背景图」后只有侧栏 / 顶栏 / 主内容区三个外壳容器半透明，消息气泡、输入框、卡片、列表行、抽屉仍是实色卡面，层层叠加把壁纸完全盖住 —— 用户观感是「设了背景图但看不见」。
- **改法（改 token 而非逐个改组件）**：`tokens.css` 拆出 5 个不透明基色（`--bg-solid` / `--bg-sub-solid` / `--card-solid` / `--card-2-solid` / `--accent-soft-solid`），原语义变量改为引用基色，**无背景图时行为逐像素不变**；`app.css` §37 在 `.cc-shell.has-bg` 下用 `color-mix()` 把这 5 个表面色统一改写为半透明，一次性覆盖全站 283 处背景引用，日后新增组件也不会漏。
- **四级层次**（壁纸 → 内容纸面 → 卡片 → 浮层）：外壳 62%~74% + 毛玻璃；内容纸面 40%（亮色 30%）；卡片 64%（亮色 58%）；抽屉 94%、弹层 / 下拉 90%、代码与日志 / diff / 编辑器等密集阅读区 96%。
- **背景图明暗校正**：`.cc-app-bg::after` 在深色主题压暗 60%、亮色主题提亮 32%，避免「亮壁纸 + 浅色文字」读不清；校正强度随不透明度一起变淡。
- **回退与例外**：`@supports not (color-mix)` 时退回实色；Toast / Confirm / Prompt / Lightbox 因 Teleport 到 `body`、不在 `.cc-shell` 内，天然保持实色（最上层提示必须清晰）。
- **验证**：18 个页面 × 明暗 2 套 = 36 次自动审计，大面积不透明元素命中 **0**。

### 🪟 桌面端顶部 32px 与页面同色（v3）

- **问题**：`titleBarStyle: 'hidden'` 下 v3 用 `.cc-shell { padding-top: 32px }` 为窗口控制按钮让位，这 32px 只剩裸壁纸层，而下方侧栏是 74% 卡色 + 毛玻璃、顶栏 62%，合成后比顶部亮一档 —— 视觉上像「壳的一块贴在上面」。
- **改法**：顶部改由前端两段式自绘 —— `.cc-titlebar__side` 对齐侧栏层，`.cc-titlebar__main` 对齐顶栏层（且叠两层：先用 `--bg-solid` 40% / 30% 垫底，再压 62% 卡色，与页面 `.cc-chat__main` + `.cc-header` 的合成顺序一致）；折叠侧栏（`cc-sidebar-collapsed`）、登录页（`is-plain`）、无壁纸等场景各有分支；`<html>` 新增 `cc-has-bg` / `cc-sidebar-collapsed` 类，供壳外的标题栏读取状态。
- **壳层保持中性**：`electron/main.js` 的 `TITLE_BAR_THEME.color` 仍为全透明，只负责切换窗口控制按钮的符号色（本次仅补充注释说明设计意图）；经典版沿用自身 `.electron-titlebar-drag` + 32px 遮罩色带。两版顶部各画各的，互不迁就对方配色。
- **验证**：Electron 真窗口 `capturePage` 取像素，深 / 亮 × 有 / 无壁纸 × 折叠 × 登录页共 7 个场景，顶部与下方页面差值 ≤ 8 级（壁纸纵向渐变内的正常差异）。

### 🔧 工具链

- **修复 `scripts/sync-version.sh` 版本提取失效**：脚本此前按 `<artifactId>codecraft</artifactId>` 查找，而 `pom.xml` 里实际是 `<artifactId>code-craft</artifactId>`（带连字符），无参运行必然报「无法从 pom.xml 提取版本号」。已修正匹配串，并 `tr -d '\r'` 避免 CRLF 尾巴混入版本号。
- **扩展同步范围**：从「仅 `electron/package.json`」扩到 electron / frontend / frontend-v3 三套 `package.json` 及其 `package-lock.json` 的顶层 `version`（lock 只改根节点前两处，不触碰 `node_modules` 里的依赖版本）。
- **写明手工同步项**：Java 常量 `CodeCraftMcpServer.SERVER_VERSION`、README 版本徽章、docs 版本标注无法由脚本安全覆盖，脚本末尾会提示。

### 🧾 版本号同步

- 后端：`3.0.0` → `3.0.1`（`pom.xml`，产物 `code-craft-3.0.1.jar`）
- 经典版前端：`3.0.0` → `3.0.1`（`frontend/package.json` + lock）
- v3 前端：`3.0.0` → `3.0.1`（`frontend-v3/package.json` + lock）
- Electron：版本与 `extraResources` jar 路径 → `3.0.1` / `code-craft-3.0.1.jar`
- MCP Server 握手版本：`3.0.0` → `3.0.1`（`CodeCraftMcpServer.SERVER_VERSION`）
- 文档：README(_EN) 版本徽章、ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) 版本标注、DEV_QUICKREF / RELEASE_CHECKLIST(_EN) 打包命令示例统一到 v3.0.1

### ⚠️ 升级说明

- 此版本**无后端接口与数据库结构变更**，替换安装包即可；已装 3.0.0 的用户可直接覆盖安装。
- 背景图与顶部配色均为纯前端样式改动，不重新打包时刷新页面 **不一定**能生效 —— 桌面端加载的是 jar 内 `v3-static/` 的构建产物，需随包更新。

---

## [3.0.0] - 2026-10-19

> 大版本：全新 v3 前端（`frontend-v3/`）正式落地，与经典版（`frontend/`）**并存可切换**，
> 补齐「版本与更新」页（F06），版本号统一到 3.0.0。
>
> **本次重建追加（同版本号覆盖发布）**：慢机器启动优化（P2P 异步化 + JVM/Spring 调优 + AppCDS 类归档）、
> 导入备份上限 64MB → 500MB。业务功能与首次构建一致。

### ⚡ 启动性能（针对慢磁盘 / 低配机器）

以一份真实慢机器日志（`Started ... in 68.281 seconds`）为准逐段优化：

- **P2P 移出启动关键路径**：`ConnectionManager.start()` 从 `@Bean` 工厂方法改为 `ApplicationReadyEvent` 之后异步执行。
  此前 TLS 初始化 + Netty 绑端口（实测 3.3s + 5.3s）全部计入 Spring 容器刷新，主界面必须等它跑完才能打开。
  现在 Tomcat 先对外服务，P2P 就绪前后 `/api/p2p/status` 返回 `running=false`。
- **移除两个适得其反的 JVM 参数**：`-XX:TieredStopAtLevel=1`（Spring 启动期大量反射/注解解析停在 C1 反而更慢）、
  `-XX:+UseSerialGC`（JDK 17 ergonomics 会按机器规格选 GC，显式指定在 8G 机器上限制了 G1）。
- **关闭 SpringDoc**：`--springdoc.api-docs.enabled=false`、`--springdoc.swagger-ui.enabled=false`，桌面端不需要 OpenAPI 建模。
- **Hikari `minimum-idle` 5 → 1**：启动少开 4 个 H2 连接（每个都要打开库文件）。
- **H2 连接串增加 `WRITE_DELAY=2000`**：把 schema.sql 100+ 条 DDL 触发的 fsync 合并，慢磁盘上省数秒。
  代价：进程被强杀时最多丢最后 2 秒写入。
- **新增 AppCDS 类归档（自动、自适应）**：首次启动 20 秒后由后台预热进程生成 `runtime/cds/codecraft.jsa`，
  后续启动用 `-XX:SharedArchiveFile` 直接内存映射复用。实测同机 **7.12s → 5.54s（-22%）**；
  jar 指纹变化自动重建；归档异常时 `-Xshare:auto` 静默回退，不影响启动。
  为此后端新增 `--app.cds-warmup=true`（跑完启动流程即正常退出，供 Electron 产归档）。

### 📦 导入备份上限 64MB → 500MB

- `spring.servlet.multipart.max-file-size` 64MB → **500MB**，`max-request-size` → 520MB，
  `server.tomcat.max-swallow-size` 70MB → 520MB（保证超限时客户端能收到错误响应而非连接重置）。
- 后端 `/api/system/import-data` 改用 `file.getInputStream()` 流式解析，避免 500MB 文件被 `getBytes()` 再复制一份进堆。
- 前端（v3 `DataImportCard` + 经典版 `SystemSettingView`）同步放开校验并提示「单文件 ≤500MB」；
  超限时保留文件信息并明确告知超出多少，而不是静默失败。
- **导入失败提示细化**：上传中断时不再笼统提示「请确认后端服务已启动」，改为「文件多大 + 可能原因
  （旧版 64MB 上限 / 后端异常退出）」。

### 🛠 其它

- `docs/FAQ.md` 新增 Q20（启动慢的分阶段拆解 + 5 项优化 + 硬件排查顺序）。

### 🎨 新增：v3 前端（`frontend-v3/`，服务在 `/v3/`，默认入口）

- **技术栈重写**：Vue 3.5 + Vite 8 + TypeScript + Pinia（3 store）+ hash 路由；零 UI 组件库依赖，全部自研 `cc-` 设计系统（1px 描边卡片、线性图标、hover 才显操作、深浅主题）。
- **19 个页面全部对接真实接口**（无一处 DEMO 数据）：对话、智能体、技能、MCP、定时任务、踩坑经验、数据库连接、文件管理、运行日志、数据管理、设备互联、用户管理、菜单权限、模型配置、外观设置、设置聚合、个人信息、版本与更新、登录。
- **聊天页能力补齐**：markdown + highlight.js 渲染（含 `diff` 红绿着色、filelist / cmd 卡片）、工具结果语义化卡片、思考过程独立滚动跟随、图片灯箱（缩放/拖拽/多图）、审批三形态（权限 / 澄清 / 迭代确认 +10/+20/+50）、任务清单（优先级 / 依赖阻塞）、快照级「回滚本轮改动」、重新生成（真删重发）、补充需求注入、上下文 Token 统计、`full` / `compact` 上下文模式与 Provider 运行时切换、多会话并行流（切页不中断后台流）、子 Agent 面板（读 `sub_agent_log` 轮询）、P2P 聊天与文件传输、右侧工作区（多标签 + 分屏 + 内嵌网页 + 代码编辑器 + Git 客户端 + xterm 终端）。
- **静态预览 `preview.html`**：与 Vue 应用同构的纯静态原型（保留在开发机，未纳入本仓库）。
- **启动时隐形登录已移除**：v3 改为真实登录页（`/login`），支持退出登录、改密后自动重登、401 统一回跳并保留原地址。

### 🔄 新增：版本与更新页（F06）

- **新增页面 `/about`**（左侧「设置 → 系统配置」入口）：页面头 + 版本矩阵（客户端版本 / 后端版本 / 构建时间 / 运行环境 / 最近检查 / 后端 PID）+ 更新卡片 + 更新设置 + 更新策略说明。
- **新增后端接口 `GET /api/system/version`**：返回应用名、版本、构建时间、Java 版本、OS、PID；**不做管理员校验**（不含敏感数据，普通用户也需可见）。版本号由 `application.yml` 的 `app.version` 经 Maven 资源过滤注入（`@project.version@`），未替换时回退内置常量。
- **复用现有 Electron 更新链路**（`electron/update-manager.js` + `preload.js` 的 `electronAPI.update`，零改动）：检查更新（GitHub Releases，6 小时缓存 + 手动 30s 最小间隔）、带进度条下载（镜像加速 + 失败回退直连）、一键安装（Windows 安装器 / macOS dmg / Linux 定位）、打开发布页。
- **浏览器环境安全降级**：无 `electronAPI` 时只显示只读版本卡片 + 一行说明，更新设置区退化为只读文案，点「检查更新」给 toast 提示而非报错。
- **两处刻意设计**：① 客户端版本与后端版本分列（只换 jar 不重装客户端时能看出不一致，不强行合并）；② Release 说明按 markdown 渲染（`html:false` 防 XSS，外链自动 `target=_blank`）。
- **数据清理联动**：「重置所有数据」成功后自动调 `clearLocalData()`，清掉升级前备份 / 已下载安装包 / 检测缓存，让「清空」是彻底清空（浏览器环境无副作用）。

### 🔧 后端

- 新增 `GET /api/system/version`（见上）。
- `application.yml` 新增 `app.version` / `app.build-time`（Maven 资源过滤注入）。
- `SystemController` 注入 `@Value` 配置并新增版本解析兜底（占位符未替换时回退 `3.0.0`）。
- 版本号同步：`pom.xml`、`CodeCraftMcpServer.SERVER_VERSION`（MCP 握手版本）。

### 🖥️ 桌面端

- `electron/package.json` 版本与随包 jar 路径同步到 `code-craft-3.0.0.jar`。
- 沿用上一版修复的 macOS 生命周期处理（单实例锁、关窗不杀后端、`activate` 重建窗口与自愈重试、最小应用菜单恢复 `Cmd+Q`）。
- **修复：覆盖安装后仍启动失败（重要）**。`electron/installer.nsh` 的 `customInit` 现在按「`CodeCraft.exe` 优雅退出（触发 `before-quit` → `stopBackend`）→ 强制结束 `CodeCraft.exe` → 兜底清理命令行含 `codecraft.jar` 的 `java.exe`」三步释放文件句柄。此前安装器不结束任何进程：`codecraft.jar` / `app.asar` 被占用时 NSIS **静默跳过写入**却照样弹「安装完成」，结果装完仍运行旧 jar，残留 java 还占着 8084 与 H2 文件锁，新客户端启动即报「后端服务启动失败：后端服务启动超时」。清理只精确匹配 `java.exe` 且命令行必须含 `codecraft.jar`，不会误杀 IDEA 等其它 JVM。
- **修复：启动自愈**。`main.js` 新增后端代际探测（`none` / `current` / `legacy` / `foreign`）：遇到旧版遗留后端先结束再启动；端口被非 CodeCraft 程序占用时直接报出占用者 PID，不再盲目 spawn 一个必然卡死的新 java；启动超时文案附带端口占用者与后端日志路径。另新增 `scripts/fix-startup.bat`，可一键结束残留进程，供已装坏的用户自救。
- **修复：启动失败时看不到任何依据**。java 子进程的 stdout / stderr 此前只写 `console.log`，而打包后的 Windows GUI 应用没有控制台，等于**直接丢弃** —— 于是「java 根本没起来」这类问题在用户侧表现为「8084 没被占用、版本号也对、日志里空无一物」，完全无从排查。现在子进程输出原样落盘到 `runtime/logs/backend-console.log`（文件开头记录平台 / 应用版本 / Java 路径 / JAR 路径 / 工作目录），启动失败的原生弹窗直接附带最后 30 行；`findJava()` 的三级回退（内置 JRE → `JAVA_HOME` → 系统 `PATH`）也会逐步写入该日志；启动前还会先跑一次 `java -version` 预检，Java 跑不起来时直接给出可读原因。
- **修复：启动慢的机器被误判为启动失败**。日志显示后端确实在推进，只是每推进一步要几十秒：`18:52:20` 启动 → `18:53:01` Tomcat 初始化（41s）→ `18:53:39` 解析器注册（79s）→ `18:53:56` 仍未走完（96s+）。原实现等 90 秒就判超时，把「正在启动」当成了「启动失败」（用户看到的日志恰好停在中途）。现改为最长等待 300 秒，超过 60 秒时启动画面提示「首次启动较慢」，进度条停在 92% 不再冲顶以免误导；进程真正退出时仍会立即失败。
- **修复：后端代际探测误判导致「后端根本没启动」却报启动超时（关键缺陷）**。`detectBackendGeneration()` 的兜底分支把「`/v3/` 探测异常（超时 / 5xx / 连接重置）」当成「已是新版后端」，于是 `startBackend()` 直接 `return true` 且**不 spawn 任何 java 进程**，随后 `waitForBackend()` 对着一个没人服务的端口干等满 90 秒并报「后端服务启动超时」。这是 2.x 完全没有的代码路径（2.x 无条件直接启动后端），正好解释「2.0.2 秒开、3.0.0 启动超时」而与应用数据量、磁盘、杀软无关。现改为：探测异常时用 TCP 探测端口 —— 有人监听按 `legacy` 结束可疑进程后重启自己的后端，无人监听按 `none` 正常启动。实测 6 种现场（`/v3/` 500、`/v3/` 挂起、`/v3/` 200、`/v3/` 404、外部程序占端口、端口空闲）判定全部正确。
- **修复：就绪探测可能永久挂起，或把「慢」判成「失败」**。① `waitForBackend()` 的 `http.get` 原先没有请求超时，Tomcat 已 listen 但 Spring 尚在初始化时请求会挂起不返回，轮询再也不被调度、Promise 永久 pending，用户只能看到启动画面一直转圈；现改为单轮 3 秒超时，到点 `destroy` 进入下一轮。② 原先固定轮询次数用尽即判失败，现改为「后端 30 秒内仍有输出就自动续期」，只有「长时间零输出 + 端口不响应」才判失败 —— 真正卡死与单纯慢被彻底区分开。
- **修复：探测地址与页面加载地址由 `localhost` 改为 `127.0.0.1`**。Windows 上 `localhost` 可能优先解析到 `::1`（IPv6），而后端 Tomcat 绑定 IPv4；一旦解析到 `::1`，会出现「TCP 探测（用 `127.0.0.1`）说端口有人监听、HTTP 探测（用 `localhost`）说完全没响应」的自相矛盾判定，进而把正常机器误判成 `legacy` 或空等满超时。
- **修正文档中的错误归因**：此前把「启动慢」统一归因于杀毒软件实时扫描。经实测，同一台机器上 v3.0.0 与 v2.0.4 的空库冷启动分别为 **7.8 秒 / 8.0 秒**（后端 jar 并无退化），且无杀软环境同样会触发上述超时。`docs/FAQ.md` Q19 已改写为四个现场（旧 jar / java 未启动 / 真慢 / 探测误判），并把杀软从「根因」降级为「仅在确实装了时的可能因素」。

### 🧾 版本号同步

- 后端：`2.0.4` → `3.0.0`（`pom.xml`，产物 `code-craft-3.0.0.jar`）
- 经典版前端：`2.0.4` → `3.0.0`（`frontend/package.json` + lock）
- v3 前端：`3.0.0`（`frontend-v3/package.json`，本次保持一致）
- Electron：`2.0.4` → `3.0.0`（`package.json` + lock + `extraResources` jar 路径）
- MCP Server 握手版本：`2.0.4` → `3.0.0`
- 文档：README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs（ARCHITECTURE、DEEPSEEK_SERVICE_IMPL、LLM_PROVIDER_SYSTEM、DEV_QUICKREF、RELEASE_CHECKLIST）统一到 v3.0.0

---

## [2.0.4] - 2026-10-18

### 🎯 新增：GPT（OpenAI 官方专精）适配器 + 适配器选型注释

- **新增 `GptClient`**（模板 `gpt`，别名 `gpt-official` / `chatgpt`），与 `openai`（公共契约）职责严格分离：
  - 输出上限统一 `max_completion_tokens`（普通 8192 / 推理 16384；post-build 注入的 `max_tokens` 自动转换）——`max_tokens` 已废弃，GPT-5 / o 系列会直接 400；
  - `reasoning_effort` 按模型精细下发：GPT-5 支持 `none`/`minimal`，o 系列不支持 `none`（non-thinking 时不下发）；`thinking→medium`、`thinking_max→high`，也支持直接传 `low`/`high`/`xhigh`；
  - 推理模型、或开启推理（effort≠none）时自动移除 `temperature`（官方会拒绝）；
  - 流式自动带 `stream_options: {"include_usage": true}`；
  - 端点默认 `https://api.openai.com/v1/chat/completions`，支持官方代理与自定义完整路径。
- **`OpenAIClient` 回归纯公共契约**：移除「是否官方域名」分支，不再下发 `max_tokens` / `reasoning_effort` / `stream_options`（第三方兼容服务支持度不一，易 400），仅保留协议级处理（端点自适应、推理模型切 `max_completion_tokens`、模型名最后一段归一）。
- **维护性：所有适配器补「适用范围（选型指引）」注释**
  - 9 个适配器类（DeepSeek / 火山方舟 / 千问 / GPT / OpenAI / Anthropic / Ollama / MiMo / MiniMax）Javadoc 顶部统一增加「适用 / 不适用 / 专属能力」三段式说明；
  - `LLMClientManager` 类注释新增「模板选型总览」表（模板 → 适配器 → 适用对象 → 不要用于），新增 Provider 时先看这张表；
  - 文档 `LLM_PROVIDER_SYSTEM.md(+EN)` 新增 4.9（GPT vs OpenAI 分工）与 4.10（适配器选型总表）。
- **前端**：请求模板下拉新增「GPT（OpenAI 官方 / o 系列专用）」，与「OpenAI（公共契约：任意 OpenAI 兼容服务）」并列区分；模板标签区分 `GPT（官方）` / `OpenAI 兼容`，GPT 使用独立图标 💠 与配色。

### 🌋 新增：火山引擎（方舟）Provider 适配（对话 / 图片识别 / 余额 / 联网搜索抓取）

- **对话适配器 `VolcengineArkClient`**（模板 `volcengine`，别名 `ark` / `doubao`）：
  - 端点解析兼容 `baseUrl` 带 / 不带 `/api/v3`、带尾斜杠、已含完整 `chat/completions`（代理网关）四种写法，统一产出绝对 URL，避免 WebClient baseUrl 路径被覆盖导致 404；
  - `thinkingMode` 映射方舟 `thinking.type`：`non-thinking → disabled`、`thinking / thinking_max → enabled`、`auto → auto`；
  - `reasoning_effort`（low/high/max）仅对 `deepseek-v4` 系列下发，其他模型不下发，规避 `400 InvalidParameter`。
- **图片识别（视觉理解）**：
  - `FileVisionService.supportsVisionModel` 增加火山分支：方舟上的 `deepseek-*` 文本模型前置拦截并给出明确提示，`doubao-seed` / `vision` / `-vl` 系列放行；
  - `VolcengineArkClient` 自动把 OpenAI 风格的 `image_url.detail=auto` 归一为 `high`（方舟取值域仅 low/high/xhigh）；
  - 火山不在 Files API 白名单内 → 图片自动走 base64 `image_url` 块降级路径，无需额外配置。
- **余额查询**：新增 `VolcengineBillingClient`（费用中心 OpenAPI `QueryBalanceAcct`，火山 V4 签名：HMAC-SHA256 + Credential Scope + X-Date/X-Content-Sha256），`ProviderBalanceService` 扩展为多平台（DeepSeek + 火山），返回可用余额/现金余额/信控额度/冻结/欠费/账号 ID；VO 增加对应可选字段，前端悬浮提示按平台显示不同语义。
- **联网搜索**：新增 `VolcengineSearchApiClient`（豆包搜索 Custom 版 `POST https://open.feedcoopapi.com/search_api/web_search`）：
  - `web_search` 工具在「当前 Provider 为火山 + 已配置联网搜索 Key」时优先调用官方接口，返回结构化结果（Title/Url/Summary/Content/SiteName/PublishTime/AuthInfoLevel），失败或无结果自动回退 Bing/百度链路；
  - `web_fetch` 工具新增「联网搜索正文」通道（URL 域名 + 路径关键词检索并命中同 URL 正文，best-effort），未命中回退 Jina Reader / 本地抓取；
  - 能力判定基于「请求模板 + 实际域名 + 凭证有效性」，与用户自定义 providerCode 无关；搜索 Key 支持 `extraConfig.searchApiKey` 或环境变量 `VOLCENGINE_SEARCH_API_KEY` / `WEB_SEARCH_API_KEY`。
- **数据模型**：`llm_provider` 新增可选列 `extra_config`（TEXT，平台增强凭证 JSON），建表语句 + 启动自动 `ALTER TABLE` 兼容旧库；`LLMProviderController` 列表接口对 `accessKey/secretKey/searchApiKey/apiKey/token` 掩码返回，提交含掩码视为「未修改」，空串视为清空。

### 🔧 优化：存量适配器对齐最新接口行为

- **`OpenAIClient`**：推理模型判定从「o1/o3 前缀」扩展为 o1/o3/o4 与 gpt-5 系列；默认输出上限 4096 → 8192，推理模型走 `max_completion_tokens`（16384）；
- **`AnthropicClient`**：修复扩展思考模式下的参数冲突——思考开启时 `max_tokens`（16000）严格大于 `budget_tokens`（8000），并移除 `temperature`（Anthropic 要求思考模式 temperature=1，自定义值会 400）；普通模式上限 4096 → 8192；
- **`OllamaClient`**：不再无条件剔除 `tools`（Ollama 0.4+ 已支持 function calling），本地模型恢复工具能力；新增 `think=true` 映射（0.6+ 推理模型）；`temperature` 写入 `options` 时改为合并已有选项而非覆盖。

### 🔎 补充：MiniMax / 小米 MiMo 平台能力适配

调研结论：**MiniMax 的搜索、图片理解、套餐额度都有官方接口可接；MiMo 只有图片理解与（Cookie 方式的）余额；两家都没有公开的网页抓取 API。**

- **新增 `MiniMaxCodingPlanClient`**（Bearer Coding Plan Key，区域 host 跟随 baseUrl：`api.minimaxi.com` / `api.minimax.io`，可用 `extraConfig.apiHost` 覆盖）：
  - 联网搜索：`POST /v1/coding_plan/search`（`{"q":"..."}`）→ 解析 `organic[title/link/snippet/date]`；`web_search` 工具在该通道可用时优先调用，失败/无结果自动回退 Bing/百度；
  - 图片理解：`POST /v1/coding_plan/vlm`（prompt + image_url，支持公网 URL 与 base64，JPEG/PNG/WebP）；
  - 套餐额度：`GET /v1/token_plan/remains` → 剩余百分比 / 剩余次数 / 重置时间（注意 `current_interval_usage_count` 实为「剩余」，解析优先用 `remaining_percent`）。
- **`ProviderBalanceService` 扩展为四平台**：DeepSeek（余额）、火山引擎（余额）、MiniMax（`balanceType=quota` 套餐额度）、小米 MiMo（控制台 Cookie 余额 `platform.xiaomimimo.com/api/v1/balance`，约 24h 有效，失效给明确提示）。
- **`ProviderBalanceVO` 增加 `balanceType` 与额度字段**（`remainingPercent` / `remainingCount` / `totalCount` / `resetAt` / `planName`），前端聊天页额度型展示为「💰 额度 67%」，悬浮提示含套餐名、次数与重置时间。
- **图片识别兼容**：`FileVisionService.supportsVisionModel` 增加 MiMo（v2.5 系列）与 MiniMax（M3 / VL / abab-vl，M2.x 为纯文本）判定；`AbstractLLMClient.stripImageDetail` 供 MiMo / MiniMax 适配器剔除协议未声明的 `image_url.detail` 字段，避免严格校验 400。
- **不做的部分（如实说明）**：MiniMax 无官方网页抓取接口，MiMo 无官方搜索/抓取接口 → `web_fetch` 继续走 Jina 与本地抓取；MiMo 现金余额官方未开放 OpenAPI，只能靠控制台 Cookie。

### 🐱 新增：通义千问（阿里云百炼 DashScope / QwenCloud）适配器

- **新增 `QwenClient`**（模板 `qwen`，别名 `dashscope` / `tongyi`）：OpenAI 兼容协议 + Qwen 扩展参数
  - 端点自适应：`https://dashscope.aliyuncs.com` → 自动补 `/compatible-mode/v1/chat/completions`；工作空间专属域名 `https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1` 直接可用；已写全 `/chat/completions` 的中转站地址原样使用（绝对 URL，避免 baseUrl 路径被覆盖导致 404）
  - 思考模式：`thinkingMode` → `enable_thinking`（`non-thinking=false`、`thinking / thinking_max=true`）+ `thinking_budget`（thinking_max 默认 8192，可用 `extraConfig.thinkingBudget` 覆盖；空模式不下发，交给模型默认策略）
  - 对话级联网：`extraConfig.enableSearch=true` → 请求体下发 `enable_search: true` + `search_options`（DashScope 不支持 OpenAI 的 `web_search_options`）
  - 图片：自动剔除 DashScope 未声明的 `image_url.detail` 字段
- **新增 `AliyunBillingClient`**（余额查询）：阿里云费用中心 `QueryAccountBalance`（BssOpenApi 2017-12-14），自实现 **RPC 风格 HMAC-SHA1 签名**（参数排序 → percentEncode → StringToSign → Base64(HMAC-SHA1(SK+"&", ...))），返回可用余额 / 现金余额 / 信用额度 / 币种；凭证走 `extraConfig.accessKey` / `secretKey`（与百炼 API Key 是两套）。
- **`FileVisionService`** 增加 Qwen 视觉判定：Qwen-VL / Qwen3-VL / Omni 系列放行，`qwen-plus` / `qwen-max` 等纯文本模型前置拦截。
- **`ProviderBalanceService` 扩展为五平台**：DeepSeek / 火山引擎 / MiniMax（额度）/ MiMo（Cookie）/ 通义千问（阿里云余额）。

### 🔌 重构：OpenAI / Anthropic 升级为「公共契约」适配器

> 目标：用户通过这两个模板可以接入**任意符合协议规范的服务**（官方、Azure、OpenRouter 与中转站、vLLM / LM Studio / One-API 自建网关、GLM / DeepSeek / MiniMax 的 `/anthropic` 兼容层）。

- **`OpenAIClient`**：
  - 端点智能解析（裸域名补 `/v1`、已含 `/v1` 不重复、完整 URL 原样使用，统一绝对 URL）；
  - **参数分级下发**：只有官方 `api.openai.com` 才下发 `max_tokens`（8192）与 `reasoning_effort`；第三方兼容服务不下发，避免各家上限/支持度差异导致 400；
  - 模型名归一（`openai/gpt-4o`、`azure/o3-mini` 按最后一段判定），推理模型仍自动切 `max_completion_tokens` 并移除 `temperature`，不会因中转站命名误判；
  - 清理其他适配器残留的内部标记字段。
- **`AnthropicClient`**：
  - 端点智能解析（裸域名 → `/v1/messages`、`/anthropic` 兼容层 → `/anthropic/v1/messages`、完整 URL 原样使用）；
  - **图片块协议转换（新增能力）**：内部统一的 OpenAI 风格 `image_url` 块自动转成 Anthropic `image/source`（`data:` URL → `base64` + `media_type`，http(s) → `url`），让 Claude 兼容服务也能正常识图；
  - `thinking` **只在开启时下发**（`non-thinking` 不发送该字段，规避兼容层 400）；`max_tokens` 支持 `extraConfig.maxTokens` 覆盖，思考模式自动放宽到 `budget + 8192` 满足 `max_tokens > budget_tokens`；
  - 工具转换修正通配符类型问题（`parameters` / `description` 缺省值安全处理），并保留 `tool_choice` 移除策略。

### 🖥️ 前端

- Provider 管理页（`ProviderConfigView` / `ConfigView`）：请求模板下拉新增「火山方舟（豆包 / OpenAI 兼容）」「通义千问（阿里云百炼 / OpenAI 兼容）」，OpenAI / Anthropic 选项标注为「公共契约（任意兼容服务）」；新增「扩展配置」JSON 输入（带合法性校验）；模板标签/配色/图标补充 `volcengine` / `ark` / `doubao` / `qwen` / `dashscope` / `tongyi`；扩展配置提示汇总各平台凭证（火山 AK/SK + searchApiKey、通义 AK/SK + enableSearch、MiniMax codingPlanKey、MiMo mimoCookie、Anthropic maxTokens）；
- 聊天页余额展示：从「仅 DeepSeek」扩展为 DeepSeek + 火山引擎 + MiniMax + MiMo + 通义千问（`BALANCE_TEMPLATES`），支持 `quota` 类型（额度百分比）与各平台差异化悬浮提示（通义显示可用余额/现金余额/信用额度）。

### ✅ 测试

- 新增 `VolcengineAdapterTest`（32 断言）：端点解析 4 例、thinking 映射 5 例、reasoning_effort 3 例、多模态 detail 归一、V4 签名结构与确定性 6 例、联网搜索解析 5 例、URL 关键词 3 例、vision 能力判定 5 例；
- 新增 `MiniMaxAdapterTest`（29 断言）：搜索解析 9 例、图片理解 3 例、额度解析 6 例、区域 host 4 例、视觉判定 6 例；
- 新增 `QwenAdapterTest`（58 断言）：千问端点/思考/联网/图片剔除、OpenAI 公共契约边界、Anthropic 端点与图片协议转换、阿里云 RPC 签名、千问视觉判定；
- 新增 `GptAdapterTest`（31 断言）：GPT 端点、reasoning_effort 全档位映射、max_completion_tokens、temperature 移除、stream_options、注入 max_tokens 转换；
- `SearchToolLogicTest`（16 断言）、`DeepSeekToolsApiClientTest`（26 断言）回归通过。

### 🔖 版本号同步（2.0.3 → 2.0.4）

- 后端：`2.0.3` → `2.0.4`（pom.xml）
- 前端：`2.0.3` → `2.0.4`（package.json + package-lock.json）
- Electron：`2.0.3` → `2.0.4`（package.json + package-lock.json，打包 jar 路径同步 `code-craft-2.0.4.jar`）
- MCP Server 握手版本：`2.0.3` → `2.0.4`（`CodeCraftMcpServer.SERVER_VERSION`）
- 打包产物：`code-craft-2.0.3.jar` → `code-craft-2.0.4.jar`
- 说明文档：README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs（ARCHITECTURE、DEEPSEEK_SERVICE_IMPL、LLM_PROVIDER_SYSTEM、DEV_QUICKREF、RELEASE_CHECKLIST 等）同步至 v2.0.4，平台支持列表补充 GPT / 通义千问 / 火山方舟

---

## [2.0.3] - 2026-10-17

### 💬 修复：聊天记录渲染重叠 / 位置错乱 / 超长会话卡顿

- **后端新增「按轮」游标分页接口** `GET /conversation/{conversationId}/messages/page?beforeId=&rounds=`：
  - 以 `role=USER`（排除 `desktop_inject` 注入消息）为「轮」边界，边界只落在用户提问上，`processMessageGroups` 不会跨页聚合；
  - 默认返回最近 5 轮，`rounds` 上限 50；响应含 `messages`（id 升序）+ `hasMore` + `nextBeforeId`；
  - 游标为 `beforeId`（上一页最早消息 id），避免 offset 分页在新消息写入后错位。
- **前端改为懒加载**：首屏只取最近 5 轮 → 上滑到顶部（`scrollTop ≤ 80`）自动加载更早 5 轮 → `nextBeforeId` 持续向前翻；本地新建会话（`local-*`）迁移真实 ID 时同步迁移分页状态。
- **加载历史后阅读位置不漂移**：`preserveScrollAfterPrepend` 改为双向补偿（`delta !== 0` 即补偿），并加入用户滚动检测（偏差 > 48px 视为用户主动滚动，放弃补偿）。
- **渲染重叠 / 位置错误修复**：
  - 虚拟列表按会话强制重建（`:key="currentConversationId"`）；消息 id 全局唯一（`user-` / `assistant-` / `reconnect-` + `localMsgSeq`），并保留重复 id 兜底；
  - 移除消息入场动画与 `transition: all`（高度测量期动画会让动态列表估算错位）；`min-item-size` 80 → 120；
  - 新增 `v-track-msg-size` 指令 + `ResizeObserver`：内容真实高度变化（代码块渲染 / 图片加载 / 折叠展开）后 120ms 节流、差异超过 1.5px 才触发 `forceUpdate()` 自愈，修正滚动条抖动与条目错位；
  - 切换会话 / 切换 Agent 恢复快照后强制贴底（`scrollToBottomForce`：token 取消 + 逐帧贴底 + 高度稳定 3 帧判定），修复切回 Agent 后列表停在顶部。
- **历史加载不再被「拽到底部」**：新增 `lastHistoryPrependAt`（500ms 窗口）标记，避免「加载历史 → 消息数变化 → watcher 误判为新消息 → 强制贴底」。
- **`loadingMoreMessages` 按会话隔离**（`loadingMoreConvIds`）：并行加载多个会话历史不再互相阻塞，顶部「加载中」提示不再串台。
- **多智能体并行状态修复**：
  - `hasRunningTask` / `hasActiveStream` 统一覆盖四类运行态（前台流 `sendingStates` / 后台流 `backgroundStreams` / 重连中 `reconnectingConvIds` / 活跃任务 `activeTaskMap`）——切走智能体再切回，「补充需求」「结束当前任务」按钮与输入框 loading 均能恢复；
  - `onStreamComplete` 按「本流」`abortController` 精确移除后台流条目（同一会话可并存多条后台流，原按 `convId` 全量移除会摘掉仍在运行的流，导致停止按钮失效）；
  - 后台任务完成通知的 Agent 名称/头像改为按「本流归属 agentConfigId」精确取（原取当前选中 Agent，多智能体并行时头像/名字货不对板）。

### 🧠 修复：工具调用序列孤立导致的接口 400（会话永久卡死）

- **新增 `ToolCallSequenceSanitizer`（幂等 / 纯内存 / copy-on-write / 不改数据库）**，在「唯一请求出口」统一净化，取代历史上「只删 `assistant.tool_calls`」的局部修复（那样会让已落库的 tool 消息变成孤立 tool 消息，接口同样 400，反复修不好）：
  - 丢弃孤立 `tool` 消息（同轮内找不到 id 匹配、尚未被消费的 tool_call）；
  - 逐个剔除「无结果」的 `tool_call`；全部无结果时清空 `tool_calls`（assistant 退化为普通文本，内容保留）；
  - 丢弃清洗后既无 `content` 又无 `tool_calls` 的空 assistant 消息；
  - 剔除无 id / id 为 `"null"` / 重复 id 的非法调用项。
- **接入全部请求出口**：`ContextBuilder`（消息转换后 + 压缩/裁剪后各净化一次）、`AbstractLLMClient` / `AnthropicClient` / `OllamaClient` 的请求体构造；`ContextBuilder` 同时移除旧的孤立 tool_calls 局部修复逻辑。
- **写入侧加固**：`DeepSeekServiceImpl.appendToolResultMessages` 为本批次「已声明但没有拿到结果」的 tool_call 补一条「【工具未执行】」占位 tool 消息（任务被取消 / 工具返回 null / 结果构建异常场景），从源头避免序列缺口。
- **回归测试**：新增 `ToolCallSequenceSanitizerTest`（36 断言，覆盖孤立 tool、缺失结果、非法 id、重复 id、幂等性）。

### 🤖 优化：评委机制不再硬终止，改由用户决策

- **评委否决（reject）/ 响应解析失败 / 评委调用异常且本地判定无进展 / 累计扩容达 `MAX_JUDGE_GRANTED_ITERATIONS=100` 上限** → 全部改为通过 `ask_user` 询问用户（`askType=iteration_confirm`），不再直接终止任务。
- **新增「任务迭代确认」面板**：展示触发原因、评委理由、当前进度、当前迭代（`n / max`）与累计扩容（`x / 100`），提供「继续执行 +10 / +20 / +50 次」与「结束任务」；等待超时 5 分钟按「结束任务」处理并清理待处理问题，避免悬挂。
- 页面刷新 / 任务重连后，按问题文本前缀 `【任务迭代确认】` 还原面板类型，不会退化成普通追问。

### 🔄 新增：桌面端自动更新（基于 GitHub Releases）

- **新增 `electron/update-manager.js`**：检测 GitHub Releases（`/releases/latest`，6 小时结果缓存 + 手动检查最小间隔 30 秒，规避未认证 API 60 次/小时限流）→ 页面内带进度下载（镜像前缀加速，失败自动回退直连）→ 分平台安装（Windows 启动安装器并退出；macOS 打开 dmg 引导拖拽；Linux 在文件管理器中定位 AppImage）。
- **新增 `electron/update-utils.js`**：语义化版本比较（支持 `v` 前缀 / 预发布）与发布资产按「平台 + 架构」匹配，可单独单测。
- **升级不丢数据（三层保护）**：
  - 后端工作目录（cwd）由安装目录迁至 `userData/runtime`，含老数据自动迁移、`legacy-backup` 恢复、迁移失败回退；
  - 升级前停止后端进程，并把 `userData/runtime/data` 备份到 `userData/backups`；
  - 新增 `electron/installer.nsh`（NSIS `customInit`）：首次升级前备份旧数据目录，避免覆盖安装清库。
- **前端**：新增 `frontend/src/utils/update.ts`（IPC 封装 + 分平台引导文案）；`SystemSettingView` 新增「版本与更新」卡片（当前版本 / 最新版本 / 检查更新 / 下载进度 / 一键安装 / 启动时自动检查开关 / 打开发布页，浏览器环境展示降级提示）；`Layout.vue` 启动 15 秒后自动检查，发现新版本弹出通知并可跳转。
- **本地数据重置联动**：`clearLocalData` 一并清理 `backups` / `legacy-backup` / 安装包 / 更新缓存。
- **preload 新增**：`update.*`（getState / check / download / cancelDownload / install / openReleasePage / getSettings / setSettings / onAvailable / onDownloadProgress）与 `clearLocalData`。

### 🌐 新增：DeepSeek 官方 web_search / web_fetch 接口

- **新增 `DeepSeekToolsApiClient`**：当 Provider 的 `baseUrl` 主机为 `api.deepseek.com` 且已配置 API Key 时自动启用（第三方中转 / 自建兼容服务不启用，避免误发请求），复用 `LLMWebClientManager` 的认证头、连接池与重试策略：
  - `POST /v1/tools/search`：query / count / need_content 等参数，解析 `results[]`（title / url / snippet / summary / content / site_name / date / authority / rerank_score）；
  - `POST /v1/tools/fetch`：url → title + Markdown 正文。
- **`SearchTool` / `WebFetchTool` 改为「官方优先 + 失败回退」**：官方接口异常 / 超时 / 非官方 Provider 时自动回退原链路（Bing/百度多源抓取、Jina/本地抓取），保证工具始终可用；`WebFetchTool` 官方通道仅对公网地址启用。
- **`AgentForkManager`**：子 Agent 补 `ToolContext.setProviderCode(...)`，保证子 Agent 内同样按 Provider 正确判定。
- **回归测试**：新增 `DeepSeekToolsApiClientTest`（26 断言，main 方法风格）。

### 🏷️ 版本号

- 后端：`2.0.2` → `2.0.3`（pom.xml）
- 前端：`2.0.2` → `2.0.3`（package.json + package-lock.json）
- Electron：`2.0.2` → `2.0.3`（package.json + package-lock.json，打包 jar 路径同步 `code-craft-2.0.3.jar`）
- MCP Server 握手版本：`2.0.2` → `2.0.3`
- 打包产物：`code-craft-2.0.2.jar` → `code-craft-2.0.3.jar`
- 说明文档：README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs（ARCHITECTURE、DEEPSEEK_SERVICE_IMPL、TOOL_SYSTEM、LLM_PROVIDER_SYSTEM、DEV_QUICKREF、RELEASE_CHECKLIST 等）同步至 v2.0.3

---

## [2.0.2] - 2026-09-24

### 🎨 新增：外观设置（全局背景图 / 窗口透明度）

- **侧边栏底部新增「外观设置」抽屉**（AppearanceSettingsDrawer）：上传全局背景图（≤10MB）后整个应用（侧边栏 / 内容区 / 标题栏）透出背景图；提供「背景不透明度 / 背景模糊 / 窗口整体透明度」三滑块与「恢复默认」
- **后端**：新增 BackgroundStore（文件存至 `data/backgrounds/`）与 AppearanceController——`POST /api/appearance/background`（需登录）上传并返回 URL；`GET /api/appearance/file/{name}` 免鉴权供 CSS/img 引用
- **前端**：App.vue 新增全局背景层（fixed 铺满），style.css 新增 `html.has-app-bg` 半透明规则链（根容器透明 + 业务页半透明面板）；外观设置持久化（bgImageUrl / bgOpacity / bgBlur / windowOpacity）
- **Electron**：preload 暴露 `setWindowOpacity` → 主进程 `mainWindow.setOpacity()`（clamp 0.2~1，异常静默）——「窗口整体透明度」对含标题栏的整个窗口生效

### 🖥️ 桌面端：透明自定义标题栏 + 启动画面（Splash）

- **透明标题栏**：标题栏覆盖色改为全透明——标题栏区域直接露出网页内容（开启背景图时随应用背景变化）；窗口控制按钮符号色随深浅主题切换
- **启动画面**：新增 `electron/loading.html` 与 Splash 窗口（居中悬浮、无边框透明、鼠标穿透、不抢焦点、最短展示 600ms）：
  - 进度双通道：Spring Boot 启动日志锚点（Starting / Tomcat initialized / Tomcat started / Started）跳跃推进 + 时间维度平滑兜底
  - 就绪后进度补满 + 页面淡出动画衔接主窗口；后端进程提前退出 → 立即失败（展示错误原因 + 原生弹窗，不再空等轮询超时）
- **preload 新增 `openExternal`**：应用内网页标签页的「在浏览器打开」按钮调起系统默认浏览器

### 🧩 重构：技能系统改为「渐进式披露」（Progressive Disclosure）

- **新增 SkillCatalogBuilder（L1 目录层）**：把全部活跃技能压缩为「技能目录」（名称 / ID / 置信度 / 触发词 / 一句话描述）动态注入 system prompt，LLM 始终拥有全量技能全局视野；目录受 3500 字符预算约束，超出按置信度降序截断
- **技能说明按需加载（L2 层）**：LLM 通过 `skill action=load` 读取完整使用说明——从「BM25 自动匹配注入」改为「目录常驻 + LLM 主动加载」，不再有隐形匹配过程
- **移除 SkillIndexer / SkillMatcher**（BM25 + 触发词匹配）与 SSE 事件 `skill_match`；前端「思考过程」改为展示「命中技能」标签（LLM 实际执行 skill load 时动态追加）

### 🌐 优化：网络工具（搜索源 / 缓存 / 反爬 / Jina / 代理自适应）

- **web_search 搜索源升级**：多搜索源优先级——有代理时 Bing 全球 → Bing 中国 → 百度；无代理（国内直连兜底）仅保留国内可达源；新增搜索结果缓存（TTL 300s / 最多 100 条）；低质量域名（如百家号）排序降权
- **web_fetch 升级为「Jina 优先 + 本地降级」**：本机有可用代理时优先走 Jina Reader 渲染抓取（反爬 / JS 渲染页友好）；Jina 不可用（429 配额受限进入冷却）或本机无代理时自动降级本地抓取
- **本地抓取加固**：UA 池按域名稳定选择 + 失败换 UA 重试（403/429/503/5xx/超时/反爬拦截页识别，429 优先遵循 Retry-After）
- **代理策略重构为「自动探测」**：`network-tool.proxy.mode` = auto（默认）/ always / never；AUTO 模式依次探测候选端口（Clash 7890 / Clash Verge 7897 / socks 7891 / v2rayN 10809）+ 出网验证（识别「端口在监听但代理已失效」）+ 分向缓存（走代理 300s / 直连 30s，中途启动代理可快速自适应）
- **废弃 `web-fetch.proxy`**（WebFetchConfig 删除）：所有网络工具代理统一由 `network-tool.proxy` 管理；新增 ProxyResolver 组件与单元测试

### 💾 新增：数据管理（备份导出 / 导入）

- **「数据管理」页新增「导出备份 / 导入备份」**：以「表级快照」JSON 导出 7 个类别（LLM 配置 / 智能体 / 技能 / 聊天记录 / 踩坑经验 / MCP 服务器 / 数据库连接，共 10 张表）；导入按主键 UPSERT 合并（同 id 覆盖、新 id 追加，不清空现有数据），并自动修复自增序列
- **后端**：新增 DataTransferService；SystemController 新增 `/data-stats`、`/export-data`、`/import-data` 端点（管理员）；导入完成后自动刷新 LLM Provider 缓存（新导入配置立即生效）；单行失败不中断（返回新增/更新/失败统计）
- **安全提示**：备份文件含 API Key、数据库密码密文等敏感信息（用于重装 / 跨设备迁移后免重新配置），前端已提示妥善保管

### 🗄️ 增强：数据库连接（管理页「执行 SQL」）

- **「数据库连接」页新增「执行 SQL」抽屉**（SqlExecutorDrawer）：选连接 → 输入 SQL（Ctrl+Enter 执行）→ 结果表格化展示——多条语句按顺序执行、单条错误独立定位、最大行数可选（100~1000）、展示执行语句数 / 总耗时 / 影响行数 / 截断提示
- **新增 SqlExecutor 核心组件**（管理页与 AI 工具 `execute_sql` 共用）：双档检查策略——严格模式（AI 工具：单语句 + 白名单 + 5000 字符）与宽松模式（管理页：多语句 + 20000 字符）；单条 SELECT 无 LIMIT 自动追加；语句级 30s 超时
- **API**：新增 `POST /api/db-connections/{id}/execute`；前端通用请求支持自定义超时（长耗时 SQL 场景）

### 🖼️ 新增：头像上传（用户 / 智能体）

- **支持上传本地头像图片**（≤5MB，png/jpg/jpeg/gif/webp/bmp）：新增 AvatarController + AvatarStore（文件存至 `data/avatars/`）；`GET /api/avatar/file/{name}` 免鉴权供 img 标签直接引用
- **前端**：新增 AvatarUploader 组件；个人资料页、智能体配置页、聊天头像展示接入（图片头像 / 默认 emoji 双形态）
- **数据库**：`agent_config.avatar` 列扩容 VARCHAR(20) → VARCHAR(255)（存储本地 URL；老库启动时自动迁移）

### 📎 新增：应用内查看（文件 / 图片 / 链接标签页）

- **AI 回复中的项目文件路径、图片、外链可直接点击**，在应用内以标签页打开（可随时关闭）：
  - Markdown 渲染管线扩展：图片语法 / 链接语法 / 行内代码 / 纯文本中的本地路径自动转为可点击链接（文件芯片 / 图片芯片）
  - 本地文件 → 文件标签页；本地图片 → 图片标签页（blob 加载）；http(s) 外链 → 内嵌 `<webview>` 网页标签页（支持刷新与「在浏览器打开」）
- **后端**：ProjectService 新增 `resolveFilePath`（不完整路径 → 项目内候选解析，精确匹配在前、最多 50 个、排除 node_modules 等黑名单）与 `readFileBytes`；ProjectController 新增 `GET /api/project/resolve`、`GET /api/project/raw`（按扩展名推断 Content-Type）
- **提示词**：核心 Agent 提示词新增「内容引用规范」与「应用内查看」说明（相对路径写法 / 图片语法 / 外链格式）

### ⚠️ 增强：LLM 接口错误友好提示（task_error）

- **新增 LLMErrorFormatter**：将 LLM API 底层异常按 DeepSeek 官方错误码表（400 / 401 / 402 / 422 / 429 / 500 / 503 + 上下文超长特判 + 网络类异常）转为「标题 + 原因 + 解决建议」中文提示
- **统一任务级错误出口**（工具循环异常 / 无工具直连）下发 `task_error` SSE 事件；错误信息同步写入 `agent_task.error_message`
- **任务中断恢复**：任务状态接口附带「最近一次失败任务」摘要 → 页面刷新后恢复聊天区错误详情 + 输入区「任务中断」横幅与「一键继续」入口；AgentEventBus 新增身份校验发射（错误事件只发本任务通道，避免误发新任务流）
- **P2P Agent** 同步处理 `task_error` 事件（远程任务携带友好失败原因）

### 🗂️ 优化：侧边栏菜单结构（4 组重排）

- **菜单收敛为 4 组 + 底部管理**：「对话」/「AI 能力」（智能体、技能、MCP 服务器、定时任务、踩坑经验）/「数据与工具」（数据库连接、文件管理、设备互联）/「系统」（模型配置、运行日志、数据管理）+ 底部（个人信息、用户管理、菜单权限管理）
- **命名优化**：「协作」→「设备互联」、「配置」→「模型配置」
- **前端**：Layout.vue 改为 MENU_GROUPS 配置化渲染（空组自动隐藏）+ 组间并行加载；MenuPermissionView 与 api/menu.ts 同步 5 类菜单枚举
- **数据库**：schema.sql 追加幂等迁移（分组 / 排序 / 命名条件式 UPDATE + 普通用户「AI 助手」断链修复）；新增 SchemaMenuMigrationTest 回归测试

### 🛠️ 修复与调整

- **全新库初始化修复**：`agent_config` 表内联索引改为 H2 兼容的 `CREATE INDEX IF NOT EXISTS` 写法（原索引名与 conversation 表重名导致全新库 agent_config 建表失败）
- **提示词**：核心 Agent 提示词精简（移除冗余语言强制段）；聊天流式状态条背景透明化（与背景图融为一体）
- **应用内查看修复**（点击 LLM 输出的文件 / 图片链接）：
  - 修复「标签已打开但内容空白 / 图片一直加载中」：tab 对象改用 `reactive` 包装——原实现入列后对原始对象直接异步赋值，不触发 Vue 响应式更新
  - 路径拼接统一为正斜杠：原 `workDir + '/' + path` 会拼出 `C:\dir/sub/file` 混合形式（显示观感差、跨入口去重不可靠）；文件树双击 / Git 操作 / 授权面板的同类拼接一并统一，tab 去重做规范化比较
  - 修复纯文件名（如 `README.md` / `main.py`）被 linkify 误识别为 http 链接（`.md` / `.py` 恰为有效 TLD）——现还原为本地文件链接（走「点击打开文件」逻辑；真域名 `example.com` 不受影响）
  - 文件编辑器 / 图片 / 网页标签适配背景图透明化：深色编辑器降为半透明 + 毛玻璃（头部 / 行号区 / 高亮层去底），图片 / 网页标签工具栏半透明

### 🏷️ 版本号

- 后端：`2.0.1` → `2.0.2`（pom.xml）
- 前端：`2.0.1` → `2.0.2`（package.json + package-lock.json）
- Electron：`2.0.1` → `2.0.2`（打包 jar 路径同步 `code-craft-2.0.2.jar`）
- MCP Server 握手版本：`2.0.1` → `2.0.2`
- 打包产物：`code-craft-2.0.1.jar` → `code-craft-2.0.2.jar`
- 说明文档：README(_EN) / BUILD_AND_RUN(_EN) / docs（ARCHITECTURE、DEEPSEEK_SERVICE_IMPL、TOOL_SYSTEM、LLM_PROVIDER_SYSTEM、DEV_QUICKREF、RELEASE_CHECKLIST 等）同步至 v2.0.2

---

## [2.0.1] - 2026-09-22

### 🔧 增强：Git 工具家族功能补齐（AI 工具 / REST / 前端 UI 三层同步）

- **新增 3 个 Git 工具（内置工具数 24 → 27）**：`git_stash`（储藏管理 save/list/pop/drop）、`git_tag`（标签管理 list/create/delete/push）、`git_remote`（远程仓库管理 list/add/set_url/remove）
- **`git_submit` 扩展 6 个 action**：pull（拉取并合并）、fetch（获取远程更新）、unstage（取消暂存）、restore（还原工作区改动）、reset（回退提交，--hard 必须 confirm=true）、revert（撤销指定提交）；修复推送被拒提示「请先 git pull」但系统无 pull 工具的死循环文案
- **`git_query` 新增 show action**：查看某次提交详情或某文件在该提交中的改动（ref/file/stat 参数，超长输出自动截断）
- **`git_branch` 新增 merge action**：将指定分支合并到当前分支（no_ff/message 参数）；create 支持 switch=true 创建并切换；修复切换失败提示「必要时 stash」但系统无 stash 工具的死循环文案
- **权限注解统一**：`git_query` / `git_submit` 补充 `@ToolPermission`（写类工具 affectsData=true，manual 模式审批；此前 git_submit 无注解不受审批）
- **REST 层**：GitController 新增 22 个端点（pull / push / fetch / stash×4 / merge / reset / revert / branches / branch×3 / tags / tag×3 / remotes / remote×2）；/restore 支持 all 参数
- **前端**：GitSidebar 新增同步按钮（拉取/推送/获取）、储藏/分支/标签折叠区、文件还原按钮；修复「取消暂存」误调 /add 接口的 bug；`api/git.ts` 新增 18+ API 函数；CodeAssistantView 工具标签映射同步
- **配置与文档**：application.yml tool-groups 与核心提示词工具名单更新为 6 个 Git 工具；README(_EN) / BUILD_AND_RUN(_EN) / docs（TOOL_SYSTEM(_EN)、ARCHITECTURE(_EN)、MCP_SYSTEM）同步（内置工具数 24 → 27）

### 🐛 修复：子 Agent 重复调用检测「误杀」正常批处理（F3）

- **根因**：fork 循环（AgentForkManager）的重复检测判据仅比对「第一个工具调用的工具名」，连续读取不同文件 / 搜索不同关键词等正常批处理被误判为死循环；且终止处置为零日志 break、状态保持初始值（completed）——表现为「子 Agent 静默提前停止且无任何痕迹可查」
- **修复**：①判据对齐主循环 ToolLoopManager（「相同工具 + 相同关键参数」才计次，全量遍历所有工具调用），删除本地残缺实现；②重复检测终止补 log.warn + `completionSuspicious=true`（复用 ⚠️ 核验通道）；③评委终止 / 用户拒绝 / API 解析失败三处退出路径统一补「疑似未完成」标记（退出路径收口）；④`ToolLoopManager.extractToolKey` 的 file_explorer/file_writer 签名纳入 `pattern`（grep/glob 关键词）——连续搜索不同关键词不再误判
- **验证**：新增回归测试 SubAgentRepeatDetectTest（8 用例，含「连续读不同文件不误杀 / 真死循环仍检测」双向断言），8/8 通过

### 🐛 修复：file_explorer 的 grep 无法搜索 .log 等非白名单文本类型文件

- **根因**：grep 按 `TEXT_EXTENSIONS` 白名单过滤文件，`.log`（及 .csv/.diff/.mjs 等常见文本类型）不在名单中被静默跳过；且显式传入 `include` 也无法绕过——日志文件内容永远搜不到（与文件大小无关，372KB 小日志同样受影响；read 无此限制，行为割裂易误判「文件里没有该内容」）
- **修复**：①白名单扩容（.mjs/.cjs/.log/.csv/.tsv/.diff/.patch/.rst/.adoc/.jsonl/.ndjson/.lock）；②新增 include 逃生通道（显式指定类型时不再套用默认白名单；二进制拦截保留）；③0 命中提示新增「特殊后缀用 include 显式指定」建议
- **验证**：新增回归测试 FileExplorerGrepLogTest（6 用例，红绿对照：修复前 2/6 → 修复后 6/6 通过）

### 🏷️ 版本号

- 后端：`2.0.0` → `2.0.1`（pom.xml）
- 前端：`2.0.0` → `2.0.1`（package.json + package-lock.json）
- Electron：`2.0.0` → `2.0.1`（打包 jar 路径同步 `code-craft-2.0.1.jar`）
- MCP Server 握手版本：`2.0.0` → `2.0.1`
- 打包产物：`code-craft-2.0.0.jar` → `code-craft-2.0.1.jar`
- 说明文档：BUILD_AND_RUN(_EN) / docs（ARCHITECTURE、DEEPSEEK_SERVICE_IMPL、LLM_PROVIDER_SYSTEM、TOOL_SYSTEM、DEV_QUICKREF、RELEASE_CHECKLIST 等）同步至 v2.0.1

---

## [2.0.0] - 2026-09-16

### 🖼️ 新增：图像理解与文件管理（Vision / Files API）

- **粘贴/上传图片直通 LLM**：聊天中 Ctrl+V 粘贴或上传图片（≤64MB），经云端 Files API 以 file_id 引用注入 user 消息（不支持 Files 的 Provider 自动 base64 降级）；支持多图与历史消息图片回显
- **Files API 适配体系**：新增 FilesApiClient 抽象层（FilesApiClient 接口 + AbstractFilesApiClient + DeepSeek/Anthropic 双实现 + FilesApiClientManager），仿 LLMClient 适配器模式按 Provider 路由
- **文件资产模块**：新增 file_asset / file_reference 两表与 FileAssetController / FileAssetMapper / FileReferenceMapper / service/files（FileAssetService / FileAssetStore / FileVisionService）；文件永久保存（不再传 expires_after），引用归零时级联删除（含 orphan 补偿重试）
- **独立文件管理页**（SETTING 菜单）：上传 / 列表 / 重命名 / 删除 / 预览、「引用到会话」双入口；粘贴大图自动压缩
- **文档附件统一（M7）**：storage_type 区分 cloud（图片走云端 Files API）/ local（PDF/Word/Excel/文本存本地）；LLM 读取文档统一走 chat_attachment 的 read_by_file_asset 通道
- **前端**：聊天页图片消息组件与隐私提示、FileManageView 页面、file-asset API 模块

### 🪟 新增：桌面自动化（Computer Use）

- **新增 `screen_capture` 工具（第 23 个）**：截屏 → 分辨率标准化 → 自动上传 Files API → 以 user 消息注入上下文；截图叠加 10×10 网格 + 四边三级刻度（25/50/100）辅助坐标读数；支持 region 局部放大（放大镜）与 mark 准星标记（估坐标 → 带标记截图 → 目测校正 → 操作）
- **新增 `desktop_control` 工具（第 24 个）**：桌面键鼠模拟（mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / screen_size），单次支持 1~20 个批量动作（也兼容单动作）；坐标采用 0~1000 归一化协议（基于最近一次截图基准）
- **安全机制**：DESKTOP 高危权限分类（授权弹窗展示动作摘要）+ 坐标准星预检闸门（点击/拖拽前未校验坐标时先返回带准星的校验图，预检轮经 SideEffectFreePreflight 免弹窗）+ 红线约束（禁止密码/支付类输入）
- **跨平台**：DesktopPlatformAdapter 平台适配层（Windows / macOS / Linux）；application.yml 新增 desktop 配置块（capture / control）

### ⚡ 优化：流式渲染性能（stream-render-perf M1~M5）

- **前端渲染**：分段稳定渲染、更新管线去冗余、巨型消息瘦身、流式降级渲染（超大消息流式期间降级为纯文本，结束后恢复 Markdown）
- **后端 SSE 聚合推送（M5）**：SseBatchUtil 按输出边界（50ms / 32 条）批量合并推送，前端零改动

### 💰 新增：Provider 余额查询

- 新增 ProviderBalanceController / ProviderBalanceService（对接 DeepSeek `/user/balance`）；聊天页进入与每轮对话结束后自动刷新余额展示

### 🛠️ 修复与增强

- **LLM 网络重试增强**：LLMWebClientManager 网络异常自动重试与认证归属修复
- **全局异常处理**：新增 GlobalExceptionHandler 统一兜底
- **权限管道增强**：OperationCategory 新增 DESKTOP 分类；新增 SideEffectFreePreflight（无副作用预检豁免）与 ToolPermissionLevel
- **数据库连接**：连接测试修复
- **智能体互调增强**：`agent_invoke` 工具描述动态注入「可用智能体清单」（委托方智能体可自主发现可用目标，推荐用 ID 调用）

### 🏷️ 版本号

- 后端：`1.1.8` → `2.0.0`（pom.xml）
- 前端：`1.1.8` → `2.0.0`
- Electron：`1.1.8` → `2.0.0`（打包 jar 路径同步 `code-craft-2.0.0.jar`）
- MCP Server 握手版本：`1.1.8` → `2.0.0`
- 打包产物：`code-craft-1.1.8.jar` → `code-craft-2.0.0.jar`
- 说明文档：README(_EN) / BUILD_AND_RUN(_EN) / docs（ARCHITECTURE、TOOL_SYSTEM、MCP_SYSTEM 等）同步至 v2.0.0（内置工具数 22 → 24）

---

## [1.1.8] - 2026-09-14

### 🤝 新增：智能体互相调用（Agent-to-Agent Invocation）

- **新增 `agent_invoke` 内置工具（第 22 个）**：智能体 A 在执行中委托另一个智能体 B（agent_config 实例）——B 以自身身份（角色/模型/工作目录/工具集）在独立会话中执行；支持 `create_session`（新建会话）/ `continue_session`（按会话 ID 继续）/ `poll`（查结果）/ `cancel`（取消）
- **委托即授权**：manual 模式下批准一次 `agent_invoke` 即视为显式委托授权，B 执行期间免弹窗；信任沿调用链传递（环检测 + 深度 ≤ 3 防死循环）；A 停止任务级联取消 B 的委托任务
- **透明可审计**：B 的委托会话出现在其会话列表（名称带「[A 委托]」前缀）；agent_task 增加 caller 溯源；委托结果与【工具轨迹摘要】如实返回
- **接入**：MCP 暴露白名单新增 `agent_invoke`；核心 Agent 提示词新增「智能体互调」使用规则；新增 `docs/AGENT_INVOKE_DESIGN.md` 设计文档

### 🗄️ 新增：外部数据库连接（数据管理）

- **「数据库连接」管理页**（SETTING 菜单）：配置 MySQL / PostgreSQL / H2 外部业务库；密码 AES-256-GCM 加密存储（复用 P2P CryptoHelper）、API 不回显明文；支持测试连接、启用/停用
- **`execute_sql` 支持 `connection` 参数**：不传连 CodeCraft 系统库（向后兼容）；传连接名称/id 连外部业务库，查询结果标注目标库防混淆
- **后端**：新增 `db_connection` 表、DbConnectionController / Mapper / Entity、service/dbconnection（DbConnectionService / DbConnectionManager / CredentialCipher）；pom 新增 mysql-connector-j、postgresql 驱动
- **前端**：新增 DbConnectionView 页面与 db-connection API

### 🚦 优化：LLM 限流与重试（P4）

- **全局并发限流**：按 DeepSeek 官方并发模型（v4-pro 500 / v4-flash 2500，账号粒度）重构为单一全局并发信号量（移除 QPS 令牌桶与 per-provider 分桶），占满时排队等待，超时报「Provider 繁忙」
- **429/5xx 指数退避重试**：最多 3 次尝试（1s → 2s → 4s，封顶 10s）；流式安全——仅响应头阶段错误重试，不重复流式数据

### 📚 优化：经验库检索（P1）

- **错误码别名归一化**：新增 canonical-aliases 映射（如 CMD_ENCODING_MISMATCH → CMD_ENCODING），同义错误码统一为 canonical 形态，防同坑多码碎片
- **检索增强**：`lesson` 工具 keyword 支持空格分隔多关键词模糊匹配；`error_code` 可传原始报错文本，系统自动归一化对齐

### 🖥️ 优化：运行日志页

- 支持**选中复制**与**导出**日志

### 🛠️ 修复与调整

- **桌面端启动脚本**：start.bat / start.sh 动态扫描 `target` 下最新 `code-craft-*.jar`（消除 JAR 名版本写死漂移，与 main.js 逻辑一致）
- **前端**：切回智能体后输入框锁定修复；会话恢复、菜单图标（数据库连接）等配套调整
- **MCP Server 握手版本修复**：`1.1.6`（1.1.7 升级遗漏）→ `1.1.8`

### 🏷️ 版本号

- 后端：`1.1.7` → `1.1.8`
- 前端：`1.1.7` → `1.1.8`
- Electron：`1.1.7` → `1.1.8`
- MCP Server 握手版本：`1.1.6` → `1.1.8`（修复 1.1.7 遗漏）
- 打包产物：`code-craft-1.1.7.jar` → `code-craft-1.1.8.jar`
- 说明文档：README(_EN) / BUILD_AND_RUN(_EN) / docs（TOOL_SYSTEM、ARCHITECTURE、MCP_SYSTEM 等）同步至 v1.1.8

---

## [1.1.7] - 2026-08-18

### 🌐 新增 MiniMax LLM Provider

- **新增 MiniMaxClient**：支持 MiniMax API（OpenAI 兼容协议），覆盖 M3 旗舰 / M2.7 / M2.5 / M2.1 / M2 系列模型
- **thinking 模式适配**：`non-thinking` → `thinking.type=disabled`，`thinking` → `enabled`，`thinking_max` → `adaptive`（M3 自适应深度思考；M2.x 系列服务端忽略 disabled）
- **输出参数兼容**：`max_tokens` 自动转 `max_completion_tokens`（MiniMax 已弃用 max_tokens），默认 65536
- **reasoning_split 开关**：将思考内容拆分到 `reasoning_content` 字段，避免 `<think>` 标签混入正文，与 AbstractLLMClient 默认 delta.reasoning_content 解析天然契合
- **认证**：Authorization: Bearer $MINIMAX_API_KEY（与 DeepSeek / OpenAI 一致，复用 getAuthHeader / getAuthHeaderPrefix 路由）
- **路由接入**：LLMClientManager 新增 `case "minimax"` → 实例化 MiniMaxClient；LLMWebClientManager 认证头注释同步补充 minimax（与 deepseek/openai 共用 Authorization + Bearer）
- **前端选项**：ConfigView / ProviderConfigView 的 Provider 下拉新增 `minimax`（紫色主题色 #4a36e0，emoji 🔮）；templateLabel / providerEmoji / templateStyle 全套同步
- **文档同步**：README.md / README_EN.md / docs/ARCHITECTURE(_EN).md / BUILD_AND_RUN(_EN).md / docs/LLM_PROVIDER_SYSTEM(_EN).md / docs/MCP_SYSTEM.md 等共 7 份文档同步新增 MiniMax，Provider 实现数 5 → 6
- **关键词**：项目根 README 关键词列表新增 `minimax`

### 🏷️ 版本号

- 后端：`1.1.6` → `1.1.7`
- 前端：`1.1.6` → `1.1.7`
- Electron：`1.1.6` → `1.1.7`
- MCP Server 握手版本：`1.1.6` → `1.1.7`
- 打包产物：`code-craft-1.1.6.jar` → `code-craft-1.1.7.jar`

---

## [1.1.6] - 2026-08-12

### 📚 成长体系：经验库进化（P0 归一化 + P1 弯路通道 + P2 环境感知）

- **P0 错误归一化管线**：新增「错误码字典」（application.yml 配置，正则匹配报错文本 → 稳定短码 + 错误类别）；规则未命中时由 LLM 语义归一化兜底（`LessonNormalizerService`，异步队列 + `lesson_norm_cache` 缓存，命中缓存免调 LLM）
- **P1 弯路经验通道（DETOUR）**：经验类型分型（FAILURE 失败经验 / DETOUR 弯路经验），弯路经验按任务目标（goal）维度指纹去重；任务启动时自动检索弯路经验并注入「弯路预警」system 提示（会话级去重）；LLM 最终回复中的【方案取舍】块自动解析入库；信号扫描（用户否定/纠正、LLM 自述换方案、工具序列辅助）+ LLM 判定异步提炼（C3）
- **P2 环境感知检索**：记录经验时自动附加操作系统环境（env_params），检索时「通用经验 > 同环境经验 > 异环境经验」排序降权，不误杀通用经验
- **P2 规则自学习表**：新增 `lesson_rule` 表沉淀「报错文本片段 → 类别 + 短码」规则（LLM 归一化成功时自动沉淀，唯一索引防并发重复），提取时规则表优先命中；看板按容量上限淘汰「候选且从未被提取命中」的最旧规则（替代时间淘汰）
- **管理界面**：经验列表新增「类型」列与过滤（失败/弯路），详情展示类型与目标，统计看板新增「弯路经验」卡片；看板新增归一化指标（规则命中/LLM 调用/缓存命中/回写）与规则统计（总数/候选/转正/使用度）
- **lesson 工具**：search 新增 type 参数（FAILURE / DETOUR 过滤），示例补充弯路经验检索用法
- **核心 Agent 提示词精简重构**：大幅精简冗余说明（工具清单等以 function 定义为准），新增 P1 规划期约定——「新任务规划方案前先查弯路经验」与【方案取舍】块输出规范（自动入库 type=detour）
- **数据库**：lesson 表新增 type / goal / env_params 列（H2 兼容 ALTER TABLE ADD COLUMN IF NOT EXISTS），新增 lesson_norm_cache、lesson_rule 两张表及索引

### 🏷️ 版本号

- 后端：`1.1.5` → `1.1.6`
- 前端：`1.1.5` → `1.1.6`
- Electron：`1.1.5` → `1.1.6`
- MCP Server 握手版本：`1.1.5` → `1.1.6`
- 打包产物：`code-craft-1.1.5.jar` → `code-craft-1.1.6.jar`

---

## [1.1.5] - 2026-08-11

### 📚 成长体系：踩坑经验库（Lesson）

- **新增 `lesson` 内置工具**：search（检索经验）/ record（记录经验）/ complete（补全草稿）/ feedback（反馈验证）/ list（巡检经验库）五合一，按项目隔离沉淀失败经验
- **自动捕获**：ToolExecutor 工具执行失败时自动入库草稿（source=auto），LLM 主动记录（source=llm）、人工沉淀（source=manual）、对话级复盘（source=review）多来源汇聚
- **被动注入**：工具失败后自动检索经验库，向 LLM 注入「解法提示 + 补全引导」（会话级去重、零常驻成本、不影响主流程）
- **验证闭环**：F3 追踪机制自动反馈——注入解法后会话结束未再犯同样错误 → 自动判有效；再次失败 → 自动判无效；经验被有效复用 2 次自动转正，连续失败 5 次自动隐藏
- **对话级复盘（C2）**：工具循环结束后异步调 LLM 提炼根因/解法，友好提示不抛异常也能捕获经验
- **管理界面**：新增「踩坑经验」管理页（/lesson-manage，菜单 SETTING 组），支持分页浏览、详情、人工编辑补全、反馈验证、删除、成长看板统计（总数/草稿/有效/隐藏/命中/成功率）
- **核心 Agent 提示词**：内置工具清单 20 → 21，新增「成长体系闭环」最高优先级规则（先查经验 → 用经验 → 记经验 → 评经验）

### 🔧 构建脚本修复

- **sync-version.bat**：`setlocal DisableDelayedExpansion` 修复 build.bat 调用链下 `!j.build` 等延迟展开吞字符导致的 "Expected ')', got '='" 报错

### 🏷️ 版本号

- 后端：`1.1.4` → `1.1.5`
- 前端：`1.1.4` → `1.1.5`
- Electron：`1.1.4` → `1.1.5`
- MCP Server 握手版本：`1.1.4` → `1.1.5`
- 打包产物：`code-craft-1.1.4.jar` → `code-craft-1.1.5.jar`

---

## [1.1.4] - 2026-08-10

### 🛰️ MCP 双向功能（Model Context Protocol）

- **MCP Server**：将内置工具暴露为 MCP 服务，供 Claude Desktop / Cursor 等外部客户端调用（Streamable HTTP 传输 + 可选 X-API-Key 认证 + 白名单控制）
- **MCP Client**：连接外部 MCP Server，将外部工具动态注册到 ToolRegistry 供 LLM 调用（http/stdio 双传输、自定义请求头、连接失败不阻塞启动）
- **MCP 服务器管理工具**：新增 `mcp_server_manager` 内置工具，可在聊天窗口直接创建/删除/连接/断开/刷新 MCP 服务器，无需打开配置页面
- **动态权限档位**：MCP 外部工具按 SAFE/DATA/HIGH_RISK 三档映射权限元数据，断开连接时自动注销工具与权限
- **前后端管理界面**：新增 MCP 服务器配置页（/mcp-config），支持 CRUD、连接状态三态展示、工具数统计

### ✨ 提示词系统优化

- **重构核心 Agent 系统提示词**（code_agent_prompt.txt）：工具清单修正为 20 个内置工具、补充 MCP 外部工具说明、新增工作目录/执行模式/上下文压缩/快照保护等系统行为说明
- **重构评委提示词**（judge_prompt.txt）：迭代限制动态化（不再写死 50 次）、细化 extend/reject 评估维度、明确 JSON 输出格式与中文字段要求
- **增强提示词优化器**（prompt_optimize.txt）：新增代码需求改写规则（保留代码标识符原样）、500 字长度控制、明确无需优化的场景

### 🔧 修复与优化

- **application.yml** 工具列表补充 `mcp_server_manager`，与代码实际注册的 20 个内置工具保持一致
- **.gitignore** 排除文件化任务规划工作文件（task_plan.md / findings.md / progress.md / .planning/）

### 🏷️ 版本号

- 后端：`1.1.3` → `1.1.4`
- 前端：`1.1.3` → `1.1.4`
- Electron：`1.1.3` → `1.1.4`
- MCP Server 握手版本：`1.1.3` → `1.1.4`
- 打包产物：`code-craft-1.1.3.jar` → `code-craft-1.1.4.jar`

---

## [1.1.3] - 2026-07-02

### 🌐 多 LLM Provider 支持系统

- **多 Provider 支持**：支持 DeepSeek、OpenAI、Anthropic、Ollama、MiMo 等主流 LLM 平台
- **动态切换**：前端运行时可随时切换 Provider，无需重启服务
- **Agent 绑定**：每个 Agent 可以绑定特定的 Provider 和模型
- **统一接口**：所有 Provider 通过统一的 `LLMClient` 接口调用，屏蔽平台差异
- **热刷新**：Provider 配置变更后自动刷新客户端缓存

### 🏗️ 核心架构变更

- **新增 LLMClient 抽象层**：统一接口适配 DeepSeek/OpenAI/Anthropic/Ollama/MiMo
- **新增 LLMClientManager**：核心管理器，负责 Provider 注册、路由和缓存
- **新增 6 个 Provider 实现**：DeepSeekClient、OpenAIClient、AnthropicClient、OllamaClient、MiMoClient、AbstractLLMClient
- **新增 LLMProviderController**：REST API 控制器，支持 Provider CRUD 操作
- **新增 llm_provider 数据库表**：存储 Provider 配置信息

### 🎨 前端 UI 增强

- **新增 Provider 切换 UI**：CodeAssistantView 支持运行时切换 Provider
- **动态模型列表**：根据当前 Provider 动态刷新模型列表
- **无 Provider 引导界面**：当没有配置任何 Provider 时，显示引导界面
- **Agent 配置增强**：AgentConfigView 新增 Provider 绑定配置

### 🔧 修复与优化

- **工具调用参数累积中断时保存部分内容**
- **评委扩展计数器内存泄漏防护**
- **子 Agent 超时统计**
- **NullNode 处理修复**

### 🏷️ 版本号

- 后端：`1.1.2` → `1.1.3`
- 前端：`1.1.2` → `1.1.3`
- Electron：`1.1.2` → `1.1.3`
- 打包产物：`code-craft-1.1.2.jar` → `code-craft-1.1.3.jar`

### 📦 新增依赖

- 后端：`LLMClientManager`、`LLMClient` 接口及 6 个实现类
- 前端：`llm-provider.ts` API 接口、`ProviderConfigView.vue` 页面

---

## [1.1.2] - 2026-07-01

### 🌡️ Agent 采样温度（Temperature）全链路支持

- **数据库层**：`agent_config` 表新增 `temperature` 列（DOUBLE，默认 0.3），`AgentConfigServiceImpl` 启动时自动建表 / ALTER TABLE 兼容旧表升级
- **实体层**：`AgentConfig` 新增 `temperature` 字段，MyBatis Mapper 全量 SQL 同步新增该字段的读写
- **API 层**：`ChatRequest` / `ForkAgentRequest` 新增 `temperature` 参数，前端可在发送消息或 fork 子 Agent 时指定
- **服务层**：`DeepSeekServiceImpl` 支持三级优先级（前端传入 > Agent 配置 > 默认 0.3），`ToolContext` 新增 `temperature` ThreadLocal 全程传递
- **子 Agent**：`AgentForkManager` 子 Agent 执行使用配置温度值，`AgentTool` fork 时自动传递当前 Agent 的 temperature
- **前端 UI**：`AgentConfigView` 新增采样温度滑块（0~2，步长 0.1），刻度标记 + 实时数值显示，`agent-config.ts` API 接口同步新增字段

### 🐚 Shell 自动发现与多 Shell 支持

- **智能 Shell 发现**：`CommandUtils` 重构，从硬编码 `cmd`/`sh` 改为自动检测最佳 Shell
  - Windows：pwsh → powershell → Git Bash → cmd（按优先级依次尝试）
  - Unix/Linux：`$SHELL` 环境变量 → zsh → bash → sh
- **新增 `ShellDiscoveryService`**：统一 Shell 发现与命令包装服务，`ProjectBuildService` 构建/运行/执行命令全部通过该服务包装
- **工作目录切换**：Shell 包装命令支持 `cd` 前置（cmd: `cd /d`、pwsh: `Set-Location`、bash: `cd &&`），确保命令在正确目录执行
- **Git Bash 路径检测**：自动搜索 Program Files / LocalAppData 下的 Git Bash 安装路径，覆盖多种安装场景

### 🖥️ 前端终端面板独立化（xterm.js）

- **新增 `TerminalPanel.vue`**：独立终端组件，集成到右侧工具栏「终端」标签页
- **引入 xterm.js**：`@xterm/xterm` (6.0.0) + `@xterm/addon-fit` (0.11.0)，替代旧的手写 HTML 终端
- **CodeAssistantView 重构**：移除旧的终端 Tab（Shell 风格手写终端 + 运行日志混排），精简为仅「运行日志」面板
- **日志 xterm 终端**：运行日志使用 xterm.js 渲染，支持明暗主题自适应（Pinia settingsStore + 系统 `prefers-color-scheme` 媒体查询双监听）
- **日志面板优化**：独立拖拽调整高度、清屏 `xterm.clear()`、增量同步 `writeln`（避免全量重绘）

### 📂 目录浏览器增强

- **DirectoryEntry 新增 `directory` 属性**：区分目录与文件，前端可据此显示不同图标
- **`listChildren` 新增 `includeFiles` 参数**：支持按需包含文件列表（默认仅目录），用于终端 Tab 补全等场景
- **排序优化**：目录优先，再按名称字母排序（目录在前，文件在后）
- **前端 API 适配**：`project.ts` 新增 `includeFiles` 查询参数、`DirectoryEntry` 接口新增 `directory` 字段

### 🔧 修复与优化

- **artifactId 修正**：`pom.xml` 中 `artifactId` 从 `codecraft` 修正为 `code-craft`（与 jar 文件名 `code-craft-{version}.jar` 保持一致）
- **默认 Agent 名称**：从「编码助手」更名为「AI 助手」
- **前端文本对齐修复**：消息/代码/日志/工具结果等多处 CSS 新增 `text-align: left`，修复暗色主题下文本异常居中的问题
- **暗色主题控制台样式清理**：移除已废弃的 `.console-panel` / `.console-tab-bar` 暗色样式代码

### 🏷️ 版本号

- 后端：`1.1.1` → `1.1.2`
- 前端：`1.1.1` → `1.1.2`
- Electron：`1.1.1` → `1.1.2`
- 打包产物：`code-craft-1.1.1.jar` → `code-craft-1.1.2.jar`

### 📦 新增依赖

- 前端：`@xterm/xterm` ^6.0.0、`@xterm/addon-fit` ^0.11.0
- 后端：`ShellDiscoveryService` 新服务类

### 📄 新增文件

- `frontend/src/components/TerminalPanel.vue` — 独立终端面板（xterm.js）
- `src/main/java/com/example/agentdeepseek/service/ShellDiscoveryService.java` — Shell 自动发现服务

---

## [1.1.1] - 2026-06-10

### 🎉 工具系统重大重构（Tool Unification）

- **工具合并统一（30 工具 → 19 工具）**：将原有 30+ 个独立工具合并为 19 个统一工具，采用 `action` 参数区分操作模式，大幅降低 LLM 工具选择混淆度
  - **文件操作**：`read_file`/`glob_files`/`grep_search`/`read_project_tree` → `file_explorer`（action: read/glob/grep/tree）
  - **文件编辑**：`write_file`/`edit_file`/`delete_file` → `file_writer`（action: write/edit/delete）
  - **命令执行**：`run_command`/`run_server`/`service_control` → `command`（action: exec/start/list/logs/stop）
  - **Git 操作**：`git_status`/`git_diff`/`git_log` → `git_query`；`git_add`/`git_commit`/`git_push` → `git_submit`
  - **Agent 协作**：`fork_agent`/`collect_agent`/`inspect_agent` → `agent`（action: fork/collect/inspect）
  - **技能管理**：`manage_skill`/`report_skill_result` → `skill`（action: create/update/delete/list/report）
- **新增工具**：`chat_attachment`（PDF/Word/Excel 附件按需读取）、`schedule_task`（定时任务增删改查启停）
- **Action 参数铁律**：12 个带 action 参数的工具缺一不可，系统提示词首屏醒目提醒
- **智能 action 参数补齐（Smart Action Fix）**：`ToolExecutor` 新增智能补齐引擎，LLM 忘记传 action 时根据已有参数自动推断（如 `file_path` → `read`、`content` → `write`），覆盖 12 个工具全覆盖推断逻辑；无法推断时返回精确修复指导

### 📎 附件系统（ChatAttachment）

- **PDF/Word/Excel 解析支持**：新增 PDFBox（3.0.2）+ POI（5.2.5）依赖，支持 PDF、Word(.docx)、Excel(.xlsx/.xls) 文件的文本提取
- **附件上传改为暂存模式**：前端上传不再拼接内容到消息，改为返回 `attachmentId`；LLM 通过 `chat_attachment` 工具按需读取（节省 Token）
- **附件图标按类型区分**：PDF 📕、Word 📘、Excel 📊、图片 🖼️、文本 📄
- **配置项**：`chat-attachment.store.temp-dir` / `chat-attachment.parse.pdf-max-pages` 等

### 🚀 连接池与性能优化

- **WebClient 连接池**：新增 `ConnectionProvider("deepseek-pool")`，空闲 40s 超时主动关闭连接（比服务端 ~60s 短，防止死连接）、后台 20s 清理、最大存活 5 分钟强制轮换
- **HTTP/2 优先**：`HttpProtocol.H2, HTTP11` 配置，HTTP/2 下 401 不关闭连接
- **连接预热**：启动完成后异步预热 DeepSeek API 的 HTTPS 连接（DNS+TCP+TLS），消除首次用户请求 10~20s 延迟。优先从数据库 `sys_config` 读取 API Key，回退配置文件
- **性能诊断日志**：记录每次 LLM 请求的 TTFB（首字节到达时间）和 requestBodySize

### ⚡ 工具异步执行 + 加载动画

- **工具调用异步化**：`DeepSeekServiceImpl` 中工具执行从同步改为 `Mono.fromCallable` + `boundedElastic` 线程池，避免阻塞 Netty 事件循环
- **SSE 事件流优化**：先发 `tool_call_start` 事件（含工具名 + 操作摘要）→ 前端渲染紫色加载卡片 → 工具完成后替换为结果卡片
- **前端 pending 卡片**：紫色脉冲边框 + 进度条滑动 + 跳动圆点动画，暗色主题适配，pending 卡片始终展开不响应折叠
- **操作摘要显示**：`OperationDetailGenerator` 新增 action 网关分发，支持 `command`（exec/start/logs/stop）、`file_writer`（write/edit/delete）、`git_submit`（add/commit/push）等所有统一工具

### 🖥️ 前端多项改进

- **AgentPanel.vue**：工具事件新增 `action` 字段显示（绿色标签），修复无 action 且无 filePath 时的空状态显示
- **CodeAssistantView.vue**：附件系统完整重写（`attachmentId` 模式、`type` 字段替换 `image`/`language`）、工具调用 pending 加载卡片、工具结果卡片增强（操作类型标签如「file_explorer · 搜索内容」+ 错误检测仅检查第一行防止误判）、附件图标按类型区分、`attachmentIds` 传递到后端
- **Layout.vue**：主题切换跳过 auto 循环（亮→暗→亮 直接切换），移除 `ThemeMode` 类型导入冗余
- **RightToolbar.vue**：drawer 面板 `overflow: hidden` → `overflow-y: auto` 修复内容不可滚动问题
- **sse-client.ts**：新增 `tool_call_start` 事件类型和 `ToolCallStartData` 接口
- **chat.ts**：`ChatRequest`/`StreamChatOptions` 新增 `attachmentIds` 字段，`FileUploadResult` 返回 `attachmentId` 和 `type`
- **暗色主题**：pending 卡片、action 标签、tr-toggle 等多组件暗色主题适配

### 👥 子Agent 并行度大幅提升

- **最大并发 5 → 20**：`AgentForkManager.MAX_CONCURRENT_AGENTS` 提升至 20
- **线程池重构**：`corePoolSize` 从 2 升到 20（= MAX），`LinkedBlockingQueue(20)` → `SynchronousQueue`（无缓冲，核心线程满直接 CallerRuns 策略）
- **线程命名**：子Agent 线程统一命名为 `sub-agent-{id}`，便于日志排查
- **批量收集**：新增 `batchCollectAgents()` 方法，一次调用收集所有子Agent（并行等待 + 整体超时保护），推荐在 agent tool 中使用 `action=batch_collect`

### 🏠 API Key 数据库化

- **配置存储迁移**：API Key 从前端「配置」页面设置，存储到 `sys_config` 表（`deepseek_api_key`），不再从环境变量或 `application-local.yml` 读取
- **向后兼容**：预热和运行时优先查数据库，数据库无记录则回退到配置文件

### 📝 系统提示词全面升级

- **语言强制指令**：移到提示词最前并升级为「最高优先级指令」，5 条子规则覆盖思考/回复/代码/工具返回/优先级
- **工具清单表格**：新增「可用工具清单」19 工具完整表格（工具名 + 典型用法 + 说明）
- **Action 参数铁律**：醒目提醒框 + 记忆口诀 + 12 工具自检清单
- **多Agent 协作**：更新为 action 模式（fork → batch_collect/collect → inspect），推荐 batch_collect 一次性收集
- **所有工具引用名称**：提示词中所有旧工具名统一替换为新工具名

### 🐛 修复

- **DeepSeekAnalyzer 括号匹配修复**：`extractJsonFromText()` 改用 `findMatchingBrace()` 栈计数器精确匹配 `{}` 对，解决嵌套 JSON 场景下首尾截取跨越多个 JSON 块的问题
- **DeepSeekAnalyzer non-thinking 回退**：评委调用不传 `thinking_mode` 时显式设 `"non-thinking"`，防止 `deepseek-v4-pro` 等模型默认启用 thinking 导致 `content=""` 提取 JSON 失败
- **ScheduleTaskServiceImpl**：默认 `max_execute_count` 从 0（不限）改为 100（安全上限）

### 🗑️ 删除文件

- 旧工具实现全部删除（19 个文件）：`ReadFileTool`、`WriteFileTool`、`EditFileTool`、`DeleteFileTool`、`GlobFilesTool`、`GrepSearchTool`、`ReadProjectTreeTool`、`RunCommandTool`、`RunServerTool`、`ServiceControlTool`、`GitStatusTool`、`GitDiffTool`、`GitLogTool`、`GitAddTool`、`GitCommitTool`、`GitPushTool`、`ForkAgentTool`、`CollectAgentTool`、`InspectAgentTool`、`ManageSkillTool`、`ReportSkillResultTool`
- 配置文件：`DeleteFileConfig` → 重命名为 `EditFileConfig`（适配 `file_writer` 体系）
- `OperationCategory` 枚举注释全局更新（旧工具名 → 新工具名）

### 🏷️ 版本号

- 后端：`1.1.0` → `1.1.1`
- 前端：`1.1.0` → `1.1.1`
- Electron：`1.1.0` → `1.1.1`
- 打包产物：`CodeCraft-Setup-1.1.0.exe` → `CodeCraft-Setup-1.1.1.exe`

### 📝 文档

- `README.md`：工具名更新（`delete_file` → `file_writer action=delete`）、子Agent 并发数更新（5→20）
- `BUILD_AND_RUN.md` 版本号同步更新至 `1.1.1`
- `CHANGELOG.md` 新增 `1.1.1` 版本条目（本文档）

---

## [1.1.0] - 2026-06-04

### 🎉 新增功能

- **右侧工具栏（RightToolbar）**：全新的右侧图标工具栏，集成文件树、Git 面板、Agent 运行面板，竖排按钮栏一键切换，面板宽度可拖拽调整
- **分屏布局（SplitLayout）**：支持拖拽分屏的通用布局组件，可将文件树/Git 等面板拖拽到上/下/左/右四个方向分屏展示，拖拽文件到热区自动切换分屏模式
- **HEAD 版本文件查看**：新增 `git show HEAD:file` API（`/api/git/show`），支持查看任意文件在 HEAD 提交中的原始内容，用于对比/还原参考
- **按块还原改动（Hunk Restore）**：新增 `git apply --reverse` API（`/api/git/restore-hunks`），支持按 diff hunk 选择性还原文件改动，而非全量 `git restore`
- **快照文件内容对比**：新增快照文件内容读取 API（`/api/snapshots/file-content`），支持将工作区文件与历史快照版本进行 diff 对比

### 🔧 修复优化

- **Git 状态查询重构**：两步法精准区分已跟踪/未跟踪文件——`git diff --name-only HEAD`（已跟踪）+ `ls-files --others --exclude-standard`（未跟踪），彻底解决 `git status --porcelain` 因 autocrlf 将全部文件误报为"已修改"的问题
- **Git stderr/stdout 分离**：`GitCommandExecutor` 不再合并错误流（`redirectErrorStream=false`），避免 CRLF warning 混入正常输出导致 diff 解析失败，同时防止 stderr 管道堵塞
- **HOME 环境变量注入**：Git 子进程继承 `HOME`/`USERPROFILE` 环境变量，确保全局 `.gitconfig` 配置（`core.autocrlf` 等）在子进程中生效
- **Git diff 基准修正**：`git diff` 始终以 `HEAD` 为基准对比，展示工作区/暂存区 vs 最新提交的真实差异
- **权限审批增强**：手动模式下审批事件（`ask_user`）携带工具详情（`toolName`/`filePath`/`fullDetail`），用户可在弹窗中了解即将执行的具体操作
- **变更文件过滤**：Git 状态查询自动排除构建产物/快照/日志等目录（`target/`、`node_modules/`、`snapshots/` 等），避免噪音干扰
- **Agent 面板暗色模式适配**：`AgentPanel.vue` 完整适配暗色主题，事件列表/技能标签/滚动条全面暗色化
- **多组件暗色模式优化**：`AgentSelector`、`DiffView`、`FileEditor`、`FileTree`、`GitSidebar`、`SkillList`、`TreeNode` 等多组件暗色主题完善

### 🛠️ 技术架构

- **GitCommandExecutor 重构**：新增 `executeWithStdin()` 方法（支持 `git apply --reverse` 等需 stdin 的命令），stdout/stderr 独立线程消费防止管道死锁
- **GitController 重构**：状态查询逻辑提取为 `appendTrackedChanges()` / `appendUntrackedFiles()` / `isExcludedPath()` 三个私有方法，新增 `show` 和 `restore-hunks` 两个接口
- **SnapshotService 扩展**：新增 `getSnapshotFileContent()` 方法，支持按 sessionId + filePath 检索快照文件内容
- **ToolLoopManager 扩展**：`createAskUserEvent()` 新增 `toolName`/`filePath`/`fullDetail` 参数
- **DeepSeekServiceImpl 增强**：权限审批流程集成工具详情传递，审批弹窗展示更丰富的操作信息

### 🏷️ 版本号

- 后端：`1.0.9` → `1.1.0`
- 前端：`1.0.9` → `1.1.0`
- Electron：`1.0.9` → `1.1.0`
- 打包产物：`CodeCraft-Setup-1.0.9.exe` → `CodeCraft-Setup-1.1.0.exe`

### 📝 文档

- `BUILD_AND_RUN.md` 版本号同步更新至 `1.1.0`
- `CHANGELOG.md` 新增 `1.1.0` 版本条目（本文档）

---

## [1.0.9] - 2026-06-03

### 🎉 新增功能

- **上下文模式（Context Mode）**：全新的双策略上下文注入系统，支持全量/精简两种模式，大幅优化 Token 消耗
  - **全量模式（Full）**：所有历史消息完整注入，LLM 拥有完整上下文
  - **精简模式（Compact）**：非本轮对话的工具调用结果仅保留成功/失败摘要，推理过程（reasoning_content）移除，Token 消耗预计降低 90%+
  - 精简模式下 LLM 可使用 `query_tool_history` 工具按需查询历史工具调用的完整细节
  - 配置持久化到服务端 `sys_config` 表，运行时在聊天输入区底部快速切换
- **QueryToolHistory 新工具**：`query_tool_history` 工具支持按 tool_name、limit、message_id 查询历史工具调用的完整原始结果，精简模式下按需检索，全量模式下也可用于深入排查
- **上下文 Token 可视化**：聊天输入区底部实时显示当前上下文 Token 总数，精简模式时附紫色「⚡ 精简」标记并应用精确折扣算法
- **配置页上下文模式管理**：新增"上下文模式"配置卡片，全量/精简双选 radio 按钮 + 详细使用说明

### 🔧 修复优化

- **输入框发送后不清空**：修复 AI 助手消息发送后输入框残留内容的问题（根因：Ant Design Vue `a-textarea` 在 `disabled` 状态下同一渲染周期不响应 `v-model` 变更，改为 `await nextTick()` 后再禁用 + 兜底清空逻辑）
- **服务端口修正**：修正服务端口为 8084（alignment 统一）
- **application.yml 配置同步**：v1.0.9 配置项完善

### 🛠️ 技术架构

- **ContextBuilder 重构**：新增 `buildMessagesFromHistory(conversationId, contextMode)` 双模式消息构建方法，`compactHistoryMessages()` 精简核心逻辑（工具结果摘要化 + reasoning 移除 + token 估算），`buildCompactModeInstruction()` 注入智能提示指令
- **DeepSeekAnalyzer 增强**：集成紧凑上下文模式支持，优化分析器与 ContextBuilder 协作
- **AgentForkManager 适配**：子 Agent 创建时正确传播上下文模式配置
- **DeepSeekServiceImpl 重构**：消息构建管线集成 ContextBuilder，统一上下文管理
- **TokenEstimator**：新增 Token 估算工具类，支持消息列表级 Token 预估
- **配置层扩展**：`DeepSeekConfig` 新增 `contextMode` 字段，`ChatRequest` 新增 `contextMode` 参数

### 🗄️ 数据库变更

- `sys_config` 表新增 `context_mode` 配置项（full/compact，默认 full）

### 🏷️ 版本号

- 后端：`1.0.8` → `1.0.9`
- 前端：`1.0.5` → `1.0.9`
- Electron：`1.0.8` → `1.0.9`
- 打包产物：`CodeCraft-Setup-1.0.8.exe` → `CodeCraft-Setup-1.0.9.exe`

### 📝 文档

- `README.md` 更新项目特性描述
- `BUILD_AND_RUN.md` 版本号同步更新

---

## [1.0.8] - 2026-06-02

### 🎉 新增功能

- **P2P 图片/文件传输**：支持在聊天中发送图片和文件
  - 图片≤20MB 缩略图预览 + 点击放大查看，>20MB 自动降级为文件传输
  - 文件最大支持 2GB，分块传输（1MB/块），TLS 加密通道
  - 文件完整落盘存储（`data/p2p/received/{peerId}/{transferId}/`），数据库只存元信息
  - 接收方收到图片自动生成缩略图，文件点击直接打开本地目录
  - `p2p_chat_message` 表新增 7 个文件元信息字段（`file_name`/`file_size`/`mime_type`/`file_category`/`transfer_id`/`file_status`/`local_path`）
  - 新增 `FileTransferHandler` + `FileTransferManager` 独立管理文件传输协议
- **输入区增强**：支持拖拽发送、Ctrl+V 粘贴图片、📎按钮选择文件
- **P2P 节点管理完善**：离线节点支持重连/删除，Agent 模式下对方离线自动禁用

### 🔧 修复优化

- **P2P 面板多项修复**：reactive 未导入、Token 丢失（FormData 请求 + img 标签）、Desktop HeadlessException、文件名丢失（String.format 的 % 冲突）、发送方图片闪烁
- **http-client 修复**：FormData 请求自动跳过 Content-Type 设置，headers 显式合并防止 token 丢失
- **TokenAuthenticationFilter**：修正认证过滤器逻辑

### 📝 文档

- **README.md 精简重构**：去除冗余描述，改为核心功能概览 + 关键特性摘要，阅读体验更简洁

### 🗄️ 数据库变更

- `p2p_chat_message` 表新增 `file_name`/`file_size`/`mime_type`/`file_category`/`transfer_id`/`file_status`/`local_path` 字段
- `P2pChatService` 新增 `saveFileMessage()` 和 `findByTransferId()` 方法

---

## [1.0.7] - 2026-05-31

### 🎉 新增功能

- **提示词优化**：输入框新增 ✨ 优化按钮，使用 LLM 自动改写用户消息使其更清晰明确
  - 后端 `PromptOptimizeService` + `PromptOptimizeController`，使用 DeepSeek Flash 非流式调用
  - 前端点击后锁定输入框 + loading 动画，优化结果自动覆盖原始文本
  - 优化模板聚焦于「识别模糊指代、明确操作意图、保持原意」
- **补充需求（中途注入）**：AI 执行过程中可随时补充需求，消息注入到正在运行的 ToolLoop
  - 新增 `SupplementStore` 消息队列
  - 前端 `supplementRequest()` API + 后端 `/api/deepseek/supplement` 接口

### 🎨 UI 优化

- **发送面板重构**：统一按钮组风格（附件/优化/发送按钮不再各玩各的），下拉选择器使用 emoji 图标（🛡️执行 ⚡模型 💡思考），圆角对齐 Bento 设计语言，暗色主题完整适配

### 🔧 修复优化

- **优化按钮 loading 修复**：改为手动切换 LoadingOutlined，解决 Ant Design `:loading` 导致的溢出问题
- **提示词模板修正**：添加「不要回答用户问题」硬约束，防止优化助手把自己当成对话角色

---

## [1.0.6] - 2026-05-30

### 🎉 新增功能

- **P2P 消息方向感知**：前端根据 `direction` 字段自动区分「我发出的」和「对方发出的」消息
- **P2P Agent 调用 loading 动画**：调用方发起 Agent 调用后显示「AI 正在思考中...」加载状态
- **P2P Markdown 渲染**：Agent 响应内容支持完整 Markdown 渲染（代码高亮/表格/列表等）
- **会话自动重建**：当用户清除聊天记录后，P2P 映射自动检测并重建新会话，避免 AI 响应为空

### 🔧 修复优化

- **JSON 解析改进**：`P2pController` 改用 Jackson ObjectMapper 完整解析，替换原有的字符串查找方式
- **P2P 暗色模式适配**：loading 动画、消息气泡、发送按钮等组件暗色主题适配
- **消息气泡间距修复**：修复 chat 消息气泡间距不一致的问题

### 📝 文档系统

- **新增 `docs/` 文档目录**：架构全景图、工具系统、核心引擎、P2P 系统、快照系统、开发速查、发布清单、常见问题（8 份）
- **新增 `README` 文档导航表格**：按读者角色推荐对应文档
- **新增 `BUILD_AND_RUN` 懒人通道**：一键脚本打包说明

### 🤖 CI / 自动化

- **新增 `.github/workflows/release.yml`**：推送 `v*` tag 自动触发 Win/Mac/Linux 三平台构建 + Release 发布
- **新增 `scripts/` 目录**：一键构建脚本（`build.bat` / `build.sh`）+ 版本同步脚本

---

## [1.0.5] - 2026-05-28

### 🎉 新增功能

- **P2P 远程协作**：全新的点对点远程 Agent 调用系统，支持设备间安全直连通信
  - Netty TCP Server/Client 实现高性能异步网络通信
  - Protobuf 高效二进制序列化（消息协议）
  - TLS 自签名证书加密通信（BouncyCastle）
  - 二维码扫码配对（ZXing），免手动输入地址
  - Agent 授权共享（双向授权管理面板）
  - P2P 聊天消息完整留存与查询
- **P2P 前端面板**：`P2pPanel.vue` 组件，支持连接状态展示、消息收发、授权管理
- **P2P 菜单项**：左侧设置菜单新增「P2P连接」入口

### 🎨 UI 优化

- **侧边栏全面重构**：Layout.vue 升级为 Bento 卡片风格，CSS 变量体系 + 微交互动画
- **主题切换功能**：支持亮色/暗色/自动三种模式，侧边栏底部一键切换
- **菜单项溢出提示**：菜单项新增 title 属性，折叠状态悬停可查看完整名称
- **折叠动画优化**：侧边栏折叠/展开过渡更流畅（cubic-bezier 缓动）

### 🔧 修复优化

- **Electron 缓存清理**：覆盖安装后自动清除 HTTP 缓存，解决旧缓存导致页面白屏问题
- **Electron 防火墙管理**：启动时自动注册 P2P 端口防火墙规则，退出时自动清理
- **消息气泡间距修复**：虚拟滚动器中消息项改用 `padding-bottom` 替代 `margin-bottom`，解决气泡紧贴问题
- **暗色模式发送按钮**：disabled 状态下背景色适配暗色主题，不再显示为浅色
- **思考过程头部布局优化**：技能标签溢出处理改进，`flex-wrap: nowrap` + 缩小最大宽度
- **技能列表暗色适配**：SkillList 组件全面适配暗色模式（卡片、文本、标签等）
- **技能管理 TransitionGroup**：添加 `tag="div"` 和 `min-height: 0` 修复过渡动画布局问题

### 🗄️ 数据库变更

- 新增 `p2p_chat_message` 表：P2P 聊天记录存储
- 新增 `p2p_agent_authorization` 表：P2P Agent 授权记录
- 新增 `p2p_agent_conversation` 表：P2P Agent 会话映射
- 新增菜单项：P2P连接（菜单 ID=13，SETTING 类型）

### 🏷️ 版本号

- 后端：`1.0.4` → `1.0.5`
- 前端：`1.0.4` → `1.0.5`
- Electron：`1.0.4` → `1.0.5`
- 打包产物：`CodeCraft-Setup-1.0.4.exe` → `CodeCraft-Setup-1.0.5.exe`

### 📄 文档

- `README.md` 新增 P2P 远程协作功能说明
- `BUILD_AND_RUN.md` 版本号同步更新
- 所有 `.md` 文档版本号同步更新至 `1.0.5`

---

## [1.0.4] - 2026-05-26

### 🏷️ 版本号

- 后端：`1.0.3` → `1.0.4`
- 前端：`1.0.1` → `1.0.4`
- Electron：`1.0.3` → `1.0.4`
- 打包产物：`CodeCraft-Setup-1.0.3.exe` → `CodeCraft-Setup-1.0.4.exe`

### 📄 文档

- 所有 `.md` 文档版本号同步更新至 `1.0.4`

---

## [1.0.3] - 2026-05-25

### 🎉 新增功能

- **Agent 选择器展开/收起**：AgentSelector 组件默认只显示前 3 个 Agent，超过 3 个时显示"展开全部"按钮，避免拥堵
- **技能列表按置信度排序**：SkillList 技能列表按置信度降序排列，置信度相同按创建时间升序，最高效的技能优先展示
- **定时任务按 Agent 过滤**：ScheduleTaskView 新增 Agent 过滤下拉框，可快速筛选指定 Agent 的定时任务
- **技能标签溢出处理**：CodeAssistantView 中技能匹配标签增加 title 属性和溢出省略样式，长技能名不会撑破布局

### 🔧 修复优化

- **主内容区域滚动修复**：Layout.vue 中 main-content 的 `overflow` 从 `hidden` 改为 `overflow-y: auto`，修复某些场景下内容无法滚动的问题
- **技能匹配强制截断**：SkillMatcher.java 增加强制截断逻辑，确保返回的技能不会超过 TOP_K 限制，防止保底逻辑导致技能数超限

### 🏷️ 版本号

- 后端：`1.0.2` → `1.0.3`
- Electron：`1.0.2` → `1.0.3`
- 打包产物：`CodeCraft-Setup-1.0.2.exe` → `CodeCraft-Setup-1.0.3.exe`

---



## [1.0.2] - 2026-05-25

### 🎉 新增功能

- **工具选择区按类型分组**：Agent 管理和技能管理的工具选择区改为折叠面板按分类分组显示，每个工具附带功能描述和高危标记 ⚠️
- **后端工具注册表 API**：新增 `GET /api/tools/registry` 接口，返回所有工具的按分类分组信息（含描述和风险等级）
- **多 Agent 后台流式切换**：切换 Agent 时后台流式继续运行，切回时自动恢复流式状态和中断按钮，支持多个 Agent 同时并行流式

### 🔧 修复优化

- **工作目录检查**：用户未设置工作目录时发送消息会提示，不会默认使用项目根目录
- **文件 Tab 栏加载状态**：修复"加载中..."字样在加载完成后不隐藏的问题
- **文件树默认显示**：修复未选择工作目录时文件树默认显示项目根目录的问题
- **流式停止按钮**：修复点击停止按钮无法取消后端任务的问题（cancelTask 未调用）
- **中断流式后消息空白**：修复点击停止后已输出的一半消息丢失变为空白的问题
- **停止按钮需点两次**：修复因 `checkAndReconnect` 重连导致的第一下停止无效的问题
- **agent_task 建表 SQL**：修复 H2 数据库不兼容 `ENGINE=InnoDB` 语法导致任务记录无法创建的问题
- **工具选择区样式同步**：Agent 管理和技能管理的工具选择区样式完全统一

### 🗄️ 数据库变更

- `schema.sql` 新增 `agent_task` 表建表语句（含 `pending_question_uuid` 和 `pending_question_text` 字段及索引）
- 修复 `agent_task` CREATE TABLE 动态 SQL 的 H2 兼容性

### 🏷️ 版本号

- 后端：`1.0.1` → `1.0.2`
- 前端：`1.0.1` → `1.0.2`
- Electron：`1.0.1` → `1.0.2`
- 打包产物：`CodeCraft-Setup-1.0.1.exe` → `CodeCraft-Setup-1.0.2.exe`

---

## [1.0.1] - 2026-05-24

### 🎉 新增功能

- **Agent 配置管理**：支持创建和管理多个自定义 AI Agent，每个 Agent 可独立配置系统提示词、可用工具集、AI 模型（如 deepseek-v4-flash）、思考模式（non-thinking / thinking / thinking_max）和执行模式（自动 / 手动）
- **Agent 选择器**：聊天界面顶部新增 AgentSelector 组件，可快速切换不同的 AI Agent
- **技能管理独立页面**：新增 `/skill-manage` 路由和 SkillManageView，支持对技能进行可视化增删改查，技能支持绑定到特定 Agent 配置
- **会话级工作目录**：Conversation 实体新增 `workDir` 字段，会话可绑定独立的工作目录
- **Agent 配置关联**：会话、技能、定时任务均新增 `agentConfigId` 字段，支持绑定到指定的 Agent 配置

### 🔧 改进优化

- **前端菜单重组**：左侧菜单栏改为分组布局（"聊天"组 + "设置"组），LINK 类型菜单归入聊天组，SETTING 类型菜单归入设置组
- **菜单项名称优化**："编码助手" → "AI 助手"
- **前端 API 层统一**：Skill API 从原生的 `fetch` 迁移到统一的 `request` 工具，接口更加规范
- **Chat API 扩展**：`ChatRequest` 和 `StreamChatOptions` 新增 `agentConfigId` 可选参数
- **Conversation API 扩展**：`getConversationList` 支持按 `agentConfigId` 过滤会话
- **ScheduleTask API 扩展**：`ScheduleTaskItem` 和 `CreateTaskParams` 新增 `agentConfigId` 字段
- **前端构建脚本优化**：`build` 命令移除 `vue-tsc -b` 前置检查，新增独立的 `typecheck` 命令

### 🗄️ 数据库变更

- 新增 `agent_config` 表：存储自定义 Agent 配置，含初始化内置"编码助手"Agent（ID=1，不可修改/删除）
- `conversation` 表新增 `agent_config_id` 和 `work_dir` 字段
- `skill` 表新增 `agent_config_id` 字段（null=全局技能）
- `schedule_task` 表新增 `agent_config_id` 字段
- 新增菜单项：Agent 管理（`/agent-config`）、技能管理（`/skill-manage`）

### 🏷️ 版本号

- 后端：`0.0.1-SNAPSHOT` → `1.0.1`
- 前端：`0.0.0` → `1.0.1`
- Electron：`1.0.0` → `1.0.1`
- 打包产物：`CodeCraft-Setup-1.0.0.exe` → `CodeCraft-Setup-1.0.1.exe`

### 📄 文档

- `README.md` 更新功能描述和项目结构
- `BUILD_AND_RUN.md` 更新版本号引用
- 新增 `CHANGELOG.md`（本文档）

---

## [1.0.0] - 2026-05-19

### 首次正式发布

- 🤖 AI Agent 多工具调用（30+ 工具：读写文件、搜索代码、执行命令、Git 操作、API 调用等）
- 🧩 任务拆解与并行子 Agent 执行
- 🔄 自动纠错与重试机制
- 🎯 技能系统：支持创建和管理可复用技能
- 👨‍💻 编码辅助：代码生成、文件浏览编辑、代码搜索、Diff 对比、文件快照
- 🔧 项目管理：Maven 构建、Git 集成、项目结构分析
- 🗄️ H2 嵌入式数据库（零配置）+ Caffeine 内置缓存
- 🖥️ Electron 桌面应用（Windows/macOS/Linux），内置 JRE 无需安装 Java
- 🔐 用户认证与权限管理（Token 鉴权、角色权限、菜单权限）
- ⏰ 定时任务调度（Cron 表达式 + 一次性任务）
- 📝 系统日志查看
- 🌐 内置网络代理支持
