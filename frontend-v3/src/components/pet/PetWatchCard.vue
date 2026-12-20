<!--
  值守卡片（第二版，宽 240）—— 8 态文案逐字取 02-UI §6.8
  ----------------------------------------------------------------------------
  状态由主进程给（watch.uiState），本组件只渲染，不推导（05 D5-12）。
  「拒绝这条」只在 grace 态出现（H5 的落地机制）；倒计时条宽度来自 until/graceMs。
-->
<script setup lang="ts">
import { computed, ref, watch as watchFn, onUnmounted } from 'vue'
import type { PetRect, PetWatchSnapshot } from '../../utils/pet'

const props = defineProps<{ watch: PetWatchSnapshot; rect: PetRect; confirmDurationMin?: number }>()
/** 模板里的 `watch.xxx` 指这里（避开 vue 的 watch 函数同名遮蔽） */
const watch = computed(() => props.watch)
const emit = defineEmits<{ (e: 'action', act: 'start' | 'cancel' | 'stop' | 'pause' | 'resume' | 'report' | 'reject'): void }>()

const now = ref(Date.now())
let raf = 0
function loop () {
  now.value = Date.now()
  raf = window.requestAnimationFrame(loop)
}
watchFn(() => props.watch.uiState, (s) => {
  if (s === 'grace') {
    if (!raf) loop()
  } else if (raf) {
    window.cancelAnimationFrame(raf)
    raf = 0
  }
}, { immediate: true })
onUnmounted(() => { if (raf) window.cancelAnimationFrame(raf) })

const state = computed(() => props.watch.uiState)
const confirmDurationMin = computed(() => props.confirmDurationMin ?? 30)
const titles = computed(() => props.watch.scopeTitles || [])
const firstTitle = computed(() => titles.value[0] || '会话')
const extraCount = computed(() => Math.max(0, titles.value.length - 1))
const expireHm = computed(() => {
  const d = new Date(props.watch.expiresAt || Date.now())
  return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0')
})
const graceLeftMs = computed(() => {
  const pr = props.watch.pendingReview
  return pr ? Math.max(0, pr.until - now.value) : 0
})
const graceSec = computed(() => Math.ceil(graceLeftMs.value / 1000))
const barWidth = computed(() => {
  const pr = props.watch.pendingReview
  if (!pr || !props.watch.graceMs) return '0%'
  return Math.max(0, Math.min(100, (graceLeftMs.value / props.watch.graceMs) * 100)) + '%'
})
</script>

<template>
  <!-- BUG2-03：宽/高改由父层给的 rect 驱动（贴在 160px 宠物窗内），不再写死 240px -->
  <div
    class="pw-watchcard"
    :style="{
      left: `${rect.x}px`, top: `${rect.y}px`,
      width: `${rect.w}px`, maxHeight: `${rect.h}px`
    }"
  >
    <button class="pw-watchcard__close" title="收起 60 秒" @mousedown.stop @click="$emit('action', 'cancel')">×</button>

    <!-- 1 进入确认卡 -->
    <template v-if="state === 'confirm'">
      <div class="pw-watchcard__head">要我开始值守吗？</div>
      <div class="pw-watchcard__row">盯着：{{ firstTitle }}（{{ titles.length }} 个）</div>
      <div class="pw-watchcard__row">有效期：{{ confirmDurationMin ?? 30 }} 分钟</div>
      <div class="pw-watchcard__row">你可以随时点「结束值守」</div>
      <div class="pw-watchcard__btns">
        <button class="pw-watchcard__btn pw-watchcard__btn--primary" @click="$emit('action', 'start')">开始值守</button>
        <!-- 算了 = 放弃确认（不是「停止值守」）→ emit cancel，由父层按有无确认态分流 -->
        <button class="pw-watchcard__btn" @click="$emit('action', 'cancel')">算了</button>
      </div>
    </template>

    <!-- 3 等待宽限 -->
    <template v-else-if="state === 'grace'">
      <div class="pw-watchcard__head" style="color: var(--pw-warn)">正在自动批准…</div>
      <div class="pw-watchcard__row">
        {{ watch.pendingReview?.toolName || '工具' }} · {{ watch.pendingReview?.conversationTitle || firstTitle }}
      </div>
      <div class="pw-watchcard__row">{{ graceSec }} 秒后生效</div>
      <div class="pw-watchcard__bar"><i :style="{ width: barWidth }" /></div>
      <div class="pw-watchcard__btns">
        <button class="pw-watchcard__btn pw-watchcard__btn--danger" @click="$emit('action', 'reject')">拒绝这条</button>
      </div>
    </template>

    <!-- 8 到期 / 值守结束 -->
    <template v-else-if="state === 'expired'">
      <div class="pw-watchcard__head" style="color: var(--pw-warn)">值守到期，已停止代为确认</div>
      <div class="pw-watchcard__row">共自动批准 {{ watch.autoApprovedCount }} 次</div>
      <div class="pw-watchcard__btns">
        <button class="pw-watchcard__btn" @click="$emit('action', 'report')">点我查看</button>
      </div>
    </template>

    <!-- 2/4/5/6/7 值守中（含结果行） -->
    <template v-else>
      <div class="pw-watchcard__head">
        <span class="pw-watchcard__dot" :class="{ 'is-warn': state === 'paused' }" />
        值守中<template v-if="state === 'paused'">（已暂停自动批准）</template>
      </div>
      <div class="pw-watchcard__row">
        盯着：{{ firstTitle }}<template v-if="extraCount > 0">（+{{ extraCount }}）</template>
      </div>
      <div class="pw-watchcard__row">{{ expireHm }} 到期</div>
      <div class="pw-watchcard__row">共 {{ watch.autoApprovedCount }} 次</div>
      <div v-if="state === 'approved' && watch.lastResult" class="pw-watchcard__say is-ok">
        已自动批准：{{ watch.lastResult.toolName || '工具' }} · {{ watch.lastResult.conversationTitle }}
      </div>
      <div v-else-if="state === 'failed'" class="pw-watchcard__say is-danger">
        自动批准失败，请到会话里手动处理
      </div>
      <div v-else-if="state === 'rejected'" class="pw-watchcard__say">
        没有替你批（这条留在待处理里，请到会话页手动处理）
      </div>
      <div v-else-if="state === 'paused' && watch.skippedByPause > 0" class="pw-watchcard__say is-warn">
        刚才有 {{ watch.skippedByPause }} 条授权在等你，已按现状处理；要我现在开始批吗
      </div>
      <div class="pw-watchcard__btns">
        <button class="pw-watchcard__btn" @click="$emit('action', 'stop')">结束值守</button>
        <button v-if="state === 'paused'" class="pw-watchcard__btn pw-watchcard__btn--primary"
                @click="$emit('action', 'resume')">恢复自动批准</button>
        <button v-else class="pw-watchcard__btn" @click="$emit('action', 'pause')">暂停自动批准</button>
        <button class="pw-watchcard__btn" @click="$emit('action', 'report')">汇报</button>
      </div>
    </template>
  </div>
</template>
