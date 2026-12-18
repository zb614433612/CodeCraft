/**
 * 新手引导接口（一 Controller 一文件）
 * ----------------------------------------------------------------------------
 * 后端 `OnboardingController` 三个端点：
 *   GET  /api/onboarding/status             匿名（首次调用会幂等写一次 sys_config）
 *   POST /api/onboarding/bootstrap-account  匿名 multipart（含可选头像）
 *   POST /api/onboarding/complete           需管理员会话（幂等）
 *
 * 约定：**本层负责解包 `.data`** —— 三个函数返回的就是 VO，
 * `utils/onboarding.ts` 与组件不接触 `ApiResponse`。
 */
import { post, request, upload } from '@/utils/http-client'

/** 引导聚合状态（与后端 OnboardingStatusVO 一一对应） */
export interface OnboardingStatusVO {
  needOnboarding: boolean
  /** 步骤集合快照：'S1'..'S6'、'S4a'，按显示顺序 */
  steps: string[]
  /** 本次落点 = steps[0] */
  firstStep: string
  accountReady: boolean
  accountUnavailableReason:
    | 'NONE'
    | 'NO_ACCOUNT'
    | 'ADMIN_DISABLED'
    | 'ADMIN_PASSWORD_EMPTY'
    | 'NO_ADMIN_ROLE'
  modelReady: boolean
  /** 对外只有两态：未写入只存在于库层（键不存在） */
  onboardingStatus: 'NOT_COMPLETED' | 'COMPLETED'
  loggedIn: boolean
  adminSession: boolean
  /** 需要会话的步骤权威清单（本期恒 ['S4','S5','S6']），前端不得硬编码 */
  sessionSteps: string[]
}

/** 引导期建号响应（**不含 token / password**） */
export interface BootstrapAccountVO {
  userId: number
  username: string
  nickname: string
  role: string
  avatar: string | null
}

/** 引导完成落盘响应 */
export interface OnboardingCompleteVO {
  onboardingStatus: string
  completedAt: string
}

/** 聚合引导状态（匿名；带 token 时会额外算出 loggedIn / adminSession） */
export async function fetchOnboardingStatus(): Promise<OnboardingStatusVO> {
  const res = await request<OnboardingStatusVO>('/onboarding/status')
  return res.data
}

/** 引导期建号（multipart：username / password / avatar?），随后由调用方走现有两步登录链路 */
export async function bootstrapAccount(form: FormData): Promise<BootstrapAccountVO> {
  const res = await upload<BootstrapAccountVO>('/onboarding/bootstrap-account', form)
  return res.data
}

/** 引导完成落盘（需管理员会话，幂等） */
export async function completeOnboardingRequest(): Promise<OnboardingCompleteVO> {
  const res = await post<OnboardingCompleteVO>('/onboarding/complete')
  return res.data
}
