/**
 * 桌宠管理器（Electron 主进程）
 * ----------------------------------------------------------------------------
 * 唯一懂「桌宠」语义的模块：设置读写与校验、会话状态机、窗口创建/销毁、命中判定与穿透、
 * 拖动、位置校验、菜单覆盖层、全屏让位策略、以及全部 `pet:*` IPC。
 *
 * 为什么全部集中在主进程（红线 1）：
 *   只有主进程能同时拿到 screen.getCursorScreenPoint() 与 win.getBounds()，也只有它能调
 *   setIgnoreMouseEvents —— 把这套几何算到渲染进程就是两份坐标系，命中区必然错位。
 *
 * 为什么不 require('./main.js')（红线 5）：需要的能力（backendUrl / handleActivate /
 *   getMainWindow / devMode）全部由 initPetManager(ctx) 注入，避免与 main.js 成环。
 *
 * 红线提醒（改动前先读 05 §9）：
 *   · 拖动期间 ignore 恒 false（refreshMouseIgnore 的 dragging 守卫不得删）
 *   · 拖动结束只走 finishDrag() 一个出口
 *   · 任何路径都不调 win.focus()/show()，只 showInactive()
 *   · 命中矩形只用于命中判定，不参与窗口定位
 */

const { app, BrowserWindow, ipcMain, screen } = require('electron')
const { spawn } = require('child_process')
const path = require('path')
const fs = require('fs')
const { initPetApi } = require('./pet-api')
const { initPetWatch } = require('./pet-watch')
const { initPetTalk } = require('./pet-talk')

// ── 常量（唯一真值；前端通过 pet:getState.effective 拿副本，不自己算）──────────────
const DESIGN_CANVAS = 200        // 02 §5.6：所有形象等比缩放同一份 200×200 设计画布
const HIT_PAD = 4               // 命中矩形外扩（EX-09：±4px 在 CSS px 下加，不随档位缩放）
const BUBBLE_W = 148            // 气泡宽（单行 148；**不动**，guard ⑩ 与前端 PET_BUBBLE_W 同源）
const BUBBLE_RESERVE = 100      // 顶部气泡预留（REQ-20261220-001：4 行 4×18+16=88 + 底距 8 = 96 ≤ 100）
const PET_BUBBLE_MAX_W = 220    // 折行气泡最大宽（与 frontend utils/pet.ts 同源，guard ⑩ 校验）
const WIN_MIN_W = PET_BUBBLE_MAX_W + 8   // 窗口最小宽 = 折行最大宽 + 左右各 4（**公式**，不写死第二份）
const SETTINGS_GEOM_REV = 2     // settings.json 的 version：2 = position 已按新几何（winW 228 / RESERVE 100）迁移过
const ANCHOR_GAP = 16           // 默认锚点：右 16 / 底 16（workArea 右下角）
const SCALE_PX = { sm: 120, md: 160, lg: 200 }
// 与 utils/pet-avatars/index.ts 同源（check:pet ⑩ 强制一致）
const AVATAR_IDS = ['dafeiyu', 'gpt', 'claude', 'doubao', 'gemini']
const CURSOR_POLL_MS = 100      // 主进程常驻定时器只有这 1 个（仅可见时）
const DRAG_POLL_MS = 16         // 拖动：按光标轮询驱动 setPosition（不用 -webkit-app-region）
const DRAG_ALIVE_TIMEOUT_MS = 2000   // 渲染进程 500ms 心跳，2s 未到即收尾（IMP-2）
const WINDOW_READY_TIMEOUT_MS = 3000 // 渲染进程 windowReady 未到也先显示（宁可显示不空白）
const MENU_OVERLAY_TIMEOUT_MS = 5000 // 菜单覆盖层**租约时长**：前端每 2s 用 pet:menuAlive 续期，连续 5s 无续期才判渲染进程卡死（BUG-05）
const FS_POLL_FALLBACK_MS = 500     // 全屏探针看门狗周期：该有探针却没在跑时按此周期重启（隐藏态也必须能测到「退出全屏」，BUG-04）
const FS_RESTART_MIN_GAP_MS = 2000  // 看门狗重启探针的最小间隔（防「探针起不来」时 500ms 一次重启风暴）
const FS_ENTER_CONFIRM = 2      // 进入全屏需连续 2 次确认（≈1.0~1.5s，退出 1 次即恢复）
const FS_FIRST_LINE_TIMEOUT_MS = 3000
// ── 第二版新增常量（走动 / 输入框 / 值守宽限窗）─────────────────────────────────
const WALK_TICK_MS = 16          // 走动位移步进：瞬态定时器（不计入常驻预算）
const WALK_SPEED_PX_S = 60        // 速度 60px/s（去程与回程同速）
const WALK_EDGE_PAD = 8           // 贴边留 8px
const WALK_MIN_RANGE_PX = 80      // 可用宽度 <80 → 本次不走（跨屏/贴边）
const WALK_MAX_RANGE_PX = 320
// ★ BUG2-07：原 WALK_SETTLE_PX（回程残余 ≤20px 直接归位）已删除 —— 回程改为**同样 60px/s 匀速走回**
const WALK_MAX_MS = 20000         // 单次走动上限
const INPUT_W = 320               // 输入框期窗口宽
const INPUT_BOX = { x: 20, y: 8, w: 280, h: 36 }   // 复用顶部 bubbleReserve 带 → 窗口高度不变
// ★ BUG2-01 修正：这是**失联 / 失焦兑底窗口**（3s），**不是「打开即计时」**：
//   只有「窗口失焦且未再获焦」或「渲染进程失联 / 无响应」时才起这 3s；
//   用户任何输入（before-input-event）或重新获焦立刻清零 → 空闲 30s 不敲字输入框也仍在。
//   原意图（窗口不得钉在 320 宽且可聚焦）保留：失联/隐藏/销毁时仍在 3s 内复原 bounds + focusable:false。
const INPUT_WATCHDOG_MS = 3000
/**
 * 置顶看门狗周期：Windows 上窗口的置顶位（WS_EX_TOPMOST）会被系统 / 窗口操作洗掉
 * （showInactive、覆盖层进出、走动定位……）——一旦掉了，桌宠会被**任意普通窗口**盖住。
 * 低频重新声明一次置顶（settings.alwaysOnTop=false 时什么都不做）。
 * ★ 2026-12-21：钉钉截图（Ctrl+Shift+A，Qt 全屏遮罩）实测会把其它置顶窗口的 WS_EX_TOPMOST
 *   清掉并在截图期间持续压制 → 心跳从 4s 压到 1s（只在真丢了的时候才 SetWindowPos，平时零开销）。
 */
const TOPMOST_KEEPER_MS = 1000
const WATCH_GRACE_DEFAULT_MS = 3000
const WATCH_GRACE_MIN_MS = 500
const WATCH_GRACE_MAX_MS = 60000
const DEFAULTS = {
  enabled: true,
  avatarId: 'dafeiyu',
  scale: 'md',
  opacity: 100,
  alwaysOnTop: true,
  hideOnFullscreen: true,
  position: null,
  hintShown: false,
  // ↓ 第二版新增 3 项（watchGraceMs 是隐藏字段：不在 DEFAULTS / SETTING_KEYS 里，只能改 JSON 或环境变量）
  petLlmEnabled: true,
  petProactiveEnabled: true,
  watchDefaultDurationMin: 30,
  // 桌宠对话用哪个 Provider / 模型（空串 = 自动：第一个可用 Provider + 它的默认模型）
  petLlmProvider: '',
  petLlmModel: ''
}

// ── 模块级状态（单例；只存在于主进程内存）──────────────────────────────────────
let ctx = null                   // { backendUrl, isMac, isWin, devMode, getMainWindow, handleActivate }
let settings = { ...DEFAULTS }
let readFailed = false
let session = { hiddenInSession: false, hiddenByFullscreen: false, fullscreenOverride: false }
let petWin = null
let hitRects = []                // 窗口本地 CSS px；rects[0] 恒为本体命中矩形（D-5 顺序契约）
let hitMode = 'pet'              // 'pet' | 'overlay'
let lastHit = null
let lastHitCount = -1             // BUG2-03 复核：hitRects 条数变化时落一条日志（取证用）
let dragging = false
let dragOrigin = null
let dragTimer = null
let dragAliveTimer = null
let cursorTimer = null
let menuStage = null
let menuTimer = null
let fullscreen = false
let fsProbe = null
let fsSupported = false
let fsReason = ''
let fsEnterCount = 0
let fsFirstLineTimer = null
let fsWatchdogTimer = null
let fsNextRestartAt = 0
let windowReadyTimer = null
let topmostKeeperTimer = null
let topmostLogAt = 0
let topmostFocusBound = false
let perf = null
let lastDragEnd = { ok: true, position: null }
let ipcRegistered = false
let displayListenersBound = false
// ── 第二版新增模块级状态 ────────────────────────────────────────────────
let walk = null                  // { origin:{x,y}, x, y, dir, remaining, phase, startedAt, timer }
let inputStage = null            // 输入框打开前的 stage bounds（close 时复原）
let hitRectsSnapshot = null      // open 时快照 hitRects，close 时回滚（不依赖渲染进程重报）
let inputWatchdog = null         // 输入框失联/失焦兑底定时器（BUG2-01：非「打开即计时」）
let inputWatchdogWhy = null      // 兑底原因：blur | unresponsive | open-unfocused
let inputLivenessBound = false   // webContents / 窗口事件是否已绑（只绑一次）
let inputSupported = true        // setFocusable 能否运行时切换（实机判定；false → 渲染进程走降级）
let hiddenWatchGraceMs = null    // 只从盘上 JSON 解析；不进 settings 对象、不进 UI
let watchApi = null              // pet-watch 实例
let talkApi = null               // pet-talk 实例
let petApi = null                // pet-api 实例

