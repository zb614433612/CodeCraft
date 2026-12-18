<!--
  A1 · 账号设置（`data-step="a1"` 的 slide 壳在 OnboardingView，本组件只放内容）
  ----------------------------------------------------------------------------
  · 用户名 / 密码 / 确认密码 + 头像**本地选择**（blob: 预览，**不发 `/api/avatar`**）+ 随建号提交（D4）
  · 校验反馈**不依赖 touched 才显示**（BUG-06）：字段有内容且不合规 → 立即报；空值 → 失焦/提交后报
  · **校验闸门（BUG-08）**：`setup` 期就能拿到桥（父组件在 setup 里就绪）→ 注册 `isValid / onNext`；
    主按钮 disabled 由引导页按 `isValid()` 刷（BUG-10 → `.ob-btn:disabled`）
  · **Enter 提交**：表单内放一个视觉隐藏的 `type="submit"` 按钮（多输入框表单必须有 submit 按钮才会隐式提交）
  · 面板结构按 02 v4 §4 / §4.8 SY 表：`ob-panel` + `ob-panel__head` + `ob-ico-tile` + `ob-anim --i` + `ob-seq` + `ob-field__hint`
--><template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>账号设置</h2>
      <p class="ob-lead">这个账号是本机的管理员账号，请记住用户名和密码（不做密码找回）。</p>
      <p v-if="reasonText" class="ob-lead ob-lead--warn">{{ reasonText }}</p>
    </header>

    <form class="ob-panel ob-anim" style="--i: 1" novalidate @submit.prevent="onSubmit">
      <div class="ob-panel__head">
        <div class="ob-panel__t">
          <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-lock" /></svg></span>
          <div>
            <h3>本机管理员账号</h3>
            <small>仅存本机数据库 · 密码以 MD5 存储</small>
          </div>
        </div>
      </div>

      <div class="ob-fgrid">
        <div class="ob-field ob-seq" style="--d: 0.15s">
          <span class="ob-field__label">用户名<em>*</em></span>
          <input
            v-model="username"
            class="ob-input"
            :class="{ 'is-err': !!usernameError }"
            type="text"
            autocomplete="username"
            placeholder="3~32 位字母/数字/下划线/连字符"
            :disabled="submitting"
            @blur="touchedUsername = true"
          />
          <span class="ob-field__hint">登录时用；创建后可在「个人资料」里再改一次</span>
          <span v-if="usernameError" class="ob-field__err" role="alert">{{ usernameError }}</span>
        </div>

        <div class="ob-field ob-seq" style="--d: 0.25s">
          <span class="ob-field__label">密码<em>*</em></span>
          <input
            v-model="password"
            class="ob-input"
            :class="{ 'is-err': !!passwordError }"
            type="password"
            autocomplete="new-password"
            placeholder="8~64 位，需同时含字母与数字"
            :disabled="submitting"
          />
          <span class="ob-field__hint">没有找回入口，请自行记住</span>
          <span v-if="passwordError" class="ob-field__err" role="alert">{{ passwordError }}</span>
        </div>

        <div class="ob-field ob-seq" style="--d: 0.35s">
          <span class="ob-field__label">确认密码<em>*</em></span>
          <input
            v-model="confirm"
            class="ob-input"
            :class="{ 'is-err': !!confirmError }"
            type="password"
            autocomplete="new-password"
            placeholder="再输入一次密码"
            :disabled="submitting"
          />
          <span v-if="confirmError" class="ob-field__err" role="alert">{{ confirmError }}</span>
        </div>

        <div class="ob-field ob-seq" style="--d: 0.45s">
          <span class="ob-field__label">头像（可选）</span>
          <div
            class="ob-avatar-pick"
            role="button"
            tabindex="0"
            title="选择头像（可选）"
            @click="pickFile"
            @keydown.enter.prevent="pickFile"
          >
            <img v-if="previewUrl" :src="previewUrl" alt="头像预览" />
            <span v-else class="ob-avatar-pick__ph">+</span>
          </div>
          <span class="ob-field__hint">png / jpg / gif / webp / bmp，≤ 5MB；不选则用默认头像</span>
          <input
            ref="fileInput"
            type="file"
            accept="image/png,image/jpeg,image/gif,image/webp,image/bmp"
            style="display: none"
            @change="onFileChange"
          />
        </div>
      </div>

      <p v-if="fieldError || formError" class="ob-alert ob-alert--danger ob-seq" style="--d: 0.5s" role="alert">{{ fieldError || formError }}</p>
      <p v-if="submitting" class="ob-field__hint ob-seq" style="--d: 0.55s">正在创建账号…</p>

      <!-- 隐式提交按钮：没有它，多输入框表单里按 Enter 不会提交 -->
      <button class="ob-visually-hidden" type="submit" tabindex="-1" aria-hidden="true">创建账号</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useOnboardingBootstrap } from '../../composables/useOnboardingBootstrap'
