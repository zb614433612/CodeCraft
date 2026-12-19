<!--
  桌宠形象媒体渲染（image / video / sprite 三形态各一段，互不嵌套）
  ----------------------------------------------------------------------------
  · `image`  = <img> 单帧位图 + CSS 动效类（**本期定稿**，5 套全走它）
  · `video`  = <video muted autoplay playsinline>（muted 是必须的，否则 Chromium 自动播放策略会拦）
  · `sprite` = CSS steps() 背景帧（配 frames.count / cols）
  形态分派属于 `PetAvatar*.vue` 的职责（红线 18：form 只允许出现在 sources/*.ts、
  PetAvatar*.vue 与 resolveState()）—— 页面 / composable 里不得出现 `form === 'video'` 分支。

  prefers-reduced-motion（UX-AC30 / 04 IMP-9）：video 形态必须 pause() + currentTime = 0
  （停在首帧），ST2 不退化为播放（直切首帧即可）；image 形态由 CSS 媒体查询把 animation 置 none。
-->
<script setup lang="ts">
import { ref, watch, onMounted } from 'vue'
import type { PetAvatarForm } from '../../utils/pet-avatars/types'

const props = defineProps<{
  form: PetAvatarForm
  src: string
  state: 'st1' | 'st3'
  paused: boolean
  animClass: string
  alt: string
  /** video 形态是否循环（st1/st3 = true；tap 池全是 image，不会走到这里） */
  loop?: boolean
}>()

const videoRef = ref<HTMLVideoElement | null>(null)
const reduced = ref(false)

function syncVideo () {
  const v = videoRef.value
  if (!v) return
  if (props.paused || reduced.value) {
    // 停首帧（不播放、不留末帧），与 04 IMP-9 的口径一致
    try { v.pause(); v.currentTime = 0 } catch { /* 媒体尚未就绪：忽略 */ }
  } else if (props.loop !== false) {
    v.play().catch(() => { /* 自动播放被拦时静默（不该发生：muted 已设） */ })
  }
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    const mq = window.matchMedia('(prefers-reduced-motion: reduce)')
    reduced.value = mq.matches
    mq.addEventListener?.('change', (e) => { reduced.value = e.matches; syncVideo() })
  }
  syncVideo()
})

watch(() => [props.paused, props.state, props.src], () => syncVideo())
</script>

<template>
  <img
    v-if="form === 'image'"
    class="av-img av-anim"
    :class="animClass"
    :src="src"
    :alt="alt"
    draggable="false"
  />
  <video
    v-else-if="form === 'video'"
    ref="videoRef"
    class="av-img av-anim"
    :class="animClass"
    :src="src"
    muted
    autoplay
    playsinline
    disablepictureinpicture
    :loop="loop !== false"
  />
  <div
    v-else
    class="av-img av-anim"
    :class="animClass"
    :style="{ backgroundImage: `url(${src})`, backgroundSize: '100% 100%', backgroundRepeat: 'no-repeat' }"
  />
</template>
