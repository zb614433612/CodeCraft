<!--
  新手引导页（/welcome）
  ----------------------------------------------------------------------------
  布局：独立全屏，不套 AppShell（和登录页一样是路由守卫的落地页）。
  步骤集合由**后端**给（GET /api/onboarding/status 的 steps 快照），本页只负责渲染：
      S1 欢迎 → S2 功能速览 → S3 创建管理员账号 → (S4a 登录) → S4 配置模型
      → S5 个性化（主题/字体/背景图，可跳过）→ S6 完成 → 落盘 → /chat
  · 没有步骤条、没有跳过按钮（去掉 nav.ob-steps / #skipBtn）；顶部只有一条细进度线，
    宽度 = (快照内当前下标 + 1) / 快照步骤数。
  · 唯一主按钮在页脚（#nextBtn）；各步骤组件不渲染提交按钮。
  · 图标一律用**本页内的本地 symbol**（obi-*）：AppShell 的全局 sprite 不在这个路由里渲染，
    直接 <use href="#i-xxx"> 会渲染成 0 尺寸且控制台不报错。
  · 401 接管：本页挂载期间 http-client 的 401 不跳 /login，而是就地弹阻塞卡 → 登录 → 自动重放。
-->
<template>
  <div class="ob-root">
    <svg width="0" height="0" style="position: absolute" aria-hidden="true" focusable="false">
      <symbol id="obi-chat" viewBox="0 0 24 24"><path d="M21 11.5a8 8 0 0 1-8 8H7l-4 3v-7a8 8 0 0 1 8-8h2a8 8 0 0 1 8 4z" /></symbol>
      <symbol id="obi-agent" viewBox="0 0 24 24"><rect x="4" y="8" width="16" height="12" rx="3" /><path d="M12 8V4M9 14h.01M15 14h.01" /></symbol>
      <symbol id="obi-term" viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M7 9l3 3-3 3M13 15h4" /></symbol>
      <symbol id="obi-plug" viewBox="0 0 24 24"><path d="M9 3v4M15 3v4M7 7h10v4a5 5 0 0 1-10 0V7zM12 16v5" /></symbol>
      <symbol id="obi-brush" viewBox="0 0 24 24"><path d="M4 20l4-1 10-10a2.5 2.5 0 0 0-3.5-3.5L4.5 15.5 4 20z" /></symbol>
      <symbol id="obi-type" viewBox="0 0 24 24"><path d="M4 7V5h16v2M12 5v14M9 19h6" /></symbol>
      <symbol id="obi-clock" viewBox="0 0 24 24"><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></symbol>
      <symbol id="obi-db" viewBox="0 0 24 24"><ellipse cx="12" cy="6" rx="8" ry="3" /><path d="M4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6" /><path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" /></symbol>
      <symbol id="obi-book" viewBox="0 0 24 24"><path d="M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2V5z" /><path d="M6 17h13" /></symbol>
      <symbol id="obi-check" viewBox="0 0 24 24"><path d="M20 6L9 17l-5-5" /></symbol>
      <symbol id="obi-arrow" viewBox="0 0 24 24"><path d="M5 12h14M13 6l6 6-6 6" /></symbol>
      <symbol id="obi-image" viewBox="0 0 24 24"><rect x="3" y="5" width="18" height="14" rx="2" /><path d="M3 16l5-4 4 3 3-2 6 5" /><circle cx="9" cy="10" r="1.4" /></symbol>
      <symbol id="obi-lock" viewBox="0 0 24 24"><rect x="5" y="11" width="14" height="9" rx="2" /><path d="M8 11V8a4 4 0 0 1 8 0v3" /></symbol>
      <symbol id="obi-trash" viewBox="0 0 24 24"><path d="M4 7h16M9 7V5h6v2M6 7l1 13h10l1-13" /></symbol>
      <symbol id="obi-refresh" viewBox="0 0 24 24"><path d="M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5" /></symbol>
      <symbol id="obi-shield" viewBox="0 0 24 24"><path d="M12 3l7 3v6c0 4.5-3 8-7 9-4-1-7-4.5-7-9V6l7-3z" /><path d="M9.5 12.5l1.8 1.8L15 10.5" /></symbol>
    </svg>

    <div id="progress" class="ob-progress" :style="{ width: progressPercent + '%' }" aria-hidden="true"></div>

    <div class="ob-bg" aria-hidden="true">
      <span class="ob-orb ob-orb--a"></span>
      <span class="ob-orb ob-orb--b"></span>
      <span class="ob-orb ob-orb--c"></span>
      <span class="ob-bg__grid"></span>
    </div>

    <div class="ob-page">
      <header class="ob-header">
        <div class="ob-header__in">
          <div class="ob-brand">
            <span class="ob-brand__logo">C</span>
            <span class="ob-brand__name">CodeCraft</span>
            <span class="ob-brand__tag">新手引导</span>
          </div>
        </div>
      </header>

      <main class="ob-main">
        <!-- 启动期连不上后端 / 取不到引导状态 -->
        <section v-if="bootError" class="ob-slide is-active">
          <div class="ob-slide__in">
            <div class="ob-done">
              <div class="ob-done__ring ob-done__ring--warn">
                <svg class="ob-icon"><use href="#obi-refresh" /></svg>
              </div>
              <h2>无法读取引导状态</h2>
              <p class="ob-lead">{{ bootError }}</p>
              <button class="ob-btn ob-btn--primary" type="button" @click="retryBoot">
                <svg class="ob-icon"><use href="#obi-refresh" /></svg>重试
              </button>
            </div>
          </div>
        </section>

        <!-- ST-9：401 就地阻塞卡（不跳 /login）。仅在「确实有东西要重放」时出现（BUG-07） -->
        <section v-else-if="session.blockerVisible.value" class="ob-slide is-active">
          <OnboardingLoginStep ref="blockerRef" variant="blocker" @done="onBlockerDone" />
          <p v-if="session.replaying.value" class="ob-replay">正在重放刚才的操作…</p>
        </section>

        <!-- S1 欢迎 -->
        <section v-else-if="current === 'S1'" class="ob-slide is-active">
          <OnboardingIntroStep />
        </section>

        <!-- S2 功能速览（6 张卡片演示，结构约束见 OnboardingFeatureStep） -->
        <section v-else-if="current === 'S2'" class="ob-slide is-active">
          <OnboardingFeatureStep />
        </section>

        <!-- S3 -->
        <section v-else-if="current === 'S3'" class="ob-slide is-active">
          <OnboardingAccountStep ref="accountRef" @valid="accountValid = $event" />
        </section>

        <!-- S4a -->
        <section v-else-if="current === 'S4a'" class="ob-slide is-active">
          <OnboardingLoginStep ref="loginRef" variant="step" @done="onLoginDone" />
        </section>

        <!-- S4 -->
        <section v-else-if="current === 'S4'" class="ob-slide is-active">
          <OnboardingModelStep ref="modelRef" @state="modelState = $event" />
        </section>

        <!-- S5 个性化（主题 + 皮肤 + 字体 + 背景图） -->
        <section v-else-if="current === 'S5'" class="ob-slide is-active">
          <OnboardingStyleStep />
        </section>

        <!-- S6 完成 -->
        <section v-else-if="current === 'S6'" class="ob-slide is-active">
          <div class="ob-slide__in">
            <div class="ob-done">
              <div class="ob-done__ring"><svg class="ob-icon"><use href="#obi-check" /></svg></div>
              <h2>一切就绪</h2>
              <p class="ob-lead">管理员账号、模型与外观都已配置完成。</p>
              <div class="ob-sum">
                <button v-for="item in summaryItems" :key="item.key" class="ob-sum__item" type="button"
                        :class="{ 'is-static': !item.step || !has(item.step) }"
                        :disabled="!item.step || !has(item.step)"
                        @click="item.step && go(item.step)">
                  <span>{{ item.label }}</span><b>{{ item.value }}</b>
                </button>
              </div>
              <p v-if="completeError" class="ob-alert ob-alert--danger" role="alert">{{ completeError }}</p>
              <p class="ob-done__tip">接下来就可以开始你的第一个对话</p>
            </div>
          </div>
        </section>

        <!-- 未知步骤兜底（理论上不会出现） -->
        <section v-else class="ob-slide is-active">
          <div class="ob-slide__in">
            <div class="ob-done"><h2>正在准备引导…</h2></div>
          </div>
        </section>
      </main>

      <footer v-if="!bootError && !session.blockerVisible.value" class="ob-footer">
        <div class="ob-footer__in">
          <div class="ob-hint"><kbd>←</kbd><kbd>→</kbd> 切换步骤<i class="ob-hint__sep"></i><kbd>Enter</kbd> 下一步</div>
          <div class="ob-footer__btns">
            <button id="prevBtn" class="ob-btn ob-btn--ghost" type="button" :disabled="!canPrev" @click="prev">
              上一步
            </button>
            <button id="nextBtn" class="ob-btn ob-btn--primary" type="button"
                    :disabled="nextDisabled" @click="onNext">
              <span id="nextLabel">{{ nextLabel }}</span>
              <svg class="ob-icon"><use href="#obi-arrow" /></svg>
            </button>
          </div>
        </div>
      </footer>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import '../../assets/onboarding.css'
