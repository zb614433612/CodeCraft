/*
 * 只给主框架注入（防御性兜底）：
 * render_page 生成的 AI 页面渲染在沙箱 iframe 里，子帧若也拿到 preload 暴露的 electronAPI，
 * 等于把桌面端能力（目录选择 / 剪贴板 / 文件拖拽 …）交给不可信内容。
 * 当前主窗口未开 nodeIntegrationInSubFrames（默认只在主帧注入），这里再加一道零成本防线。
 */
if (typeof process !== 'undefined' && process.isMainFrame === false) return

const { contextBridge, ipcRenderer, webUtils } = require('electron')

contextBridge.exposeInMainWorld('electronAPI', {
  selectDirectory: () => ipcRenderer.invoke('dialog:selectDirectory'),
  // 拖入文件取真实路径。浏览器里 File 对象拿不到磁盘路径，只有 Electron 的
  // webUtils 能拿到（Electron 32+ 官方通道，替代已被移除的 File.path）。
  // 文件树「从桌面拖入 → 复制到目标目录」依赖它。
  getPathForFile: (file) => {
    try {
      return webUtils.getPathForFile(file)
    } catch {
      return ''
    }
  },
  // 把文件拖出到系统（资源管理器 / Finder）。
  // 浏览器做不到这件事，必须主进程 webContents.startDrag；用 send 而不是 invoke，
  // 因为 startDrag 必须在 dragstart 的同步上下文里尽快发出，等 Promise 回来就晚了。
  startDrag: (filePath) => ipcRenderer.send('fs:startDrag', filePath),
  // 读取系统剪贴板里的文件路径（Windows 的 CF_HDROP）。
  // Chromium 不会把「在资源管理器里复制的文件」暴露成 clipboardData.files，
  // 只能由主进程按 FileNameW 格式读原始 Buffer 再解析。
  readClipboardFiles: () => ipcRenderer.invoke('clipboard:readFiles'),
  setTheme: (mode) => ipcRenderer.invoke('theme:setTheme', mode),
  // 设置窗口整体透明度（0.2~1），用于「外观设置」中的整体透明度调节
  setWindowOpacity: (value) => ipcRenderer.invoke('window:setOpacity', value),
  // 用系统默认浏览器打开外部链接（网页标签页的「在浏览器中打开」按钮）
  openExternal: (url) => ipcRenderer.invoke('shell:openExternal', url),
  // 用系统默认程序打开本地文件（文件标签的「用默认程序打开」按钮；VS Code 等由文件关联决定）
  // 主进程侧只接受已存在的绝对路径，失败返回 false（前端 toast 提示）
  openPath: (targetPath) => ipcRenderer.invoke('shell:openPath', targetPath),
  // 在系统文件管理器中定位文件（资源管理器 / Finder 选中该文件）。
  // 浏览器内核不能把文件写入系统剪贴板，所以「复制到桌面」只能靠这条路径绕：
  // 打开所在文件夹，用户自己复制一次。
  // 注：这里曾与上面重复声明过一次同名键（后者静默覆盖前者），已合并（2026-12-06）。
  showItemInFolder: (targetPath) => ipcRenderer.invoke('shell:showItemInFolder', targetPath),
  // 监听启动进度（启动画面 loading.html 专用）：
  // 回调接收 { percent, message, error, done }；返回取消监听函数
  onStartupProgress: (callback) => {
    const listener = (_event, data) => callback(data)
    ipcRenderer.on('startup-progress', listener)
    return () => ipcRenderer.removeListener('startup-progress', listener)
  },

  // ==================== 新手引导（安装完成后引导一次） ====================
  // 「待引导」标记由安装器每次安装时写入（electron/installer.nsh）
  // 返工轮 v5（W-R1）：两个本机布尔同源存在这个标记文件里；reset() 不可省
  onboarding: {
    /** 当前是否待引导（只读不删） */
    isPending: () => ipcRenderer.invoke('onboarding:isPending'),
    /** 引导已看完 / 已跳过：让主进程删掉标记，之后启动不再引导 */
    complete: () => ipcRenderer.invoke('onboarding:complete'),
    /** 读本机两个布尔：{ installCompleted, started } */
    getState: () => ipcRenderer.invoke('onboarding:getState'),
    /** 已进入引导页并渲染首帧：只置 started（installCompleted 仍为 false） */
    markStarted: () => ipcRenderer.invoke('onboarding:markStarted'),
    /** 重置引导：**重写**标记文件（installCompleted=false, started=false） */
    reset: () => ipcRenderer.invoke('onboarding:reset')
  },

  // ==================== 自动更新（实现见 electron/update-manager.js） ====================
  // 检测：GitHub Releases（公开仓库，无需 token）
  // 下载：支持国内镜像前缀 + 失败自动回退直连
  // 安装：Windows 启动安装器（可静默）/ macOS 打开 dmg / Linux 定位文件
  update: {
    /** 当前版本、最新版本、下载状态、本地设置（渲染进程初始化用） */
    getState: () => ipcRenderer.invoke('update:getState'),
    /** 检查更新；force=true 表示用户手动点击（仍受 30s 最小间隔保护） */
    check: (force) => ipcRenderer.invoke('update:check', !!force),
    /** 开始下载安装包（已有完整文件会直接返回完成态） */
    download: () => ipcRenderer.invoke('update:download'),
    /** 取消下载 */
    cancelDownload: () => ipcRenderer.invoke('update:cancelDownload'),
    /** 执行安装：{ silent: true } 走静默安装（仅 Windows 生效） */
    install: (options) => ipcRenderer.invoke('update:install', options || {}),
    /** 打开发布页（浏览器兜底） */
    openReleasePage: () => ipcRenderer.invoke('update:openReleasePage'),
    getSettings: () => ipcRenderer.invoke('update:getSettings'),
    setSettings: (patch) => ipcRenderer.invoke('update:setSettings', patch),
    /** 监听下载进度；返回取消监听函数 */
    onDownloadProgress: (callback) => {
      const listener = (_event, data) => callback(data)
      ipcRenderer.on('update:download-progress', listener)
      return () => ipcRenderer.removeListener('update:download-progress', listener)
    },
    /** 监听「自动检查发现新版本」；返回取消监听函数 */
    onAvailable: (callback) => {
      const listener = (_event, data) => callback(data)
      ipcRenderer.on('update:available', listener)
      return () => ipcRenderer.removeListener('update:available', listener)
    }
  },

  // ==================== 真终端 PTY（实现见 electron/pty-manager.js） ====================
  // xterm.js 只负责渲染，真正执行命令靠主进程的 node-pty（VS Code 同款伪终端）。
  // 只在 Electron 桌面端可用；浏览器环境前端会降级到后端 /project/exec。
  pty: {
    /** 探测可用性：{ available, platform, defaultShell, maxSessions } 或 { available:false, error } */
    isAvailable: () => ipcRenderer.invoke('pty:isAvailable'),
    /**
     * 创建会话：{ cwd, cols, rows, shell, sessionId }
     * @returns {{sessionId:string, pid:number, shell:string, cwd:string, cols:number, rows:number}}
     */
    create: (options) => ipcRenderer.invoke('pty:create', options || {}),
    /** 写入键盘输入 / 粘贴内容 */
    write: (sessionId, data) => ipcRenderer.invoke('pty:write', { sessionId, data }),
    /** 同步终端尺寸（xterm fit 之后必须调，否则 PTY 换行错位） */
    resize: (sessionId, cols, rows) => ipcRenderer.invoke('pty:resize', { sessionId, cols, rows }),
    /** 结束会话（前端切目录/重开时先 kill 再 create） */
    kill: (sessionId) => ipcRenderer.invoke('pty:kill', { sessionId }),
    /** 监听终端输出；返回取消监听函数 */
    onData: (callback) => {
      const listener = (_event, payload) => callback(payload)
      ipcRenderer.on('pty:data', listener)
      return () => ipcRenderer.removeListener('pty:data', listener)
    },
    /** 监听会话退出（shell 自己 exit 时触发）；返回取消监听函数 */
    onExit: (callback) => {
      const listener = (_event, payload) => callback(payload)
      ipcRenderer.on('pty:exit', listener)
      return () => ipcRenderer.removeListener('pty:exit', listener)
    }
  },

  // ==================== 桌面宠物（实现见 electron/pet-manager.js） ====================
  // 与 onboarding / update / pty 同构：invoke 用于有返回值的动作，send 用于高频单向信号。
  // 全部失败以返回值表达（主进程 handler 内部 try/catch），渲染进程不做 try/catch 兜 UI。
  pet: {
    getState: () => ipcRenderer.invoke('pet:getState'),
    setSettings: (patch) => ipcRenderer.invoke('pet:setSettings', patch || {}),
    hideForSession: () => ipcRenderer.invoke('pet:hideForSession'),
    show: () => ipcRenderer.invoke('pet:show'),
    closePet: () => ipcRenderer.invoke('pet:closePet'),
    resetPosition: () => ipcRenderer.invoke('pet:resetPosition'),
    openMain: (route) => ipcRenderer.invoke('pet:openMain', route),
    menuOpen: () => ipcRenderer.invoke('pet:menuOpen'),
    menuClose: () => ipcRenderer.invoke('pet:menuClose'),
    /** 菜单覆盖层心跳（BUG-05）：菜单可见期间每 2s 一次，重置主进程的 5s 租约；不续期才判渲染进程卡死 */
    menuAlive: () => ipcRenderer.send('pet:menuAlive'),
    dragEnd: () => ipcRenderer.invoke('pet:dragEnd'),
    windowReady: () => ipcRenderer.send('pet:windowReady'),
    /** rects[0] 恒为本体命中矩形，其后是气泡矩形（顺序契约，见 05 §2.6） */
    setHitRects: (payload) => ipcRenderer.send('pet:setHitRects', payload || { rects: [], mode: 'pet' }),
    pointerPing: () => ipcRenderer.send('pet:pointerPing'),
    dragStart: () => ipcRenderer.send('pet:dragStart'),
    dragAlive: () => ipcRenderer.send('pet:dragAlive'),
    bubbleShown: () => ipcRenderer.send('pet:bubbleShown'),
    setBubbleVisible: (visible) => ipcRenderer.send('pet:setBubbleVisible', !!visible),
    reportPerf: (p) => ipcRenderer.send('pet:reportPerf', p || {}),
    /** 监听状态快照（任何设置/状态变化都推）；返回取消监听函数 */
    onState: (callback) => {
      const listener = (_event, data) => callback(data)
      ipcRenderer.on('pet:state', listener)
      return () => ipcRenderer.removeListener('pet:state', listener)
    },
    /** 监听路由跳转（主窗口用）；返回取消监听函数 */
    onNavigate: (callback) => {
      const listener = (_event, route) => callback(route)
      ipcRenderer.on('pet:navigate', listener)
      return () => ipcRenderer.removeListener('pet:navigate', listener)
    },

    // ==================== 第二版新增 23 个通道（19 invoke + 4 on*）====================
    // v1 的 21 个成员全部保留、语义不变；下面这些与 05 §5.5 逐行对应。
    /** 渲染进程推 token（主进程只存内存，不落盘、不打日志） */
    setAuthToken: (token) => ipcRenderer.invoke('pet:setAuthToken', token),
    chatSend: (arg) => ipcRenderer.invoke('pet:chatSend', arg || {}),
    chatSnapshot: () => ipcRenderer.invoke('pet:chatSnapshot'),
    chatClear: () => ipcRenderer.invoke('pet:chatClear'),
    reportActivity: (arg) => ipcRenderer.invoke('pet:reportActivity', arg || {}),
    proactiveGate: () => ipcRenderer.invoke('pet:proactiveGate'),
    getPendingApprovals: () => ipcRenderer.invoke('pet:getPendingApprovals'),
    getWatchScopes: () => ipcRenderer.invoke('pet:getWatchScopes'),
    watchStart: (arg) => ipcRenderer.invoke('pet:watchStart', arg || {}),
    watchStop: () => ipcRenderer.invoke('pet:watchStop'),
    watchPause: () => ipcRenderer.invoke('pet:watchPause'),
    watchResume: () => ipcRenderer.invoke('pet:watchResume'),
    watchReject: (arg) => ipcRenderer.invoke('pet:watchReject', arg || {}),
    watchReport: () => ipcRenderer.invoke('pet:watchReport'),
    getWatchAudit: () => ipcRenderer.invoke('pet:getWatchAudit'),
    walkStart: (arg) => ipcRenderer.invoke('pet:walkStart', arg || {}),
    walkAbort: (arg) => ipcRenderer.invoke('pet:walkAbort', arg || {}),
    inputOpen: () => ipcRenderer.invoke('pet:inputOpen'),
    inputClose: () => ipcRenderer.invoke('pet:inputClose'),
    /** 值守状态变化（两个渲染进程都订阅）；返回取消监听函数 */
    onWatchState: (callback) => {
      const listener = (_event, payload) => callback(payload)
      ipcRenderer.on('pet:watchState', listener)
      return () => ipcRenderer.removeListener('pet:watchState', listener)
    },
    /** 主进程把回复/主动短句推给两个渲染进程（A 与 B 同时看到同一条）；返回取消监听函数 */
    onTalk: (callback) => {
      const listener = (_event, payload) => callback(payload)
      ipcRenderer.on('pet:onTalk', listener)
      return () => ipcRenderer.removeListener('pet:onTalk', listener)
    },
    /** 走动阶段与位置；返回取消监听函数 */
    onWalkState: (callback) => {
      const listener = (_event, payload) => callback(payload)
      ipcRenderer.on('pet:walkState', listener)
      return () => ipcRenderer.removeListener('pet:walkState', listener)
    },
    /** 降级路径用：主窗口 /pet 收到后聚焦对话框输入框；返回取消监听函数 */
    focusChatInput: (callback) => {
      const listener = () => callback()
      ipcRenderer.on('pet:focusChatInput', listener)
      return () => ipcRenderer.removeListener('pet:focusChatInput', listener)
    }
  },

  /**
   * 清理本地非数据库数据（升级备份 / 已下载安装包 / 更新检测缓存）。
   * 「重置所有数据」成功后调用，确保"清空"是彻底清空（备份里不会残留数据库副本）。
   */
  clearLocalData: () => ipcRenderer.invoke('app:clearLocalData')
})