import { getOnboardingBridge, requireOnboardingBridge } from '../../composables/useOnboardingGuide'
import { getOnboardingStatus } from '../../utils/onboarding'
import { validatePassword, validateUsername } from '../../utils/credentials'

const { submitting, fieldError, formError, submitAccount } = useOnboardingBootstrap()

const username = ref('')
const password = ref('')
const confirm = ref('')
const avatarFile = ref<File | null>(null)
const previewUrl = ref('')
const fileInput = ref<HTMLInputElement | null>(null)
const touchedUsername = ref(false)
const attempted = ref(false)

/** 行内错误：有内容即校验（BUG-06）；空值只在失焦/提交后提示 */
const usernameError = computed(() => {
  if (!username.value && !touchedUsername.value && !attempted.value) return ''
  return validateUsername(username.value)
})
const passwordError = computed(() => {
  if (!password.value && !attempted.value) return ''
  return validatePassword(password.value, username.value)
})
const confirmError = computed(() => {
  if (!confirm.value && !attempted.value) return ''
  if (!confirm.value) return '请再输入一次密码'
  return confirm.value === password.value ? '' : '两次输入的密码不一致'
})

const valid = computed(
  () =>
    !validateUsername(username.value) &&
    !validatePassword(password.value, username.value) &&
    !!confirm.value &&
    confirm.value === password.value
)
/** 闸门：能不能前进（同时驱动主按钮 disabled 视觉） */
const canAdvance = computed(() => valid.value && !submitting.value)

const reasonText = computed(() => {
  const reason = getOnboardingStatus()?.accountUnavailableReason
  if (reason === 'ADMIN_DISABLED') return '本机已有的管理员账号已被禁用，请新建一个管理员账号继续'
  if (reason === 'ADMIN_PASSWORD_EMPTY') return '本机已有的管理员账号未设置密码，请新建一个管理员账号继续'
  if (reason === 'NO_ADMIN_ROLE') return '本机只有普通账号，请新建一个管理员账号继续'
  return ''
})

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

function doSubmit(): void {
  if (!canAdvance.value) return
  void submitAccount(username.value.trim(), password.value, avatarFile.value)
}

/** 表单提交（Enter / 隐藏 submit 按钮） */
function onSubmit(): void {
  attempted.value = true
  doSubmit()
}

/** 校验状态变化 → 让引导页刷新主按钮的 disabled 视觉 */
watch(canAdvance, () => getOnboardingBridge()?.notifyValidity())

onMounted(() => {
  // 桥已 ok（父组件在 setup 期就绪）；拿不到会抛错，绝不静默放行（BUG-08）
  requireOnboardingBridge().registerStep('A1', {
    isValid: () => canAdvance.value,
    onNext: () => {
      attempted.value = true
      doSubmit() // 建号成功 → 桥的 recompute() 重新落点（→ A2 / A1s）
      return false // 永不在这里直接前进
    }
  })
})

onBeforeUnmount(() => {
  getOnboardingBridge()?.unregisterStep('A1')
  if (previewUrl.value) URL.revokeObjectURL(previewUrl.value)
})
</script>
