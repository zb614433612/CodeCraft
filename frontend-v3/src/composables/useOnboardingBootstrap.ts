/**
 * A1 引导期建号 + 自动两步登录 + 触发重算（ST-8 时机①）。
 * ----------------------------------------------------------------------------
 * 建号成功后：立即用用户刚输入的用户名/密码走现有两步登录（**不回 token**，方案 A′）；
 * 自动登录失败也不报「创建失败」（用户已经建号成功）。
 * 无论自动登录成败，**只重算一次**快照：`refreshOnboardingStatus()` + 桥 `recompute()`
 * （落点由 `computeLandingStep` 算出：成功 → A2；失败 → A1s）。
 */
import { ref } from 'vue'
import { bootstrapAccount } from '@/api/onboarding'
import { ApiError, performLogin } from '../utils/http-client'
import { useUserStore } from '@/store/user'
import { ensureIdentity } from '../utils/session'
import { refreshOnboardingStatus } from '../utils/onboarding'
import { getOnboardingBridge } from './useOnboardingGuide'

export function useOnboardingBootstrap() {
  const submitting = ref(false)
  /** 用户名 / 密码字段级错误（40001 / 40902） */
  const fieldError = ref('')
  /** 表单级错误（40901 重算、40002 头像、500 等） */
  const formError = ref('')

  async function submitAccount(username: string, password: string, avatar: File | null): Promise<boolean> {
    submitting.value = true
    fieldError.value = ''
    formError.value = ''
    try {
      const form = new FormData()
      form.append('username', username)
      form.append('password', password)
      if (avatar) form.append('avatar', avatar)
      await bootstrapAccount(form)
    } catch (error) {
      if (error instanceof ApiError) {
        if (error.code === 40901) {
          // 本机已存在管理员账号 → 重算快照（ST-8 时机②）
          formError.value = '本机已存在管理员账号，正在重新检测引导步骤'
          await refreshOnboardingStatus()
          getOnboardingBridge()?.recompute()
        } else if (error.code === 40902) {
          fieldError.value = '该用户名已被占用'
        } else if (error.code === 40001) {
          fieldError.value = error.message
        } else if (error.code === 40002) {
          formError.value = error.message || '头像文件不合规，请重新选择'
        } else {
          formError.value = error.message || '创建账号失败，请重试'
        }
      } else {
        formError.value = error instanceof Error ? error.message : '创建账号失败，请重试'
      }
      submitting.value = false
      return false
    }

    // 建号成功 → 自动两步登录（失败静默：落点会算成 A1s，不提示「创建失败」）
    try {
      const result = await performLogin(username, password)
      useUserStore().saveLoginResponse({ code: 200, data: { ...result } })
      // ★ 同登录页：/user/login 不带头像，补一次 /user/profile 把 nickname / avatar 回填到 store
      //   （否则引导建号时上传的头像在侧栏 / 聊天气泡上不显示）
      await ensureIdentity(true)
    } catch {
      // 自动登录失败/超时 → 交给下面这一次重算决定落点
    }

    // ST-8 时机①：建号成功即重算（无论自动登录成败），只重算一次
    await refreshOnboardingStatus()
    getOnboardingBridge()?.recompute()
    submitting.value = false
    return true
  }

  return { submitting, fieldError, formError, submitAccount }
}
