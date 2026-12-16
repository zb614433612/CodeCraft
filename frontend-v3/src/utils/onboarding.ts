/**
 * 新手引导的触发判定 —— 「每次安装完成后引导一次」
 * ----------------------------------------------------------------------------
 * 判定来源两条，按环境自动选：
 *
 *   1) 桌面端（Electron）：安装器每次安装都会写一个「待引导」标记文件
 *      （%APPDATA%\codecraft-desktop\onboarding-pending，见 electron/installer.nsh），
 *      前端通过 preload 的 onboarding.isPending / onboarding.complete 与主进程交互。
 *      → 每装一次，装完之后第一次启动就引导一次；引导完成（或跳过）时把标记删掉，
 *        之后启动不再出现。覆盖安装 / 重装会重新写标记，所以会再引导一次。
 *
 *   2) 浏览器 / 开发环境（没有 Electron）：退回 localStorage 记「本机是否引导过」，
 *      没记录就引导一次，引导完写记录。
 *
 * 为什么必须放在 utils 且由 main.ts 在路由解析之前 await：
 *   路由守卫要**同步**判断「是否待引导」，否则首帧会先落到登录页闪一下再跳走。
 */

/** localStorage 的「已引导」标记（仅浏览器 / 开发环境兜底用） */
const SEEN_KEY = 'cc-onboarding-seen'

/** 本次启动是否待引导（main.ts 的 bootstrapOnboarding 写入，守卫同步读取） */
let pending = false

/** preload 暴露的引导相关接口（浏览器环境不存在） */
interface ElectronOnboardingApi {
  isPending?: () => Promise<boolean>
  complete?: () => Promise<void>
}

function onboardingApi(): ElectronOnboardingApi | null {
  if (typeof window === 'undefined') return null
  const api = (window as unknown as { electronAPI?: { onboarding?: ElectronOnboardingApi } }).electronAPI
  return api?.onboarding ?? null
}

/**
 * 启动前置判定：在首次路由解析之前 await 一次，把结果缓存在模块内。
 *
 * @returns 是否需要展示新手引导
 */
export async function bootstrapOnboarding(): Promise<boolean> {
  const api = onboardingApi()
  if (api?.isPending) {
    try {
      pending = Boolean(await api.isPending())
      return pending
    } catch {
      // IPC 偶发失败（主进程未就绪等）→ 落到下面的 localStorage 兜底，不阻断启动
    }
  }
  try {
    pending = window.localStorage.getItem(SEEN_KEY) !== '1'
  } catch {
    // 存储被禁用（隐私模式等）：读不到就别弹引导，免得每次启动都弹
    pending = false
  }
  return pending
}

/** 当前是否需要展示引导（路由守卫同步调用） */
export function isOnboardingPending(): boolean {
  return pending
}

/**
 * 引导结束（点「进入 CodeCraft」或「跳过引导」）：清掉待引导状态并落盘。
 *
 * <p>桌面端删标记文件（留给主进程做），浏览器写 localStorage。</p>
 */
export function completeOnboarding(): void {
  pending = false
  const api = onboardingApi()
  if (api?.complete) {
    void api.complete().catch(() => {
      // 删标记失败不影响本次流程：用户已经看完引导，下次启动再引导一次也无害
    })
    return
  }
  try {
    window.localStorage.setItem(SEEN_KEY, '1')
  } catch {
    // 存储被禁用时忽略：最多是下次启动再引导一次
  }
}
