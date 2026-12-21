/**
 * 桌宠悬浮窗：状态机 / 手势 / 气泡 / 命中上报 / perf 上报
 * ----------------------------------------------------------------------------
 * 所有权（05 §2.8）：快照 snap、形象 avatarId、舞台 ref、手势与 ST 状态机、命中/气泡矩形、reportHit。
 * 菜单（menuVisible / geo / 定位 / C1~C4）在 usePetMenu；两者**不互相 import** ——
 * `PetWindowApp` 先建本 composable，再把两个 getter 注入 usePetMenu，最后 `bindMenu(menu)` 晚绑定。
 *
 * 红线（改动前先读 05 §9）：
 *   · 命中矩形只由 bboxLocal/hitRect 这一处算（bboxBase × k × fitScale ± 4）
 *   · 隐藏 / 离页 **不挂 .is-stN 类** → getAnimations() running = 0（0 通道硬保证）
 *   · overlay 期宠物定位只由 petStyle 的两分支决定（禁止用 display:none 藏起来代替重定位）
 */
import { ref, computed, watch, nextTick, onMounted, onUnmounted, type Ref } from 'vue'
import {
  getPetApi, emptySnapshot,
  PET_HIT_PAD, PET_BUBBLE_W, PET_BUBBLE_H, PET_BUBBLE_GAP,
  PET_CLICK_PX, PET_BUBBLE_MS
} from '../utils/pet'
import type { PetRect, PetStateSnapshot, PetMenuGeometry } from '../utils/pet'
import { getAvatar, getTapPool, preloadAssets, preloadSrcs, resolveState, resolveTap } from '../utils/pet-avatars'
import type { PetAnimState, PetTapAsset } from '../utils/pet-avatars/types'
import type { PetFrameState } from '../utils/pet-avatars'
import { usePetStage } from './usePetStage'

/** 菜单对外暴露的最小面（由 PetWindowApp 注入，避免两个 composable 相互 import） */
export interface PetMenuInjected {
  menuVisible: Ref<boolean>
  /** menuOpen 的原始回包；overlay 期用它把宠物摆回原位 */
  geo: Ref<PetMenuGeometry | null>
  open: () => Promise<void>
  close: (immediate?: boolean) => Promise<void>
}

