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

/** 8 项本机设置（与 userData/pet-settings.json 一一对应，字段名不得改） */
export interface PetSettings {
  enabled: boolean
  avatarId: PetAvatarId
  scale: 'sm' | 'md' | 'lg'
  opacity: number
  alwaysOnTop: boolean
  hideOnFullscreen: boolean
  position: { x: number; y: number } | null
  hintShown: boolean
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
    /** 窗口宽稳态恒 max(scale,148)（气泡期/稳态同宽，IMP-7 方案 a） */
    winW: number
    /** kv = renderSize / 200（0.6 / 0.8 / 1.0） */
    renderScale: number
    designCanvas: number
    hitPad: number
  }
  /** 仅 DEV_MODE 有值（宠物窗上报的动画通道数，V-15 用） */
  debug?: { perf?: { animations: number; videos: number; paused: boolean; at: number } }
  session: { hiddenInSession: boolean; hiddenByFullscreen: boolean; fullscreenOverride: boolean }
}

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
}

/** 取主进程暴露的桌宠 API（浏览器环境返回 undefined） */
export function getPetApi (): PetApi | undefined {
  if (typeof window === 'undefined') return undefined
  const api = (window as unknown as { electronAPI?: { pet?: PetApi } }).electronAPI
  return api?.pet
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
  hintShown: false
}

/** 首帧空快照：getState 回来之前给个结构完整的初值（避免模板里空指针，同样不是校验） */
export function emptySnapshot (): PetStateSnapshot {
  return {
    status: 'visible',
    settings: { ...PET_DEFAULT_SETTINGS },
    readFailed: false,
    fullscreenDetect: { supported: false, reason: 'not-probed' },
    effective: {
      size: 160, height: 216, bubbleReserve: 56, alwaysOnTop: true,
      winW: 160, renderScale: 0.8, designCanvas: 200, hitPad: 4
    },
    session: { hiddenInSession: false, hiddenByFullscreen: false, fullscreenOverride: false }
  }
}

/* ── 几何常量（05 §2.7 D-6：唯一真值在前端）────────────────────────────────── */
export const PET_BUBBLE_W = 148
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
