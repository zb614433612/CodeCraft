/**
 * S3 引导期建号 + 自动登录 + 同一次重算（P-01 两分支的唯一落点）。
 * ----------------------------------------------------------------------------
 * 建号成功后：
 *  1. **不返回 token**（方案 A′）→ 立即用用户刚输入的用户名 + 密码走现有两步登录链路；
 *  2. 自动登录**失败也不报「创建失败」**（用户已经建号成功）→ 落 S4a（EX-66）；
 *  3. 无论自动登录成败，**只调一次** `refreshOnboardingStatus()` 并整体采用快照：
 *       · 登录成功 → `adminSession=true` → `steps=[S4,S5,S6]`、落点 S4；
 *       · 登录失败 → `adminSession=false` → `steps=[S4a,S4,S5,S6]`（默认 `modelReady=false`）、落点 S4a。
 */
import { ref } from 'vue'
import { bootstrapAccount } from '@/api/onboarding'
import { ApiError, performLogin } from '../utils/http-client'
import { useUserStore } from '@/store/user'
import { adoptSnapshot, reloadSnapshot } from './useOnboardingGuide'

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
          // 本机已存在管理员账号 → 重算快照（ST-8 时机②），S3 会从步骤里消失
          formError.value = '本机已存在管理员账号，正在重新检测引导步骤'
          await reloadSnapshot()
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

    // 建号成功 → 自动两步登录（失败静默：落 S4a，不提示「创建失败」）
    try {
      const result = await performLogin(username, password)
      useUserStore().saveLoginResponse({ code: 200, data: { ...result } })
    } catch {
      // 自动登录失败/超时 → 交给下面的同一次重算决定落点（S4a）
    }

    // ST-8 时机①：建号成功即重算（无论自动登录成败），整体采用快照
    const vo = await reloadSnapshot()
    adoptSnapshot(vo)
    submitting.value = false
    return true
  }

  return { submitting, fieldError, formError, submitAccount }
}