// ── 小工具 ────────────────────────────────────────────────────────────────
function isFiniteNum (v) { return typeof v === 'number' && Number.isFinite(v) }
function clamp (v, lo, hi) { return Math.min(Math.max(v, lo), hi) }
function isObj (v) { return !!v && typeof v === 'object' }

// ── 设置读写与校验（红线 2：校验只做一次，就在 sanitizeSettings）──────────────────
function settingsPath () {
  return path.join(app.getPath('userData'), 'pet-settings.json')
}

function sanitizeSettings (raw) {
  const s = isObj(raw) ? raw : {}
  let opacity = Math.round((isFiniteNum(s.opacity) ? s.opacity : DEFAULTS.opacity) / 10) * 10
  opacity = clamp(opacity, 40, 100)
  const position = (isObj(s.position) && isFiniteNum(s.position.x) && isFiniteNum(s.position.y))
    ? { x: Math.round(s.position.x), y: Math.round(s.position.y) }
    : null
  return {
    enabled: typeof s.enabled === 'boolean' ? s.enabled : DEFAULTS.enabled,
    avatarId: AVATAR_IDS.includes(s.avatarId) ? s.avatarId : DEFAULTS.avatarId,
    scale: ['sm', 'md', 'lg'].includes(s.scale) ? s.scale : DEFAULTS.scale,
    opacity,
    alwaysOnTop: typeof s.alwaysOnTop === 'boolean' ? s.alwaysOnTop : DEFAULTS.alwaysOnTop,
    hideOnFullscreen: typeof s.hideOnFullscreen === 'boolean' ? s.hideOnFullscreen : DEFAULTS.hideOnFullscreen,
    position,
    hintShown: typeof s.hintShown === 'boolean' ? s.hintShown : DEFAULTS.hintShown,
    // 第二版新增 3 项；watchGraceMs 故意不在这里（它不进 UI 白名单，红线 8）
    petLlmEnabled: typeof s.petLlmEnabled === 'boolean' ? s.petLlmEnabled : DEFAULTS.petLlmEnabled,
    petProactiveEnabled: typeof s.petProactiveEnabled === 'boolean' ? s.petProactiveEnabled : DEFAULTS.petProactiveEnabled,
    watchDefaultDurationMin: [15, 30, 60, 120].includes(s.watchDefaultDurationMin)
      ? s.watchDefaultDurationMin : DEFAULTS.watchDefaultDurationMin,
    // 桌宠对话模型选择（空串 = 自动）；去空白 + 截断防脏数据
    petLlmProvider: typeof s.petLlmProvider === 'string'
      ? s.petLlmProvider.trim().slice(0, 64) : DEFAULTS.petLlmProvider,
    petLlmModel: typeof s.petLlmModel === 'string'
      ? s.petLlmModel.trim().slice(0, 128) : DEFAULTS.petLlmModel
  }
}

/** 读盘。文件不存在 → 全默认（首启是正常路径）；JSON 损坏 → 全默认 + readFailed=true */
function loadSettings () {
  const file = settingsPath()
  if (!fs.existsSync(file)) {
    settings = { ...DEFAULTS }
    hiddenWatchGraceMs = null
    readFailed = false
    return
  }
  try {
    const parsed = JSON.parse(fs.readFileSync(file, 'utf8'))
    settings = sanitizeSettings(parsed)
    // 隐藏字段只在这里解析（不进 sanitizeSettings 白名单，UI 改不了它；见 05 §9.1）
    hiddenWatchGraceMs = isObj(parsed) && isFiniteNum(parsed.watchGraceMs) ? parsed.watchGraceMs : null
    // ★ REQ-20261220-001：旧几何（winW 148/160/200、RESERVE 56）存下的 position 一次性迁移（version 1→2）
    //   换算：x − Δw/2、y − Δh（Δh = 100 − 56 = 44）→ 宠物屏幕坐标逐像素不变；随后 clampPos 夹回 workArea
    //   幂等：写盘失败 → 文件仍 version:1 → 下次从同一个旧值重算（不二次位移）
    const rawRev = isObj(parsed) && isFiniteNum(parsed.version) ? parsed.version : 0
    if (settings.position && rawRev < SETTINGS_GEOM_REV) {
      const g = geometry(settings.scale)
      const legacyWinW = Math.max(g.renderSize, BUBBLE_W)      // 改前 winW（148/160/200）
      const dw = g.winW - legacyWinW                           // 80 / 68 / 28
      settings = {
        ...settings,
        position: clampPos({
          x: Math.round(settings.position.x - dw / 2),
          y: Math.round(settings.position.y - (BUBBLE_RESERVE - 56))
        }, g)
      }
      writeSettings(settings)                                  // 立刻回写 → payload version: 2
    }
    readFailed = false
  } catch (e) {
    console.warn('[pet] 读取本机设置失败，已回落默认值: ' + (e && e.message))
    settings = { ...DEFAULTS }
    readFailed = true
  }
}

/** 写盘（原子：写 .tmp 再 rename）。**失败时保留内存值**——本次运行照常生效，重启回旧值 */
function writeSettings (next) {
  const file = settingsPath()
  const tmp = file + '.tmp'
  try {
    // ★ 必须把隐藏字段带回去（D5-03）：sanitizeSettings 会丢掉白名单外字段，
    // 若只写 {version, ...next}，用户改一次设置就会把注入的 watchGraceMs 洗掉。
    const payload = hiddenWatchGraceMs == null
      ? { version: SETTINGS_GEOM_REV, ...next }
      : { version: SETTINGS_GEOM_REV, ...next, watchGraceMs: hiddenWatchGraceMs }
    fs.writeFileSync(tmp, JSON.stringify(payload, null, 2), 'utf8')
    fs.renameSync(tmp, file)   // 原子替换，避免半截 JSON
    readFailed = false
    return { ok: true }
  } catch (e) {
    console.warn('[pet] 写盘失败: ' + (e && e.message))
    try { if (fs.existsSync(tmp)) fs.unlinkSync(tmp) } catch { /* 清理失败忽略 */ }
    return { ok: false, error: '写入本机设置失败' }
  }
}

function saveSettings (patch) {
  const next = sanitizeSettings({ ...settings, ...(isObj(patch) ? patch : {}) })
  const res = writeSettings(next)
  settings = next
  return res
}

// ── 状态派生与快照（红线 1：真值只在主进程）───────────────────────────────────────
function deriveStatus () {
  if (!settings.enabled) return 'closed'
  if (session.hiddenInSession) return 'hiddenSession'
  if (session.hiddenByFullscreen && !session.fullscreenOverride) return 'hiddenFullscreen'
  return 'visible'
}

/** 窗口/舞台几何（唯一公式，04 §6.8）：winW 稳态恒 max(scale, WIN_MIN_W)、winH = scale + 100（REQ-20261220-001） */
function geometry (scaleKey) {
  const renderSize = SCALE_PX[scaleKey] || SCALE_PX.md
  const winW = Math.max(renderSize, WIN_MIN_W)
  const winH = renderSize + BUBBLE_RESERVE
  return { renderSize, winW, winH, stageX: (winW - renderSize) / 2, stageY: BUBBLE_RESERVE }
}

function snapshot () {
  const g = geometry(settings.scale)
  const snap = {
    status: deriveStatus(),
    settings: { ...settings },
    readFailed,
    fullscreenDetect: { supported: fsSupported, reason: fsReason },
    effective: {
      size: g.renderSize,
      height: g.winH,
      bubbleReserve: BUBBLE_RESERVE,
      alwaysOnTop: settings.alwaysOnTop,
      winW: g.winW,
      renderScale: g.renderSize / DESIGN_CANVAS,   // kv = 0.6 / 0.8 / 1.0
      designCanvas: DESIGN_CANVAS,
      hitPad: HIT_PAD,
      // 第二版新增（06 断言注入生效 / 实机判定 setFocusable 是否可用）
      watchGraceMs: resolveWatchGraceMs(),
      focusable: petWin && !petWin.isDestroyed() ? petWin.isFocusable() : false,
      inputSupported
    },
    session: { ...session },
    // 第二版新增：对话与值守的摘要（供 /pet 与宠物窗读）
    talk: talkApi ? {
      inFlight: talkApi.snapshot().inFlight,
      todayProactive: talkApi.snapshot().todayProactive,
      hourProactive: talkApi.snapshot().hourProactive
    } : { inFlight: false, todayProactive: 0, hourProactive: 0 },
    watch: watchApi ? watchApi.snapshot() : null,
    walk: walk ? { phase: walk.phase, x: Math.round(walk.x), y: Math.round(walk.y) } : null
  }
  if (ctx && ctx.devMode && perf) snap.debug = { perf: { ...perf } }
  return snap
}

