<!--
  A1s · 管理员登录（`data-step="a1s"`）**与 ST-9 阻塞卡**共用
  ----------------------------------------------------------------------------
  · variant="step"    → A1s 步骤内容（`ob-panel` + `ob-panel__head` + `ob-ico-tile`）；
    注册闸门 `isValid / onNext`（BUG-08），登录成功后 `recompute()` 重新落点（→ A2 / O3）
  · variant="blocker" → ST-9 就地阻塞卡：卡内自带 **`<button type="submit">`**（「登录并继续」，
    BUG-07）+ `<form @submit.prevent>` → Enter 可提交；登录成功 → `session.replay()` **只重放一次**
  · 非管理员账号 → 就地报错 + 清空密码 + 焦点回密码框（UI-AC9），不前进
--><template>
  <div :class="variant === 'blocker' ? 'ob-blocker' : 'ob-slide__in'">
    <template v-if="variant === 'blocker'">
      <p class="ob-blocker__t">
        <svg class="ob-icon"><use href="#i-lock" /></svg>
        <span>会话已失效，请重新输入本机管理员账号 —— 登录后会自动继续刚才的操作</span>
      </p>
    </template>
    <template v-else>
      <header class="ob-sec-head">
        <h2>登录管理员账号</h2>
        <p class="ob-lead">本机已有管理员账号，请用管理员账号登录后继续。</p>
      </header>
    </template>

    <form
      :class="variant === 'blocker' ? 'ob-blocker__form' : 'ob-panel ob-anim'"
      :style="variant === 'blocker' ? undefined : '--i: 1'"
      novalidate
      @submit.prevent="submit"
    >
      <div v-if="variant !== 'blocker'" class="ob-panel__head">
        <div class="ob-panel__t">
          <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-shield" /></svg></span>
          <div>
            <h3>管理员身份验证</h3>
            <small>账号已存在 · 只需登录即可继续引导</small>
          </div>
        </div>
      </div>

      <div class="ob-fgrid">
        <div class="ob-field ob-seq" style="--d: 0.15s">
          <span class="ob-field__label">管理员用户名<em>*</em></span>
          <input
            v-model="username"
            class="ob-input"
            type="text"
            autocomplete="username"
            placeholder="本机管理员账号"
            :disabled="loading"
          />
        </div>

        <div class="ob-field ob-seq" style="--d: 0.25s">
          <span class="ob-field__label">密码<em>*</em></span>
          <div class="ob-passwrap">
            <input
              ref="pwdRef"
              v-model="password"
              class="ob-input"
              :type="showPwd ? 'text' : 'password'"
              autocomplete="current-password"
              placeholder="管理员密码"
              :disabled="loading"
            />
            <button
              class="ob-passbtn"
              type="button"
              :title="showPwd ? '隐藏密码' : '显示密码'"
              @click="showPwd = !showPwd"
            >
              <svg class="ob-icon"><use :href="showPwd ? '#i-eye-off' : '#i-eye'" /></svg>
            </button>
          </div>
          <span class="ob-field__hint">忘记密码？用已有的其他管理员账号登录，或先「重置所有数据」</span>
        </div>
      </div>

      <p v-if="error" class="ob-alert ob-alert--danger ob-seq" style="--d: 0.3s" role="alert">{{ error }}</p>
      <p v-if="session.replaying.value" class="ob-field__hint ob-seq" style="--d: 0.35s">正在重放刚才的操作…</p>
      <p v-if="loading" class="ob-field__hint ob-seq" style="--d: 0.35s">正在登录…</p>

      <!-- blocker 变体：**可见的**「登录并继续」提交按钮（BUG-13 ②）；Enter 仍由 form 隐式提交
           step 变体：主按钮在页脚，这里只放一个视觉隐藏的 submit（Enter 隐式提交需要它） -->
      <button
        v-if="variant === 'blocker'"
        class="ob-btn ob-btn--primary"
        type="submit"
        :disabled="loading || !canAdvance"
      >
        <span>{{ loading ? '正在登录…' : session.replaying.value ? '正在继续…' : '登录并继续' }}</span>
        <svg class="ob-icon"><use href="#i-arrow" /></svg>
      </button>
      <button v-else class="ob-visually-hidden" type="submit" tabindex="-1" aria-hidden="true">登录</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useOnboardingSession } from '../../composables/useOnboardingSession'
import { getOnboardingBridge, requireOnboardingBridge } from '../../composables/useOnboardingGuide'
import { refreshOnboardingStatus } from '../../utils/onboarding'

const props = defineProps<{ variant?: 'step' | 'blocker' }>()

const session = useOnboardingSession()

const username = ref('')
const password = ref('')
const error = ref('')
const loading = ref(false)
const showPwd = ref(false)
const pwdRef = ref<HTMLInputElement | null>(null)

/** 闸门：两个字段都有值且没在登录中 */
const canAdvance = computed(() => !!username.value.trim() && !!password.value && !loading.value)

async function submit(): Promise<void> {
  if (loading.value) return
  error.value = ''
  const name = username.value.trim()
  if (!name || !password.value) {
    error.value = '请输入管理员用户名和密码'
    return
  }
  loading.value = true
  try {
    await session.login(name, password.value)
    const vo = await refreshOnboardingStatus()
    if (vo && !vo.adminSession) {
      error.value = '该账号不是管理员，无法继续引导，请改用本机管理员账号登录'
      password.value = ''
      await nextTick()
      pwdRef.value?.focus()
      return
    }
    password.value = ''
    if (props.variant === 'blocker') {
      await session.replay() // 阻塞卡：自动重放被阻塞的那次提交（只重放一次）
    } else {
      getOnboardingBridge()?.recompute() // A1s 步骤：按新三量重新落点（→ A2 / O3）
    }
  } catch (err) {
    error.value = err instanceof Error ? err.message : '登录失败，请检查账号密码'
  } finally {
    loading.value = false
  }
}

watch(canAdvance, () => {
  if (props.variant !== 'blocker') getOnboardingBridge()?.notifyValidity()
})

onMounted(() => {
  if (props.variant === 'blocker') return
  // 桥已 ok（父组件 setup 期就绪）；拿不到会抛错，不静默放行（BUG-08）
  requireOnboardingBridge().registerStep('A1s', {
    isValid: () => canAdvance.value,
    onNext: () => {
      void submit() // 登录成功后由 recompute() 决定落点
      return false
    }
  })
})

onBeforeUnmount(() => {
  if (props.variant !== 'blocker') getOnboardingBridge()?.unregisterStep('A1s')
})
</script>
