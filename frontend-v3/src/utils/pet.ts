/**
 * 桌宠 IPC 封装（**不是 HTTP 封装** —— 本需求零 REST 接口、零数据库表）
 * ----------------------------------------------------------------------------
 * 约定（照 utils/update.ts 的写法）：
 *  · 浏览器环境 `window.electronAPI.pet` 不存在 → `getPetApi()` undefined → 页面走 unsupported 降级；
 *  · 所有 invoke 通道**不抛异常**（主进程 handler 内部 try/catch），前端只读返回值；
 *  · ★ 校验只有一处：主进程的 `sanitizeSettings`（红线 2）。本文件里的
 *    `PET_DEFAULT_SETTINGS` / `emptySnapshot()` **只用于展示兜底，不做校验、不回写**。
 *  · 几何常量（气泡 / 菜单尺寸）真值只在这里；主进程不持有 MENU_H（它只管 5s 兜底）。
 */
import type { PetAvatarId } from './pet-avatars/types'
import { clearAuthToken, readRevokedFlag } from './http-client'

/** 8 项本机设置 + 第二版新增 3 项 + 桌宠对话模型选择 2 项（共 13 项；watchGraceMs 是隐藏字段，不在设置对象里） */
export interface PetSettings {
  enabled: boolean
  avatarId: PetAvatarId
  scale: 'sm' | 'md' | 'lg'
  opacity: number
  alwaysOnTop: boolean
  hideOnFullscreen: boolean
  position: { x: number; y: number } | null
  hintShown: boolean
  /** 第二版：跟我说话（用用户配的模型） */
  petLlmEnabled: boolean
  /** 第二版：主动说短句 */
  petProactiveEnabled: boolean
  /** 第二版：下次进入值守的默认有效期 */
  watchDefaultDurationMin: 15 | 30 | 60 | 120
  /** 桌宠对话用哪个 Provider（空串 = 自动：第一个可用 Provider） */
  petLlmProvider: string
  /** 桌宠对话用哪个模型（空串 = 自动：该 Provider 的默认模型） */
  petLlmModel: string
}

/** 状态真值（主进程派生，见 pet-manager.js 的 deriveStatus） */
export type PetStatus = 'visible' | 'hiddenSession' | 'hiddenFullscreen' | 'closed'
/** 页面展示用：'unsupported' 只存在于前端（浏览器环境） */
export type PetUiStatus = PetStatus | 'unsupported'

export interface PetRect { x: number; y: number; w: number; h: number }

export interface PetStateSnapshot {
  status: PetStatus
  settings: PetSettings
  /** 读盘失败（已用默认值回落）→ 页面顶部告警条 */
  readFailed: boolean
  /** 全屏检测平台支持情况（UE-Q3：不静默失效的可断言出口） */
  fullscreenDetect: { supported: boolean; reason: string }
  effective: {
    size: number
    height: number
    bubbleReserve: number
    alwaysOnTop: boolean
    /** 窗口宽稳态恒 max(scale, PET_WIN_MIN_W=228)（气泡期/稳态同宽，IMP-7 方案 a；REQ-20261220-001） */
    winW: number
    /** kv = renderSize / 200（0.6 / 0.8 / 1.0） */
    renderScale: number
    designCanvas: number
    hitPad: number
    /** 第二版：值守宽限窗（环境变量 / JSON 隐藏字段 / 3000；只读，不进 UI 开关） */
    watchGraceMs: number
    /** 第二版：窗口当前是否可聚焦（输入框期临时 true，关闭后 ≤100ms 恢复 false） */
    focusable: boolean
    /** 第二版：setFocusable 运行时切换是否可用（false → 输入框走降级） */
    inputSupported: boolean
  }
  /** 第二版：对话摘要 */
  talk?: { inFlight: boolean; todayProactive: number; hourProactive: number }
  /** 第二版：值守摘要 */
  watch?: PetWatchSnapshot | null
  /** 第二版：走动阶段（null = 没在走） */
  walk?: { phase: string; x: number; y: number } | null
  /** 仅 DEV_MODE 有值（宠物窗上报的动画通道数，V-15 用） */
  debug?: { perf?: { animations: number; videos: number; paused: boolean; at: number } }
  session: { hiddenInSession: boolean; hiddenByFullscreen: boolean; fullscreenOverride: boolean }
}

/** 第二版：值守卡片 8 态（主进程算好的，渲染进程只读不推导） */
export type PetWatchUiState =
  'confirm' | 'watching' | 'grace' | 'approved' | 'failed' | 'rejected' | 'paused' | 'expired'

