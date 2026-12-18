/**
 * 新手引导判定（v3 · 后端状态驱动）
 * ----------------------------------------------------------------------------
 * 权威来源是**后端的引导状态**（`GET /api/onboarding/status`，状态落 `sys_config`），
 * 本模块只做三件事：取数、内存缓存（供路由守卫同步读）、启动失败兜底。
 *
 * <h3>四条硬约定</h3>
 * <ol>
 *   <li><b>必须由 main.ts 在 `app.use(router)` 之前 await</b>：路由守卫要同步判断
 *       「是否待引导」，否则首帧会先闪一下登录页；</li>
 *   <li><b>localStorage 只作启动兜底缓存</b>：键 `codecraft.onboarding.status` **只允许写
 *       `completed` 或删除**（绝不在本地表达「未写入 / notCompleted」，那会把三态坍缩成两态）；</li>
 *   <li><b>不再看 Electron 安装标记</b>：是否引导由后端决定，不看「装过一次」；
 *       `electronAPI.onboarding.complete()` 只在完成后 best-effort 清旧标记；</li>
 *   <li><b>401 接管开关不在这里</b>：唯一归属 `utils/http-client.ts` 的
 *       `registerOnboardingGuard`（避免出现两套开关）。</li>
 * </ol>
 */
import {
  completeOnboardingRequest,
  fetchOnboardingStatus,
  type OnboardingStatusVO
} from '@/api/onboarding'
import { OnboardingBlockedError } from '@/utils/http-client'

/** 启动兜底缓存：只写 'completed' 或删除 */
const CACHE_KEY = 'codecraft.onboarding.status'

/** 旧版的「已引导」标记：不再写入，只在清理时删除 */
const LEGACY_SEEN_KEY = 'cc-onboarding-seen'

/** 后端不可用时的首屏提示（F5-3） */
const BOOT_ERROR_TEXT = '无法连接后端服务，请确认服务已启动（默认 8084 端口）'

/** 最近一次 status 响应（引导页 / S4a / S6 判定都读它） */
let statusCache: OnboardingStatusVO | null = null

/** 是否需要引导（路由守卫同步读） */
let needCache = false

/** 启动期「连不上后端」提示（首屏展示 + 重试） */
let bootError: string | null = null

interface ElectronOnboardingApi {
  isPending?: () => Promise<boolean>
  complete?: () => Promise<void>
}

function onboardingApi(): ElectronOnboardingApi | null {
  if (typeof window === 'undefined') return null
  const api = (window as unknown as { electronAPI?: { onboarding?: ElectronOnboardingApi } }).electronAPI
  return api?.onboarding ?? null
}

/** 本机缓存是否标记为「已完成引导」（仅用于后端不可用时的乐观判断） */
function readLocalCompleted(): boolean {
  try {
    return window.localStorage.getItem(CACHE_KEY) === 'completed'
  } catch {
    return false
  }
}

/**
 * 重新拉一次引导状态（**唯一重拉入口**）。
 *
 * 调用方决定「整体采用快照」还是「只合并 readiness」（ST-8）；本函数只负责取数与缓存。
 * 失败不抛（返回 null），由调用方决定提示。
 */
export async function refreshOnboardingStatus(): Promise<OnboardingStatusVO | null> {
  try {
    const vo = await fetchOnboardingStatus()
    statusCache = vo
    needCache = vo.needOnboarding
    bootError = null
    return vo
  } catch {
    return null
  }
}

/**
 * 启动前置判定（main.ts 专用）：在首次路由解析之前 await 一次，把结果缓存在模块内。
 *
 * @returns 是否需要展示新手引导
 */
export async function bootstrapOnboarding(): Promise<boolean> {
  const vo = await refreshOnboardingStatus()
  if (vo) {
    return vo.needOnboarding
  }
  // 后端不可用（F5-3）：本机缓存为 completed 就不弹引导；否则进引导页并提示可重试
  if (readLocalCompleted()) {
    needCache = false
    bootError = null
    return false
  }
  needCache = true
  bootError = BOOT_ERROR_TEXT
  return true
}

/** 当前是否需要展示引导（路由守卫同步调用） */
export function isOnboardingPending(): boolean {
  return needCache
}

/** 最近一次 status 响应（未取到时为 null） */
export function getOnboardingStatus(): OnboardingStatusVO | null {
  return statusCache
}

/** 启动期「连不上后端」提示文案（无错误时为 null） */
export function getBootError(): string | null {
  return bootError
}

/**
 * 引导完成落盘：`POST /api/onboarding/complete`（需管理员会话，幂等）。
 *
 * @returns 成功 true（已写缓存）；失败 false（调用方留在 S6 并提示，可重试）
 */
export async function completeOnboarding(): Promise<boolean> {
  try {
    await completeOnboardingRequest()
  } catch (err) {
    /*
     * ST-9 / BUG-03：被 401 接管（就地阻塞 + 登录后重放）**必须冒泡给调用方**，
     * 不能当成「落盘失败」—— 否则调用方会走失败分支去重算快照、把落点从 S6 重置（BUG-04）。
     * 只有真正落盘失败（网络 / 5xx / 40301）才返回 false。
     */
    if (err instanceof OnboardingBlockedError) throw err
    return false
  }
  if (statusCache) {
    statusCache = { ...statusCache, needOnboarding: false, onboardingStatus: 'COMPLETED' }
  }
  needCache = false
  try {
    window.localStorage.setItem(CACHE_KEY, 'completed')
  } catch {
    // 存储被禁用：仅内存生效，下次启动会重新问后端
  }
  // 旧版安装标记：best-effort 清掉，避免旧版本残留把用户再带进引导
  const api = onboardingApi()
  if (api?.complete) {
    void api.complete().catch(() => {
      // 清理失败不影响本次流程
    })
  }
  return true
}

/** 清引导本地缓存（重置全部数据后调用；后端状态会由下一次 status 重新给出） */
export function clearOnboardingCache(): void {
  statusCache = null
  needCache = false
  bootError = null
  try {
    window.localStorage.removeItem(CACHE_KEY)
    window.localStorage.removeItem(LEGACY_SEEN_KEY)
  } catch {
    // 存储被禁用时忽略
  }
}
