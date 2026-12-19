<!--
  `/pet` 形象卡（预览 + 名称 + 定位文案 + 角标）—— 480 档 + 点击动作池版
  ----------------------------------------------------------------------------
  · 常态：预览区循环播 **ST1**（每张卡都在动 —— PA7 / UX-AC15）
  · 悬停：**固定播 `tap[0]`**（E-16：`jump` / `happy`，**不抽池**）→ 播完回 ST1，不改选中态
  · 选中：1.5px accent 边 + 外圈 + 右上「使用中」；同一时刻最多 1 张（UI-AC5）
  · 浏览器端：opacity .62 + 右上「仅桌面端」+ 不可点（UI-AC6）
  · 键盘等价：tabindex=0，回车 = 选中（02 §10.3）
-->
<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import PetAvatar from './PetAvatar.vue'
import { getTapPool } from '../../utils/pet-avatars'
import type { PetAnimState, PetAvatarMeta, PetTapAsset } from '../../utils/pet-avatars/types'

const props = defineProps<{
  avatar: PetAvatarMeta
  selected: boolean
  disabled?: boolean
  /** 路由离页 / 窗口隐藏时暂停（5 张卡动画全停 → 0 通道） */
  paused?: boolean
}>()
const emit = defineEmits<{ (e: 'select', id: string): void }>()

const state = ref<PetAnimState>('st1')
/** 悬停预览的 tap（E-16 固定 tap[0]；不抽池） */
const tap = ref<PetTapAsset | null>(null)
const seq = ref(0)
let hoverTimer: number | null = null

/** tap[0]（E-16）：没有池时退回 st1（不该发生，check:pet ⑨ 卡） */
const firstTap = computed(() => getTapPool(props.avatar)[0] ?? null)

function clearHover () {
  if (hoverTimer) { clearTimeout(hoverTimer); hoverTimer = null }
}

function onEnter () {
  if (props.disabled) return
  clearHover()
  const t = firstTap.value
  if (!t) return
  tap.value = t
  seq.value += 1                                       // 同一动效再次 hover 也能从头播
  hoverTimer = window.setTimeout(() => { tap.value = null; hoverTimer = null }, t.durationMs)
}

function onLeave () {
  clearHover()
  tap.value = null
}

function onSelect () {
  if (props.disabled) return
  emit('select', props.avatar.id)
}

function onKey (e: KeyboardEvent) {
  if (e.key === 'Enter' || e.key === ' ') {
    e.preventDefault()
    onSelect()
  }
}

watch(() => props.disabled, (d) => { if (d) onLeave() })
/* 换了一套（比如父层切换形象）→ 池子也换了，掉悬停状态 */
watch(() => props.avatar.id, () => onLeave())
onUnmounted(clearHover)

const tint = computed(() => props.avatar.primaryColor)
</script>

<template>
  <div
    class="cc-pet-card"
    :class="{ 'is-selected': selected && !disabled, 'is-disabled': !!disabled }"
    role="button"
    :tabindex="disabled ? -1 : 0"
    :aria-pressed="selected && !disabled"
    :aria-label="`使用 ${avatar.name}`"
    @mouseenter="onEnter"
    @mouseleave="onLeave"
    @click="onSelect"
    @keydown="onKey"
  >
    <span v-if="selected && !disabled" class="cc-pet-card__badge">使用中</span>
    <span v-else-if="disabled" class="cc-pet-card__badge cc-pet-card__badge--off">仅桌面端</span>

    <div class="cc-pet-card__body" :style="{ '--cc-pet-tint': tint }">
      <PetAvatar
        :avatar-id="avatar.id"
        :state="state"
        :tap="tap"
        :seq="seq"
        :size="132"
        :paused="paused"
        ctx="card"
      />
    </div>

    <div class="cc-pet-card__name">{{ avatar.name }}</div>
    <div class="cc-pet-card__tagline">{{ avatar.tagline }}</div>
  </div>
</template>
