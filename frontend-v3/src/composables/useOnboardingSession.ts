/**
 * 引导期会话与「就地阻塞 + 自动重放」（ST-9 / 返工轮 v5）
 * ----------------------------------------------------------------------------
 * 401 的接管开关唯一归属 `utils/http-client.ts`（`registerOnboardingGuard`）：
 * 引导页挂载期间，任何带会话的请求遇到 401 都不跳 `/login`，而是：① 切到阻塞态；
 * ② **让本次请求 reject**（`OnboardingBlockedError`，P-02）。提交函数捕获后登记自己的闭包，
 * 用户在本页登录成功 → `replay()` **只重放一次**。
 *
 * 两个关键点（BUG-03 / BUG-04 / BUG-07）：
 *   · **引用计数**：引导页内多个组件共用本 composable，最后一个卸载才置 null；
 *   · **`blockerVisible = blocked && pending`**：只有真的有东西要重放才弹阻塞卡
 *     （刷新后残留失效 token 引发的 401 不该把按快照算出的 A1s 步骤盖掉）。
 */
import { computed, onBeforeUnmount, ref } from 'vue'
import { performLogin, registerOnboardingGuard } from '../utils/http-client'
import { useUserStore } from '@/store/user'

const blocked = ref(false)
const pending = ref(false)
const replaying = ref(false)

let pendingAction: (() => Promise<void>) | null = null
let guardRefs = 0

function guardHandler(): void {
  blocked.value = true
}

export function useOnboardingSession() {
  guardRefs += 1
  registerOnboardingGuard(guardHandler)
  onBeforeUnmount(() => {
    guardRefs = Math.max(0, guardRefs - 1)
    if (guardRefs === 0) registerOnboardingGuard(null)
  })

  /** 提交函数捕获 `OnboardingBlockedError` 后调用：记住这次提交，等登录成功自动重放 */
  function markBlocked(action?: () => Promise<void>): void {
    if (action) {
      pendingAction = action
      pending.value = true
    }
    blocked.value = true
  }

  function clearBlocked(): void {
    blocked.value = false
    pending.value = false
    pendingAction = null
  }

  const blockerVisible = computed(() => blocked.value && pending.value)

  /** 两步登录（随机码 + 二次 MD5 在 performLogin 内部）+ 同步 pinia 镜像 */
  async function login(username: string, password: string): Promise<void> {
    const result = await performLogin(username, password)
    useUserStore().saveLoginResponse({ code: 200, data: { ...result } })
  }

  /** 自动重放被阻塞的那次提交（**只重放一次**） */
  async function replay(): Promise<void> {
    const action = pendingAction
    pendingAction = null
    if (!action) {
      blocked.value = false
      return
    }
    replaying.value = true
    try {
      await action()
    } catch {
      // 重放失败：错误态由提交函数自己展示
    } finally {
      replaying.value = false
      pending.value = false
      if (pendingAction === null) blocked.value = false
    }
  }

  return { blocked, blockerVisible, replaying, markBlocked, clearBlocked, login, replay }
}
