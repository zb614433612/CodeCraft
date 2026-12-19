<!--
  桌宠形象渲染（单套 · 当前状态）—— /pet 卡片与桌宠悬浮窗**共用同一实现**
  ----------------------------------------------------------------------------
  为什么不各写一份：形态分派 + 双缓冲切帧只该有一处实现（AGENTS §0 铁律 3）。
  · 形态分派只在这里（红线 18：`form` 只允许出现在 sources/*.ts、PetAvatar*.vue、resolveState()）
  · 切图不闪白（E-13）：新图 decode 完成后才换显示层；`token` 保证「以最后一次为准」（EX-33）
  · 隐藏 / 离页时 **不挂动效类** → getAnimations() running = 0（硬保证）
  · 点击动作池（E-04a~g）：`tap` 有值时用它自己的图 + 它的 CSS 动效类（`tap.anim`）；
    `seq`（序号）变化时用 `:key` 重建节点 → 同一动效连点也能从头重播（E-04y / EX-10）
  · 不 import 任何 CSS（红线 10）
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { getAvatar, resolveState, resolveTap } from '../../utils/pet-avatars'
import type { PetAnimState, PetTapAsset } from '../../utils/pet-avatars/types'
import PetAvatarMedia from './PetAvatarMedia.vue'

const props = defineProps<{
  avatarId: string
  /** 待机 / 拖动：'st1' | 'st3'（`tap` 有值时以 tap 为准） */
  state?: PetAnimState
  /** 点击动作池当前项（E-04a~g）；null/未传 = 播 `state` */
  tap?: PetTapAsset | null
  /** 播放序号：变化时强制重建节点 → 同一种动效连点也能从头重播 */
  seq?: number
  /** 方框边长（CSS px）：卡片 132 / 宠物窗 renderSize × fitScale */
  size: number
  /** true = 不挂动效类（隐藏 / 离页 → running = 0 的硬保证） */
  paused?: boolean
  /** 渲染上下文：'card' 才走 card 低载素材（本期无 card 素材，两者同源） */
  ctx?: 'window' | 'card'
}>()

const avatar = computed(() => getAvatar(props.avatarId))
const stateKey = computed<PetAnimState>(() => props.state ?? 'st1')
const asset = computed(() =>
  props.tap ? resolveTap(props.tap) : resolveState(avatar.value, stateKey.value, props.ctx ?? 'window')
)
/** 隐藏 / 离页时不挂动效类 —— 这是「0 通道」的硬保证，不是靠 animation-play-state */
const animClass = computed(() => {
  if (props.paused) return ''
  return props.tap ? props.tap.anim : `is-${stateKey.value}`
})
const alt = computed(() => `${avatar.value.name}（非官方 Q 版 AI 娘）`)

/** 双缓冲切帧：新图先 decode，成功后才换显示层（避免闪白） */
const shownSrc = ref('')
let token = 0

function preload (src: string): Promise<void> {
  return new Promise((resolve) => {
    const img = new Image()
    img.onload = () => resolve()
    img.onerror = () => resolve() // 解码失败也继续（降级为直切，不卡住）
    img.src = src
    if (typeof img.decode === 'function') img.decode().then(() => resolve()).catch(() => resolve())
  })
}

watch(() => asset.value.src, async (src) => {
  if (!src) return
  if (!shownSrc.value) { shownSrc.value = src; return }   // 首帧：直接给（不留白）
  const mine = ++token
  await preload(src)
  if (mine === token) shownSrc.value = src                // 只有最新一次才切（EX-33）
}, { immediate: true })
</script>

<template>
  <div class="av-slot" :style="{ width: size + 'px', height: size + 'px' }">
    <div v-if="asset.form === 'svg'" class="av-anim" :class="animClass" v-html="asset.src" />
    <PetAvatarMedia
      v-else
      :key="seq ?? 0"
      :form="asset.form"
      :src="shownSrc"
      :state="stateKey"
      :paused="!!paused"
      :anim-class="animClass"
      :alt="alt"
    />
  </div>
</template>
