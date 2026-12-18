<!--
  管理员登录表单 —— S4a 步骤 与 ST-9「就地阻塞卡」共用
  ----------------------------------------------------------------------------
  两个变体：
    · variant="step"     → S4a：快照里没有 S4/S3，但当前无管理员会话，需要先登录
    · variant="blocker"  → ST-9：带会话的提交被 401 接管后就地弹出的阻塞卡（不跳 /login）
  登录成功：
    · step   → emit('done')，由页面继续（S4a 是独立步骤，前进到下一步）
    · blocker→ emit('done')，由页面 `session.replay()` **自动重放**被阻塞的那次提交
  非管理员账号 → 就地报错 + 清空密码 + 焦点回到密码框（UI-AC9），**不前进**。

  ⚠️ BUG-07：提交入口必须在**卡内**（阻塞态不渲染页脚主按钮），且要是 `type="submit"` ——
  这样两个输入框按 Enter 也能触发隐式提交（`<form @submit.prevent="submit">`）。
-->
<template>
  <div :class="variant === 'blocker' ? 'ob-blocker' : 'ob-slide__in'">
    <template v-if="variant === 'blocker'">
      <p class="ob-blocker__t">
        <svg class="ob-icon"><use href="#obi-lock" /></svg>
        <span>会话已失效，请重新输入本机管理员账号 —— 登录后会自动继续刚才的操作</span>
      </p>
    </template>
    <header v-else class="ob-sec-head">
      <h2>登录管理员账号</h2>
      <p class="ob-lead">当前没有管理员会话，登录后才能配置模型与完成引导。</p>
    </header>

    <form class="ob-form" novalidate @submit.prevent="submit">
      <label class="cc-field">
        <span class="cc-field__label">管理员用户名<em>*</em></span>
        <input
          v-model="username"
          class="ob-input"
          type="text"
          autocomplete="username"
          placeholder="本机管理员账号"
          :disabled="loading"
        />
      </label>
      <label class="cc-field">
        <span class="cc-field__label">密码<em>*</em></span>
        <input
          ref="pwdRef"
          v-model="password"
          class="ob-input"
          type="password"
          autocomplete="current-password"
          placeholder="管理员密码"
          :disabled="loading"
        />
      </label>

      <p v-if="error" class="ob-alert ob-alert--danger" role="alert">{{ error }}</p>

      <div class="ob-login-actions">
        <button id="loginSubmitBtn" class="ob-btn ob-btn--primary" type="submit" :disabled="loading">
          <svg v-if="loading" class="ob-icon"><use href="#obi-refresh" /></svg>
          <span>{{ loading ? '登录中…' : submitLabel }}</span>
        </button>
      </div>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { useOnboardingSession } from '../../composables/useOnboardingSession'
import { mergeReadiness } from '../../composables/useOnboardingGuide'
import { refreshOnboardingStatus } from '../../utils/onboarding'

const props = defineProps<{ variant?: 'step' | 'blocker' }>()
const emit = defineEmits<{ (e: 'done'): void }>()

const session = useOnboardingSession()

const username = ref('')
const password = ref('')
const error = ref('')
const loading = ref(false)
const pwdRef = ref<HTMLInputElement | null>(null)

/** 阻塞卡是「登录并继续」（登录后自动重放被阻塞的提交）；S4a 步骤就是「登录」 */
const submitLabel = computed(() => (props.variant === 'blocker' ? '登录并继续' : '登录'))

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
    // 只合并 readiness（**不动 steps**，ST-9 不重算快照），据此判断是不是管理员会话
    const vo = await refreshOnboardingStatus()
    mergeReadiness(vo)
    if (vo && !vo.adminSession) {
      error.value = '该账号不是管理员，无法继续引导，请改用本机管理员账号登录'
      password.value = ''
      await nextTick()
      pwdRef.value?.focus()
      return
    }
    if (props.variant === 'blocker') {
      password.value = ''
    }
    emit('done')
  } catch (err) {
    error.value = err instanceof Error ? err.message : '登录失败，请检查账号密码'
  } finally {
    loading.value = false
  }
}

defineExpose({ submit })
</script>
