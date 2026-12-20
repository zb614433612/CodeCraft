/**
 * `/pet` 页状态与动作
 * ----------------------------------------------------------------------------
 * 约定：
 *  · 状态真值在主进程（红线 1）：本文件**不推导 status**，只做展示映射（btnLabel / 徽标）
 *  · 浏览器端（无 electronAPI.pet）→ uiStatus='unsupported'，控件全禁用、卡片仍动、无选中态
 *  · 写盘失败（setSettings 返回 ok:false）→ toast「设置未保存成功，请重试」（UE-Q4）
 *  · 不透明度滑块：input 节流 80ms 预览（内存即时生效），change 时落盘（EX-39）
 *  · 离页 / 窗口隐藏 → paused=true（5 张卡动画全停 → 0 通道）
 */
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import {
  getPetApi, isPetSupported, emptySnapshot, PET_DEFAULT_SETTINGS
} from '../utils/pet'
import type { PetSettings, PetStateSnapshot, PetUiStatus } from '../utils/pet'
import { AVATARS, getAvatar, preloadAssets, preloadSrcs } from '../utils/pet-avatars'
import type { PetAvatarId } from '../utils/pet-avatars/types'
import { toast } from '../utils/toast'

const BTN_LABEL: Record<PetUiStatus, string> = {
  visible: '立即隐藏',
  hiddenSession: '显示桌宠',
  hiddenFullscreen: '显示桌宠',
  closed: '打开桌宠',
  unsupported: '仅桌面端可用'
}

