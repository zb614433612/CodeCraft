/**
 * 值守视图态（第二版）—— ★ 零 HTTP，只发 5 个 IPC
 * ----------------------------------------------------------------------------
 * 为什么不在这里推导状态（05 D5-12）：值守真值在主进程（pet-watch）；
 * 卡片 8 态由主进程算出（uiState），A（宠物窗）与 B（/pet）读同一份快照，
 * 两边各推一份就会漂移。
 *
 * ★ BUG2-02 修复：新增「进入确认卡」的**本地态** —— 入口 A（说话）命中值守意图后
 *   只出确认卡（此时仍是 W0，主进程 watch 仍 inactive），点「开始值守」才真正 watchStart。
 *   确认卡是**纯渲染进程本地状态**（不进主进程），90s 无操作自动放弃（01 §4.4.1）。
 */
import { computed, ref, onUnmounted, toRaw, watch as vueWatch } from 'vue'
import { getPetApi } from '../utils/pet'
import type { PetWatchSnapshot, PetWatchUiState } from '../utils/pet'

const CARD_DISMISS_MS = 60 * 1000
/** 进入确认卡无人操作 90s → 视为放弃（01 §4.4.1） */
const CONFIRM_TTL_MS = 90 * 1000

/** 确认卡本地态：只带确认卡要用的 3 个字段（scope 来自 pet:getWatchScopes） */
export interface PetWatchConfirm {
  scope: number[]
  scopeTitles: string[]
  durationMin: number
  at: number
}

/** 主进程快照还没来时的占位（只在确认卡阶段用得到，uiState 由 cardWatch 覆盖） */
const EMPTY_WATCH: PetWatchSnapshot = {
  active: false,
  watchId: null,
  paused: false,
  pausedBy: null,
  scope: [],
  scopeTitles: [],
  startedAt: 0,
  expiresAt: 0,
  autoApprovedCount: 0,
  failedCount: 0,
  skippedByPause: 0,
  rejectedByUserCount: 0,
  handledCount: 0,
  endedBy: null,
  uiState: 'watching',
  graceMs: 3000,
  pollActive: false,
  lastResult: null,
  pendingReview: null
}

