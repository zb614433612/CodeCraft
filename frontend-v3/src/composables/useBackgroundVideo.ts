/**
 * 窗口背景视频（动态背景）的播放与自愈
 * ----------------------------------------------------------------------------
 * 背景视频一旦停在某一帧，页面自己不会恢复（重启才好）。常见诱因：
 *   · 窗口隐藏/最小化再还原时 play() 与 pause() 赶在一起 → play() 返回被拒的 Promise
 *     （AbortError），早先的实现把 catch 吞掉就再也不播了；
 *   · mp4 解码/取流抖一下 → currentTime 不再前进（画面卡住，但 paused 仍是 false）。
 *
 * 这里统一兜住（全都不弹窗、不打断界面）：
 *   1) visibilitychange：隐藏暂停、回来续播；
 *   2) play() 被拒/被打断 → 300ms 后重试一次（重试失败由看门狗接手）；
 *   3) 每 2s 巡检：可见却 paused → 续播；currentTime 连续两拍不前进（≈4s）→ reload 源，
 *      同一轮卡顿最多 8s reload 一次，避免死循环。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { isVideoBackground } from '../utils/appearance'

/** 巡检周期 */
const WATCH_MS = 2000
/** 连续几拍 currentTime 不前进就判定卡住（2 拍 ≈ 4s） */
const STUCK_TICKS = 2
/** 两次 reload 的最小间隔（防止坏源把页面拖进重载风暴） */
const RELOAD_COOLDOWN_MS = 8000
/** play() 被拒后的重试延时 */
const RETRY_MS = 300

export function useBackgroundVideo(source: () => string) {
  const videoRef = ref<HTMLVideoElement | null>(null)
  const isVideo = computed(() => isVideoBackground(source()))

  let watchTimer: number | null = null
  let retryTimer: number | null = null
  let lastTime = -1
  let stuckTicks = 0
  let lastReloadAt = 0

  function play(): void {
    const video = videoRef.value
    if (!video || !isVideo.value || document.hidden) return
    // 个别环境标签属性晚于首帧生效，会使自动播放被拦 —— play() 前再设一次 muted
    video.muted = true
    const p = video.play()
    if (p && typeof p.catch === 'function') {
      p.catch(() => {
        // play() 被拒/被打断：保留首帧不打扰，但这里必须重试（旧实现只是吞掉 → 永远静止）
        if (retryTimer !== null) return
        retryTimer = window.setTimeout(() => {
          retryTimer = null
          play()
        }, RETRY_MS)
      })
    }
  }

  /** 可见性联动：隐藏暂停（省解码），回到前台续播 */
  function sync(): void {
    const video = videoRef.value
    if (!video || !isVideo.value) return
    if (document.hidden) {
      video.pause()
      return
    }
    play()
  }

  function reload(): void {
    const video = videoRef.value
    if (!video || !isVideo.value || document.hidden) return
    if (Date.now() - lastReloadAt < RELOAD_COOLDOWN_MS) return
    lastReloadAt = Date.now()
    console.warn('[appearance] 背景视频疑似卡住 → 重新加载')
    try {
      video.load()
    } catch {
      /* 忽略：下一拍再看 */
    }
    play()
  }

  function tick(): void {
    const video = videoRef.value
    if (!video || !isVideo.value || document.hidden) {
      lastTime = -1
      stuckTicks = 0
      return
    }
    if (video.error) {
      reload()
      return
    }
    if (video.paused) {
      play()
      return
    }
    const t = video.currentTime
    if (lastTime >= 0 && Math.abs(t - lastTime) < 0.01) {
      stuckTicks += 1
      if (stuckTicks >= STUCK_TICKS) {
        stuckTicks = 0
        reload()
      }
    } else {
      stuckTicks = 0
    }
    lastTime = t
  }

  /** 换背景（切到/切离视频、换文件）后主动播一次：仅靠 autoplay 属性不一定生效 */
  watch([isVideo, source], () => {
    lastTime = -1
    stuckTicks = 0
    void nextTick(sync)
  })

  onMounted(() => {
    document.addEventListener('visibilitychange', sync)
    watchTimer = window.setInterval(tick, WATCH_MS)
  })

  onBeforeUnmount(() => {
    document.removeEventListener('visibilitychange', sync)
    if (watchTimer !== null) {
      window.clearInterval(watchTimer)
      watchTimer = null
    }
    if (retryTimer !== null) {
      window.clearTimeout(retryTimer)
      retryTimer = null
    }
  })

  return { videoRef, isVideo }
}