export interface PetWatchSnapshot {
  active: boolean
  watchId: string | null
  paused: boolean
  pausedBy: 'user' | 'fullscreen' | null
  scope: number[]
  scopeTitles: string[]
  startedAt: number
  expiresAt: number
  autoApprovedCount: number
  failedCount: number
  skippedByPause: number
  rejectedByUserCount: number
  handledCount: number
  endedBy: 'expired' | 'manual' | 'exit' | null
  uiState: PetWatchUiState
  graceMs: number
  pollActive: boolean
  lastResult: { uuid: string; toolName: string | null; conversationTitle: string; at: number; ok: boolean; error: string | null } | null
  pendingReview: {
    uuid: string; conversationId: number; conversationTitle: string
    toolName: string | null; summary: string; until: number
  } | null
}

export interface PetPendingApproval {
  uuid: string
  conversationId: number
  conversationTitle: string
  askType: string
  toolName: string | null
  summary: string
  question: string
  createdAt: string
  waitedSeconds: number
  /** 只有 askType === 'permission' 才为 true（acp_* / clarification 一律 false） */
  answerable: boolean
}

export interface PetWatchScope { conversationId: number; title: string; elapsedSec: number }

export interface PetTalkSnapshot {
  messages: Array<{ role: 'user' | 'pet'; text: string; at: number }>
  inFlight: boolean
  cooldownRemainingMs: number
  todayProactive: number
  hourProactive: number
  /** 每小时主动短句上限（主进程 PROACTIVE_MAX_PER_HOUR，单一真值；渲染层不另算配额） */
  proactiveMaxPerHour?: number
}

export interface PetInputOpenResult {
  ok: boolean
  wa: PetRect
  stage: PetRect
  stage2: PetRect
  stageX: number
  input: PetRect
  focusable: boolean
  inputSupported?: boolean
}

/**
 * 走动事件负载。★ BUG2-09：`dir` = 窗口移动方向（+1 向右 / -1 向左）
 * —— 渲染层按它决定要不要 `scaleX(-1)` 镜像（素材原生朝向 = 朝左，见 sources 的 `WALK_FACING`）。
 * 撞边折返时主进程会发 `phase:'turn'` 且 `dir` 取反 → 自然转身。
 */
export interface PetWalkStatePayload { phase: 'out' | 'back' | 'turn' | 'done' | 'aborted'; x: number; y: number; dir?: number }

export interface PetSettingsResult { ok: boolean; error?: string; settings?: PetSettings }
/**
 * `pet:menuOpen` 回包 —— **三个字段全部是 `PetRect {x,y,w,h}`**（BUG-06）。
 * 主进程那边源头的 wa/stage 是 Electron 的 `Rectangle {x,y,width,height}`，已在 `menuOpen()`
 * 用 `toPetRect()` 显式规范化（不要再改回直接透传：`wa.w` 为 undefined 会让菜单夹紧算出 NaN
 * → 菜单掉到屏幕最左）。
 * · `wa`    = 宠物所在显示器的 workArea（覆盖层窗口的新 bounds 就是这个矩形）
 * · `stage` = 菜单打开前的宠物窗口 bounds（overlay 期宠物靠它摆回原位）
 * · `pet`   = **本体包围盒**（窗口本地 CSS px，主进程已把命中矩形向内收 ±HIT_PAD，EX-20 的 6px 靠它）
 */
export interface PetMenuGeometry { wa: PetRect; stage: PetRect; pet: PetRect }
export interface PetDragResult { ok: boolean; position: { x: number; y: number } | null }

export interface PetApi {
  getState: () => Promise<PetStateSnapshot>
  setSettings: (patch: Partial<PetSettings>) => Promise<PetSettingsResult>
  hideForSession: () => Promise<PetStateSnapshot>
  show: () => Promise<PetStateSnapshot>
  closePet: () => Promise<PetStateSnapshot>
  resetPosition: () => Promise<PetStateSnapshot>
  openMain: (route?: string) => Promise<boolean>
  menuOpen: () => Promise<PetMenuGeometry | null>
  menuClose: () => Promise<PetStateSnapshot>
  /** 菜单覆盖层心跳（BUG-05）：菜单可见期间每 2s 一次 → 主进程重置 5s 租约；不续期才判渲染进程卡死 */
  menuAlive: () => void
  dragEnd: () => Promise<PetDragResult>
  windowReady: () => void
  /** rects[0] 恒为本体命中矩形，其后是气泡矩形（顺序契约，见 05 §2.6） */
  setHitRects: (p: { rects: PetRect[]; mode: 'pet' | 'overlay' }) => void
  pointerPing: () => void
  dragStart: () => void
  dragAlive: () => void
  bubbleShown: () => void
  setBubbleVisible: (visible: boolean) => void
  reportPerf: (p: { animations: number; videos: number; paused: boolean }) => void
  onState: (cb: (s: PetStateSnapshot) => void) => () => void
  onNavigate: (cb: (route: string) => void) => () => void

