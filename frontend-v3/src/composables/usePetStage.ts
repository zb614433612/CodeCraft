/**
 * 桌宠舞台（S-9 真动画）—— 段切换 / 五部位点击 / 说话动作
 * ----------------------------------------------------------------------------
 * 为什么单开一个 composable：红线 17 要求 `usePetWindow.ts`「只接线、净增 ≤30 行且零删除」，
 * 舞台逻辑全部落在这里，`usePetWindow` 只做注入与转发（本文件改了，那文件一行不动）。
 *
 * ★ S-9 变化（05 §17.4）：
 *   · **微动作换帧下线**（`micro` / `microClass` / `av-blink` / `av-arm`）—— 眨眼与摆臂/踢脚由 `idle` 段帧动画承担
 *   · **走动帧交替下线**（`walkFrame` / 400ms 定时器）—— 走动由 `walk` 段自己循环
 *   · 舞台只管「**当前该播哪一段**」：`frameState` 返回段名（idle / walk / drag），tap 走 `activeTap`
 *   · `microClass` 恒为 ''（保留导出名只是为了 `usePetWindow` 的接线不改 —— 该文件受红线 17 约束）
 * ★ 命中判定仍在渲染进程（usePetPart），分母取 `idle` 首帧的 bboxBase；主进程 hitRects 不变。
 *
 * ★ S-10（动着节奏，`14-产品变更-动着节奏.md`）—— ST1 拆两子态：
 *   · **ST1-s 静止**（`frameState` 返 `'idle-still'`）—— 停 `idle` 第 1 帧，`paused` + `currentTime=0`，无 CSS 动画
 *   · **ST1-p 动一下**（`frameState` 返 `'idle'`）—— `play()` **1 段** `idle`（宠物窗 `loop=false`）→ 回静止
 *   节奏：静止期 random(4.0, 5.5)s（+ 1s 心跳量化 ⇒ 实测 [4.0, 6.5) ⊆ PA2-42 允许的 [3.5, 6.5]）
 *   → **复用 1s 心跳**（`usePetBehavior.onTick`），**不新增常驻定时器**；每次只播 1 段、不得连播。
 *   走动 / 点击 / 拖动 / 说话 / 菜单 / 输入框 / 值守卡片 / 隐藏 / 全屏 / reduced-motion → 不播，
 *   且接管结束后重新排 4~6s。
 */
import { computed, ref, watch, type ComputedRef, type Ref } from 'vue'
import { getAvatar, getTapPool, talkActionKeys, WALK_NATIVE_FACING } from '../utils/pet-avatars'
import type { PetAnimState, PetSegName, PetTapAsset } from '../utils/pet-avatars'
import type { PetRect } from '../utils/pet'
import { getPetApi, PET_IDLE_GAP_MIN_MS, PET_IDLE_GAP_MAX_MS, PET_ST2_MS } from '../utils/pet'
import { usePetPart } from './usePetPart'
import { usePetBehavior } from './usePetBehavior'
import { nextPreset } from './usePetTalk'

export interface PetStageDeps {
  isVisible: () => boolean
  avatarId: () => string
  animState: Ref<PetAnimState>
  activeTap: Ref<PetTapAsset | null>
  tapSeq: Ref<number>
  bboxLocal: ComputedRef<PetRect>
  /** 菜单 / 输入框 / 卡片 / 拖动 任一为真 → 不排走动 */
  isBusy: () => boolean
  getStageEl: () => HTMLElement | null
  onOpenTalk: () => void
}

/* ==================== ★ REQ-20261220-003：tap 起播探针（只读，仅验收用） ==================== */
/**
 * tap 起播日志（**只读探针**：业务代码不得调用、不改变正常路径行为）。
 * · 两处起播口都打点：`playPartAction`（部位动作 ST2 → `'part'`）、`playTalkAction`（说话动作 ST5 → `'talk'`）
 * · **PA-1 只看 `kind === 'part'` 的条目**（否则窗口内恰好来一条 onTalk 的 `'talk'` 会误伤）
 * · 环形保留最近 20 条
 */
