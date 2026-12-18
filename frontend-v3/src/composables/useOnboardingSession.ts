/**
 * 引导期会话与「就地阻塞 + 自动重放」（ST-9）。
 * ----------------------------------------------------------------------------
 * 401 的接管开关唯一归属 `utils/http-client.ts`（`registerOnboardingGuard`）：
 * 引导页挂载期间，任何带会话请求遇到「无 token / 401 / business code 401」都不会跳 `/login`，
 * 而是：① 调本 guard → 切到阻塞态；② 让**本次请求 reject**（`OnboardingBlockedError`）。
 * 提交函数捕获它后调 `markBlocked(自己的闭包)`，等用户在这一页登录成功 → `replay()` 自动重放一次。
 */
import { computed, onBeforeUnmount, ref } from 'vue'
import { performLogin, registerOnboardingGuard } from '../utils/http-client'
import { useUserStore } from '@/store/user'

/** 是否处于「就地阻塞」态（渲染阻塞卡） */
const blocked = ref(false)

/**
 * 是否真的**有待重放的提交**（决定要不要弹阻塞卡）。
 *
 * <p>BUG-07：只有 `blocked` 还不够 —— 刷新后本地可能还残留一个已失效的旧 token，
 * 任何带会话请求（如 App.vue 的身份拉取）都会 401 并由 guard 置 `blocked=true`，
 * 但这时**根本没有要重放的东西**，弹一个卡只会把用户困在无意义的阻塞卡里（看不到 S4a 步骤）。
 * 所以阻塞卡只在「blocked ✅ 且有 pendingAction ✅」时出现；否则正常按快照渲染（无会话 → S4a）。</p>
 */
const pending = ref(false)

/** 是否正在重放被阻塞的那次提交 */
const replaying = ref(false)

/** 被阻塞的提交闭包（重放一次后清空） */
let pendingAction: (() => Promise<void>) | null = null

/** 交给 http-client 的 guard：只切状态，不在这里登记闭包（闭包只有提交函数自己知道） */
function guardHandler(): void {
  blocked.value = true
}

/**
 * 引用计数：引导页内**多个组件**共用同一 composable（视图 + LoginStep / ModelStep / BgPanel）。
 *
 * <p>BUG-03 / BUG-05 的根因就是这里：早先每个调用方都在 `onBeforeUnmount` 里直接调
 * `registerOnboardingGuard(null)` —— 离开 S4a（LoginStep 卸载）就把**视图自己注册的开关**关掉了，
 * 之后 S5/S6 的 401 落到普通链路（`setUnauthorizedHandler`）→ 被带去 `/login?redirect=%2Fwelcome`，
 * `complete` 也不再进就地阻塞/重放。现在改成：**计到 0 才关**（视图卸载后所有子组件也卸完 → 归零）。</p>
 */
let guardRefs = 0

export function useOnboardingSession() {
  // 评审 S-03：在 setup 顶层注册（不放 onMounted）—— 消掉「mount 前发出的请求不在接管范围」的时序窗口
  // BUG-03/05：引用计数，子组件卸载不得关掉开关；最后一个卸载才置 null
  guardRefs += 1
  registerOnboardingGuard(guardHandler)
  onBeforeUnmount(() => {
    guardRefs = Math.max(0, guardRefs - 1)
    if (guardRefs === 0) {
      registerOnboardingGuard(null)
    }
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

  /** 阻塞卡是否应该出现（= 接管了且有东西要重放） */
  const blockerVisible = computed(() => blocked.value && pending.value)

  /** 两步登录（随机码 + 二次 MD5 在 performLogin 内部）+ 同步 pinia 镜像 */
  async function login(username: string, password: string): Promise<void> {
    const result = await performLogin(username, password)
    useUserStore().saveLoginResponse({ code: 200, data: { ...result } })
  }

  /**
   * 自动重放被阻塞的那次提交（**只重放一次**）。
   *
   * <p>重放成功 → 由提交函数自己走原成功分支；重放失败（非 401）→ 走原错误态且不再回阻塞态；
   * 重放期间再次被 401 接管 → 不再自动重放（避免死循环），留在阻塞卡提示重试。</p>
   */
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
      // 重放失败：错误态由提交函数自己展示，这里只收尾
    } finally {
      replaying.value = false
      pending.value = false
      // 若重放期间又被接管（pendingAction 被重新登记），保留阻塞卡；否则收起
      if (pendingAction === null) {
        blocked.value = false
      }
    }
  }

  return { blocked, blockerVisible, replaying, markBlocked, clearBlocked, login, replay }
}