function broadcast () {
  const snap = snapshot()
  for (const w of BrowserWindow.getAllWindows()) {
    if (!w || w.isDestroyed() || !w.webContents) continue
    try { w.webContents.send('pet:state', snap) } catch { /* 窗口正在销毁：忽略 */ }
  }
  return snap
}

// ── 位置（T4）──────────────────────────────────────────────────────────────
/** 默认锚点（REQ-20261220-001 §2.5 路径 A，两步，缺一不可）：
 *  ① 宠物中心锚定：x 加 +Δw/2 让宠物中心与改前重合（Q-5）
 *  ② 再夹进 workArea（Q-6，窗口必在屏内）→ sm/md 宠物中心相对改前一次性左移 24/18px（lg 0）
 */
function anchorPos () {
  const d = screen.getPrimaryDisplay().workArea
  const g = geometry(settings.scale)
  const legacyWinW = Math.max(g.renderSize, BUBBLE_W)        // 改前 winW（148/160/200）
  const dw = g.winW - legacyWinW                             // 80 / 68 / 28
  return clampPos({
    x: d.x + d.width - ANCHOR_GAP - g.winW + dw / 2,
    y: d.y + d.height - g.winH - ANCHOR_GAP
  }, g)
}

/** 「宠物中心」= 本体绘制区中心（≡ stage 中心）——两条分支都用它判是否在某个 workArea 内 */
function petCenter (pos, g) {
  return { x: pos.x + g.winW / 2, y: pos.y + g.winH - g.renderSize / 2 }
}

function inAnyWorkArea (center) {
  return screen.getAllDisplays().some(d => {
    const a = d.workArea
    return center.x >= a.x && center.x <= a.x + a.width && center.y >= a.y && center.y <= a.y + a.height
  })
}

/** 启动 / 恢复 / 显示器变化：位置不合法就回落默认锚点（不写盘 —— EX-13） */
function displayPos (pos) {
  const g = geometry(settings.scale)
  if (!pos) return anchorPos()
  return inAnyWorkArea(petCenter(pos, g)) ? { x: pos.x, y: pos.y } : anchorPos()
}

/** 松手落位：夹回最近 workArea（整只可见，EX-12）。第二参可传目标尺寸的几何量 */
function clampPos (pos, g) {
  const geo = g || geometry(settings.scale)
  const c = petCenter(pos, geo)
  const d = screen.getDisplayNearestPoint({ x: Math.round(c.x), y: Math.round(c.y) }).workArea
  return {
    x: Math.round(clamp(pos.x, d.x, d.x + d.width - geo.winW)),
    y: Math.round(clamp(pos.y, d.y, d.y + d.height - geo.winH))
  }
}

/**
 * 改尺寸保持中心点（EX-38）。
 * **旧档位必须显式传入**：调用方若先 saveSettings，内存里的 settings.scale 已是新值，
 * 函数内再读就会用新 winW/winH 去解旧 bounds → 中心点偏（sm↔md 纵向偏 20px）。
 */
function setScaleKeepCenter (prevScale, nextScale) {
  const cur = (petWin && !petWin.isDestroyed()) ? petWin.getBounds() : displayPos(settings.position)
  const oldG = geometry(prevScale)
  const center = petCenter(cur, oldG)
  const ng = geometry(nextScale)
  const raw = { x: Math.round(center.x - ng.winW / 2), y: Math.round(center.y - ng.winH + ng.renderSize / 2) }
  const next = clampPos(raw, ng)
  writeSettings({ ...settings, position: next })
  settings = { ...settings, position: next }
  if (petWin && !petWin.isDestroyed()) {
    petWin.setBounds({ x: next.x, y: next.y, width: ng.winW, height: ng.winH })
  }
}

// ── 窗口创建 / 销毁（T1 / T6）────────────────────────────────────────────────
function ensurePetWindow () {
  if (petWin && !petWin.isDestroyed()) return petWin
  const g = geometry(settings.scale)
  const pos = displayPos(settings.position)
  const win = new BrowserWindow({
    x: pos.x, y: pos.y, width: g.winW, height: g.winH,
    frame: false, transparent: true, hasShadow: false,
    resizable: false, movable: false, minimizable: false, maximizable: false, fullscreenable: false,
    skipTaskbar: true, alwaysOnTop: !!settings.alwaysOnTop, focusable: false, show: false,
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      preload: path.join(__dirname, 'preload.js')
      // 不抄 splash 的 backgroundThrottling:false —— 隐藏态需要 Chromium 降频（0 通道）
    }
  })
  win.__ccPet = true   // M-2：handleActivate 的候选过滤必须排除它（否则 macOS 点 Dock 把宠物窗当主界面）
  petWin = win
  // 常驻穿透：没有收到命中矩形之前也不可点（SUG-6：宁可不点，不可乱点）
  win.setIgnoreMouseEvents(true, { forward: true })
  win.loadURL(`${ctx.backendUrl}/v3/pet-window.html`).catch(e => {
    console.warn('[pet] 加载宠物窗失败: ' + (e && e.message))
  })
  wireWindowEvents(win)
  windowReadyTimer = setTimeout(() => {
    // 渲染进程 3s 没报 windowReady 也先显示（宁可显示也不空白）
    if (petWin === win && !win.isDestroyed() && !win.isVisible()) {
      console.warn('[pet] windowReady 超时，强制 showInactive')
      win.showInactive()
    }
  }, WINDOW_READY_TIMEOUT_MS)
  if (ctx.devMode) {
    try { win.webContents.openDevTools({ mode: 'detach' }) } catch { /* 仅调试 */ }
  }
  startCursorPoll()
  syncProbe()
  console.log('[pet] 建窗 bounds=' + JSON.stringify({ x: pos.x, y: pos.y, w: g.winW, h: g.winH })
    + ' status=' + deriveStatus())
  return win
}

function wireWindowEvents (win) {
  let retry = 0
  let rebuilt = 0
  win.webContents.on('did-fail-load', (_e, code, desc) => {
    if (retry < 3) {
      retry += 1
      console.warn('[pet] 页面加载失败（第 ' + retry + ' 次重试）: ' + desc)
      setTimeout(() => { if (!win.isDestroyed()) win.reload() }, 1200)
      return
    }
    console.warn('[pet] 页面加载连续失败: ' + desc)
    session.hiddenInSession = true
    if (!win.isDestroyed()) win.hide()
    stopCursorPoll()
    stopProbe()
    broadcast()
  })
  win.webContents.on('render-process-gone', () => {
    console.warn('[pet] 渲染进程异常退出')
    if (rebuilt < 1) {
      rebuilt += 1
      destroyPetWindow()
      if (deriveStatus() === 'visible') ensurePetWindow()   // 重建后渲染进程必须重报 rects
      return
    }
    session.hiddenInSession = true
    broadcast()
  })
  win.on('closed', () => {
    if (petWin === win) {
      petWin = null
      // 被系统/OS 关掉（不是本模块 destroy 触发）→ 记一次「本次运行隐藏」
      if (session.hiddenInSession !== true) {
        session.hiddenInSession = true
        console.log('[pet] 窗口被销毁 → hiddenSession')
        broadcast()
      }
    }
  })
}

/** 同步、幂等、无 await（红线 7：不得阻止 window-all-closed 触发） */
function destroyPetWindow () {
  clearTimeout(windowReadyTimer); windowReadyTimer = null
  clearTimeout(menuTimer); menuTimer = null
  // BUG2-01：窗口销毁时把输入框的失联兑底定时器一并清掉，下次重建重新绑事件
  clearInputWatchdog()
  inputLivenessBound = false
  stopCursorPoll()
  stopProbe()
  clearDragTimers()
  menuStage = null
  hitRects = []
  lastHit = null
  hitMode = 'pet'
  dragging = false
  dragOrigin = null
  if (petWin && !petWin.isDestroyed()) petWin.destroy()   // destroy 而非 close（close 会被拦阻）
  petWin = null
}

// ── 性能观测（仅 PET_PERF_LOG=1 时启用；供 08 复测 TC-78 / TC-81 用，**默认不启**）───────
// 为什么加：测试用 WMI 原始计数器采样，口径不稳定（且本轮机器带 OrayIddDriver 虚拟显示）。
// `app.getAppMetrics()` 是 Electron 自带的逐进程 CPU%/WS 读数，与本产品同源，复测时比 WMI 更可对账。
// 用环境变量门控而不是 DEV_MODE：保证默认运行下主进程定时器数量仍为 1（不破 04 §7.3(c) 的「定时器 1 个」判据）。
let perfLogTimer = null

function startPerfLog () {
  if (perfLogTimer) return
  perfLogTimer = setInterval(() => {
    try {
      const rows = app.getAppMetrics().map(m => {
        const cpu = m.cpu && typeof m.cpu.percentCPUUsage === 'number' ? m.cpu.percentCPUUsage.toFixed(2) : '0.00'
        const mem = m.memory && typeof m.memory.workingSetSize === 'number' ? (m.memory.workingSetSize / 1024).toFixed(1) : '0.0'
        return `${m.pid}:${m.type}:cpu=${cpu}%:mem=${mem}MB`
      })
      console.log('[pet][perf] ' + rows.join(' | '))
    } catch (e) {
      console.warn('[pet][perf] 采样失败（忽略）: ' + (e && e.message))
    }
  }, 30000)
}