export function usePetWindow () {
  const snap = ref<PetStateSnapshot>(emptySnapshot())
  const animState = ref<PetAnimState>('st1')
  /** 点击动作池当前项（E-04a~g）；null = 现在在播 st1/st3 */
  const activeTap = ref<PetTapAsset | null>(null)
  /** 播放序号：作 PetAvatar 的 :key → 同一种动效连点也能从头重播（E-04y） */
  const tapSeq = ref(0)
  const bubbleVisible = ref(false)
  const bubbleLeaving = ref(false)
  const stageRef = ref<HTMLElement | null>(null)

  // ── 内部可变状态（非响应式，不需要渲染）──────────────────────────────────
  let tapTimer: number | null = null
  /** shuffle-bag（E-04x）：本轮未抽出的下标序列 + 上一轮最后一个下标（保证相邻不重复） */
  let tapBag: number[] = []
  let tapLast = -1
  let bubbleTimer: number | null = null
  let bubbleLeaveTimer: number | null = null
  let menu: PetMenuInjected | null = null
  let stopMenuWatch: (() => void) | null = null
  let lastMenuCloseAt = 0
  let unsub: (() => void) | null = null
  let downAt: { x: number; y: number } | null = null
  let dragging = false
  let aliveTimer: number | null = null
  let perfTimer: number | null = null


  /** 晚绑定菜单对象（保证单向依赖）。**watch 必须建在这里**（SUG-R3-1）：
   *  只有拿到 menu 实例后才有可追踪的响应式源，放模块顶层会读不到依赖。 */
  function bindMenu (m: PetMenuInjected) {
    menu = m
    if (stopMenuWatch) stopMenuWatch()
    stopMenuWatch = watch(() => m.menuVisible.value, (v) => {
      if (!v) {
        lastMenuCloseAt = performance.now()
        /* BUG-10：菜单关闭后必须**重新上报命中矩形**。
         * 菜单打开时（usePetMenu.open）发过一次 `setHitRects({rects: [], mode:'overlay'})`，
         * 主进程的 hitRects 被清成空 → 关后不论怎么轮询都只能得到「不可点」→
         * 宠物变成完全穿透，**第二次右键根本进不来**。nextTick 后 menuVisible 已为 false，
         * reportHit() 会按 mode:'pet' 把本体（+ 气泡）矩形重新报上去。 */
        void nextTick(() => reportHit())
      }
    })
  }
  const isMenuOpen = () => !!menu && menu.menuVisible.value

  /* ST2（旧一次性点击动效）已被**点击动作池 tap[]** 取代（REQ-20261218-001 第 8 轮）：
   * 计时器与 shuffle-bag 在下面的「状态机」一节一并定义（clearTapTimer / drawTap / playTap）。 */
  function clearBubbleTimers () {
    if (bubbleTimer) { clearTimeout(bubbleTimer); bubbleTimer = null }
    if (bubbleLeaveTimer) { clearTimeout(bubbleLeaveTimer); bubbleLeaveTimer = null }
  }

  // ── 派生几何（全部来自快照 effective + 清单 bboxBase；页面与窗不各算一遍）────────
  const isVisible = computed(() => snap.value.status === 'visible')
  const avatarId = computed(() => getAvatar(snap.value.settings.avatarId).id)
  const stage = computed(() => {
    const size = snap.value.effective.size
    return {
      size,
      winW: snap.value.effective.winW,
      x: (snap.value.effective.winW - size) / 2,
      y: snap.value.effective.bubbleReserve
    }
  })
  /** 档位系数 k = renderSize / 160（0.75 / 1.0 / 1.25） */
  const k = computed(() => snap.value.effective.size / 160)
  const asset = computed(() => {
    const av = getAvatar(avatarId.value)
    return activeTap.value ? resolveTap(activeTap.value) : resolveState(av, animState.value, 'window')
  })
  /** 04 DEV-10：把包围盒收进 renderSize−12，防 ST2 上跳 9px 被裁（舞台本身也不裁剪，双保险） */
  const fitScale = computed(() => Math.min(1, (snap.value.effective.size - 12) / (asset.value.bboxBase.h * k.value)))
  const avatarSize = computed(() => snap.value.effective.size * fitScale.value)

  /** 本体包围盒（窗口本地 CSS px）：bboxBase × k × fitScale，居中于舞台 —— **唯一一处生成** */
  const bboxLocal = computed<PetRect>(() => {
    const s = stage.value
    const w = asset.value.bboxBase.w * k.value * fitScale.value
    const h = asset.value.bboxBase.h * k.value * fitScale.value
    return { x: s.x + (s.size - w) / 2, y: s.y + (s.size - h) / 2, w, h }
  })

  /* 第二版舞台：微动作 / 走动帧 / 五部位点击 / 说话动作（实现在 usePetStage，本文件只注入与转发） */
  let openTalk: (() => void) | null = null
  let extraHitFn: (() => PetRect | null) | null = null   // BUG2-03：值守卡片的命中矩形（由根组件注入）
  const stageApi = usePetStage({
    isVisible: () => isVisible.value,
    avatarId: () => avatarId.value,
    animState,
    activeTap,
    tapSeq,
    bboxLocal,
    isBusy: () => isMenuOpen() || dragging || !!document.activeElement?.closest?.('.pw-input-wrap') !== false,
    getStageEl: () => stageRef.value,
    onOpenTalk: () => { if (openTalk) openTalk() }
  })
  const { microClass, frameState, setWalking, handlePartUp, playTalkAction, behaviorStats } = stageApi

  /** 命中矩形 = 本体包围盒 ±4px（±4 在 CSS px 下加，不随档位缩放） */
  function hitRect (): PetRect {
    const b = bboxLocal.value
    return { x: b.x - PET_HIT_PAD, y: b.y - PET_HIT_PAD, w: b.w + PET_HIT_PAD * 2, h: b.h + PET_HIT_PAD * 2 }
  }

  /* ── 气泡实测框（REQ-20261220-001 §2.4）：**两个独立来源**，各自 setter/clear ──────────
   * 为何必须拆（Q-7 BL5-2）：首次提示气泡 4s 隐藏时会清它自己那一份；若与气泡层共用一个 ref，
   * 正在屏上的 4 行气泡会被回落成 148×32（top 跳 20px + 命中区错）。 */
  type BubbleBox = { w: number; h: number; kind?: 'hint' | 'part-line' | 'reply' | 'proactive' | 'watch' }
  /** 来源 1：首次提示气泡（点我互动，恒 148×32）—— 只在它自己隐藏时清 */
  const hintBox = ref<BubbleBox | null>(null)
  /** 来源 2：气泡层（4 类气泡，实测 offsetWidth/offsetHeight，含 kind）—— 只在气泡层为空时清 */
  const layerBox = ref<BubbleBox | null>(null)
  /** 气泡层有气泡在屏（命中集开关；唯一置/复位出口 = PetWindowApp 的 bubbles.value.length watch） */
  const layerBubble = ref(false)
  function setHintBox (b: BubbleBox | null) { hintBox.value = b; reportHit() }
  function setLayerBox (b: BubbleBox | null) { layerBox.value = b; reportHit() }
  function setLayerBubble (v: boolean) {
    if (layerBubble.value === v) return
    layerBubble.value = v
    if (!v) layerBox.value = null          // ★ 只清自己这一份（不得碰 hintBox）
    reportHit()
  }
  /** 「当前在屏那个」来源：气泡层优先 → 首次提示气泡 → null（只有 null 才走首帧兜底） */
  function activeBubbleBox (): BubbleBox | null {
    if (layerBubble.value) return layerBox.value
    if (bubbleVisible.value) return hintBox.value
    return null
  }

  /**
   * 气泡矩形（**唯一**几何：定位与命中上报共用）：
   *  · x 水平居中按**实际宽**（单行 148 → 40；折行 ≤220 → ≥4；Q-4）
   *  · y 分段（Q-7）：watch 汇报气泡**不参与**底边锚定（维持既有 petTop − GAP − 32，PB-12 优先）；
   *    part-line / reply / proactive → 底边锚定 + 贴顶保护 `max(0, petTop − GAP − h)`（禁 y < 0）
   */
  function bubbleRect (): PetRect {
    const s = stage.value
    const petTop = s.y + (s.size - bboxLocal.value.h) / 2
    const box = activeBubbleBox()
    const w = Math.min(box ? box.w : PET_BUBBLE_W, s.winW)     // 不超窗口宽
    const h = box ? box.h : PET_BUBBLE_H                       // 兜底只在「当前来源未量到」的 ≤1 帧
    const y = box && box.kind === 'watch'
      ? petTop - PET_BUBBLE_GAP - PET_BUBBLE_H
      : Math.max(0, petTop - PET_BUBBLE_GAP - h)
    return { x: (s.winW - w) / 2, y, w, h }
  }
  /** 给 PetBubbleLayer 的 :rect（响应式） */
  const bubbleRectNow = computed<PetRect>(() => bubbleRect())

  /** 唯一上报出口（D-5 顺序契约）：rects[0] = 本体命中矩形，其后是气泡矩形 */
  function reportHit () {
    const rects: PetRect[] = [hitRect()]
    if (bubbleVisible.value || layerBubble.value) rects.push(bubbleRect())   // ★ 气泡层的气泡也进命中集
    if (extraHitFn) { const ex = extraHitFn(); if (ex) rects.push(ex) }
    getPetApi()?.setHitRects({ rects, mode: isMenuOpen() ? 'overlay' : 'pet' })
  }

  /**
   * 舞台定位 —— **两个分支（BLK-1）**
   * 常规：{ stageX, stageY }（窗口本地 CSS px）。
   * 覆盖层期：主进程已把窗口 bounds 扩成整块 workArea，此时若仍用窗口本地坐标画，宠物会跑到
   *   显示器左上角（md 档 (0,100)）并停留整段菜单开启时间。覆盖层窗口原点 == wa 原点，所以
   *   「宠物原地不动」等价于把 stage 的窗口坐标整体平移 (stage − wa)：
   *   overlayLeft = (stage.x − wa.x) + stageX；overlayTop = (stage.y − wa.y) + stageY。
   * 关闭后 menuVisible=false → 自动回到常规分支（即 04 §6.3 的「撤销 overlay 布局」）。
   */
  const petStyle = computed(() => {
    const s = stage.value
    const opacity = Math.min(1, Math.max(0.4, snap.value.settings.opacity / 100))
    const box = { width: `${s.size}px`, height: `${s.size}px`, opacity: `${opacity}` }
    if (menu && menu.menuVisible.value && menu.geo.value) {
      const { wa, stage: st } = menu.geo.value
      return { ...box, left: `${st.x - wa.x + s.x}px`, top: `${st.y - wa.y + s.y}px` }
    }
    return { ...box, left: `${s.x}px`, top: `${s.y}px` }
  })

  const bubbleStyle = computed(() => {
    const r = bubbleRect()
    return { left: `${r.x}px`, top: `${r.y}px` }
  })

  // ── 气泡（EX-01 / EX-02）───────────────────────────────────────────────────
  function hideBubble (immediate = false) {
    if (!bubbleVisible.value) return
    if (bubbleTimer) { clearTimeout(bubbleTimer); bubbleTimer = null }
    if (immediate) {
      bubbleVisible.value = false
      bubbleLeaving.value = false
    } else {
      bubbleLeaving.value = true                       // E-07 退场 140ms
      if (bubbleLeaveTimer) clearTimeout(bubbleLeaveTimer)
      bubbleLeaveTimer = window.setTimeout(() => {
        bubbleVisible.value = false
        bubbleLeaving.value = false
        reportHit()
      }, 140)
    }
    getPetApi()?.setBubbleVisible(false)
    reportHit()
  }

  function maybeShowBubble () {
    if (snap.value.settings.hintShown || !isVisible.value) return
    bubbleVisible.value = true
    bubbleLeaving.value = false
    getPetApi()?.setBubbleVisible(true)
    getPetApi()?.bubbleShown()                          // 主进程落盘 hintShown=true（只在 false→true 写一次）
    reportHit()
    if (bubbleTimer) clearTimeout(bubbleTimer)
    bubbleTimer = window.setTimeout(() => hideBubble(), PET_BUBBLE_MS)   // 4 秒
  }

  // ── 状态机：ST1 待机 / ST3 拖动 / tap 池（E-04a~g + E-04x/y/z）────────────────
  function clearTapTimer () {
    if (tapTimer) { clearTimeout(tapTimer); tapTimer = null }
  }

  /** 回待机：清计时器 + 掉 tap（松手落位 / 切形象 / 隐藏 都走这里） */
  function toIdle () {
    clearTapTimer()
    activeTap.value = null
    animState.value = 'st1'
    // ★ BUG2-22：拖动态必须一并复位。旧实现只在 onPointerUp 里把 dragging 置 false ——
    //   拖动中若被隐藏 / 切形象 / 改尺寸（这些路径都走 toIdle），pointerup 可能再也不会来，
    //   dragging 永久为 true → isBusy() 恒真 → 待机自动动作 / 走动 / 主动短句全被挡。
    if (dragging) {
      dragging = false
      if (aliveTimer) { clearInterval(aliveTimer); aliveTimer = null }
    }
  }

  /** 换形象 → 池子重置（E-04x：不得沿用上一套的洗牌顺序/历史） */
  function resetTapBag () {
    tapBag = []
    tapLast = -1
  }

  /**
   * shuffle-bag 抽一个（E-04x）：
   *  · 池洗牌后按序播完一轮再洗；
   *  · **新一轮首个 ≠ 上一轮末尾** → 相邻两次不重复；
   *  · 首次点击 = 洗牌后的第 1 个（**不固定从 happy 起**）。
   */
  function drawTap (): PetTapAsset | null {
    const pool = getTapPool(getAvatar(avatarId.value))
    if (!pool.length) return null
    if (!tapBag.length) {
      const bag = pool.map((_, i) => i)
      for (let i = bag.length - 1; i > 0; i--) {           // Fisher–Yates
        const j = Math.floor(Math.random() * (i + 1))
        const t = bag[i]; bag[i] = bag[j]; bag[j] = t
      }
      if (bag.length > 1 && bag[0] === tapLast) {          // 新一轮首个 ≠ 上一轮末尾
        const t = bag[0]; bag[0] = bag[bag.length - 1]; bag[bag.length - 1] = t
      }
      tapBag = bag
    }
    const idx = tapBag.shift() as number
    tapLast = idx
    return pool[idx]
  }

  /**
   * 点击互动：从池里抽下一个并立即开播（≤60ms，EX-10 / EX-34）。
   * 连点 = **抽下一个（不重播当前）** + `clearTimeout` 重置计时（E-04y / E-04z）；
   * `tapSeq++` 让 PetAvatar 重建节点 → 即使抽到同一套动效也从头播。
   */
  function playTap () {
    const tap = drawTap()
    if (!tap) return
    clearTapTimer()                    // 旧计时器必须先清（不得提前把新动作打回 ST1）
    activeTap.value = tap
    // ★ 用「存进 ref 后读出来的值」做身份对比：ref 会把对象包成 reactive 代理，
    //   `activeTap.value === tap`（Proxy 对原始对象）永远为 false → 定时器到点也清不掉。
    const mine = activeTap.value
    tapSeq.value += 1
    tapTimer = window.setTimeout(() => {
      tapTimer = null
      // 只清「当前仍是这一条」的动作：后起播的部位/说话动作（activeTap 已被覆盖）不能被它提前清掉
      if (activeTap.value === mine) activeTap.value = null
    }, tap.durationMs)
  }

  // ── 手势：3px 阈值（EX-10 / EX-11）──────────────────────────────────────────
  function onPointerDown (e: PointerEvent) {
    /* BUG-11：**菜单内的点击不交给宠物手势**。.pw-menu 在 .pw-root 里，pointerdown 会冒泡到
     * 根 → 下面的 C3 分支会立刻 `menu.close()`（退场动画 80ms 后菜单就被移除）→
     * 真人点击的点击时长往往 >80ms → 按钮在 click 之前消失 → click 永不触发 →
     * 菜单项「一个都不能用」。这里先按 target 拦截（PetMenu 上另加了 @pointerdown.stop 双保险）。 */
    const t = e.target as (HTMLElement & { closest?: (s: string) => Element | null }) | null
    if (t && typeof t.closest === 'function' && t.closest('.pw-menu')) return
    if (e.button !== 0 || !isVisible.value || dragging) return
    if (isMenuOpen()) { void menu?.close(); return }     // C3（EX-18）：点宠物只关菜单、**不播 ST2**
    downAt = { x: e.screenX, y: e.screenY }
    const el = e.currentTarget as HTMLElement | null
    try { el?.setPointerCapture?.(e.pointerId) } catch { /* 某些环境不支持：忽略 */ }
  }

  function onPointerMove (e: PointerEvent) {
    if (!isVisible.value) return
    if (!dragging) pingThrottled()                       // 快速路径：主进程立刻重算命中
    if (!downAt || dragging) return
    if (Math.hypot(e.screenX - downAt.x, e.screenY - downAt.y) < PET_CLICK_PX) return   // <3px：什么都不做
    dragging = true
    clearTapTimer()
    activeTap.value = null                               // 拖动起手 → 抽池动作立即结束（E-05 ≤1 帧）
    animState.value = 'st3'                              // E-05（≤1 帧）
    hideBubble(true)                                     // EX-19：拖动开始气泡立即消失
    getPetApi()?.dragStart()
    aliveTimer = window.setInterval(() => getPetApi()?.dragAlive(), 500)   // 心跳（主进程 2s 兜底）
  }

  async function onPointerUp (e: PointerEvent) {
    if (dragging) {
      dragging = false
      if (aliveTimer) { clearInterval(aliveTimer); aliveTimer = null }
      toIdle()                                           // 松手 → 直切 ST1（无空白帧）
      await getPetApi()?.dragEnd()                       // 落位 + 保存由主进程 finishDrag 完成
      void getPetApi()?.reportActivity({ type: 'interaction' })   // ⑦ 拖动结束（松手）→ 交互活跃（PS-3）
      downAt = null
      return
    }
    if (downAt && Math.hypot(e.screenX - downAt.x, e.screenY - downAt.y) < PET_CLICK_PX) {
      playTap()                                          // 单击：从点击动作池抽一个，同帧起播（EX-10 / E-04y）
    }
    downAt = null
  }

  /**
   * 右键（C2 / EX-17）：已开 → 关；未开 → 开。
   * SUG-R2-2：overlay 期「点菜单外」会先触发 C1 关闭，紧接着的 contextmenu 不得把菜单又弹回来
   * （观感「闪一下又回来」）→ 关闭后 250ms 内忽略 contextmenu。
   */
  function onContextMenu (e: MouseEvent) {
    e.preventDefault()
    if (!isVisible.value || !menu || dragging) return     // 拖动中右键忽略（EX-19）
    if (isMenuOpen()) void menu.close()
    else if (performance.now() - lastMenuCloseAt >= 250) void menu.open()
  }

  /** 点气泡（EX-02）：走**同一个池**抽一个 + 气泡立即消失 */
  function onBubbleAction (e: MouseEvent) {
    e.stopPropagation()
    playTap()
    hideBubble(true)
  }

  // ── perf 上报（V-15：隐藏态 0 通道可从主窗口读）────────────────────────────────
  let lastPing = 0
  function pingThrottled () {
    const now = performance.now()
    if (now - lastPing < 30) return
    lastPing = now
    getPetApi()?.pointerPing()
  }

  function runningCount () {
    const animations = typeof document.getAnimations === 'function'
      ? document.getAnimations().filter(a => a.playState === 'running').length
      : 0
    const videos = Array.from(document.querySelectorAll('video')).filter(v => !v.paused).length
    return { animations, videos }
  }

  function reportPerf () {
    const { animations, videos } = runningCount()
    getPetApi()?.reportPerf({ animations, videos, paused: !isVisible.value })
  }

  // ── 生命周期 ──────────────────────────────────────────────────────────────
  onMounted(async () => {
    const api = getPetApi()
    if (!api) return
    try {
      snap.value = await api.getState()
    } catch { /* 保持 emptySnapshot，页面会按默认渲染 */ }
    unsub = api.onState((s) => { snap.value = s })
    await nextTick()
    reportHit()
    reportPerf()
    api.windowReady()                                    // 主进程收到才 showInactive（防白闪）
    maybeShowBubble()
    // 动画通道数在状态切换后不是同一帧就稳定，补一次延时采样（V-15 观测用）
    perfTimer = window.setTimeout(() => reportPerf(), 400)
  })

  onUnmounted(() => {
    if (stopMenuWatch) { stopMenuWatch(); stopMenuWatch = null }
    unsub?.()
    unsub = null
    clearTapTimer()
    clearBubbleTimers()
    if (aliveTimer) { clearInterval(aliveTimer); aliveTimer = null }
    if (perfTimer) { clearTimeout(perfTimer); perfTimer = null }
    if (perfRecheckTimer) { clearTimeout(perfRecheckTimer); perfRecheckTimer = null }
    hideBubble(true)
  })

  /**
   * 等 DOM 更新 **+ 一次绘制** 后再上报 perf（BUG-09），但**隐藏方向不能等 rAF**。
   * 为什么：watch 默认 `flush:'pre'` → 回调跑在 Vue patch **之前**，读 `document.getAnimations()`
   * 拿到的是上一帧（隐藏报 1 / 恢复报 0）；改用 `flush:'post'` 后类已改完。
   * 但隐藏方向还有第二个坑（BUG-09 第 2 轮回归）：窗口 `hide()` 后 Chromium **不再派发 rAF**
   * → rAF 回调永远不来 → `debug.perf` 停在旧值（{animations:1, paused:false}，且 `at` 不刷新）。
   * 所以：**不可见 → 直接报**（此时 DOM 已 patch、`.is-stN` 已摘，getAnimations() 就是 0）；
   * **可见 → rAF 后再报 + 80ms setTimeout 兑底**（rAF 被节流也能报）。
   */
  let perfRecheckTimer: number | null = null
  function reportPerfAfterPaint () {
    void nextTick(() => {
      const fire = () => reportPerf()
      if (!isVisible.value || document.hidden) { fire(); return }
      if (typeof requestAnimationFrame === 'function') requestAnimationFrame(fire)
      else fire()
      if (perfRecheckTimer) clearTimeout(perfRecheckTimer)
      perfRecheckTimer = window.setTimeout(fire, 80)
    })
  }

  watch([avatarId, () => snap.value.settings.scale], () => {
    toIdle()                                             // EX-31：切形象/改尺寸立即回 ST1（取消进行中的 tap）
    resetTapBag()                                        // E-04x：换形象 → 池子重置
    void nextTick(() => { reportHit(); reportPerfAfterPaint() })
  })
  /* 形象变了 → 预加载新形象的**全量素材**（st1 + st3 + tap 池，04 §4.5 宠物窗口径） */
  watch(avatarId, (id) => { preloadAssets(preloadSrcs(getAvatar(id), 'window')) }, { immediate: true })
  // D-4：state 变化补一次上报（flush:'post' → 类名已改完再量）
  watch(animState, () => { void nextTick(() => reportHit()); reportPerfAfterPaint() }, { flush: 'post' })
  /* 点击池动作切换（开播 / 播完回 ST1）也要重算命中框（不同 tap 的 bboxBase 不同）并重报通道数 */
  watch(activeTap, () => { void nextTick(() => reportHit()); reportPerfAfterPaint() }, { flush: 'post' })
  /* 可见性切换：**必须在 DOM 更新后**报（BUG-09），否则隐藏报 1 / 恢复报 0 */
  watch(isVisible, (v) => {
    if (v) { reportHit() } else { toIdle(); hideBubble(true) }
    reportPerfAfterPaint()
  }, { flush: 'post' })
  watch(() => snap.value.settings.avatarId, () => { /* 形象切换由 avatarId computed 驱动 */ })

  return {
    snap,
    isVisible,
    avatarId,
    animState,
    activeTap,
    tapSeq,
    avatarSize,
    fitScale,
    stageRef,
    petStyle,
    bubbleVisible,
    bubbleLeaving,
    bubbleStyle,
    onPointerDown,
    onPointerMove,
    onPointerUp,
    onContextMenu,
    onBubbleAction,
    bindMenu,
    reportHit,
    setHintBox,
    setLayerBox,
    setLayerBubble,
    bubbleRectNow,
    // ── 第二版注入点（订阅在 PetWindowApp.onMounted，不在本文件）────────────
    microClass,
    frameState,
    setWalking,
    handlePartUp,
    playTalkAction,
    setTalkOpen: (fn: () => void) => { openTalk = fn },
    setExtraHit: (fn: (() => PetRect | null) | null) => { extraHitFn = fn; void nextTick(() => reportHit()) },
    behaviorStats,
    /** 仅 DEV_MODE 调试用（06 量命中区）：不得作为正式 API */
    __debug: {
      hitRects: () => [hitRect(), ...((bubbleVisible.value || layerBubble.value) ? [bubbleRect()] : [])],
      bboxLocal
    }
  }
}
