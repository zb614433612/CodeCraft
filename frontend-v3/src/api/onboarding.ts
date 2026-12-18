/**
 * 新手引导接口（返工轮 v5）
 * ----------------------------------------------------------------------------
 * **只有两个端点**（`POST /api/onboarding/complete` 已删除 —— 完成态只写本机）：
 *   GET  /api/onboarding/status             匿名，**纯读**，只返 6 字段
 *   POST /api/onboarding/bootstrap-account  匿名 multipart（username / password / avatar）
 */
import { request } from '@/utils/http-client'

/** `GET /api/onboarding/status` 出参（**6 字段**；后端不再返回 needOnboarding/onboardingStatus/steps/firstStep） */
export interface OnboardingStatusVO {
  accountReady: boolean
  accountUnavailableReason: string
  modelReady: boolean
  loggedIn: boolean
  adminSession: boolean
  sessionSteps: string[]
}

/** `POST /api/onboarding/bootstrap-account` 出参（**不含 token**，方案 A′） */
export interface BootstrapAccountVO {
  userId: number
  username: string
  nickname: string
  role: string
  avatar: string | null
}

/** 读引导状态（匿名；**纯读**，不写库） */
export async function fetchOnboardingStatus(): Promise<OnboardingStatusVO> {
  const res = await request<OnboardingStatusVO>('/onboarding/status')
  if (!res.data) {
    throw new Error('引导状态响应为空')
  }
  return res.data
}

/** 引导期建号（匿名 multipart，含可选头像 `avatar`）；业务码 40901/40902/40001/40002 */
export async function bootstrapAccount(form: FormData): Promise<BootstrapAccountVO> {
  const res = await request<BootstrapAccountVO>(
    '/onboarding/bootstrap-account',
    { method: 'POST', body: form },
    60000
  )
  if (!res.data) {
    throw new Error('建号响应为空')
  }
  return res.data
}