function stopPerfLog () {
  if (perfLogTimer) { clearInterval(perfLogTimer); perfLogTimer = null }
}

function dispose () {
  stopFsWatchdog()
  stopPerfLog()
  stopTopmostKeeper()
  // 第二版：先停新增模块，再销毁窗口（顺序不能反：watch 依赖可见性回调）
  if (walk) finishWalk('dispose')
  if (inputStage) finishInput('dispose')
  if (watchApi) watchApi.dispose()
  if (talkApi) talkApi.dispose()
  destroyPetWindow()
  if (displayListenersBound) {
    screen.removeListener('display-added', onDisplayChange)
    screen.removeListener('display-removed', onDisplayChange)
    screen.removeListener('display-metrics-changed', onDisplayChange)
    displayListenersBound = false
  }
}

// ── 命中与穿透（T3；红线 16：两个守卫不得删）───────────────────────────────────
function refreshMouseIgnore () {
  if (!petWin || petWin.isDestroyed() || !petWin.isVisible()) return
  if (hitMode === 'overlay') { petWin.setIgnoreMouseEvents(false); return }   // 菜单覆盖层：全窗可点
  if (dragging) { petWin.setIgnoreMouseEvents(false); return }                // 拖动期锁定，不重算
  if (!hitRects.length) {                                                     // 首帧/重建未上报 → 宁可不点
    if (lastHit !== false) { lastHit = false; petWin.setIgnoreMouseEvents(true, { forward: true }) }
    return
  }
  const c = screen.getCursorScreenPoint()
  const b = petWin.getBounds()
  const lx = c.x - b.x
  const ly = c.y - b.y
  const hit = hitRects.some(r => lx >= r.x && lx <= r.x + r.w && ly >= r.y && ly <= r.y + r.h)
  if (hit !== lastHit) {
    lastHit = hit
    petWin.setIgnoreMouseEvents(!hit, { forward: true })
    console.log('[pet] 命中切换 ignore=' + (!hit))
  }
}

function startCursorPoll () {
  if (cursorTimer) return
  cursorTimer = setInterval(refreshMouseIgnore, CURSOR_POLL_MS)
}

function stopCursorPoll () {
  if (cursorTimer) { clearInterval(cursorTimer); cursorTimer = null }
}

// ── 拖动（T4；红线 16：任何拖动结束只走 finishDrag 一个出口）─────────────────────
function clearDragTimers () {
  if (dragTimer) { clearInterval(dragTimer); dragTimer = null }
  if (dragAliveTimer) { clearTimeout(dragAliveTimer); dragAliveTimer = null }
}

function armDragAlive () {
  if (dragAliveTimer) clearTimeout(dragAliveTimer)
  dragAliveTimer = setTimeout(() => {
    console.warn('[pet] 拖动心跳超时 → finishDrag')
    finishDrag('heartbeat')
  }, DRAG_ALIVE_TIMEOUT_MS)
}

function beginDrag () {
  if (!petWin || petWin.isDestroyed() || dragging) return
  const b = petWin.getBounds()
  const c = screen.getCursorScreenPoint()
  dragOrigin = { winX: b.x, winY: b.y, cursorX: c.x, cursorY: c.y }
  dragging = true
  refreshMouseIgnore()   // 立刻 ignore=false 并锁定
  dragTimer = setInterval(() => {
    if (!petWin || petWin.isDestroyed() || !dragOrigin) return
    const n = screen.getCursorScreenPoint()
    petWin.setPosition(
      Math.round(dragOrigin.winX + (n.x - dragOrigin.cursorX)),
      Math.round(dragOrigin.winY + (n.y - dragOrigin.cursorY))
    )
  }, DRAG_POLL_MS)
  armDragAlive()
}

/** 拖动结束的唯一出口：松手 / 心跳超时 / 全屏中断 / 窗口隐藏 / 重复 dragEnd 全部走这里 */
function finishDrag (reason) {
  clearDragTimers()
  if (!dragging) return lastDragEnd     // 幂等：重复调用返回上次结果
  dragging = false
  dragOrigin = null
  if (petWin && !petWin.isDestroyed()) {
    const clamped = clampPos(petWin.getBounds())
    petWin.setPosition(clamped.x, clamped.y)      // 越界则夹回（EX-12）
    settings = { ...settings, position: clamped }
    writeSettings(settings)
    lastDragEnd = { ok: true, position: clamped }
  } else {
    lastDragEnd = { ok: false, position: null }
  }
  console.log('[pet] 拖动结束（' + reason + '）→ 落位 ' + JSON.stringify(lastDragEnd.position))
  refreshMouseIgnore()
  broadcast()
  return lastDragEnd
}

// ── 菜单覆盖层（T10；5s 兜底）─────────────────────────────────────────────────
/**
 * 菜单覆盖层租约（BUG-05）：每次续期把 5s 倒计时重置。
 * 目的：区分「用户还在看菜单」与「渲染进程卡死」—— 只有后者才该被强制关掉。
 * 前端在菜单可见期间每 2s 发一次 `pet:menuAlive`（renderer: usePetMenu 的心跳）。
 */
function armMenuLease () {
  if (menuTimer) clearTimeout(menuTimer)
  menuTimer = setTimeout(() => {
    console.warn('[pet] 菜单覆盖层 5s 无心跳续期 → 判定渲染进程卡死，强制关闭')
    menuClose()
  }, MENU_OVERLAY_TIMEOUT_MS)
}

/**
 * Electron `Rectangle {x,y,width,height}` → 对外契约 `PetRect {x,y,w,h}`（BUG-06）。
 * `pet:menuOpen` 回包的 wa / stage 必须过这一步：前端 usePetMenu 读的是 `wa.w` / `wa.h`，
 * 直接传 Electron 的 Rectangle 会拿到 undefined → 夹紧分支算出 NaN → 菜单落到屏幕 x≈0
 * （实机 2/2 复现）。已兼容传入已是 `{x,y,w,h}` 的对象（幂等）。
 */
function toPetRect (r) {
  if (!r) return { x: 0, y: 0, w: 0, h: 0 }
  return {
    x: r.x,
    y: r.y,
    w: typeof r.w === 'number' ? r.w : r.width,
    h: typeof r.h === 'number' ? r.h : r.height
  }
}

function menuOpen () {
  if (!petWin || petWin.isDestroyed() || !petWin.isVisible()) return null
  const g = geometry(settings.scale)
  menuStage = petWin.getBounds()
  const center = petCenter(menuStage, g)
  const display = screen.getDisplayNearestPoint({ x: Math.round(center.x), y: Math.round(center.y) })
  petWin.setAlwaysOnTop(true)              // 临时置顶（关闭后恢复 settings.alwaysOnTop）
  petWin.setBounds(display.workArea)       // 覆盖层：整块 workArea（不调 focus()，不违反 AC7）
  hitMode = 'overlay'
  lastHit = null
  petWin.setIgnoreMouseEvents(false)       // 临时接管点击
  armMenuLease()                           // 租约：前端每 2s 用 pet:menuAlive 续期（见 armMenuLease）
  // pet = **本体包围盒**（IMP-1）：rects[0] 是命中矩形（bbox ±HIT_PAD），向内收 4px 还原。
  // 不还原的话 03 EX-20 的「菜单与宠物间隔 6px」会系统性变成 10px。
  const hit = hitRects[0]
  const petRect = hit
    ? {
        x: hit.x + HIT_PAD,
        y: hit.y + HIT_PAD,
        w: Math.max(1, hit.w - 2 * HIT_PAD),
        h: Math.max(1, hit.h - 2 * HIT_PAD)
      }
    : { x: g.stageX, y: g.stageY, w: g.renderSize, h: g.renderSize }   // 退化兜底（rects 尚未上报）
  // ★ 回包一律是 PetRect { x, y, w, h }（BUG-06）：wa / stage 源头是 Electron 的
  // Rectangle { x, y, width, height }，必须显式规范化；pet 本来就是这个口径。
  const waRect = toPetRect(display.workArea)
  const stageRect = toPetRect(menuStage)
  console.log('[pet] 菜单覆盖层进入 wa=' + JSON.stringify(waRect) + ' stage=' + JSON.stringify(stageRect)
    + ' pet=' + JSON.stringify(petRect))
  return { wa: waRect, stage: stageRect, pet: petRect }
}

function menuClose () {
  if (menuTimer) { clearTimeout(menuTimer); menuTimer = null }
  if (hitMode !== 'overlay' && !menuStage) return broadcast()
  const stage = menuStage
  menuStage = null
  hitMode = 'pet'
  lastHit = null
  if (petWin && !petWin.isDestroyed()) {
    if (stage) petWin.setBounds(stage)                   // 同一 tick 恢复 stage bounds
    petWin.setAlwaysOnTop(!!settings.alwaysOnTop)        // 恢复设定值
    refreshMouseIgnore()                                 // 关后穿透立即恢复
  }
  console.log('[pet] 菜单覆盖层退出')
  return broadcast()
}

function menuCloseIfOpen () {
  if (hitMode === 'overlay') menuClose()
}