  // ── 第二版新增 23 个通道（19 invoke + 4 on*）─────────────────────────────────
  setAuthToken: (token: string | null) => Promise<{ ok: boolean }>
  chatSend: (arg: { text: string; scene?: 'chat' | 'proactive' }) =>
    Promise<{ ok: boolean; reply?: string; degraded?: boolean; reason?: string | null; error?: string; cooldownRemainingMs?: number }>
  chatSnapshot: () => Promise<PetTalkSnapshot>
  chatClear: () => Promise<{ ok: boolean }>
  reportActivity: (arg: { type: 'bubble' | 'interaction' }) => Promise<{ ok: boolean }>
  proactiveGate: () => Promise<{ allow: boolean; reason?: string }>
  getPendingApprovals: () =>
    Promise<{ ok: boolean; count?: number; serverTime?: number; pending?: PetPendingApproval[]; error?: string }>
  getWatchScopes: () => Promise<{ ok: boolean; scopes?: PetWatchScope[]; error?: string }>
  watchStart: (arg: { scope: number[]; scopeTitles: string[]; durationMin: number }) =>
    Promise<{ ok: boolean; watch?: PetWatchSnapshot; error?: string }>
  watchStop: () => Promise<{ ok: boolean; watch?: PetWatchSnapshot }>
  watchPause: () => Promise<{ ok: boolean; watch?: PetWatchSnapshot }>
  watchResume: () => Promise<{ ok: boolean; watch?: PetWatchSnapshot }>
  watchReject: (arg: { uuid: string }) => Promise<{ ok: boolean; watch?: PetWatchSnapshot; error?: string }>
  watchReport: () => Promise<{ ok: boolean; watch?: PetWatchSnapshot; records?: unknown[] }>
  getWatchAudit: () => Promise<{ ok: boolean; watches?: unknown[]; records?: unknown[] }>
  walkStart: (arg: { distancePx: number }) => Promise<{ ok: boolean; dx?: number; phase?: string; error?: string }>
  walkAbort: (arg: { reason: string }) => Promise<{ ok: boolean; position?: unknown }>
  inputOpen: () => Promise<PetInputOpenResult | { ok: false; error: string }>
  inputClose: () => Promise<{ ok: boolean; restored?: boolean; hitRectsRolledBack?: boolean; focusable?: boolean }>
  onWatchState: (cb: (w: PetWatchSnapshot) => void) => () => void
  onTalk: (cb: (p: { kind: 'reply' | 'proactive'; text: string; at: number }) => void) => () => void
  onWalkState: (cb: (p: PetWalkStatePayload) => void) => () => void
  focusChatInput: (cb: () => void) => () => void
}

/* ==================== ★ REQ-20261220-002：AUTH 拦截（IMP5-1，全仓唯一落点） ==================== */
/**
 * pet-api 返回 `code === 'AUTH'`（主进程拿到真 401/403）时，**渲染层自己清 token 并推空**。
 *
 * <p><b>为什么必须在这里</b>：`getPetApi()` 是渲染层**唯一的 pet IPC 出口**（usePetTalk /
 * PetPendingTable / PetWatchPanel / PetWindowApp / usePetWatch / usePetStage 均经它）→ 一处拦截即覆盖
 * chat / pendingApprovals / watchScopes / answer / watchReject / watchStart / watchStop / watchAudit 全部出网函数；
 * 放到各个调用点会漏且散落。</p>
 *
 * <p><b>为什么不跳登录页</b>（有意设计）：只调 `clearAuthToken()`（清本地 + revoked 标记 + 触发
 * `onAuthCleared`），**不调 `notifyUnauthorized()`** —— 桌宠是后台伴随能力，不该因为一次 pet-api 401
 * 把主窗正在用的页面打断跳走；主窗的跳登录由它自己 http-client 的 401 统一处理。</p>
 */
const AUTH_WRAPPED = new WeakMap<object, PetApi>()

