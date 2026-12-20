<!--
  入口 A 输入框（第二版）：280×36，挂在顶部 bubbleReserve 带（窗口高度不变）
  · petLlmEnabled=false → 不渲染本组件（由上层判，输入框根本不打开、只冒泡说明）
  · 失焦 ≥300ms 关闭；发送即收起（01 §4.3 步 5）；思考中「说」禁用
-->
<script setup lang="ts">
import { ref, computed, watch, nextTick } from 'vue'
import { PET_INPUT_W, PET_INPUT_H, PET_TEXT_MAX } from '../../utils/pet'
import type { PetRect } from '../../utils/pet'

const props = defineProps<{ rect: PetRect; thinking: boolean; cooldownMs: number }>()
const emit = defineEmits<{ (e: 'send', text: string): void; (e: 'close'): void }>()

const text = ref('')
const field = ref<HTMLInputElement | null>(null)
let blurTimer: number | null = null

const count = computed(() => text.value.length)
const full = computed(() => count.value >= PET_TEXT_MAX)
const cooling = computed(() => props.cooldownMs > 0)
const canSend = computed(() => !props.thinking && !cooling.value && text.value.trim().length > 0)

watch(() => props.rect, () => {
  void nextTick(() => field.value?.focus())
}, { immediate: true })

function onFocus () {
  if (blurTimer !== null) {
    window.clearTimeout(blurTimer)
    blurTimer = null
  }
}

function onBlur () {
  // 失焦是主要关闭路径（300ms 宽限，避免点「说」按钮时先失焦把自己关了）
  if (blurTimer !== null) window.clearTimeout(blurTimer)
  blurTimer = window.setTimeout(() => {
    blurTimer = null
    emit('close')
  }, 300)
}

function send () {
  if (!canSend.value) return
  const t = text.value.trim()
  emit('send', t)
  text.value = ''
}

function onKeydown (e: KeyboardEvent) {
  if (e.key === 'Enter') {
    e.preventDefault()
    send()
  } else if (e.key === 'Escape') {
    e.preventDefault()
    emit('close')
  }
}
</script>

<template>
  <div class="pw-input-wrap" :style="{ left: `${rect.x}px`, top: `${rect.y}px` }">
    <div class="pw-input" :style="{ width: `${PET_INPUT_W}px`, height: `${PET_INPUT_H}px` }">
      <input
        ref="field"
        v-model="text"
        class="pw-input__field"
        type="text"
        placeholder="说点什么…"
        :maxlength="PET_TEXT_MAX"
        :disabled="thinking"
        @focus="onFocus"
        @blur="onBlur"
        @keydown="onKeydown"
      >
      <button class="pw-input__btn" :disabled="!canSend" @mousedown.prevent @click="send">
        {{ thinking ? '…' : '说' }}
      </button>
    </div>
    <button class="pw-input__close" title="收起" @mousedown.prevent @click="$emit('close')">×</button>
    <span class="pw-input__count" :class="{ 'is-full': full }">{{ count }} / {{ PET_TEXT_MAX }}</span>
    <span v-if="cooling" class="pw-input__cool">{{ Math.ceil(cooldownMs / 1000) }}s 后能再说</span>
  </div>
</template>