import '../../assets/onboarding-v2.css'
import OnboardingIntroStep from '../components/onboarding/OnboardingIntroStep.vue'
import OnboardingFeatureStep from '../components/onboarding/OnboardingFeatureStep.vue'
import OnboardingAccountStep from '../components/onboarding/OnboardingAccountStep.vue'
import OnboardingLoginStep from '../components/onboarding/OnboardingLoginStep.vue'
import OnboardingModelStep from '../components/onboarding/OnboardingModelStep.vue'
import OnboardingStyleStep from '../components/onboarding/OnboardingStyleStep.vue'
import {
  adoptSnapshot,
  initFromCache,
  mergeReadiness,
  reloadSnapshot,
  useOnboardingGuide
} from '../composables/useOnboardingGuide'
import { useOnboardingSession } from '../composables/useOnboardingSession'
import { completeOnboarding, getBootError, refreshOnboardingStatus } from '../utils/onboarding'
import { OnboardingBlockedError } from '../utils/http-client'
import { useSettingsStore } from '../store/settings'
import { themeLabel } from '../utils/themes'
import { fontLabel } from '../utils/fonts'
import { toast } from '../utils/toast'

interface StepHandle { submit?: () => Promise<void> }
interface ModelHandle { saveIfNeeded?: () => Promise<'saved' | 'nochange' | 'failed' | 'blocked'> }