// ── 全屏让位（T5；仅 Windows 有探针，其余平台 supported=false）───────────────────
// BUG-04：探针的「需要与否」不能只看 status==='visible' —— 进入全屏隐藏后仍需继续采样，
// 否则永远等不到 fs=0，「退出全屏 ≤3s 自动恢复」直接失效。所以这里把 hiddenFullscreen
// 也算作需要探针；又因为探针可能被系统/异常带走，另配一个 FS_POLL_FALLBACK_MS 周期的看门狗兜底重启。
function needsProbe () {
  if (!ctx || !ctx.isWin || !settings.hideOnFullscreen) return false
  const st = deriveStatus()
  return st === 'visible' || session.hiddenByFullscreen
}

function syncProbe () {
  if (!ctx) return
  if (!ctx.isWin) {
    fsSupported = false
    fsReason = ctx.isMac ? 'macos-unsupported' : 'linux-unsupported'
    stopProbe()
    return
  }
  const should = needsProbe()
  if (should && !fsProbe) startProbe()
  if (!should && fsProbe) stopProbe()
}

/** 看门狗（BUG-04）：需要探针却没在跑时按 FS_POLL_FALLBACK_MS 周期补起（带最小重启间隔） */
function startFsWatchdog () {
  if (fsWatchdogTimer) return
  fsWatchdogTimer = setInterval(() => {
    if (!needsProbe()) return
    if (fsProbe) return
    if (Date.now() < fsNextRestartAt) return
    fsNextRestartAt = Date.now() + FS_RESTART_MIN_GAP_MS
    console.warn('[pet] 全屏探针缺失 → 看门狗重启')
    startProbe()
  }, FS_POLL_FALLBACK_MS)
}

function stopFsWatchdog () {
  if (fsWatchdogTimer) { clearInterval(fsWatchdogTimer); fsWatchdogTimer = null }
}

function startProbe () {
  if (fsProbe) return
  const script = path.join(__dirname, 'pet-fullscreen-probe.ps1')
  try {
    fsProbe = spawn('powershell.exe', ['-NoProfile', '-NoLogo', '-ExecutionPolicy', 'Bypass', '-File', script], {
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'ignore']
    })
  } catch (e) {
    fsSupported = false
    fsReason = 'probe-spawn-failed'
    console.warn('[pet] 探针启动失败: ' + (e && e.message))
    return
  }
  fsSupported = true
  fsReason = ''
  fsEnterCount = 0
  if (fsFirstLineTimer) clearTimeout(fsFirstLineTimer)
  fsFirstLineTimer = setTimeout(() => {
    if (fsProbe && !fsSupported) return
    // 3s 内没有首行 → 判定不可用（例如 PowerShell 被组策略禁用）
    fsSupported = false
    fsReason = 'probe-no-output'
    console.warn('[pet] 探针无输出，全屏检测降级')
    stopProbe()
    broadcast()
  }, FS_FIRST_LINE_TIMEOUT_MS)
  let buf = ''
  fsProbe.stdout.on('data', (chunk) => {
    buf += chunk.toString('utf8')
    let idx
    while ((idx = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, idx).trim()
      buf = buf.slice(idx + 1)
      if (!line) continue
      if (fsFirstLineTimer) { clearTimeout(fsFirstLineTimer); fsFirstLineTimer = null }
      const parts = line.split('|')
      if (parts[0] !== 'FS') continue
      onFullscreen(parts[1] === '1')
    }
  })
  fsProbe.on('exit', (code) => {
    fsProbe = null
    if (fsFirstLineTimer) { clearTimeout(fsFirstLineTimer); fsFirstLineTimer = null }
    if (code !== 0 && fsReason !== 'probe-no-output') {
      fsSupported = false
      fsReason = 'probe-exited'
      console.warn('[pet] 探针进程退出 code=' + code + '（不自动重启）')
      broadcast()
    }
  })
  fsProbe.on('error', (e) => {
    fsProbe = null
    fsSupported = false
    fsReason = 'probe-error'
    console.warn('[pet] 探针进程出错: ' + (e && e.message))
  })
}

function stopProbe () {
  if (fsFirstLineTimer) { clearTimeout(fsFirstLineTimer); fsFirstLineTimer = null }
  fsEnterCount = 0
  fullscreen = false
  if (!fsProbe) return
  const p = fsProbe
  fsProbe = null
  try { p.kill() } catch { /* 已退出就忽略 */ }
}

function onFullscreen (detected) {
  if (detected === fullscreen) return
  if (detected) {
    fsEnterCount += 1
    if (fsEnterCount < FS_ENTER_CONFIRM) return     // 进入需连续 2 次确认
    fullscreen = true
    if (session.hiddenInSession || session.fullscreenOverride) return
    session.hiddenByFullscreen = true
    console.log('[pet] 全屏进入 → 隐藏')
    menuCloseIfOpen()
    if (dragging) finishDrag('fullscreen')
    if (petWin && !petWin.isDestroyed()) petWin.hide()   // 不销毁窗口（EX-40）
    stopCursorPoll()
    // ★ BUG2-14：全屏让位**要走与 applyWindowVisibility 同一条值守通知**——
    //   不得自己 hide 完就不管（否则 watchApi 不知道，paused/pausedBy 不置位、卡片文案不对）
    if (watchApi) watchApi.onVisibility(false, 'fullscreen')
    // ★ 不 stopProbe()：隐藏期间仍要听 fs=0，否则永远等不到「退出全屏」（BUG-04）
    broadcast()
  } else {
    fullscreen = false
    fsEnterCount = 0
    session.hiddenByFullscreen = false
    session.fullscreenOverride = false              // 策略复位（EX-41）
    console.log('[pet] 全屏退出 → 恢复')
    if (settings.enabled && !session.hiddenInSession) {
      const g = geometry(settings.scale)
      try {
        const pos = displayPos(settings.position)
        if (petWin && !petWin.isDestroyed()) {
          petWin.setBounds({ x: pos.x, y: pos.y, width: g.winW, height: g.winH })
          petWin.showInactive()                      // 不抢焦点（红线 3）
        } else {
          ensurePetWindow()
        }
        startCursorPoll()
        // ★ BUG2-15：退出全屏也要通知值守（onVisibility(true) → syncPollTimer）——
        //   否则 pollTimer 一关再也回不来（只能 watchStop+watchStart 才好）。
        //   注意：因 paused 保持（EX2-81），退出后仍为暂停，用户点「恢复自动批准」才续跑
        if (watchApi) watchApi.onVisibility(true)
        reassertTopmost('fullscreen-exit')
      } catch (e) {
        console.warn('[pet] 全屏恢复失败: ' + (e && e.message))
        try { ensurePetWindow() } catch { /* 尽力而为，不改状态 */ }
      }
    }
    syncProbe()
    broadcast()
  }
}

// ── 显示器变化（SUG-4：先关菜单，再重算位置；不写盘）────────────────────────────
function onDisplayChange () {
  menuCloseIfOpen()
  if (!petWin || petWin.isDestroyed()) return
  const g = geometry(settings.scale)
  const pos = displayPos(petWin.getBounds())
  petWin.setBounds({ x: pos.x, y: pos.y, width: g.winW, height: g.winH })
  refreshMouseIgnore()
}

// ── 置顶（alwaysOnTop）兜底─────────────────────────────────────────────────
/**
 * 重新声明置顶：仅在「设定了置顶 + 窗口在屏 + 置顶位真的丢了」时调 setAlwaysOnTop(true)。
 * 调用点：每次显示后（visibility / 退出全屏 / windowReady）+ 看门狗 + 我们的窗口重新得焦。
 *
 * ★ 2026-12-21 实测（钉钉截图 Ctrl+Shift+A）：截图工具的全屏遮罩会先把其它置顶窗口的
 *   WS_EX_TOPMOST 清掉、并在截图期间持续压制 —— 期间任何 setAlwaysOnTop(true) 都会被立刻压回；
 *   遮罩销毁后要等下一次心跳才回得来（旧 4s 心跳 = 最多被盖 4 秒）。
 *   所以：心跳 1s（只在真丢了才 set，平时不产生 SetWindowPos）+ 窗口得焦时立刻补一次。
 *   （Electron 33 的 isAlwaysOnTop() 读的是 OS 真实 WS_EX_TOPMOST：实测外部 SetWindowPos
 *    NOTOPMOST 后它立刻返回 false，所以这个前置判断不会把「丢了」当成「没丢」。）
 */
function reassertTopmost (why) {
  if (!settings.alwaysOnTop) return
  if (!petWin || petWin.isDestroyed() || !petWin.isVisible()) return
  if (petWin.isAlwaysOnTop()) return              // 没丢：什么都不做
  petWin.setAlwaysOnTop(true)
  // 最多 10s 一条，避免被压制期间刷屏（但能看出「丢了→补回来」确实在跑）
  if (Date.now() - topmostLogAt > 10000) {
    topmostLogAt = Date.now()
    console.log('[pet] 置顶被清 → 重新声明（' + why + '）')
  }
}

function startTopmostKeeper () {
  if (topmostKeeperTimer) return
  topmostKeeperTimer = setInterval(() => reassertTopmost('watchdog'), TOPMOST_KEEPER_MS)
}

function stopTopmostKeeper () {
  if (topmostKeeperTimer) { clearInterval(topmostKeeperTimer); topmostKeeperTimer = null }
}