/**
 * 把主进程暴露的 pet 对象包一层 AUTH 拦截。
 * · 用 `Object.getOwnPropertyNames` 逐键复制到**普通对象**（能拿到不可枚举键 → 不漏键）；
 *   **不用 `Proxy`**（contextBridge 对象是冻结的，`get` 陷阱返回新闭包会违反 Proxy 不变量、首次访问就抛 TypeError）；
 * · **只读返回值、不改返回值**（res 原样返回）→ 各入口既有分支看到的还是同一个 r；
 * · 非函数成员原样带过；函数成员里只对返回 Promise 的看结果（send 型返回 undefined、on* 返回取消监听函数）。
 */
function wrapPetApi (raw: PetApi): PetApi {
  const hit = AUTH_WRAPPED.get(raw as unknown as object)
  if (hit) return hit
  const out: Record<string, unknown> = {}
  for (const k of Object.getOwnPropertyNames(raw as unknown as object)) {
    const v = (raw as unknown as Record<string, unknown>)[k]
    if (typeof v !== 'function') { out[k] = v; continue }
    out[k] = (...args: unknown[]) => {
      const r = (v as (...a: unknown[]) => unknown).apply(raw, args)
      if (r && typeof (r as Promise<unknown>).then === 'function') {
        return (r as Promise<{ code?: string } | undefined>).then((res) => {
          if (res && res.code === 'AUTH') onPetAuthFailure()
          return res
        })
      }
      return r
    }
  }
  AUTH_WRAPPED.set(raw as unknown as object, out as unknown as PetApi)
  return out as unknown as PetApi
}

let authHandling = false

/** pet-api 回 `code === 'AUTH'`（真 401）→ 渲染层自清（幂等 + 防同拍多次触发） */
function onPetAuthFailure (): void {
  if (authHandling) return
  authHandling = true
  try {
    // 读盘口径（不用 isTokenRevoked() 的内存缓存）：已判废就不再重复清（防 2s 轮询反复触发）
    if (!readRevokedFlag()) {
      clearAuthToken()
      // 主窗与桌宠窗是两个渲染进程，onAuthCleared 不跨进程 → 这里直接推空一次（既有 IPC，幂等）
      void getPetApi()?.setAuthToken(null)
    }
  } finally {
    authHandling = false
  }
}

/** 取主进程暴露的桌宠 API（浏览器环境返回 undefined）；返回值已包 AUTH 拦截（WeakMap 缓存、对象身份稳定） */
export function getPetApi (): PetApi | undefined {
  if (typeof window === 'undefined') return undefined
  const api = (window as unknown as { electronAPI?: { pet?: PetApi } }).electronAPI
  return api?.pet ? wrapPetApi(api.pet) : undefined
}

/** 当前是否支持桌宠（Electron 桌面端） */
export function isPetSupported (): boolean {
  return Boolean(getPetApi())
}

/** 展示兜底（**不做校验**，校验唯一在 pet-manager.js 的 sanitizeSettings） */
export const PET_DEFAULT_SETTINGS: PetSettings = {
  enabled: true,
  avatarId: 'dafeiyu',
  scale: 'md',
  opacity: 100,
  alwaysOnTop: true,
  hideOnFullscreen: true,
  position: null,
  hintShown: false,
  petLlmEnabled: true,
  petProactiveEnabled: true,
  watchDefaultDurationMin: 30,
  petLlmProvider: '',
  petLlmModel: ''
}

/** 首帧空快照：getState 回来之前给个结构完整的初值（避免模板里空指针，同样不是校验） */
export function emptySnapshot (): PetStateSnapshot {
  return {
    status: 'visible',
    settings: { ...PET_DEFAULT_SETTINGS },
    readFailed: false,
    fullscreenDetect: { supported: false, reason: 'not-probed' },
    effective: {
      size: 160, height: 260, bubbleReserve: 100, alwaysOnTop: true,
      winW: 228, renderScale: 0.8, designCanvas: 200, hitPad: 4,
      watchGraceMs: 3000, focusable: false, inputSupported: true
    },
    talk: { inFlight: false, todayProactive: 0, hourProactive: 0 },
    watch: null,
    walk: null,
    session: { hiddenInSession: false, hiddenByFullscreen: false, fullscreenOverride: false }
  }
}

