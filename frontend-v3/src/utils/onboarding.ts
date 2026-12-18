/**
 * 新手引导判定（返工轮 v5 · 本机安装维度 + 后端三量）
 * ----------------------------------------------------------------------------
 * <h3>口径（04 §16.1 / 05 R3）</h3>
 * <ul>
 *   <li><b>进不进引导页</b>只看本机 <code>installCompleted</code>（Electron 安装标记存在性 / 浏览器
 *       localStorage <code>cc-onboarding-seen</code>）—— <b>不看后端、不看是否有账号</b>（ST-1）；</li>
 *   <li><b>落在哪一步</b>看本机 <code>onboardingStarted</code> + 后端三量
 *       <code>accountReady / modelReady / adminSession</code>（ST-2 / ST-3）；</li>
 *   <li><b>onboardingStarted 置位时机</b>：进引导页 → 算落点 → 首帧渲染 → <code>nextTick</code> 之后
 *       （<code>markOnboardingStarted()</code>），绝不提前（否则新装首帧会落到 A1/A2，违反 AC1①）；</li>
 *   <li><b>完成态</b>只写本机（<code>completeOnboarding()</code> 纯本机写，<b>不发请求</b>）——
 *       <code>POST /api/onboarding/complete</code> 已删除；<code>sys_config</code> 的两个旧键不读不写。</li>
 * </ul>
 *
 * <p>两个本机布尔<b>同源存储</b>：Electron 同一个 <code>onboarding-pending</code> 标记文件（内容带
 * <code>started=1</code>）、浏览器两个 localStorage 键 —— 重装时安装器重写标记会把 started 一起清掉
 * （否则重装后落点会跳过 O1，违反 AC13）。</p>
 */
import { fetchOnboardingStatus, type OnboardingStatusVO } from '@/api/onboarding'

/** installCompleted：本次安装是否已走完引导（Electron 标记 / localStorage） */
const SEEN_KEY = 'cc-onboarding-seen'
/** onboardingStarted：本次安装是否已进过引导页（与 installCompleted 同源） */
const STARTED_KEY = 'cc-onboarding-started'
/** 第一轮的废键（只清不写） */
const LEGACY_STATUS_KEY = 'codecraft.onboarding.status'

const BOOT_ERROR_TEXT = '无法连接后端服务，请确认服务已启动（默认 8084 端口）'

let installCompletedCache = false
let startedCache = false
let statusCache: OnboardingStatusVO | null = null
let bootError: string | null = null

export type StepKey = 'O1' | 'O2' | 'A1' | 'A1s' | 'A2' | 'O3' | 'O4'

interface ElectronOnboardingApi {
  getState?: () => Promise<{ installCompleted: boolean; started: boolean }>
  markStarted?: () => Promise<void>
  complete?: () => Promise<void>
  reset?: () => Promise<void>
}

function onboardingApi(): ElectronOnboardingApi | null {
  if (typeof window === 'undefined') return null
  const api = (window as unknown as { electronAPI?: { onboarding?: ElectronOnboardingApi } }).electronAPI
  return api?.onboarding ?? null
}

function readSeen(): boolean {
  try {
    return window.localStorage.getItem(SEEN_KEY) === '1'
  } catch {
    return false
  }
}

function readStarted(): boolean {
  try {
    return window.localStorage.getItem(STARTED_KEY) === '1'
  } catch {
    return false
  }
}

/**
 * 读本机两布尔（Electron 优先；不可用 → localStorage；两者都不可用（隐私模式）→ 保守按 false，每次启动都进引导）。
 */
async function readInstallState(): Promise<{ installCompleted: boolean; started: boolean }> {
  const api = onboardingApi()
  if (api?.getState) {
    try {
      const state = await api.getState()
      return { installCompleted: !!state?.installCompleted, started: !!state?.started }
    } catch {
      // Electron 读失败 → 退回 localStorage（不阻断启动）
    }
  }
  return { installCompleted: readSeen(), started: readStarted() }
}

/** 同步读本机两布尔（缓存；落点计算用） */
export function getInstallState(): { installCompleted: boolean; started: boolean } {
  return { installCompleted: installCompletedCache, started: startedCache }
}

/** 最近一次 status 响应（三量，同步读） */
export function getOnboardingStatus(): OnboardingStatusVO | null {
  return statusCache
}

/** 启动期「连不上后端」提示文案（无错误时为 null） */
export function getBootError(): string | null {
  return bootError
}

/** 当前是否待引导（路由守卫同步读；签名不变） */
export function isOnboardingPending(): boolean {
  return !installCompletedCache
}

/**
 * 重新拉一次 status（唯一重拉入口）。失败返回 null（不抛）。
 * <b>不动</b>本机布尔、不动落点 —— 重算/合并由调用方决定（ST-8）。
 */
