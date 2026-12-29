<!--
  媒体生成卡片（图像 / 视频）
  ----------------------------------------------------------------------------
  生成期间在正文区显示一张带骨架屏的加载卡片（含当前阶段/等待时长）；
  工具结果到达（state 不再是 running）后原地切换为真实资源：
  图片 → 预览图，视频 → 内置播放器（Range 分段流式播放）。

  为什么放正文区而不只藏在「工具调用」折叠区：生成图像/视频是用户当下最关心的产物，
  几十秒到几分钟的等待必须看得见；完成后同一位置直接显示结果，不用再点开折叠区找。
-->
<template>
  <div class="cc-mgen" :class="[isVideo ? 'is-video' : 'is-image', { 'is-running': isRunning }]">
    <template v-if="isRunning">
      <div class="cc-mgen__head">
        <span class="cc-mgen__label">{{ title }}</span>
        <span class="cc-mgen__badge">Credits 计费</span>
      </div>
      <div class="cc-mgen__status">
        <span class="cc-mgen__spinner" aria-hidden="true"></span>
        <span class="cc-mgen__statusText">{{ statusText }}</span>
      </div>
      <div class="cc-mgen__skeleton" aria-hidden="true">
        <span class="cc-mgen__shimmer"></span>
      </div>
      <div class="cc-mgen__foot">
        <span v-if="showElapsed">已等待 {{ elapsedSec }} 秒</span>
        <span>{{ hintText }}</span>
      </div>
    </template>
    <!-- 中止 / 取消 / 中断：没拿到结果时给出明确提示，不渲染空结果卡 -->
    <template v-else-if="noResult">
      <div class="cc-mgen__notice">
        <span class="cc-mgen__label">{{ title }}</span>
        <span class="cc-mgen__noticeText">{{ noResultText }}</span>
      </div>
    </template>
    <ToolResultCard
      v-else
      :name="tool.name"
      :detail="tool.detail"
      :action="tool.action"
      :meta="tool.meta"
      :state="tool.state"
      :source="toolSourceOf(tool.name)"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { ToolCallItem } from './ChatMessage.vue'
import ToolResultCard from './ToolResultCard.vue'
import { toolSourceOf } from '../utils/tool-catalog'

const props = defineProps<{
  /** 对应的工具调用条目（image_generate / video_generate） */
  tool: ToolCallItem
}>()

const isVideo = computed(() => props.tool.name === 'video_generate')
const isRunning = computed(() => props.tool.preparing === true || props.tool.state === 'running')
const title = computed(() => (isVideo.value ? '视频生成' : '图像生成'))

/** 未拿到结果就结束（中止 / 中断 / 授权未通过）：显示提示卡而不是空结果卡 */
const noResult = computed(() =>
  !isRunning.value
  && !(props.tool.detail || '').trim()
  && (props.tool.state === 'unknown' || props.tool.state === 'cancelled')
)
const noResultText = computed(() => {
  if (props.tool.state === 'cancelled') return '生成已取消'
  return props.tool.summary?.trim() || '生成未完成：未返回结果（可能被中止、授权未通过或连接断开）'
})

/* ---- 等待计时（仅在生成中走表；进度事件到达时以进度文案为准） ---- */
const elapsedSec = ref(0)
let timer: ReturnType<typeof setInterval> | null = null

function stopTimer(): void {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

watch(
  isRunning,
  running => {
    stopTimer()
    if (!running) return
    elapsedSec.value = 0
    timer = setInterval(() => {
      elapsedSec.value += 1
    }, 1000)
  },
  { immediate: true }
)

onBeforeUnmount(stopTimer)

const statusText = computed(() => {
  const msg = props.tool.mediaProgress?.message?.trim()
  if (msg) return msg
  // 还没有进度事件：可能在等用户授权，也可能刚刚开始（不说「正在生成」以免误导）
  return isVideo.value ? '正在准备视频生成…' : '正在准备图片生成…'
})

const showElapsed = computed(() => !props.tool.mediaProgress?.message && elapsedSec.value >= 1)

const hintText = computed(() =>
  isVideo.value
    ? '视频生成耗时较长（约 1~5 分钟），完成后自动替换为播放器'
    : '图像生成通常需要 30~60 秒，完成后自动显示图片'
)
</script>