/* ── 几何常量（05 §2.7 D-6：唯一真值在前端）────────────────────────────────── */
export const PET_BUBBLE_W = 148
/** 折行气泡最大宽（与 electron/pet-manager.js 的 PET_BUBBLE_MAX_W 同源，guard ⑩ 校验） */
export const PET_BUBBLE_MAX_W = 220
/** 窗口最小宽 = 折行最大宽 + 8（左右各 4）：**公式**，不写死第二份 */
export const PET_WIN_MIN_W = PET_BUBBLE_MAX_W + 8
export const PET_BUBBLE_H = 32
export const PET_BUBBLE_GAP = 8      // 气泡底 → 本体包围盒顶
export const PET_MENU_W = 184
export const PET_MENU_H = 245        // 5×30 + 3×(6+2+15) + 2×(1+4+4) + 4×2（06 实测回填）
export const PET_MENU_GAP = 6        // 菜单 → 本体包围盒 6px（EX-20）
export const PET_HIT_PAD = 4         // 命中矩形外扩（±4px，不随档位缩放）
export const PET_EDGE_PAD = 4        // 上方不足 4px → 翻转（EX-20）
export const PET_CLICK_PX = 3        // 单击 / 拖动阈值（EX-10 / EX-11）
export const PET_BUBBLE_MS = 4000    // 首次气泡 4 秒（EX-01）
export const PET_ST2_MS = 1200       // ST2 一次性时长（E-04）
/** 菜单覆盖层心跳周期（BUG-05）：主进程租约 5s（MENU_OVERLAY_TIMEOUT_MS），这里 2s 一次续期 */
export const PET_MENU_ALIVE_MS = 2000

/* ── 气泡折行判定（REQ-20261220-001 §2.3④：单行态放不下才折行；纯函数、可单测） ────────── */
/** 单行态（148×32）内容宽 = 148 − 12×2(padding) − 1×2(border) = 122px */
const SINGLE_CONTENT_W = 122
let measureCtx: CanvasRenderingContext2D | null | undefined
/**
 * 这段文案在单行气泡（148 宽）里是否放不下 → 需要走折行分支（`.pw-bubble--wrap`）。
 * 字体必须与 `.pw-bubble` 一致（font-size 12px / font-weight 600），否则量出来的边界不准。
 */
export function bubbleNeedsWrap (text: string): boolean {
  const t = String(text == null ? '' : text)
  if (!t) return false
  if (typeof document === 'undefined') return t.length > 10     // 无 DOM 兜底（10 汉字 ≈ 122px）
  if (measureCtx === undefined) {
    try { measureCtx = document.createElement('canvas').getContext('2d') } catch { measureCtx = null }
  }
  if (!measureCtx) return t.length > 10
  measureCtx.font = '600 12px system-ui, -apple-system, "Segoe UI", "Microsoft YaHei", sans-serif'
  return measureCtx.measureText(t).width > SINGLE_CONTENT_W
}

/* ── 第二版几何/时长常量（与 02 §3.2 / §6.5 一致）───────────────────────────── */
export const PET_INPUT_W = 280
export const PET_INPUT_H = 36
export const PET_TEXT_MAX = 200
export const PET_REPLY_MAX = 60
export const PET_COOLDOWN_MS = 10000
export const PET_PART_LINE_MS = 3500
export const PET_REPLY_MS = 6000
export const PET_DOUBLE_CLICK_MS = 300
export const PET_WATCH_CARD_W = 240
export const PET_MICRO_MIN_MS = 4000
export const PET_MICRO_MAX_MS = 12000
export const PET_WALK_MIN_MS = 60000
export const PET_WALK_MAX_MS = 120000
/**
 * ★ S-10（动着节奏）：ST1-s 静止期（「回到静止」→ 下一次起播）。
 * 口径（14 §2.2 唯一口径）：**从「回到静止」起算** → 标称 random(4.0, 6.0)s，判定容差 ±0.5s。
 * 但判定复用 **1s 心跳**（不新增定时器）→ 实测值 = 标称 + 一顿量化（<
 * 1s，四舍五入到下一个整秒）⇒ 为保证**实测静止期恒落 [3.5, 6.5]s** 内，
 * 标称上限收到 **5.5s**（实测 ∈ [4.0, 6.5)），下界仍 4.0s。
 * 派生：起播→起播 = 静止期 + idle 段时长（1.71~2.08s）⇒ 实测 ∈ [6, 8]s（PA2-42 允许 [5.0,9.5]）；
 *     60s 内次数：最坏周期 8s → ≥7 次（PA2-42 要求 ≥6）。
 */
export const PET_IDLE_GAP_MIN_MS = 4000
export const PET_IDLE_GAP_MAX_MS = 5500