export async function refreshOnboardingStatus(): Promise<OnboardingStatusVO | null> {
  try {
    const vo = await fetchOnboardingStatus()
    statusCache = vo
    bootError = null
    return vo
  } catch {
    return null
  }
}

/**
 * 启动前置判定（main.ts 专用，在路由解析之前 await）：读本机两布尔 + 拉 status。
 * @returns 是否需要展示新手引导（= !installCompleted）
 */
export async function bootstrapOnboarding(): Promise<boolean> {
  const state = await readInstallState()
  installCompletedCache = state.installCompleted
  startedCache = state.started
  const vo = await refreshOnboardingStatus()
  if (!vo) {
    bootError = BOOT_ERROR_TEXT
    // 后端不可用（F5-3）：**仍按本机 installCompleted 决定进不进引导页**
  }
  return !installCompletedCache
}

/** 进入引导页并成功渲染首帧 + 落点计算之后调用（ST-1 注 / 04 §16.1.3） */
export async function markOnboardingStarted(): Promise<void> {
  if (startedCache) return
  startedCache = true
  const api = onboardingApi()
  if (api?.markStarted) {
    try {
      await api.markStarted()
      return
    } catch {
      // Electron 失败 → 退回 localStorage
    }
  }
  try {
    window.localStorage.setItem(STARTED_KEY, '1')
  } catch {
    // 存储被禁用：仅内存生效
  }
}

/**
 * O4 完成 / 跳过引导：**纯本机写** installCompleted=true（不发请求）。
 * @returns 成功 true；写入失败 false（调用方留在 O4 并提示，可重试）
 */
export async function completeOnboarding(): Promise<boolean> {
  const api = onboardingApi()
  if (api?.complete) {
    try {
      await api.complete() // Electron：删标记文件
      installCompletedCache = true
      return true
    } catch {
      return false
    }
  }
  try {
    window.localStorage.setItem(SEEN_KEY, '1')
  } catch {
    return false
  }
  installCompletedCache = true
  return true
}

/** `#skipBtn`：语义 = 本次安装引导结束（与完成同一条写入路径） */
export async function skipOnboarding(): Promise<boolean> {
  return completeOnboarding()
}

/**
 * 重置全部数据后清**两个**本机布尔（04 §16.6.5）。
 * <p>⚠️ Electron 的 <code>onboarding.reset()</code> **不可省** —— 没有它，重置后 installCompleted 仍为 true
 * → 不会进引导页 → 直接违反 AC3④⑤。</p>
 */
export async function resetOnboardingInstallState(): Promise<void> {
  const api = onboardingApi()
  if (api?.reset) {
    try {
      await api.reset() // Electron：**重写**标记文件（installCompleted=false）
    } catch {
      // Electron 失败 → 退回 localStorage 清理
    }
  }
  try {
    window.localStorage.removeItem(SEEN_KEY)
    window.localStorage.removeItem(STARTED_KEY)
    window.localStorage.removeItem(LEGACY_STATUS_KEY) // 第一轮废键，顺手清
  } catch {
    // 存储被禁用时忽略
  }
  installCompletedCache = false
  startedCache = false
}

/** 兼容别名（第一轮命名；语义 = 清本机引导安装态） */
export async function clearOnboardingCache(): Promise<void> {
  await resetOnboardingInstallState()
}

/* ================================================================
 * 步骤快照与落点（前端唯一实现点；两个纯函数可单测）
 * ================================================================ */

/**
 * 步骤集合快照（04 §16.1.4）：O1/O2 恒在；`!accountReady` → A1；`accountReady && !adminSession` → A1s；
 * `!modelReady` → A2；O3/O4 恒在。
 */
export function buildSteps(s: {
  accountReady: boolean
  modelReady: boolean
  adminSession: boolean
}): StepKey[] {
  const steps: StepKey[] = ['O1', 'O2']
  if (!s.accountReady) steps.push('A1')
  if (s.accountReady && !s.adminSession) steps.push('A1s')
  if (!s.modelReady) steps.push('A2')
  steps.push('O3', 'O4')
  return steps
}

/**
 * 落点（04 §16.1.5 / `01` ST-3②）：
 * `!started` → O1；`!accountReady` → A1；`!modelReady` → A2（无管理员会话时 A1s）；均已就绪 → O3。
 * 返回值恒在 `steps` 内（不变量）。
 */
export function computeLandingStep(
  steps: StepKey[],
  s: { accountReady: boolean; modelReady: boolean; adminSession: boolean },
  started: boolean
): StepKey {
  if (!started) return 'O1'
  if (!s.accountReady) return 'A1'
  if (!s.modelReady) return s.adminSession ? 'A2' : 'A1s'
  return steps.includes('O3') ? 'O3' : 'O1'
}