const router = useRouter()
const settings = useSettingsStore()
const session = useOnboardingSession()
const { current, status, progressPercent, canPrev, has, go, next, prev } = useOnboardingGuide()

const accountRef = ref<StepHandle | null>(null)
const loginRef = ref<StepHandle | null>(null)
const blockerRef = ref<StepHandle | null>(null)
const modelRef = ref<ModelHandle | null>(null)

const accountValid = ref(false)
const modelState = ref({ saved: false, dirty: false })
const busy = ref(false)
const bootError = ref('')
const completeError = ref('')

const themeText = computed(() => themeLabel(settings.theme))
const fontText = computed(() => fontLabel(settings.fontFamily))

const accountText = computed(() => (status.value?.accountReady ? '管理员已创建' : '未创建'))
const modelText = computed(() => (status.value?.modelReady ? '已配置' : '未配置'))

/** S6 汇总 5 项：可点 ⇔ 目标步骤在当前快照内（UI-AC16）；账号项恒为静态 */
const summaryItems = computed(() => [
  { key: 'theme', label: '主题', value: themeText.value, step: 'S5' },
  { key: 'font', label: '字体', value: fontText.value, step: 'S5' },
  { key: 'bg', label: '背景', value: settings.bgImageUrl ? '已设置' : '未设置', step: 'S5' },
  { key: 'model', label: '模型', value: modelText.value, step: 'S4' },
  { key: 'account', label: '账号', value: accountText.value, step: '' }
])