// ── 让窗口可见性跟上状态（enabled / 隐藏 / 恢复 都走这里）────────────────────────
function applyWindowVisibility () {
  const st = deriveStatus()
  if (st !== 'visible') {
    menuCloseIfOpen()
    if (dragging) finishDrag('hide')
    if (walk) finishWalk('hidden')          // 走动：隐藏即中断（不写盘）
    if (inputStage) finishInput('hidden')
    if (petWin && !petWin.isDestroyed() && petWin.isVisible()) petWin.hide()
    stopCursorPoll()
    // 值守：不可见立刻关闸（停表 + 取消宽限窗 + paused/pausedBy）
    if (watchApi) watchApi.onVisibility(false, st === 'hiddenFullscreen' ? 'fullscreen' : 'hidden')
    syncProbe()
    return
  }
  if (!petWin || petWin.isDestroyed()) {
    ensurePetWindow()
  } else {
    const g = geometry(settings.scale)
    const pos = displayPos(settings.position)
    petWin.setBounds({ x: pos.x, y: pos.y, width: g.winW, height: g.winH })
    if (!petWin.isVisible()) petWin.showInactive()      // 只 showInactive（红线 3）
    startCursorPoll()
    if (watchApi) watchApi.onVisibility(true)            // 恢复可见：paused 保持不变（EX2-81）
  }
  reassertTopmost('visibility')
  syncProbe()
}

// ── 设置变更 + 连带动作（pet:setSettings 的唯一实现）──────────────────────────────
const SETTING_KEYS = ['enabled', 'avatarId', 'scale', 'opacity', 'alwaysOnTop', 'hideOnFullscreen', 'position', 'hintShown',
  // 第二版新增 3 项 + 桌宠对话模型选择 2 项（watchGraceMs 故意不在白名单 → pet:setSettings 传它无效，红线 8）
  'petLlmEnabled', 'petProactiveEnabled', 'watchDefaultDurationMin',
  'petLlmProvider', 'petLlmModel']

function applySettingsPatch (rawPatch) {
  const patch = isObj(rawPatch) ? rawPatch : {}
  const clean = {}
  for (const k of SETTING_KEYS) {
    if (Object.prototype.hasOwnProperty.call(patch, k)) clean[k] = patch[k]
  }
  const next = sanitizeSettings({ ...settings, ...clean })
  if (JSON.stringify(next) === JSON.stringify(settings)) {
    return { ok: true, settings: { ...settings } }        // 幂等：同值不写盘
  }
  const prevScale = settings.scale
  const res = writeSettings(next)
  settings = next                                          // 写盘失败也保留内存值（本次运行生效）
  // 连带动作（顺序固定：先改内存、再改窗口）
  if (settings.scale !== prevScale) setScaleKeepCenter(prevScale, settings.scale)
  if (typeof clean.enabled === 'boolean' && clean.enabled) session.hiddenInSession = false
  if (petWin && !petWin.isDestroyed()) {
    petWin.setAlwaysOnTop(!!settings.alwaysOnTop)
    if (typeof clean.position === 'object' && settings.position) {
      const g = geometry(settings.scale)
      petWin.setBounds({ x: settings.position.x, y: settings.position.y, width: g.winW, height: g.winH })
    }
  }
  applyWindowVisibility()
  broadcast()
  return res.ok ? { ok: true, settings: { ...settings } } : { ok: false, error: res.error, settings: { ...settings } }
}

// ── IPC 注册（20 通道：10 invoke + 8 send，全部 try/catch + 幂等，红线 6）──────────
function safeHandle (channel, fn) {
  ipcMain.handle(channel, async (_e, arg) => {
    try {
      return await fn(arg)
    } catch (e) {
      console.warn('[pet] handler ' + channel + ' 失败: ' + (e && e.message))
      return { ok: false, error: '内部错误' }
    }
  })
}

function safeOn (channel, fn) {
  ipcMain.on(channel, (_e, arg) => {
    try {
      fn(arg)
    } catch (e) {
      console.warn('[pet] 通道 ' + channel + ' 处理失败: ' + (e && e.message))
    }
  })
}

function registerIpc () {
  if (ipcRegistered) return
  ipcRegistered = true

  // —— invoke（10 个）——
  safeHandle('pet:getState', () => snapshot())
  safeHandle('pet:setSettings', (patch) => applySettingsPatch(patch))
  safeHandle('pet:hideForSession', () => {
    session.hiddenInSession = true
    applyWindowVisibility()
    return broadcast()
  })
  safeHandle('pet:show', () => {
    const wasFullscreenHidden = deriveStatus() === 'hiddenFullscreen'
    session.hiddenInSession = false
    if (wasFullscreenHidden) session.fullscreenOverride = true     // EX-41
    if (settings.enabled !== true && session.hiddenInSession === false) {
      // 「显示桌宠」在已关闭态不应把总开关偷偷打开：只清会话隐藏，窗口仍不建
      return broadcast()
    }
    applyWindowVisibility()
    return broadcast()
  })
  safeHandle('pet:closePet', () => {
    const r = applySettingsPatch({ enabled: false })
    return r.settings ? { ...r } : snapshot()
  })
  safeHandle('pet:resetPosition', () => {
    const pos = anchorPos()
    settings = { ...settings, position: pos }
    writeSettings(settings)
    if (petWin && !petWin.isDestroyed()) {
      const g = geometry(settings.scale)
      petWin.setBounds({ x: pos.x, y: pos.y, width: g.winW, height: g.winH })
    }
    return broadcast()
  })
  safeHandle('pet:openMain', (route) => {
    const target = route === '/pet' ? '/pet' : null       // 只允许 /pet（04 §5.1 安全边界）
    const main = ctx.getMainWindow && ctx.getMainWindow()
    if (main && !main.isDestroyed()) {
      if (main.isMinimized()) main.restore()
      main.show()
      main.focus()
      if (target) { try { main.webContents.send('pet:navigate', target) } catch { /* 忽略 */ } }
      return true
    }
    if (ctx.handleActivate) ctx.handleActivate()           // 无主窗口（macOS 关窗后）→ 走现有激活逻辑
    return true
  })
  safeHandle('pet:menuOpen', () => menuOpen())
  safeHandle('pet:menuClose', () => menuClose())
  // 菜单覆盖层心跳续期（BUG-05）：菜单可见期间前端每 2s 一次，重置 5s 租约。
  // 用 send（单向）而不是 invoke：心跳不需要回包，也避免前端 await 堆积。
  safeOn('pet:menuAlive', () => {
    if (hitMode === 'overlay' || menuStage) armMenuLease()
  })
  safeHandle('pet:dragEnd', () => finishDrag('dragEnd'))

  // —— send（8 个）——
  safeOn('pet:windowReady', () => {
    if (windowReadyTimer) { clearTimeout(windowReadyTimer); windowReadyTimer = null }
    if (petWin && !petWin.isDestroyed() && !petWin.isVisible()) petWin.showInactive()
    reassertTopmost('windowReady')
  })
  safeOn('pet:setHitRects', (payload) => {
    const p = isObj(payload) ? payload : {}
    const rects = Array.isArray(p.rects) ? p.rects.filter(r =>
      isObj(r) && isFiniteNum(r.x) && isFiniteNum(r.y) && isFiniteNum(r.w) && isFiniteNum(r.h)
    ).map(r => ({ x: r.x, y: r.y, w: r.w, h: r.h })) : []
    hitRects = rects                                        // 只用于命中判定，不参与定位
    hitMode = p.mode === 'overlay' ? 'overlay' : 'pet'
    // BUG2-03 复核取证：条数变了就落一条（能直接看出卡片命中矩形到底有没有报上来）
    if (rects.length !== lastHitCount) {
      lastHitCount = rects.length
      console.log('[pet] hitRects n=' + rects.length + ' ' + JSON.stringify(rects))
    }
    refreshMouseIgnore()
  })
  safeOn('pet:pointerPing', () => refreshMouseIgnore())
  safeOn('pet:dragStart', () => beginDrag())
  safeOn('pet:dragAlive', () => { if (dragging) armDragAlive() })
  safeOn('pet:bubbleShown', () => {
    if (!settings.hintShown) {
      settings = { ...settings, hintShown: true }
      writeSettings(settings)
    }
  })
  safeOn('pet:setBubbleVisible', () => refreshMouseIgnore())   // 不改 bounds（IMP-7 方案 a）
  safeOn('pet:reportPerf', (p) => {
    if (!isObj(p)) return
    perf = {
      animations: Number(p.animations) || 0,
      videos: Number(p.videos) || 0,
      paused: !!p.paused,
      at: Date.now()
    }
  })

  // ── 第二版新增 19 个 invoke（见 05 §5.5）────────────────────────────
  safeHandle('pet:setAuthToken', (token) => petApi.setAuthToken(token))
  safeHandle('pet:chatSend', async (arg) => {
    // 桌宠对话模型选择（主进程设置是唯一真值）：空串 = 后端沿用默认
    const r = await talkApi.chatSend({
      ...(arg || {}),
      provider: settings.petLlmProvider,
      model: settings.petLlmModel
    })
    if (r.ok && !r.degraded && r.reply) {
      sendToAll('pet:onTalk', { kind: (arg && arg.scene === 'proactive') ? 'proactive' : 'reply', text: r.reply, at: Date.now() })
    } else if (r.ok && r.degraded && arg && arg.scene === 'proactive' && arg.text) {
      // ★ BUG2-13 / AC-8：LLM 不可用时主动短句也要冒（用渲染层选好的预设句）——
      //   否则降级时“一声不出”与“回落预设句库”的硬约束不符（降级不计数、不写上下文）
      sendToAll('pet:onTalk', { kind: 'proactive', text: arg.text, at: Date.now() })
    }
    return r
  })
  safeHandle('pet:chatSnapshot', () => talkApi.snapshot())
  safeHandle('pet:chatClear', () => talkApi.clear())
  safeHandle('pet:reportActivity', (arg) => talkApi.reportActivity(arg || {}))
  safeHandle('pet:proactiveGate', () => talkApi.proactiveGate())
  safeHandle('pet:getPendingApprovals', async () => petApi.pendingApprovals({ maxAgeMs: 0 }))
  safeHandle('pet:getWatchScopes', async () => petApi.watchScopes())
  safeHandle('pet:watchStart', (arg) => watchApi.start(arg || {}))
  safeHandle('pet:watchStop', () => watchApi.stop('manual'))
  safeHandle('pet:watchPause', () => watchApi.pause('user'))
  safeHandle('pet:watchResume', () => watchApi.resume())
  safeHandle('pet:watchReject', (arg) => watchApi.reject((arg && arg.uuid) || ''))
  safeHandle('pet:watchReport', () => watchApi.report())
  safeHandle('pet:getWatchAudit', () => ({ ok: true, ...watchApi.auditSnapshot() }))
  safeHandle('pet:walkStart', (arg) => walkStart(arg))
  safeHandle('pet:walkAbort', (arg) => walkAbort((arg && arg.reason) || 'manual'))
  safeHandle('pet:inputOpen', () => inputOpen())
  safeHandle('pet:inputClose', () => inputClose())
}

