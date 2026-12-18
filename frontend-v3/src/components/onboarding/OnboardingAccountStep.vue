<!--
  S3 创建本机管理员账号（引导期建号，匿名接口）
  ----------------------------------------------------------------------------
  对接：POST /api/onboarding/bootstrap-account（multipart：username / password / avatar）
  · 头像只做**本地选择 + 本地预览**（`URL.createObjectURL`），**不产生任何 `/api/avatar` 请求**；
    真正随建号一起提交（字段名 `avatar`）。
  · 主提交按钮在页脚（`#nextBtn`）——本组件不渲染提交按钮，由 OnboardingView 调 `submit()`。
  · 规则与后端同一套（`utils/credentials.ts`）：`valid` 事件让页脚按钮能正确禁用（UI-AC26）。
-->
<template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>创建管理员账号</h2>
    </header>

    <p v-if="reasonText" class="ob-note ob-note--warn">{{ reasonText }}</p>

    <form class="ob-form" novalidate @submit.prevent="submit">
      <div class="ob-avatar-pick" role="button" tabindex="0" title="选择头像（可选）"
           @click="pickFile" @keydown.enter.prevent="pickFile">
        <img v-if="previewUrl" class="ob-avatar-pick__img" :src="previewUrl" alt="头像预览" />
        <span v-else class="ob-avatar-pick__ph">
          <svg class="ob-icon"><use href="#obi-image" /></svg>
        </span>
        <input ref="fileInput" class="ob-hidden" type="file"
               accept="image/png,image/jpeg,image/gif,image/webp,image/bmp" @change="onFileChange" />
      </div>
      <p class="ob-avatar-pick__hint">可选 · 支持 png / jpg / gif / webp / bmp，≤5MB</p>

      <label class="cc-field">
        <span class="cc-field__label">用户名<em>*</em></span>
        <input v-model="username" class="ob-input" type="text" autocomplete="username"
               placeholder="3~32 位字母/数字/下划线/连字符" />
        <span v-if="usernameError" class="cc-field__error" role="alert">{{ usernameError }}</span>
        <span v-if="fieldError" class="cc-field__error" role="alert">{{ fieldError }}</span>
      </label>

      <label class="cc-field">
        <span class="cc-field__label">密码<em>*</em></span>
        <input v-model="password" class="ob-input" type="password" autocomplete="new-password"
               placeholder="8~64 位，需同时含字母与数字" />
        <span v-if="passwordError" class="cc-field__error" role="alert">{{ passwordError }}</span>
      </label>

      <label class="cc-field">
        <span class="cc-field__label">确认密码<em>*</em></span>
        <input v-model="confirm" class="ob-input" type="password" autocomplete="new-password"
               placeholder="再输入一次密码" />
        <span v-if="confirmError" class="cc-field__error" role="alert">{{ confirmError }}</span>
      </label>

      <p v-if="formError" class="ob-alert ob-alert--danger" role="alert">{{ formError }}</p>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watchEffect } from 'vue'
import { useOnboardingBootstrap } from '../../composables/useOnboardingBootstrap'
import { getOnboardingStatus } from '../../utils/onboarding'
import { validatePassword, validateUsername } from '../../utils/credentials'

const emit = defineEmits<{ (e: 'valid', value: boolean): void }>()

const { submitting, fieldError, formError, submitAccount } = useOnboardingBootstrap()

const username = ref('')
const password = ref('')
const confirm = ref('')
const avatarFile = ref<File | null>(null)
const previewUrl = ref('')
const fileInput = ref<HTMLInputElement | null>(null)

/** 点过主按钮后空值也报「必填」（非空字段不等 touched，有内容且不合规则就立即报） */
const touched = ref(false)

/**
 * 首次提交（`touched`）之前**也要报错**：主按钮在非法状态下是 disabled，
 * 用户根本点不到「提交」，若等 `touched` 就永远不会出现行内文案（BUG-06）。
 * 口径：字段**有内容且不合规则**就立即报（与 /profile 一致）；空值只在 touched 后才提示「必填」。
 */
const usernameError = computed(() => {
  if (!touched.value && !username.value) return ''
  return validateUsername(username.value)
})
const passwordError = computed(() => {
  if (!touched.value && !password.value) return ''
  return validatePassword(password.value, username.value)
})
const confirmError = computed(() => {
  if (!touched.value && !confirm.value) return ''
  if (!confirm.value) return '请再输入一次密码'
  return confirm.value === password.value ? '' : '两次输入的密码不一致'
})

/** 本机已有账号但不可用时的原因说明（`accountUnavailableReason`，01 §3.4 S3 行） */
const reasonText = computed(() => {
  const reason = getOnboardingStatus()?.accountUnavailableReason
  if (reason === 'ADMIN_DISABLED') return '本机已有的管理员账号已被禁用，请新建一个管理员账号继续'
  if (reason === 'ADMIN_PASSWORD_EMPTY') return '本机已有的管理员账号未设置密码，请新建一个管理员账号继续'
  if (reason === 'NO_ADMIN_ROLE') return '本机只有普通账号，请新建一个管理员账号继续'
  return ''
})

const valid = computed(
  () =>
    !validateUsername(username.value) &&
    !validatePassword(password.value, username.value) &&
    !!confirm.value &&
    confirm.value === password.value
)

watchEffect(() => emit('valid', valid.value))

function pickFile(): void {
  fileInput.value?.click()
}

function onFileChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] ?? null
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
  previewUrl.value = ''
  avatarFile.value = null
  if (!file) return
  if (file.size > 5 * 1024 * 1024) {
    formError.value = '头像文件不能超过 5MB'
    return
  }
  avatarFile.value = file
  previewUrl.value = URL.createObjectURL(file)
}

/** 页脚主按钮触发：校验 → 建号 → 自动登录 → 同一次重算（落点由快照决定） */
async function submit(): Promise<void> {
  touched.value = true
  fieldError.value = ''
  if (!valid.value || submitting.value) return
  await submitAccount(username.value.trim(), password.value, avatarFile.value)
}

onBeforeUnmount(() => {
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
})

defineExpose({ submit })
</script>