const nextLabel = computed(() => {
  if (current.value === 'S1') return '开始探索'
  if (current.value === 'S3') return '创建账号'
  if (current.value === 'S4a') return '登录'
  if (current.value === 'S4') return modelState.value.saved && !modelState.value.dirty ? '继续' : '保存并继续'
  if (current.value === 'S6') return '进入 CodeCraft'
  return '下一步'
})

const nextDisabled = computed(() => {
  if (busy.value || session.replaying.value) return true
  if (current.value === 'S3') return !accountValid.value
  return false
})

function onLoginDone(): void {
  next()
}

async function onBlockerDone(): Promise<void> {
  await session.replay()
}

async function retryBoot(): Promise<void> {
  bootError.value = ''
  const vo = await reloadSnapshot()
  if (!vo) bootError.value = getBootError() ?? '无法读取引导状态，请检查后端服务后重试'
}

async function finish(): Promise<void> {
  completeError.value = ''

  // ST-8 时机③：S6 前置校验（真的没配完才整体采用快照）；会话失效不影响这两个 readiness 字段
  const vo = await refreshOnboardingStatus()
  if (vo && (!vo.accountReady || !vo.modelReady)) {
    adoptSnapshot(vo)
    toast.warning('还有未完成的配置，已回到需要补的那一步')
    return
  }

  let ok = false
  try {
    ok = await completeOnboarding()
  } catch (err) {
    if (err instanceof OnboardingBlockedError) {
      /*
       * ST-9 / BUG-03 / BUG-04：会话失效 → **不重算快照、不重置落点（留在 S6）**，
       * 就地阻塞；用户在本页登录成功后自动重放本函数（只重放一次）→ 写 completed → 跳 /chat。
       */
      session.markBlocked(() => finish())
      return
    }
    ok = false
  }

  if (ok) {
    await router.replace('/chat')
    return
  }

  // 落盘失败但请求没被 401 接管：只看会话/权限是不是变了，**只合并 readiness、不动落点**
  const now = await refreshOnboardingStatus()
  mergeReadiness(now)
  if (now && !now.adminSession) {
    session.markBlocked(() => finish())
    return
  }
  completeError.value = '无法保存引导完成状态，请检查后端服务后重试'
}

async function onNext(): Promise<void> {
  if (nextDisabled.value) return
  busy.value = true
  try {
    if (current.value === 'S3') {
      await accountRef.value?.submit?.()
      return
    }
    // BUG-07：S4a 的页脚主按钮必须调登录提交（之前直接 next() → 没登录就放行到 S5）
    if (current.value === 'S4a') {
      await loginRef.value?.submit?.()
      return
    }
    if (current.value === 'S4') {
      const result = (await modelRef.value?.saveIfNeeded?.()) ?? 'nochange'
      if (result === 'failed' || result === 'blocked') return
      if (result === 'saved') return // D6：保存成功后停留本步，按钮变「继续」
      next()
      return
    }
    if (current.value === 'S6') {
      await finish()
      return
    }
    next()
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  // BUG-07：进入引导页先复位上一次会话遗留的阻塞态；
  // 刷新后本地可能还残留已失效的旧 token，而阻塞卡是「内存态」——不能停在无入口的阻塞卡上
  session.clearBlocked()
  initFromCache()
  if (!current.value) {
    const vo = await reloadSnapshot()
    if (!vo) bootError.value = getBootError() ?? '无法连接后端服务，请确认服务已启动（默认 8084 端口）'
  }
})
</script>
