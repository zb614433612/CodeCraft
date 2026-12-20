<!--
  桌宠形象媒体渲染（S-9 真动画：`video` 为主线；`image` / `frames` 只作兜底与备选）
  ----------------------------------------------------------------------------
  05 §17.3 / 04 §4.7.3（video 生命周期，逐时机对应）：
    · 常驻 **1 个 `<video muted playsinline preload="auto">`**，切段只改 `src`、**不重建元素**（防闪白）
    · 隐藏 / 全屏让位 / 关闭 → `pause()` + `currentTime = 0`（**暂停即停解码**，`videos:0`）
    · 切形象 / 换段 → **双缓冲**：新 src 在临时 video 上 `readyState >= 2` 之后才换（超时 1.5s 直切）
    · 某段失败 → **保留上一帧** + `console.warn`（不产 poster，故没有独立静帧可回落），不空白不报错
    · `prefers-reduced-motion` → 不 `play()`；显 `<video>` **首帧**（`currentTime=0`）；仍可点击
  形态分派属于 `PetAvatar*.vue` 的职责（红线 18：`form` 只在 sources / PetAvatar*.vue / resolveState）。
-->
<script setup lang="ts">
import { ref, watch, nextTick, onMounted, onUnmounted } from 'vue'
import type { PetAvatarForm } from '../../utils/pet-avatars/types'

const props = defineProps<{
  form: PetAvatarForm
  src: string
  /** 段名（idle / walk / drag / tapNN）—— 只用于日志与调试 */
  seg: string
  loop: boolean
  /** 一次性段（tap）：播完由父层计时回 idle */
  once?: boolean
  /** true = 不播（隐藏 / 离页 / 卡片暂停）→ pause + currentTime=0 */
  paused: boolean
  /** 播放序号：同一个 src 再点一次（同段重播）时靠它重新从头播（不再靠 :key 重建元素） */
  seq?: number
  /** ★ BUG2-09：水平镜像（`scaleX(-1)`）—— 走动方向与素材原生朝向相反时为 true */
  flip?: boolean
  alt: string
}>()

const videoRef = ref<HTMLVideoElement | null>(null)
const shownSrc = ref('')
const reduced = ref(false)
const failed = ref(false)
let token = 0
let mq: MediaQueryList | null = null

/** 在临时 video 上把新 src 预载到 readyState >= 2（双缓冲：不闪白的唯一手段） */
function waitReady (src: string, timeoutMs = 1500): Promise<boolean> {
  return new Promise((resolve) => {
    if (typeof document === 'undefined') { resolve(false); return }
    const probe = document.createElement('video')
    probe.muted = true
    probe.preload = 'auto'
    let done = false
    const finish = (ok: boolean) => {
      if (done) return
      done = true
      window.clearTimeout(timer)
      probe.removeAttribute('src')
      try { probe.load() } catch { /* 释放探测元素 */ }
      resolve(ok)
    }
    const timer = window.setTimeout(() => finish(false), timeoutMs)
    probe.addEventListener('loadeddata', () => finish(true), { once: true })
    probe.addEventListener('error', () => finish(false), { once: true })
    probe.src = src
    probe.load()
  })
}

function playNow () {
  const v = videoRef.value
  if (!v || props.paused || reduced.value) return
  if (v.readyState < 2) return
  try { v.currentTime = 0 } catch { /* 尚未 seakable：忽略 */ }
  v.play().catch(() => { /* muted 下不该被拦；被拦就停在首帧，不报错 */ })
}

function syncVideo () {
  const v = videoRef.value
  if (!v) return
  if (props.paused || reduced.value) {
    try { v.pause(); v.currentTime = 0 } catch { /* 媒体尚未就绪：忽略 */ }
    return
  }
  playNow()
}

/** 换段（含切形象）：双缓冲 —— 新 src readyState>=2 才换，首帧直切不闪白 */
watch(() => props.src, async (src) => {
  if (!src) return
  const mine = ++token
  if (!shownSrc.value) { shownSrc.value = src; return }
  const ok = await waitReady(src)
  if (mine !== token) return
  if (!ok) {
    failed.value = true
    console.warn('[pet] 段加载失败，保留上一帧：', props.seg, src)
    return
  }
  failed.value = false
  shownSrc.value = src
  await nextTick()
  syncVideo()
}, { immediate: true })

function onLoaded () { void failed.value; syncVideo() }
/**
 * ★ S-10：`loop=false` 的非循环段（宠物窗的 `idle`、`tap`）播完 → **停回第 1 帧**（ST1-s / 回静止）。
 *   浏览器 `ended` 会把画面留在末帧，不去重置就会“卡在最后一帧”（PA2-43 要求结束即 paused + currentTime=0）。
 */
function onEnded () {
  const v = videoRef.value
  if (!v || props.loop) return
  try { v.pause(); v.currentTime = 0 } catch { /* 媒体尚未就绪：忽略 */ }
}
function onVideoError () {
  // 不产 poster：只能保留上一帧（并在控制台留痕），不空白、不报错
  failed.value = true
  console.warn('[pet] video 播放失败，保留上一帧：', props.seg, shownSrc.value)
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    mq = window.matchMedia('(prefers-reduced-motion: reduce)')
    reduced.value = mq.matches
    mq.addEventListener?.('change', onMq)
  }
  syncVideo()
})
function onMq (e: MediaQueryListEvent) { reduced.value = e.matches; syncVideo() }
onUnmounted(() => {
  mq?.removeEventListener?.('change', onMq)
  const v = videoRef.value
  if (v) { try { v.pause() } catch { /* noop */ } }
})

watch(() => [props.paused, props.src], () => syncVideo())
/** 同段重播（连点同一个 tap）：不重建元素，只把 currentTime 归 0 再播 */
watch(() => props.seq, () => { if (!props.paused && !reduced.value) playNow() })
</script>

<template>
  <video
    v-if="form === 'video'"
    ref="videoRef"
    class="av-img"
    :style="flip ? { transform: 'scaleX(-1)' } : undefined"
    :src="shownSrc"
    muted
    playsinline
    preload="auto"
    disablepictureinpicture
    :loop="loop"
    :aria-label="alt"
    @loadeddata="onLoaded"
    @ended="onEnded"
    @error="onVideoError"
  />
  <img
    v-else-if="form === 'image'"
    class="av-img"
    :style="flip ? { transform: 'scaleX(-1)' } : undefined"
    :src="src"
    :alt="alt"
    draggable="false"
  />
  <div
    v-else
    class="av-img"
    :style="{ backgroundImage: `url(${src})`, backgroundSize: '100% 100%', backgroundRepeat: 'no-repeat' }"
  />
</template>