// ── 第二版：watchGraceMs 解析 / 走动 / 输入框 ──────────────────────────────────────
/**
 * watchGraceMs 的**唯一常量来源**（红线 7）：
 *   CC_PET_WATCH_GRACE_MS（环境变量）→ pet-settings.json 的隐藏字段 → 3000，clamp(500, 60000)。
 * 不进 UI（不在 SETTING_KEYS / sanitizeSettings 里）—— 它只是 07/08 造用例用的注入点。
 */
function resolveWatchGraceMs () {
  const rawEnv = process.env.CC_PET_WATCH_GRACE_MS
  const env = Number(rawEnv)
  let raw = WATCH_GRACE_DEFAULT_MS
  if (rawEnv !== undefined && rawEnv !== '' && Number.isFinite(env) && env > 0) {
    raw = env
  } else if (isFiniteNum(hiddenWatchGraceMs) && hiddenWatchGraceMs > 0) {
    raw = hiddenWatchGraceMs
  }
  return Math.round(clamp(raw, WATCH_GRACE_MIN_MS, WATCH_GRACE_MAX_MS))
}

function sendToAll (channel, payload) {
  for (const w of BrowserWindow.getAllWindows()) {
    if (!w || w.isDestroyed() || !w.webContents) continue
    try { w.webContents.send(channel, payload) } catch { /* 窗口正在销毁：忽略 */ }
  }
}

function pushWalk (phase, x, y) {
  // ★ BUG2-09：带上**移动方向 dir**（+1 = 向右 / -1 = 向左）—— 渲染层要按它做 mirror（scaleX(-1)），
  //   否则素材自带朝向（大肥鱼侧身朝左）向右走时看着就是「倒退」。撞边折返时 dir 也会变 → 自然转身。
  sendToAll('pet:walkState', { phase, x: Math.round(x), y: Math.round(y), dir: walk ? walk.dir : 1 })
}

// ── 走动（D2-10/D2-11：窗口位移，不是 CSS 平移）───────────────────────
function walkStart (arg) {
  if (!petWin || petWin.isDestroyed() || !petWin.isVisible()) return { ok: false, error: 'NOT_VISIBLE' }
  if (walk) return { ok: false, error: 'WALKING' }               // 已在走动 → 忽略
  if (dragging || menuStage || inputStage) return { ok: false, error: 'BLOCKED' }
  const b = petWin.getBounds()
  const wa = currentWorkArea(b)
  const availLeft = Math.max(0, b.x - wa.x - WALK_EDGE_PAD)
  const availRight = Math.max(0, wa.x + wa.w - (b.x + b.width) - WALK_EDGE_PAD)
  const avail = Math.min(WALK_MAX_RANGE_PX, Math.max(availLeft, availRight))
  if (avail < WALK_MIN_RANGE_PX) {
    console.log('[pet] walk skip: 可用宽度 ' + avail + 'px < 80')
    return { ok: false, error: 'NO_SPACE' }
  }
  const want = isFiniteNum(arg && arg.distancePx) ? arg.distancePx : WALK_MIN_RANGE_PX
  const dist = Math.min(Math.max(want, WALK_MIN_RANGE_PX), avail)
  const dir = availRight >= availLeft ? 1 : -1
  walk = {
    origin: { x: b.x, y: b.y },
    x: b.x,
    y: b.y,
    dir,
    remaining: dist,
    phase: 'out',
    startedAt: Date.now(),
    lastTickAt: Date.now(),
    timer: null
  }
  walk.timer = setInterval(walkTick, WALK_TICK_MS)               // 16ms 瞬态定时器
  console.log('[pet] walk start dx=' + (dist * dir))
  pushWalk('out', walk.x, walk.y)
  return { ok: true, dx: dist * dir, phase: 'out' }
}

function walkTick () {
  if (!walk || !petWin || petWin.isDestroyed()) { finishWalk('aborted'); return }
  const now = Date.now()
  if (now - walk.startedAt > WALK_MAX_MS) { finishWalk('timeout'); return }
  // ★ BUG2-07（速度）：步进改成**按真实经过时间 dt 算**（不再是「每 tick 固定 0.96px」）。
  //   Windows 上 16ms 定时器实测只跑到 ~36 tick/s → 固定步进只得 34.5px/s（规格 60±10）。
  //   按 dt 算后无论定时器怎么挑，位移速度恒为 WALK_SPEED_PX_S；dt 封顶 100ms 防睡眠/卡顿跳步。
  const dt = Math.min(100, Math.max(0, now - (walk.lastTickAt || now)))
  walk.lastTickAt = now
  const step = WALK_SPEED_PX_S * dt / 1000
  if (step <= 0) return
  const b = petWin.getBounds()
  const wa = currentWorkArea(b)

  // ★ BUG2-07（回程）：不再“一跳归位”，而是与去程同速、逐帧匀速走回原点（phase='back'）。
  if (walk.phase === 'back') {
    const toOrigin = walk.origin.x - walk.x
    if (Math.abs(toOrigin) <= step + 0.5) {
      walk.x = walk.origin.x
      petWin.setPosition(Math.round(walk.x), Math.round(walk.y))
      finishWalk('done')
      return
    }
    walk.x += Math.sign(toOrigin) * step
    petWin.setPosition(Math.round(walk.x), Math.round(walk.y))
    return
  }

  const minX = wa.x + WALK_EDGE_PAD
  const maxX = Math.max(minX, wa.x + wa.w - WALK_EDGE_PAD - b.width)
  const nx = walk.x + walk.dir * step
  // 撞边界（留 8px）→ 方向取反、位置连续不瞬移（渲染进程播 E-24 转身）
  const hitLeft = nx <= minX
  const hitRight = nx >= maxX
  if (hitLeft || hitRight) {
    // ★ BUG2-21：撞边必须**先把位置夹回可走区间**再掉头。原实现只改 dir 不夹位置 →
    //   窗口贴在屏幕边缘（默认锚点就在右缘）时，下一拍 nx 仍命中同一 hit 条件 →
    //   每 16ms 原地空推一次 turn、walk.remaining 永不减，直到 20s 超时才结束
    //   （期间渲染层 walking 长期为 true → 待机自动动作与主动短句全被挡）。
    walk.x = Math.min(Math.max(walk.x, minX), maxX)
    walk.dir = hitLeft ? 1 : -1
    walk.phase = 'turn'
    pushWalk('turn', walk.x, walk.y)
    const nx2 = Math.min(Math.max(walk.x + walk.dir * step, minX), maxX)
    if (nx2 === walk.x) {               // 可走区间宽度为 0（窗口比可用区还宽）→ 直接收尾，不原地空转
      finishWalk('done')
      return
    }
    walk.x = nx2
    petWin.setPosition(Math.round(walk.x), Math.round(walk.y))
    walk.remaining -= step
    if (walk.remaining <= 0) {
      walk.phase = 'back'
      walk.dir = walk.origin.x >= walk.x ? 1 : -1
      pushWalk('back', walk.x, walk.y)
    }
    return
  }
  walk.x = nx
  petWin.setPosition(Math.round(walk.x), Math.round(walk.y))
  walk.remaining -= step
  if (walk.remaining <= 0) {
    // 去程走完 → 转回程（phase 非终态，渲染层继续播 walk 段）
    walk.phase = 'back'
    // ★ BUG2-09：回程也带有「前进方向」—— 回程朝 origin 走 → dir 取回程方向
    //   （不更新的话渲染层会按去程方向镜像 → 回程看着倒退）
    walk.dir = walk.origin.x >= walk.x ? 1 : -1
    pushWalk('back', walk.x, walk.y)
  }
}

