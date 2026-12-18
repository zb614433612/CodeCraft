<!--
  S5 · 背景图面板（唯一「需要会话」的 S5 区块）—— 02 §5.5
  ----------------------------------------------------------------------------
  上传走**现有**接口 `POST /api/appearance/background`（需 token），
  成功后写 `settingsStore.bgImageUrl`；移除走 `DELETE /api/appearance/background?url=…`（best-effort）。
  · 只影响**预览框**与设置，不改引导页整页背景（UI-AC14）。
  · 上传被 401 接管时就地阻塞 → 登录后自动重放这一次上传。
-->
<template>
  <section class="ob-panel ob-bgpanel" :class="{ 'is-blocked': uploading }">
    <div class="ob-panel__head">
      <div class="ob-panel__t">
        <span class="ob-ico-tile"><svg class="ob-icon"><use href="#obi-image" /></svg></span>
        <div>
          <h3>背景图</h3>
          <small>可选 · 进入主界面后生效</small>
        </div>
      </div>
    </div>

    <div class="ob-bgpanel__row">
      <div class="ob-bgpanel__preview" :class="{ 'is-empty': !bgImageUrl }">
        <img v-if="bgImageUrl" :src="bgImageUrl" alt="背景图预览"
             :style="{ opacity: settings.bgOpacity, filter: `blur(${settings.bgBlur}px)` }" />
        <span v-else>尚未设置背景图</span>
      </div>

      <div class="ob-bgpanel__side">
        <div class="ob-bgpanel__btns">
          <button class="ob-btn ob-btn--ghost" type="button" :disabled="uploading" @click="pickFile">
            {{ bgImageUrl ? '更换背景图' : '上传背景图' }}
          </button>
          <button class="ob-btn ob-btn--ghost" type="button" :disabled="uploading || !bgImageUrl" @click="remove">
            <svg class="ob-icon"><use href="#obi-trash" /></svg>
            移除
          </button>
        </div>

        <label class="ob-slider">
          <span>不透明度 <b>{{ Math.round(settings.bgOpacity * 100) }}%</b></span>
          <input v-model.number="settings.bgOpacity" type="range" min="0.1" max="1" step="0.05" />
        </label>
        <label class="ob-slider">
          <span>模糊 <b>{{ settings.bgBlur }}px</b></span>
          <input v-model.number="settings.bgBlur" type="range" min="0" max="20" step="1" />
        </label>
      </div>
    </div>

    <input ref="fileInput" class="ob-hidden" type="file" accept="image/*" @change="onFileChange" />
    <p v-if="error" class="ob-alert ob-alert--danger" role="alert">{{ error }}</p>
    <p class="ob-bgpanel__hint">背景图进入主界面后生效；引导页始终保持清爽的纯色底。</p>
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { deleteBackground, uploadBackground } from '@/api/appearance'
import { OnboardingBlockedError } from '@/utils/http-client'
import { useSettingsStore } from '@/store/settings'
import { useOnboardingSession } from '../../composables/useOnboardingSession'

const settings = useSettingsStore()
const session = useOnboardingSession()

const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const error = ref('')

const bgImageUrl = computed(() => settings.bgImageUrl)

function pickFile(): void {
  fileInput.value?.click()
}

async function upload(file: File): Promise<void> {
  if (uploading.value) return
  if (file.size > 10 * 1024 * 1024) {
    error.value = '背景图不能超过 10MB'
    return
  }
  uploading.value = true
  error.value = ''
  try {
    const res = await uploadBackground(file, settings.bgImageUrl || undefined)
    if (res.data?.url) {
      settings.bgImageUrl = res.data.url
    }
  } catch (err) {
    if (err instanceof OnboardingBlockedError) {
      // 被 401 接管：登录成功后自动重放这次上传
      session.markBlocked(() => upload(file))
      return
    }
    error.value = err instanceof Error ? err.message : '背景图上传失败，请重试'
  } finally {
    uploading.value = false
  }
}

function onFileChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) void upload(file)
}

async function remove(): Promise<void> {
  const url = settings.bgImageUrl
  if (!url) return
  settings.bgImageUrl = ''
  try {
    await deleteBackground(url)
  } catch {
    // best-effort：删文件失败不影响「已移除」的界面结果
  }
}
</script>
