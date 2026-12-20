<!--
  气泡层（第二版）：4 类气泡 part-line / reply / proactive / watch
  ----------------------------------------------------------------------------
  · 位置：本体上方 8px 居中（rect 由 usePetWindow 的 bubbleRect 传入，不读 innerWidth）
  · 排队：值守卡片在屏时，其它气泡最多排 1 条（3s 内未轮到 → 丢弃；02 §6.5）
  · 汇报（watch 的汇报态）用 white-space: pre-line 渲染 ≤5 行明细
-->
<script setup lang="ts">
import { computed } from 'vue'
import type { PetRect } from '../../utils/pet'

export interface BubbleItem {
  id: number
  kind: 'part-line' | 'reply' | 'proactive' | 'watch'
  lines: string[]
  ttl: number
  at: number
}

const props = defineProps<{ items: BubbleItem[]; rect: PetRect }>()
defineEmits<{ (e: 'dismiss', id: number): void }>()

/** 只显示最新的一条（旧的在渲染进程里被替换；值守卡片在屏时排在后面的最多留 1 条） */
const top = computed<BubbleItem | null>(() => props.items.length ? props.items[props.items.length - 1] : null)
const multi = computed(() => !!top.value && (top.value.lines.length > 1 || top.value.kind !== 'part-line'))
</script>

<template>
  <div v-if="top" class="pw-bubble-layer">
    <div
      class="pw-bubble"
      :class="[`pw-bubble--${top.kind}`, { 'pw-bubble--multi': multi }]"
      :style="{ left: `${rect.x}px`, top: `${rect.y}px`, width: multi ? '220px' : undefined }"
      @mousedown.stop="$emit('dismiss', top.id)"
    >
      <template v-if="top.kind === 'proactive'">
        <span class="pw-bubble__dot" />
      </template>
      <template v-if="multi">
        <div v-for="(line, i) in top.lines" :key="i" :class="i === 0 ? '' : 'pw-bubble__detail'">{{ line }}</div>
      </template>
      <template v-else>{{ top.lines[0] }}</template>
    </div>
  </div>
</template>