export function usePetWatch (opts?: { isVisible?: () => boolean }) {
  const watch = ref<PetWatchSnapshot | null>(null)
  const confirm = ref<PetWatchConfirm | null>(null)
  const cardDismissed = ref(false)
  const now = ref(Date.now())
  let off: (() => void) | null = null
  let dismissTimer: number | null = null
  let confirmTimer: number | null = null
  let clock: number | null = null

  function bind () {
    const api = getPetApi()
    if (!api) return
    if (off) off()
    off = api.onWatchState((w) => {
      const prev = watch.value
      watch.value = w
      // 命中（新建宽限 / 状态切换）→ 立即展开；被手动收起不打断
      if (w.uiState === 'grace' || (prev && prev.uiState !== w.uiState)) {
        cardDismissed.value = false
      }
      // 真进入值守了 → 确认卡本地态作废（避免卡片停在 confirm）
      if (w.active) clearConfirm()
    })
    /*
     * ★ 初始快照（否则「值守中」看不见、菜单「结束值守」永远灰）：
     *   主进程只在「状态变化」时推 pet:watchState，**订阅本身不会补发一次** ——
     *   桌宠窗 / /pet 页刚打开时 watch.value 一直是 null，哪怕主进程真的在值守，
     *   菜单的 watching 永远是 false、面板徽标显示「未值守」。
     *   这里用既有只读 IPC（watchReport）补一次当前快照（不改任何状态）；
     *   若期间已有 push 先到（watch.value 非 null），不覆盖。
     */
    void api.watchReport().then((r) => {
      if (r && r.watch && watch.value === null) watch.value = r.watch
    }).catch(() => { /* 只读失败：保持 null，后续 push 会补齐 */ })
    // ★ BUG2-18（真因，第 12 轮）：这两行以前在 bind() 里**无条件**起了一个 1s interval（不走 startClock）
    //   → `clockNeeded` 那个闸根本管不到它；而 bind() 在 onMounted 才调，比 setup 里的 immediate 晚，
    //   所以「先停后起」→ 隐藏态永远剩这 1 个。现在不再自建表，交给 clockNeeded 的 vueWatch 统一管。
    // bind() 只在 onMounted（setup 之后）调 → clockNeeded 已初始化
    if (clockNeeded.value) startClock()
  }

  // ★ BUG2-18（第 12 轮）：那个 1s 时钟**只在卡片在屏 且 宠物窗真的可见**时才跑 ——
  //   第 11 轮用 `document.hidden` 做闸，但 Electron 里 `petWin.hide()` **不会把 document.hidden 置 true**
  //   （窗口隐藏时 visibilityState 仍为 visible）→ 闸失效，隐藏态时钟仍在跑。
  //   现改为以**主进程权威可见态**为准：`opts.isVisible()`（即 `snap.status === 'visible'`）；
  //   `document.hidden` 作为网页环境的兼底。
  const docHidden = ref(typeof document !== 'undefined' ? document.hidden : false)
  function onDocVisibility () { docHidden.value = document.hidden }
  if (typeof document !== 'undefined') document.addEventListener('visibilitychange', onDocVisibility)
  function windowHidden (): boolean {
    if (opts && typeof opts.isVisible === 'function' && !opts.isVisible()) return true
    return typeof document !== 'undefined' && document.hidden
  }
  function startClock () {
    if (clock !== null) return
    now.value = Date.now()
    clock = window.setInterval(() => {
      // ★ BUG2-18 保险：窗不可见就自己停表（不依赖上层 watch 一定触发）
      if (windowHidden()) { stopClock(); return }
      now.value = Date.now()
    }, 1000)
  }
  function stopClock () {
    if (clock !== null) { window.clearInterval(clock); clock = null }
  }

  /** 卡片是否在屏：确认卡优先；其余按主进程快照 */
  const cardVisible = computed(() => {
    if (confirm.value) return !cardDismissed.value
    const w = watch.value
    if (!w) return false
    if (w.uiState === 'expired' && !w.active) return !cardDismissed.value && w.endedBy !== null
    return w.active && !cardDismissed.value
  })

  // ★ BUG2-18：时钟启停 —— 卡片在屏 **且 窗可见** 才跑（隐藏 / 无卡片 = 0 个渲染常驻定时器）
  //   注：本文件里 `watch` 是那个 ref（值守快照），所以 vue 的 watch 引入了 alias vueWatch
  const clockNeeded = computed(() =>
    cardVisible.value && !docHidden.value && !(opts && typeof opts.isVisible === 'function' && !opts.isVisible()))
  vueWatch(clockNeeded, (need) => {
    if (need) startClock(); else stopClock()
  }, { immediate: true })

  /** 交给 PetWatchCard 的快照：确认卡阶段用占位快照 + uiState='confirm' */
  const cardWatch = computed<PetWatchSnapshot>(() => {
    const base: PetWatchSnapshot = watch.value ? { ...watch.value } : { ...EMPTY_WATCH }
    if (confirm.value) {
      base.uiState = 'confirm'
      base.scope = confirm.value.scope.slice()
      base.scopeTitles = confirm.value.scopeTitles.slice()
    }
    return base
  })

  const cardState = computed<PetWatchUiState>(() => cardWatch.value.uiState)

  /** 剩余 ≤5 分钟才提示（02 §6.8 第 2 态） */
  const remainingMin = computed(() => {
    const w = watch.value
    if (!w || !w.expiresAt) return 0
    return Math.max(0, Math.ceil((w.expiresAt - now.value) / 60000))
  })
  const showRemaining = computed(() => remainingMin.value > 0 && remainingMin.value <= 5)

  function clearConfirm () {
    if (confirmTimer !== null) { window.clearTimeout(confirmTimer); confirmTimer = null }
    confirm.value = null
  }

  /** 入口 A 命中值守意图后：开进入确认卡（**仍为 W0**，不碰主进程值守状态） */
  function openConfirm (scope: number[], scopeTitles: string[], durationMin: number) {
    clearConfirm()
    confirm.value = { scope: scope.slice(), scopeTitles: scopeTitles.slice(), durationMin, at: Date.now() }
    cardDismissed.value = false
    confirmTimer = window.setTimeout(() => {
      confirmTimer = null
      confirm.value = null
      cardDismissed.value = false
    }, CONFIRM_TTL_MS)
  }

  /** 确认卡的「算了」/90s：不进入、不写任何状态 */
  function cancelConfirm () {
    clearConfirm()
  }

  /** 收起 60s（计时不停）；60s 后自动恢复显示 */
  function dismissCard () {
    cardDismissed.value = true
    if (dismissTimer !== null) window.clearTimeout(dismissTimer)
    dismissTimer = window.setTimeout(() => {
      cardDismissed.value = false
      dismissTimer = null
    }, CARD_DISMISS_MS)
  }

  async function requestStart (scope: number[], scopeTitles: string[], durationMin: number) {
    const api = getPetApi()
    if (!api) return { ok: false, error: 'UNSUPPORTED' }
    /*
     * ★ BUG2-04：IPC 参数必须可结构化克隆。
     *   `confirm.value` / `picked` 这类来自 ref 的数组在 Vue 里是**响应式 Proxy**（深层）——
     *   直接交给 contextBridge → `An object could not be cloned.` → watchStart 永远进不了。
     *   这里统一脱敏感：toRaw + 浅拷贝 + 逐项转原始类型（任何调用方传 Proxy 都安全）。
     */
    const rawScope = toRaw(scope)
    const rawTitles = toRaw(scopeTitles)
    const payload = {
      scope: (Array.isArray(rawScope) ? rawScope : []).map(n => Number(toRaw(n))),
      scopeTitles: (Array.isArray(rawTitles) ? rawTitles : []).map(s => String(toRaw(s))),
      durationMin: Number(toRaw(durationMin))
    }
    try {
      const r = await api.watchStart(payload)
      if (r && r.watch) watch.value = r.watch
      if (r && r.ok) clearConfirm()
      return r || { ok: false, error: 'IPC' }
    } catch (e) {
      // IPC 抛异常（如克隆失败）不能炸掉卡片：统一转成失败结果，由调用方冒气泡
      console.warn('[pet] watchStart failed:', e)
      return { ok: false, error: 'IPC' }
    }
  }

  /** 确认卡点「开始值守」：先清确认态再真开始；失败则回到无确认态并返回错误码 */
  async function confirmStart () {
    const c = confirm.value ? toRaw(confirm.value) : null
    if (!c) return { ok: false, error: 'NO_CONFIRM' }
    // 逐项取原始值（BUG2-04：不能让 Proxy 进 IPC）
    const r = await requestStart([...c.scope], [...c.scopeTitles], c.durationMin)
    if (!r.ok) clearConfirm()
    return r
  }

  async function stop () {
    const api = getPetApi()
    if (!api) return { ok: false }
    const r = await api.watchStop()
    if (r.watch) watch.value = r.watch
    return r
  }
  async function pause () {
    const api = getPetApi()
    if (!api) return { ok: false }
    const r = await api.watchPause()
    if (r.watch) watch.value = r.watch
    return r
  }
  async function resume () {
    const api = getPetApi()
    if (!api) return { ok: false }
    const r = await api.watchResume()
    if (r.watch) watch.value = r.watch
    return r
  }
  async function reject (uuid: string) {
    const api = getPetApi()
    if (!api) return { ok: false }
    const r = await api.watchReject({ uuid })
    if (r.watch) watch.value = r.watch
    return r
  }
  async function report () {
    const api = getPetApi()
    if (!api) return { ok: false, watch: null, records: [] }
    return api.watchReport()
  }

  onUnmounted(() => {
    if (off) off()
    if (dismissTimer !== null) window.clearTimeout(dismissTimer)
    if (confirmTimer !== null) window.clearTimeout(confirmTimer)
    if (clock !== null) window.clearInterval(clock)
    if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', onDocVisibility)
  })

  return {
    watch, confirm, cardWatch, cardVisible, cardState, remainingMin, showRemaining,
    bind, dismissCard, openConfirm, cancelConfirm, confirmStart,
    requestStart, stop, pause, resume, reject, report
  }
}
