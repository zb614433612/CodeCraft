<!--
  桌宠形象渲染（单套 · 当前段）—— `/pet` 卡片与桌宠悬浮窗**共用同一实现**
  ----------------------------------------------------------------------------
  · 形态分派只在这里（红线 18：`form` 只允许出现在 sources/*.ts、PetAvatar*.vue、resolveState()）
  · **S-9（真动画）**：5 套全走 `video`（VP9-alpha webm）—— 画面变化由**帧动画**承担，
    **不再挂任何 CSS 动效类**（`animClass` 已删：E-01′/E-20~23 在 S-9 作废、⑬ 会卡“旧关键帧还在”）
  · 切段 / 切形象 **不重建 `<video>`**（双缓冲在 PetAvatarMedia 里做）→ 不闪白
  · 隐藏 / 离页 → `paused=true`（PetAvatarMedia 里 `pause()` + `currentTime=0` → `videos:0`）
  · 不 import 任何 CSS（红线 10）
-->
<script setup lang="ts">
import { computed } from 'vue'
import { getAvatar, resolveState, resolveTap } from '../../utils/pet-avatars'
import type { PetAnimState, PetSegName, PetTapAsset } from '../../utils/pet-avatars/types'
import PetAvatarMedia from './PetAvatarMedia.vue'

const props = defineProps<{
  avatarId: string
  /** 段名：'idle' | 'walk' | 'drag' | 'st1' | 'st3'（st1/st3 为视图态兼容名，resolveState 做映射） */
  state?: PetAnimState | PetSegName
  /** 点击动作池当前项（tap01..tap10）；null/未传 = 播 `state` 段 */
  tap?: PetTapAsset | null
  /** 播放序号：变化时重新从头播（同段连点也能重播，且不重建元素） */
  seq?: number
  /** 方框边长（CSS px）：卡片 132 / 宠物窗 renderSize × fitScale */
  size: number
  /** true = 不播（隐藏 / 离页 → videos:0 的硬保证） */
  paused?: boolean
  /** 渲染上下文：'card' 走卡片口径（本期与 window 同源） */
  ctx?: 'window' | 'card'
}>()

const avatar = computed(() => getAvatar(props.avatarId))
const seg = computed<PetAnimState | PetSegName>(() => props.state ?? 'idle')
const asset = computed(() =>
  props.tap ? resolveTap(props.tap) : resolveState(avatar.value, seg.value, props.ctx ?? 'window')
)
/** 段名（日志/调试用） */
const segName = computed(() => props.tap ? props.tap.key : String(seg.value))
const alt = computed(() => `${avatar.value.name}（非官方 Q 版 AI 娘）`)
</script>

<template>
  <div class="av-slot" :style="{ width: size + 'px', height: size + 'px' }">
    <PetAvatarMedia
      :form="asset.form"
      :src="asset.src"
      :seg="segName"
      :loop="asset.loop"
      :once="asset.once"
      :seq="seq"
      :paused="!!paused || !!asset.still"
      :flip="!!asset.flip"
      :alt="alt"
    />
  </div>
</template>