/**
 * ★ 走动唯一出口（红线 11）：正常 / 超时 / 中断 / 隐藏 / dispose 全部走这里。
 * 正常或超时 → 精确回原位且 **不写 settings.position**（PA2-06）；中断 → 停在当前位置并写盘（F19）。
 */
function finishWalk (outcome) {
  if (!walk) return { ok: false }
  clearInterval(walk.timer)
  const w = walk
  walk = null
  if (!petWin || petWin.isDestroyed()) return { ok: true, outcome }
  if (outcome === 'done' || outcome === 'timeout') {
    petWin.setPosition(w.origin.x, w.origin.y)            // 精确回原位（±1px）
    // ★ 不写盘：走动是“出去看看再回来”，position 不应被改变
  } else if (outcome === 'aborted') {
    const clamped = clampPos(petWin.getBounds())
    petWin.setPosition(clamped.x, clamped.y)
    settings = { ...settings, position: clamped }
    writeSettings(settings)                                // 中断才写盘
    console.log('[pet] walk abort → 落位 ' + JSON.stringify(clamped))
  }
  pushWalk(outcome === 'done' ? 'done' : 'aborted', w.x, w.y)
  refreshMouseIgnore()
  broadcast()
  return { ok: true, outcome }
}

function walkAbort (reason) {
  if (!walk) return { ok: false, position: null }
  const outcome = reason === 'hidden' ? 'hidden' : 'aborted'
  finishWalk(outcome)
  return { ok: true, position: settings.position }
}

// ── 输入框（D2-12：临时扩窗 + 临时可聚焦 + hitRects 快照/回滚）───────────────────
function currentWorkArea (bounds) {
  const b = bounds || (petWin && !petWin.isDestroyed() ? petWin.getBounds() : null)
  if (!b) return toPetRect(screen.getPrimaryDisplay().workArea)
  const c = { x: Math.round(b.x + b.width / 2), y: Math.round(b.y + b.height / 2) }
  return toPetRect(screen.getDisplayNearestPoint(c).workArea)
}

function inputPayload () {
  const stage = toPetRect(inputStage)
  const g = geometry(settings.scale)
  return {
    ok: true,
    wa: currentWorkArea(),
    stage,
    stage2: toPetRect(petWin.getBounds()),
    stageX: (INPUT_W - g.renderSize) / 2,          // md 档 = 80
    input: { ...INPUT_BOX },
    focusable: petWin.isFocusable(),
    inputSupported
  }
}

function inputOpen () {
  if (!petWin || petWin.isDestroyed() || !petWin.isVisible()) return { ok: false, error: 'NOT_VISIBLE' }
  if (inputStage) return inputPayload()                        // 幂等
  menuCloseIfOpen()
  if (dragging) finishDrag('input')
  if (walk) finishWalk('aborted')
  const stage = petWin.getBounds()
  const g = geometry(settings.scale)
  const center = petCenter(stage, g)
  const wa = currentWorkArea(stage)
  const w = INPUT_W
  const h = stage.height                                        // ★ 高度不变（D5-04）
  const x = Math.round(clamp(center.x - w / 2, wa.x, wa.x + wa.w - w))
  const next = { x, y: stage.y, width: w, height: h }            // new.x + 160 === old.x + stage.width/2
  inputStage = stage
  hitRectsSnapshot = hitRects.map(r => ({ ...r }))
  hitMode = 'overlay'
  lastHit = null
  petWin.setBounds(next)
  try {
    petWin.setFocusable(true)
    petWin.focus()
  } catch (e) {
    inputSupported = false
    console.warn('[pet] setFocusable 不可用，降级：' + (e && e.message))
  }
  refreshMouseIgnore()
  // ★ BUG2-01：不再「一打开就 3s 硬计时」——那会把正在打字的窗口关掉（4/4 可复现）。
  //   改为失联/失焦兑底：绑一次事件，并立即清零定时器。
  bindInputLiveness()
  clearInputWatchdog()
  console.log('[pet] input open bounds=' + JSON.stringify(next) + ' focusable=' + petWin.isFocusable())
  return inputPayload()
}

/**
 * 输入框的「失联 / 失焦」兑底（BUG2-01 修法）：
 *   · 渲染进程 gone   → 立即复原（不用等 3s）
 *   · unresponsive   → 起 3s 兑底（超时没人理 → finishInput('watchdog')）
 *   · 窗口 blur       → 起 3s 兑底（正常路径下渲染进程 300ms 失焦自关，这里是它挂了时的兼底）
 *   · 任何键盘输入 / 重新获焦 / responsive → 清零（续期）
 * 只在 inputStage 存在时才生效，绑一次。
 */
function bindInputLiveness () {
  if (inputLivenessBound || !petWin || petWin.isDestroyed()) return
  inputLivenessBound = true
  const wc = petWin.webContents
  wc.on('render-process-gone', () => { if (inputStage) finishInput('renderer-gone') })
  wc.on('unresponsive', () => { if (inputStage) armInputWatchdog('unresponsive') })
  wc.on('responsive', () => { clearInputWatchdog() })
  // 用户一敲键就续期：正在打字的窗口永远不会被兑底关掉
  wc.on('before-input-event', () => { clearInputWatchdog() })
  petWin.on('blur', () => { if (inputStage) armInputWatchdog('blur') })
  petWin.on('focus', () => { clearInputWatchdog() })
}

function armInputWatchdog (why) {
  clearInputWatchdog()
  inputWatchdogWhy = why
  inputWatchdog = setTimeout(() => {
    inputWatchdog = null
    if (!inputStage) return
    console.log('[pet] input watchdog(' + inputWatchdogWhy + ') → 兑底复原')
    finishInput('watchdog')
  }, INPUT_WATCHDOG_MS)
}

function clearInputWatchdog () {
  if (inputWatchdog) { clearTimeout(inputWatchdog); inputWatchdog = null }
  inputWatchdogWhy = null
}

/** ★ 输入框单一出口：close / 看门狗 / 隐藏 / dispose 全部走这里 */
function finishInput (note) {
  if (!inputStage) return { ok: true, restored: false, hitRectsRolledBack: false, focusable: false }
  clearInputWatchdog()
  const stage = inputStage
  inputStage = null
  hitRects = hitRectsSnapshot || hitRects                     // ★ 回滚（不依赖渲染进程重报）
  hitRectsSnapshot = null
  hitMode = 'pet'
  lastHit = null
  if (petWin && !petWin.isDestroyed()) {
    petWin.setBounds(stage)                                    // 复原 bounds
    try { petWin.setFocusable(false) } catch { /* 不支持就算了 */ }
    refreshMouseIgnore()                                       // 同一 tick 重算穿透（≤100ms 硬断言）
  }
  broadcast()
  console.log('[pet] input close(' + note + ') restored=' + JSON.stringify(toPetRect(stage)))
  return { ok: true, restored: true, hitRectsRolledBack: true, focusable: false }
}

function inputClose () {
  return finishInput('close')
}

function initPetManager (c) {
  ctx = c
  loadSettings()
  registerIpc()
  // 第二版：三个新模块（HTTP 出口 / 值守引擎 / 对话状态）
  petApi = initPetApi({ getBackendUrl: () => ctx.backendUrl, log: (m) => console.log(m) })
  watchApi = initPetWatch({
    api: petApi,
    isVisibleNow: () => deriveStatus() === 'visible',
    getVisibleReason: () => (session.hiddenByFullscreen ? 'fullscreen' : 'hidden'),
    getGraceMs: () => resolveWatchGraceMs(),
    getAuditDir: () => app.getPath('userData'),
    pushState: () => { if (watchApi) sendToAll('pet:watchState', watchApi.snapshot()) },
    log: (m) => console.log(m)
  })
  talkApi = initPetTalk({ api: petApi, log: (m) => console.log(m) })
  if (!displayListenersBound) {
    screen.on('display-added', onDisplayChange)
    screen.on('display-removed', onDisplayChange)
    screen.on('display-metrics-changed', onDisplayChange)
    displayListenersBound = true
  }
  if (!ctx.isWin) {
    fsSupported = false
    fsReason = ctx.isMac ? 'macos-unsupported' : 'linux-unsupported'
  } else {
    startFsWatchdog()   // BUG-04：探针看门狗（只在需要探针时起作用）
  }
  if (process.env.PET_PERF_LOG === '1') startPerfLog()   // 仅复测用（默认不启）
  startTopmostKeeper()
  if (!topmostFocusBound) {
    // 截图工具 / 其它全屏程序退出后，我们的窗口一得焦就立刻把置顶位要回来（不用等心跳）
    topmostFocusBound = true
    app.on('browser-window-focus', () => reassertTopmost('focus'))
  }
  return {
    onMainWindowReady,
    destroyPetWindow,
    dispose,
    debugState: () => ({ ...snapshot(), hitRects, dragging, fullscreen, hitMode, menuStage, walk, inputStage })
  }
}

/** 主窗口就绪（启动 + recoverFromLoadFailure 重建都会走到）→ 幂等建窗 */
function onMainWindowReady () {
  if (!ctx) return
  loadSettings()
  if (deriveStatus() === 'closed') return     // enabled=false → 不建窗
  if (!petWin || petWin.isDestroyed()) ensurePetWindow()
}

module.exports = { initPetManager }
