<!--
  气泡层（第二版）：4 类气泡 part-line / reply / proactive / watch
  ----------------------------------------------------------------------------
  · 位置：本体上方 8px 居中（rect 由 usePetWindow 的 bubbleRect 传入，不读 innerWidth）
  · 排队：值守卡片在屏时，其它气泡最多排 1 条（3s 内未轮到 → 丢弃；02 §6.5）
  · 汇报（watch 的汇报态）用 white-space: pre-line 渲染 ≤5 行明细
  · ★ REQ-20261220-001：
      - part-line 单行放不下 → 走折行分支 `.pw-bubble--wrap`（高度不再锁 32px，PB-1/2/4）
      - 实测外框（offsetWidth/offsetHeight）回传父层 → bubbleRect 的命中/定位都按实测（PB-13）
      - 折行分支**只给 top**（水平居中交 CSS），避免 width:auto 与 left 互相循环
-->
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import type { PetRect } from '../../utils/pet'

export type BubbleKind = 'part-line' | 'reply' | 'proactive' | 'watch'

export interface BubbleItem {
  id: number
  kind: BubbleKind
  lines: string[]
  ttl: number
  at: number
  /** 单行 part-line 放不下（bubbleNeedsWrap 判定）→ 走折行分支（`.pw-bubble--wrap`） */
  wrap?: boolean
  /** 2026-12-21：到点后先标 leaving（滄出 140ms）再移除 —— 以前是瞬间消失，过渡生硬 */
  leaving?: boolean
}

const props = defineProps<{ items: BubbleItem[]; rect: PetRect }>()
const emit = defineEmits<{
  (e: 'dismiss', id: number): void
  (e: 'resize', box: { w: number; h: number; kind: BubbleKind }): void
}>()

/** 只显示最新的一条（旧的在渲染进程里被替换；值守卡片在屏时排在后面的最多留 1 条） */
const top = computed<BubbleItem | null>(() => props.items.length ? props.items[props.items.length - 1] : null)
const multi = computed(() => !!top.value && (top.value.lines.length > 1 || top.value.kind !== 'part-line'))
/** 折行分支：只对「单行 part-line 且放不下」成立（multi 恒走既有 --multi 口径） */
const wrap = computed(() => !!top.value && top.value.wrap === true && !multi.value)

const bubbleEl = ref<HTMLElement | null>(null)

/** 实测外框（布局盒：offsetWidth/offsetHeight 不受 pw-bubble-in 的 scale(.96) 动画影响） */
function emitSize () {
  const el = bubbleEl.value
  const cur = top.value
  if (!el || !cur) return
  emit('resize', { w: el.offsetWidth, h: el.offsetHeight, kind: cur.kind })
}

/** 内联定位三档（05 §2.4）：multi → 固定 220 宽；单行 → 148（CSS --pw-bubble-w）；折行 → 只给 top */
const bubbleStyle = computed(() => {
  const r = props.rect
  const st: Record<string, string> = { top: `${r.y}px` }
  if (wrap.value) return st                          // 折行：只给 top（水平居中交 CSS）
  st.left = `${r.x}px`
  if (multi.value) st.width = '220px'
  return st
})

let ro: ResizeObserver | null = null
function bindRO () {
  if (ro) { ro.disconnect(); ro = null }
  if (typeof ResizeObserver === 'undefined') return
  const el = bubbleEl.value
  if (!el) return
  ro = new ResizeObserver(() => { emitSize() })
  ro.observe(el)
}

watch(bubbleEl, () => { bindRO(); void nextTick(emitSize) })
/** 同尺寸替换（1→1 且 w/h 恰好相同）时 RO 不触发 → 用 id/kind 变化兜一次，保证 kind 不陈旧 */
watch(() => [top.value?.id, top.value?.kind], () => { void nextTick(emitSize) }, { flush: 'post' })
onMounted(() => { bindRO(); void nextTick(emitSize) })
onBeforeUnmount(() => { if (ro) { ro.disconnect(); ro = null } })
</script>

<template>
  <div v-if="top" class="pw-bubble-layer">
    <div
      ref="bubbleEl"
      :key="top.id"
      class="pw-bubble"
      :class="[`pw-bubble--${top.kind}`, { 'pw-bubble--multi': multi, 'pw-bubble--wrap': wrap, 'is-leaving': top.leaving === true }]"
      :style="bubbleStyle"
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