const TAP_LOG_MAX = 20
const tapLogs: Array<{ at: number; kind: 'part' | 'talk'; key: string }> = []
function pushTapLog (kind: 'part' | 'talk', key: string): void {
  tapLogs.push({ at: Date.now(), kind, key })
  if (tapLogs.length > TAP_LOG_MAX) tapLogs.shift()
}
/** 探针：tap 起播日志（只读副本） */
export function petTapLog (): Array<{ at: number; kind: 'part' | 'talk'; key: string }> {
  return tapLogs.slice()
}

export function usePetStage (deps: PetStageDeps) {
  /** ★ 必须是 ref（BUG2-07）：一开始写成普通布尔，`frameState` 这个 computed 不会被重新求值
   *  → 走动期间一直输出 'idle'，永远切不到 walk 段（实测 24 次采样全是 idle-*.webm） */
  const walking = ref(false)
  let talkBag: string[] = []
  let talkLast = ''

  const parts = usePetPart({ getAvatarId: deps.avatarId, bboxLocal: () => deps.bboxLocal.value })

  /* ── 一次性动作（部位点击 / 说话）的统一起播 + **定时回收** ──────────────────
   * ★ 必须回收 activeTap：tap 段是 once（loop=false），播完若不把 activeTap 清回 null，
   *   `frameState` 会永远钉在 tap 段，`behavior.getBlocked()` / `stageBusy` 恒为 true
   *   → idle 自动动作（S-10）与走动（S-9）**永久失效**（点一下桌宠或说一句话之后就再也不动了）。
   *   定时器按该段真实时长（durationMs）到期清；只清「当前仍是这一条」的，避免把后起播的误清。
   */
  let tapRecycleTimer: number | null = null
  function clearTapRecycle (): void {
    if (tapRecycleTimer !== null) { window.clearTimeout(tapRecycleTimer); tapRecycleTimer = null }
  }
  function startOneShotTap (picked: PetTapAsset): void {
    clearTapRecycle()
    deps.activeTap.value = picked
    deps.tapSeq.value += 1
    // ★ 必须拿「存进 ref 之后读出来的那个值」做身份对比：Vue 的 ref 会把对象包成 reactive 代理，
    //   `activeTap.value` 读出来是 Proxy，与原始对象 `===` 永远不等 → 回收判断全失效
    //   （5.2.4/5.2.5 的定时回收就死在这行的 `=== picked` 上：定时器到点跑了但没清掉）。
    const mine = deps.activeTap.value
    const ms = picked.durationMs > 0 ? picked.durationMs : PET_ST2_MS
    tapRecycleTimer = window.setTimeout(() => {
      tapRecycleTimer = null
      if (deps.activeTap.value === mine) deps.activeTap.value = null
    }, ms)
  }

  /** 主进程告诉我们走动阶段（out/back/turn/done/aborted）—— 同时收 `dir`（+1 右 / -1 左） */
  let walkingSince = 0
  function setWalking (on: boolean) {
    if (on && !walking.value) walkingSince = Date.now()
    walking.value = on
    if (on) {
      clearTapRecycle()          // 走动接管：一次性动作被顶掉，旧回收定时器一并作废
      deps.activeTap.value = null
    }
  }

  // ★ BUG2-09：走动方向（来自 `pet:walkState.dir`）。素材原生朝左（WALK_NATIVE_FACING），
  //   所以「向右走（dir=+1）」必须镜像 `scaleX(-1)`，否则看着是倒退；撞边折返时主进程会发新 dir → 自然转身。
  const walkDir = ref(1)
  {
    const api = getPetApi()
    if (api) {
      api.onWalkState((p) => {
        if (typeof p.dir === 'number' && p.dir !== 0) walkDir.value = p.dir
      })
    }
  }
  /** 当前走动方向是否需要水平镜像 */
  const walkFlip = computed(() =>
    WALK_NATIVE_FACING === 'left' ? walkDir.value > 0 : walkDir.value < 0
  )

  /**
   * **段 A（同步判定，只判不做动作）** —— REQ-20261220-003（PC-1~PC-5 / B-1）。
   *
   * 原 `handlePartUp` 把「抽动作/起播」与「noteClick 判双击（判到就 onOpenTalk）」揉在一起 →
   * 每次 pointerup 都冒部位台词 + 播动作，双击开框时用户会看到「打开对话框却冒了点击文字」。
   * 现在拆成两段：**本函数只判**（不 pickAction / 不起播 / 不冒泡），动作交给 `playPartAction`。
   *
   * ★ 全仓**唯一** `noteClick` 调用点（V5-01）—— 不得在别处（含段 B）再调一次。
   * ★ 坐标基准与 `hitPartAt` 同一套（BUG2-06）：直接传 clientX/clientY（窗口本地 CSS px）。
   *
   * @returns part = 命中的部位（`isBusy` 被挡 → null）；dbl = 这一次是否构成双击
   */
  function judgePartUp (e: PointerEvent): { part: string | null; dbl: boolean } {
    if (deps.isBusy()) return { part: null, dbl: false }
    const part = parts.hitPart(e.clientX, e.clientY)
    // 判双击沿用同一份状态与阈值（PET_DOUBLE_CLICK_MS = 300）—— 判定条件一字不改
    const dbl = parts.noteClick(part, performance.now())
    return { part, dbl }
  }

  /** **段 B（延迟动作）**：抽动作 → 同帧起播（**不含 `noteClick`、不含 `reportInteraction`**） */
  function playPartAction (part: string | null): void {
    if (!part) return
    const key = parts.pickAction(part as Parameters<typeof parts.pickAction>[0])
    const picked = getTapPool(getAvatar(deps.avatarId())).find(t => t.key === key) || null
    if (picked) {
      startOneShotTap(picked)
      pushTapLog('part', picked.key)
    }
  }

  /**
   * ★ 对外导出名**仍叫 `handlePartUp`**：`usePetWindow.ts`（:132 解构、:492 返回）按这个名字转发 stage 的导出，
   *   而它**不在本轮 6 文件白名单内** → 用 `Object.assign` 把它变成「段 A 判定 + 挂在身上的段 B 动作」：
   *   ```ts
   *   const { part, dbl } = win.handlePartUp(e)     // 段 A（同步判定，不冒泡不起播）
   *   win.handlePartUp.playAction(part)            // 段 B（+300ms 后或直接调用）
   *   ```
   */
  const handlePartUp = Object.assign(judgePartUp, { playAction: playPartAction })

  /** 部位台词（气泡用）：抽该部位的下一句 */
  function pickLine (part: Parameters<typeof parts.pickLine>[0]): string {
    return parts.pickLine(part)
  }

  /** ST5 说话动作：从 talkActions 洗牌取 1 个 tap key 开播 */
  function playTalkAction () {
    const av = getAvatar(deps.avatarId())
    const pool = talkActionKeys(av)
    if (!pool.length) return
    if (!talkBag.length) {
      talkBag = pool.slice()
      if (talkBag.length > 1 && talkBag[0] === talkLast) talkBag.push(talkBag.shift() as string)
    }
    const key = talkBag.shift() as string
    talkLast = key
    const picked = getTapPool(av).find(t => t.key === key) || null
    if (picked) {
      startOneShotTap(picked)
      pushTapLog('talk', picked.key)          // 探针（SUG5-3）：ST5 说话动作 → kind='talk'
    }
  }

  /** 行为引擎（1s 心跳；排走动 + **S-10 的 ST1 节奏**；隐藏即停） */
  const behavior = usePetBehavior({
    isVisible: () => deps.isVisible(),
    getBlocked: () => deps.isBusy() || !!deps.activeTap.value || walking.value,
    onWalkDue: () => { void requestWalk() },
    onTick: (now, blocked) => {
      idleTick(now, blocked)
      // ★ BUG2-13：主动短句的**排期**（同一个 1s 心跳；不新增定时器）
      if (!blocked) void proactiveTick(now)
    }
  })

  // ── S-10 动着节奏：ST1-s（静止）⇄ ST1-p（动一下）────────────────────────────
  /** 正在播那一段 idle（= ST1-p）。**必须是 ref**（frameState 要能重算） */
  const idlePlaying = ref(false)
  /** 下次可起播的绝对时刻（= 上一次「回到静止」+ 静止期） */
  let nextIdleAt = 0
  /** 本段应结束的绝对时刻（= 起播 + idle 段时长） */
  let idleEndAt = 0

  function pickIdleGap (): number {
    return Math.round(PET_IDLE_GAP_MIN_MS + Math.random() * (PET_IDLE_GAP_MAX_MS - PET_IDLE_GAP_MIN_MS))
  }
  /** 该套 idle 段的真实时长（ms）—— 决定 ST1-p 持续多久（1.5~3.0s） */
  function idleDurationMs (): number {
    const d = getAvatar(deps.avatarId()).states.idle.durationMs
    return d > 0 ? d : 2000
  }
  /** 值守卡片 / 输入框 / 菜单 在屏 = 不播（DOM 查：输入框是**非响应式**的接管态，靠心跳拍才能发现） */
  function overlayOnScreen (): boolean {
    return typeof document !== 'undefined' && !!document.querySelector('.pw-watchcard, .pw-input-wrap, .pw-menu')
  }
  /** 进入 ST1-s：停播 + 重新排一个静止期（4~6s） */
  function armIdleStill (from?: number) {
    idlePlaying.value = false
    nextIdleAt = (from ?? Date.now()) + pickIdleGap()
  }
  /** 起播 1 段 idle（ST1-p） */
  function startIdleAnim (now: number) {
    const d = idleDurationMs()
    idlePlaying.value = true
    idleEndAt = now + d
    // ★ 静止期从「回到静止」（= idleEndAt）起算 → 量的是【静止期】长度（14 §2.2 唯一口径）
    nextIdleAt = idleEndAt + pickIdleGap()
  }
  /** 1s 心跳里的 ST1 判定（不新增定时器） */
  function idleTick (now: number, blocked: boolean) {
    // ★ BUG2-23：走动看门狗。主进程 WALK_MAX_MS=20s 必结束走动并推终态（done/aborted）；
    //   若 25s 还没收到终态（事件丢失等）→ 自行解除 walking，避免永久 blocked。
    if (walking.value && now - walkingSince > 25000) setWalking(false)
    // 被接管（走动 / 拖动 / 点击动作 / 菜单 / 输入框 / 值守卡片）→ 停播 + 静止期重排（PA2-44 走动后重排、PA2-45 不播）
    if (blocked || overlayOnScreen()) {
      idlePlaying.value = false
      nextIdleAt = now + pickIdleGap()
      return
    }
    if (idlePlaying.value) {
      // 段已到长度 → 回静止（视频本身由 <video> 的 ended / 本层 paused 停在第 1 帧）
      if (now >= idleEndAt) {
        idlePlaying.value = false
        // 若这一拍来得很晚（中途被非响应式接管插队）→ 以「现在」为静止起点重排
        if (now - idleEndAt > 1500) nextIdleAt = now + pickIdleGap()
      }
      return
    }
    if (now >= nextIdleAt) startIdleAnim(now)
  }

  // ── 主动短句（★ BUG2-13 / 01 §7）—— 之前**根本没有排期**（只有 /pet 页手动按钮）───────
  //   配额与频控全在主进程 `proactiveGate()`（首 60s / 每小时 ≤6 / 距上次 ≥10min / 无交互 ≥5min）——
  //   这里只负责「到点去问一问」：复用 S-10 的 1s 心跳，**不新增常驻定时器**。
  const PROACTIVE_GATE_RETRY_MS = 60 * 1000          // 闸门没放行时：下一次再看的时间
  const PROACTIVE_AFTER_SEND_MS = 11 * 60 * 1000     // 说成一次之后至少等这么久（成功/降级都算，防 1s 一次地打 LLM）
  /** ★ BUG2-20：**发送失败**（ok:false，如 token 未推 / UPSTREAM）→ 短退避 60s 重试，
   *   不能按「已经说过一次」推 11 分钟 → 否则条件恢复（补 token）后也要干等 11min */
  const PROACTIVE_FAIL_RETRY_MS = 60 * 1000
  let nextProactiveAt = 0
  let proactiveBusy = false

  async function proactiveTick (now: number) {
    if (proactiveBusy || now < nextProactiveAt) return
    const api = getPetApi()
    if (!api) return
    try {
      const st = await api.getState()
      if (!st || !st.settings) return
      // 开关（/pet 里可关）：主动短句开关 或 LLM 开关关了 → 不排
      // ★ REQ-20261220-001（D-7）：也要退避 60s，不能每拍（1s）空转一次 getState
      if (st.settings.petProactiveEnabled === false || st.settings.petLlmEnabled === false) {
        nextProactiveAt = now + PROACTIVE_GATE_RETRY_MS
        return
      }
      const gate = await api.proactiveGate()
      if (!gate || !gate.allow) { nextProactiveAt = now + PROACTIVE_GATE_RETRY_MS; return }
      proactiveBusy = true
      const line = nextPreset()
      const r = await api.chatSend({ text: line, scene: 'proactive' })
      if (r && r.ok) {
        // 说成了（含降级占位）→ 长退避（主进程的 lastBubbleAt / 配额仍生效）
        nextProactiveAt = now + PROACTIVE_AFTER_SEND_MS
        // 说话时同步做动作（AC-7）；气泡由 PetWindowApp 的 onTalk 订阅冒（含降级占位）
        playTalkAction()
      } else {
        // ★ BUG2-20：发送失败 → **短退避**（60s 后再试，不推 11 分钟）
        nextProactiveAt = now + PROACTIVE_FAIL_RETRY_MS
      }
    } catch {
      nextProactiveAt = now + PROACTIVE_GATE_RETRY_MS
    } finally {
      proactiveBusy = false
    }
  }

  /** 任何「接管态」（走动 / 拖动 / 点击动作 / 菜单 / 输入框）进出 → ST1 节奏重排 */
  const stageBusy = computed(() => walking.value || deps.animState.value === 'st3' || !!deps.activeTap.value || deps.isBusy())
  watch(stageBusy, () => { armIdleStill() }, { immediate: true })
  // 首次显示 / 从隐藏回来：也重新排一个静止期（「先静止 4~6s 再动」）
  watch(() => deps.isVisible(), (v) => { if (v) armIdleStill() })
  // 换形象 → 新 idle 段时长不同，回静止重排
  watch(() => deps.avatarId(), () => armIdleStill())

  async function requestWalk () {
    const api = getPetApi()
    if (!api || walking.value || deps.isBusy() || !deps.isVisible()) return
    const r = await api.walkStart({ distancePx: Math.round(80 + Math.random() * 240) })
    if (r.ok) setWalking(true)
  }

  /**
   * 当前该播哪一段：走动 → `walk`；其余跟 `animState`（`st1` 待机 → `idle`、`st3` 拖动 → `drag`）。
   * ★ 名字仍叫 `frameState`（usePetWindow 的接线不改），值域从「帧名」变成「**段名**」。
   * ★ BUG2-07：`walking` 改成 ref 后，这里才会真的从 idle 切到 walk（S-9 第一版是普通布尔 → 永远 idle）。
   */
  const frameState = computed<PetSegName>(() => {
    // ★ BUG2-09：走动时按方向决定要不要镜像（'walk-flip' = walk + scaleX(-1)）
    if (walking.value) return walkFlip.value ? 'walk-flip' : 'walk'
    if (deps.animState.value === 'st3') return 'drag'
    // ★ S-10：待机拆两子态 —— ST1-p 播（'idle'）/ ST1-s 静止（'idle-still'，PetAvatar 会当成 paused）
    return idlePlaying.value ? 'idle' : 'idle-still'
  })

  /** S-9：不再有 CSS 微动作类 → 恒为空串（保留导出名，免得动 usePetWindow） */
  const microClass = computed(() => '')

  watch(() => deps.isVisible(), (v) => { if (v) behavior.start(); else behavior.stop() }, { immediate: true })

  return {
    microClass, walking, frameState,
    setWalking, handlePartUp, pickLine, playTalkAction,
    behaviorStats: () => behavior.stats(),
    behaviorStart: () => behavior.start(),
    behaviorStop: () => behavior.stop()
  }
}