export function usePetPage () {
  const snapshot = ref<PetStateSnapshot>(emptySnapshot())
  const supported = ref(isPetSupported())
  const paused = ref(false)
  const busy = ref(false)
  let unsub: (() => void) | null = null
  let opacityTimer: number | null = null
  let pendingOpacity: number | null = null

  const uiStatus = computed<PetUiStatus>(() => (supported.value ? snapshot.value.status : 'unsupported'))
  const settings = computed<PetSettings>(() => (supported.value ? snapshot.value.settings : PET_DEFAULT_SETTINGS))
  const btnLabel = computed(() => BTN_LABEL[uiStatus.value])
  const controlsDisabled = computed(() => !supported.value || busy.value)
  const selectedAvatarId = computed<PetAvatarId>(() => settings.value.avatarId)
  const avatarName = computed(() => getAvatar(selectedAvatarId.value).name)

  async function refresh () {
    const api = getPetApi()
    if (!api) { supported.value = false; return }
    try {
      snapshot.value = await api.getState()
    } catch { /* 读取失败保持上一帧（首次为 emptySnapshot） */ }
  }

  /** 统一的写入口：返回 false 表示写盘失败（页面按 UE-Q4 弹 toast） */
  async function patch (p: Partial<PetSettings>, failMessage = '设置未保存成功，请重试'): Promise<boolean> {
    const api = getPetApi()
    if (!api) return false
    busy.value = true
    try {
      const res = await api.setSettings(p)
      if (res && res.settings) snapshot.value = { ...snapshot.value, settings: res.settings }
      if (res && res.ok === false) {
        toast.error(failMessage)
        return false
      }
      return true
    } catch {
      toast.error(failMessage)
      return false
    } finally {
      busy.value = false
    }
  }

  // ── 页头主按钮（5 种文案，无第 6 种）────────────────────────────────────────
  async function headerAction () {
    const api = getPetApi()
    if (!api) return
    const st = snapshot.value.status
    if (st === 'visible') {
      snapshot.value = await api.hideForSession()
    } else if (st === 'closed') {
      await patch({ enabled: true })
    } else {
      snapshot.value = await api.show()
    }
  }

  // ── 形象切换（乐观更新 + toast）────────────────────────────────────────────
  function selectAvatar (id: string) {
    if (!supported.value || controlsDisabled.value) return
    const next = getAvatar(id)
    if (next.id === selectedAvatarId.value) return
    snapshot.value = { ...snapshot.value, settings: { ...snapshot.value.settings, avatarId: next.id } }
    void patch({ avatarId: next.id }).then((ok) => {
      if (!ok) { void refresh(); return }
      const suffix = snapshot.value.status === 'visible' ? '' : '（桌宠当前未显示）'
      toast.success(`已切换为 ${next.name}${suffix}`)
    })
  }

  // ── 显示设置 ──────────────────────────────────────────────────────────────
  function setScale (scale: PetSettings['scale']) {
    if (controlsDisabled.value || scale === settings.value.scale) return
    void patch({ scale })
  }

  /** 滑块拖动中：节流 80ms 走内存态预览（连续生效，EX-39） */
  function previewOpacity (value: number) {
    if (!supported.value) return
    const v = Math.min(100, Math.max(40, Math.round(value / 10) * 10))
    snapshot.value = { ...snapshot.value, settings: { ...snapshot.value.settings, opacity: v } }
    pendingOpacity = v
    if (opacityTimer) return
    opacityTimer = window.setTimeout(() => {
      opacityTimer = null
      if (pendingOpacity != null) void patch({ opacity: pendingOpacity })
      pendingOpacity = null
    }, 80)
  }

  /** 松手（change）：立刻落盘 */
  function commitOpacity (value: number) {
    const v = Math.min(100, Math.max(40, Math.round(value / 10) * 10))
    if (opacityTimer) { clearTimeout(opacityTimer); opacityTimer = null }
    pendingOpacity = null
    void patch({ opacity: v })
  }

  function toggleEnabled (next: boolean) {
    if (controlsDisabled.value) return
    void patch({ enabled: next })
  }

  function toggleAlwaysOnTop (next: boolean) {
    if (controlsDisabled.value) return
    void patch({ alwaysOnTop: next })
  }

  function toggleHideOnFullscreen (next: boolean) {
    if (controlsDisabled.value) return
    void patch({ hideOnFullscreen: next })
  }

  async function resetPosition () {
    const api = getPetApi()
    if (!api || controlsDisabled.value) return
    snapshot.value = await api.resetPosition()
    toast.success('已回到默认位置')
  }

  // ── 生命周期 ──────────────────────────────────────────────────────────────
  function onVisibility () {
    paused.value = document.visibilityState === 'hidden'
  }
  function onFocus () {
    // EX-43：页面每次获得焦点即重读（≤1 秒内状态与按钮文案正确）
    paused.value = false
    void refresh()
  }

  onMounted(async () => {
    /* 预加载（04 §4.5 / 12 §3.5）：`/pet` 页 = 5×st1 + 5×tap[0] = **10 张**（卡片常态 st1、hover tap[0]）；
     * 其余 tap（tap1..N 里除 tap[0]）**不进页面预加载** —— 只有宠物窗才全量。 */
    preloadAssets(AVATARS.flatMap(a => preloadSrcs(a, 'page')))
    await refresh()
    const api = getPetApi()
    if (api) unsub = api.onState((s) => { snapshot.value = s })
    document.addEventListener('visibilitychange', onVisibility)
    window.addEventListener('focus', onFocus)
  })

  onUnmounted(() => {
    unsub?.()
    unsub = null
    if (opacityTimer) { clearTimeout(opacityTimer); opacityTimer = null }
    document.removeEventListener('visibilitychange', onVisibility)
    window.removeEventListener('focus', onFocus)
  })

  onBeforeRouteLeave(() => { paused.value = true })

  watch(supported, (v) => { if (v) void refresh() })

  return {
    snapshot,
    supported,
    paused,
    uiStatus,
    settings,
    btnLabel,
    controlsDisabled,
    selectedAvatarId,
    avatarName,
    headerAction,
    selectAvatar,
    setScale,
    previewOpacity,
    commitOpacity,
    toggleEnabled,
    toggleAlwaysOnTop,
    toggleHideOnFullscreen,
    resetPosition,
    refresh,
    /** 第二版：三个新区块用到的通用写设置（跟 petLlmEnabled / petProactiveEnabled / watchDefaultDurationMin） */
    patchSettings: (p: Partial<PetSettings>) => patch(p)
  }
}
