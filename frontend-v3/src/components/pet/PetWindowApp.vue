<!--
  桌宠悬浮窗根组件：只做胶水与布局绑定
  ----------------------------------------------------------------------------
  第二版新增（都在这里接线，composable 保持"只提供状态与函数"）：
    · 订阅 onWalkState / onTalk（walking 标志、说话动作）—— 订阅属于根组件生命周期，不进几何 composable
    · 气泡层 / 输入框 / 值守卡片 三个浮层；z 序：本体 5~6 < 气泡 20 < 卡片 28 < 输入 32 < 菜单 40
    · 挂载时把 token 推给主进程（主进程只存内存），并把 usePetTalk 的 openInput 注入给舞台双击
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref, computed, watch as vueWatch, nextTick } from 'vue'
import PetAvatar from './PetAvatar.vue'
import PetMenu from './PetMenu.vue'
import PetBubbleLayer, { type BubbleItem } from './PetBubbleLayer.vue'
import PetInputBox from './PetInputBox.vue'
import PetWatchCard from './PetWatchCard.vue'
import { usePetWindow } from '../../composables/usePetWindow'
import { usePetMenu } from '../../composables/usePetMenu'
import { usePetTalk, intentOf, nextPreset } from '../../composables/usePetTalk'
import { usePetWatch } from '../../composables/usePetWatch'
import { getPetApi, PET_PART_LINE_MS, PET_REPLY_MS, PET_DOUBLE_CLICK_MS, bubbleNeedsWrap } from '../../utils/pet'
import { buildReportLines, failLine, failCodeOf, shouldExplain } from '../../utils/pet-report'
import { petTapLog } from '../../composables/usePetStage'
import { readStoredTokenFresh } from '../../utils/http-client'
import { getAvatar, resolveLines } from '../../utils/pet-avatars'
import { hitPartAt } from '../../composables/usePetPart'

const win = usePetWindow()
const menu = usePetMenu({
  getStatus: () => win.snap.value.status,
  getAvatarId: () => win.avatarId.value
})
win.bindMenu(menu)

const talk = usePetTalk()
// ★ BUG2-18：把主进程权威可见态交给 usePetWatch —— 它的 1s 倒计时时钟只在「卡片在屏且窗可见」时跑
const watch = usePetWatch({ isVisible: () => win.isVisible.value })

const {
  snap, isVisible, avatarId, animState, activeTap, tapSeq, avatarSize, petStyle,
  bubbleVisible, bubbleLeaving, bubbleStyle,
  bubbleRectNow, setHintBox, setLayerBox, setLayerBubble,
  stageRef, onPointerDown, onPointerMove, onPointerUp, onContextMenu, onBubbleAction,
  microClass, frameState, setWalking, handlePartUp, playTalkAction, setTalkOpen
} = win
const { menuVisible, menuPreparing, menuLeaving, menuStyle, onPick, onOverlayClick } = menu

// ── 气泡（第二版：4 类，排队最多 1 条）─────────────────────────────────────────
const bubbles = ref<BubbleItem[]>([])
let bubbleSeq = 0
// ★ REQ-20261220-003 探针（**只读**，业务代码不得调用）：气泡日志环形 20 + 输入框成功打开计数（PA-1 口径）
const BUBBLE_LOG_MAX = 20
const bubbleLogs: Array<{ kind: BubbleItem['kind']; lines: string[]; at: number; ttl: number }> = []
let inputOpenCountValue = 0
/** 交互活跃上报（PS-3）：只写时间戳、幂等（同一动作多次上报无害） */
function reportInteraction () {
  void getPetApi()?.reportActivity({ type: 'interaction' })
}
function pushBubble (kind: BubbleItem['kind'], lines: string[], ttl: number) {
  // 值守卡片在屏时，其它气泡最多排 1 条（02 §6.5 排队规则）
  if (kind !== 'watch' && watch.cardVisible.value) bubbles.value = []
  bubbles.value = bubbles.value.slice(-1)
  // 单行 part-line 放不下 → 折行分支（同步判定，气泡一次就渲染在正确分支）
  const wrap = kind === 'part-line' && lines.length === 1 && bubbleNeedsWrap(lines[0])
  const item: BubbleItem = { id: ++bubbleSeq, kind, lines, ttl, at: Date.now(), wrap }
  bubbles.value.push(item)
  window.setTimeout(() => { bubbles.value = bubbles.value.filter(b => b.id !== item.id) }, ttl)
  void getPetApi()?.reportActivity({ type: 'bubble' })   // B：任一气泡经 pushBubble 入列（PS-4）
  // 探针（REQ-20261220-003 §2.5，只读）：记一条气泡日志（环形 20）—— 不改变 pushBubble 任何行为
  bubbleLogs.push({ kind, lines: lines.slice(), at: item.at, ttl })
  if (bubbleLogs.length > BUBBLE_LOG_MAX) bubbleLogs.shift()
}
function dismissBubble (id: number) { bubbles.value = bubbles.value.filter(b => b.id !== id) }

// 气泡层实测（PB-13）：PetBubbleLayer 的 @resize → usePetWindow 的 layerBox 来源
function onBubbleResize (box: { w: number; h: number; kind: BubbleItem['kind'] }) {
  setLayerBox(box)
}
/** 首次提示气泡实测（hintBox 来源）：用 offsetWidth/offsetHeight（不用 getBoundingClientRect —— scale(.96) 动画） */
const hintBubbleRef = ref<HTMLElement | null>(null)
vueWatch(bubbleVisible, (v) => {
  void nextTick(() => {
    const el = hintBubbleRef.value
    if (v && el) setHintBox({ w: el.offsetWidth, h: el.offsetHeight, kind: 'hint' })
    else setHintBox(null)                                // 只在它自己隐藏时清（**不得**碰 layerBox）
  })
})
/** layerBubble 的唯一置/复位出口（05 §2.4 调用点）：气泡层空 ⇔ bubbles 长度 0 */
vueWatch(() => bubbles.value.length, (n) => { setLayerBubble(n > 0) }, { flush: 'post' })

// ── 输入框（入口 A）───────────────────────────────────────────────────────────
const inputRect = ref<{ x: number; y: number; w: number; h: number } | null>(null)

/**
 * 值守卡片矩形（BUG2-03）：宠物窗只有 160px 宽（md 档），卡片写死 240/266px 会被窗口裁掉，
 * × 与按钮直接跑出窗外、范围名被截断。现改成**贴窗口内边距的自适应矩形**（152 × 约 h*0.72），
 * 并把这个矩形用 setExtraHit 报进命中集（否则窗口穿透，卡片上的按钮依然点不到）。
 */
const cardRect = computed(() => ({
  x: 4,
  y: 4,
  w: Math.max(120, Math.round(snap.value.effective.winW) - 8),
  h: Math.max(120, Math.round(snap.value.effective.height * 0.72))
}))

/**
 * 命中用的卡片矩形（BUG2-03 复核）：**整窗**（0,0,winW,height）。
 * 为什么不再用 cardRect：08 第 3 轮实测「真鼠标点卡片按钮不触发、hitRects 里只有本体矩形」——
 * 用整窗矩形把「卡片区域到底有没有被算进命中」这个不确定因素彻底消掉：
 * 卡片在屏期间整窗可点（卡片本就是模态控件），收起后 extraHit 变 null，穿透立即恢复。
 */
const hitCardRect = computed(() => ({
  x: 0,
  y: 0,
  w: Math.max(120, Math.round(snap.value.effective.winW)),
  h: Math.max(120, Math.round(snap.value.effective.height))
}))

/** 菜单项分流（PC-4 / PC-7，先关菜单再执行）：talk / watchStart / watchStop 走既有唯一出口，不复制逻辑 */
async function onMenuPick (key: string) {
  reportInteraction()                                     // ⑤-b 选中任一项（8 个 key 统一 1 次）
  if (key === 'talk') {
    await menu.close(true)                                // ① 立即关菜单（不播 80ms 退场）
    await openInput()                                     // ② 既有唯一 openInput
    return
  }
  if (key === 'watchStart') {
    await menu.close(true)                                // ① 立即关菜单
    void askWatchConfirm()                                // ② 与「说话命中值守意图」同一条路：取范围 → 确认卡
    return
  }
  if (key === 'watchStop') {
    await menu.close(true)                                // ①
    await watch.stop()                                    // ② 既有唯一结束值守路径（api.watchStop）
    return                                                // ③ 汇报气泡由既有 watcher 产生，不新增第二条
  }
  try {
    await onPick(key)                                     // 其余 5 项：usePetMenu.onPick 既有实现
  } catch { /* 主进程已把失败变成返回值；这里只兜 IPC 异常 */ }
}

async function openInput () {
  const api = getPetApi()
  if (!api) return
  if (!snap.value.settings.petLlmEnabled) {
    pushBubble('part-line', ['跟我说话已关闭，可在「桌宠」页开启'], 3500)
    return
  }
  const r = await api.inputOpen()
  if (!r.ok) return
  if (r.inputSupported === false) {
    // 降级路径（D2-12）：不打开输入框，改去 /pet 页说话
    void api.openMain('/pet')
    pushBubble('part-line', ['在桌宠页跟我说话'], 3500)
    return
  }
  reportInteraction()                                     // ⑥ 输入框真的打开了（含右键 talk / 双击 / focusChatInput）
  cancelPendingPart()                                     // 挂起项清理时点④：输入框开（REQ-20261220-003）
  inputOpenCountValue += 1                                // 探针（PA-1 口径）：输入框成功打开次数
  inputRect.value = r.input
}
async function closeInput () {
  const api = getPetApi()
  inputRect.value = null
  if (api) await api.inputClose()
}
async function sendFromInput (text: string) {
  await closeInput()                     // 发送即收起（01 §4.3 步 5）
  const it = intentOf(text)
  if (it === 'watchStart') { await askWatchConfirm(); return }
  if (it === 'watchStop' || it === 'report') {
    // REQ-20261220-003（PC-11~PC-13）：active 判定优先用既有实例（桌宠窗启动即 bind）；
    //   `watch.value == null`（桌宠窗重启 / 实例晚挂）时**一次只读兑底**（只读、不改状态、不调 LLM）
    let active = !!(watch.watch.value && watch.watch.value.active)
    if (watch.watch.value == null) {
      const api = getPetApi()
      if (api) {
        try {
          const s0 = await api.watchReport()
          active = !!(s0 && s0.watch && s0.watch.active)
        } catch { /* 只读失败按未值守处理（不抛） */ }
      }
    }
    if (!active) { pushBubble('part-line', ['现在没在值守'], 4000); return }   // PC-13：不调 watchStop / 不调 LLM
    if (it === 'watchStop') { await watch.stop(); return }   // PC-11：**只走 watch.stop()**（汇报由既有 watcher 出，本条不再 push）
    void pushReportBubble(); return                          // PC-12：**只调 pushReportBubble()**（内部已含 watch.report()）
  }
  const r = await talk.send(text, 'chat')
  if (r.ok === true) reportInteraction()   // ③ 发送成功（含 degraded）——只放在用户入口，不放 api.chatSend 出口
  if (!r.ok || r.degraded) {
    // REQ-20261220-003（PC-6~PC-8）：预设句照旧 + **同一个 reply 气泡的第二行**给可读原因（**1 条气泡**）
    const code = failCodeOf(r)
    pushBubble('reply', shouldExplain(code) ? [nextPreset(), failLine(code)] : [nextPreset()], PET_REPLY_MS)
  }
}

/**
 * BUG2-02 修复（PM 裁定：补确认卡流程）：文本入口命中值守意图 → **先出「进入确认卡」**，
 * 此时仍为 W0（不调 pet:watchStart、不写任何值守状态），点「开始值守」才真正进入（见 confirmStartWatch）。
 * scope 取服务端 pet:getWatchScopes（它同时是归属白名单）；一个运行中会话都没有 → 不出卡，只冒一句（01 §4.4.1）。
 */
async function askWatchConfirm () {
  const api = getPetApi()
  if (!api) return
  const r = await api.getWatchScopes()
  // ★ 拉取失败（未登录 / 超时 / 后端没起）不得报成「没有在跑的任务」——
  //   以前两种都走同一句气泡，明明有任务在跑也会被说成没任务
  if (!r || r.ok !== true) {
    pushBubble('part-line', ['值守范围拉取失败，请稍后再试'], 4000)
    return
  }
  const list = r.scopes || []
  if (!list.length) {
    pushBubble('part-line', ['现在没有在跑的任务，等有任务再说一声'], 4000)
    return
  }
  const durationMin = snap.value.settings.watchDefaultDurationMin || 30
  watch.openConfirm(list.map(s => s.conversationId), list.map(s => s.title), durationMin)
}

/** 确认卡点「开始值守」→ 真正的 pet:watchStart（此时才进 W1/回执卡） */
async function confirmStartWatch () {
  try {
    const r = await watch.confirmStart()
    if (r.ok) return
    const err = (r as { error?: string }).error
    pushBubble('watch', [err === 'SCOPE_INVALID' ? '范围已失效，请再说一次' : '没能开始值守，请稍后再试'], 4000)
  } catch (e) {
    // BUG2-04：IPC 可能抛（例如参数不可克隆）—— 绝不能只留一个 unhandledrejection 而没有任何提示
    console.warn('[pet] confirmStartWatch failed', e)
    pushBubble('watch', ['没能开始值守，请稍后再试'], 4000)
  }
}

/** 值守卡片动作分流：确认态下 cancel = 放弃确认；否则 cancel = 收起 60 秒 */
function onWatchAction (act: string) {
  if (act === 'start') { void confirmStartWatch(); return }
  if (act === 'cancel') {
    if (watch.confirm.value) watch.cancelConfirm()
    else watch.dismissCard()
    return
  }
  if (act === 'stop') { void watch.stop(); return }
  if (act === 'pause') { void watch.pause(); return }
  if (act === 'resume') { void watch.resume(); return }
  if (act === 'report') { void pushReportBubble(); return }
  const pr = watch.watch.value?.pendingReview
  if (act === 'reject' && pr) {
    // ★ REQ-20261220-002（PC-5 #6）：reject 失败不得静默丢弃 → 冒一条 watch 提示气泡（非汇报气泡）
    void Promise.resolve(watch.reject(pr.uuid))
      .then((r) => { if (r && r.ok === false) pushBubble('watch', ['没能拒绝这条，请到会话页处理'], 4000) })
      .catch(() => {})
  }
}
setTalkOpen(() => { void openInput() })

/* ==================== ★ REQ-20261220-002：桌宠窗 token 兜底（PC-4） ==================== */
/**
 * 把当前登录 token 幂等推给主进程（**只兜底**）。
 * · 口径 = http-client 的 `readStoredTokenFresh()`（含经典版 `user` 兑底 / 判废标记）—— 不再裸读 localStorage；
 * · **读到非空才推；读到空不推、不清**（空值由主窗权威推，PC-4）；
 * · `setAuthToken` 幂等，重复推无副作用。
 */
function refillPetAuthIfAny (): void {
  const t = readStoredTokenFresh()
  if (t) void getPetApi()?.setAuthToken(t)
}

/** 挂/卸 window 或 document 事件（与本组件生命周期一致，onUnmounted 统一注销） */
function addWinListener (type: string, fn: () => void): () => void {
  const target: EventTarget = type === 'visibilitychange' ? document : window
  target.addEventListener(type, fn)
  return () => target.removeEventListener(type, fn)
}

// ── 汇报气泡（★ BUG2-16 / TC2-097 / PA2-20 / UX2-AC40）────────────────────────
// 汇报模板 `buildReportLines` / `resultTextOf` 已抽到 `utils/pet-report.ts`（REQ-20261220-003 · PC-15，
// 与 `/pet` 对话框共用同一份 → **文案一字不改**）；本文件只留调用。
async function pushReportBubble () {
  const r = await watch.report() as unknown as { ok?: boolean; records?: Array<Record<string, unknown>> } | undefined
  const recs = (r && Array.isArray(r.records)) ? r.records : []
  const n = watch.watch.value ? watch.watch.value.autoApprovedCount : recs.filter(x => x.result === 'approved').length
  pushBubble('watch', buildReportLines(recs, n), PET_REPLY_MS)
}
/** 值守结束（到期 / 手动 / 隐藏）→ 也冒一条汇报（TC2-098 ①、TC2-099） */
vueWatch(
  () => [watch.watch.value ? watch.watch.value.active : false, watch.watch.value ? watch.watch.value.endedBy : null] as [boolean, string | null],
  ([a, e], [pa]) => {
    if (pa && !a && e) void pushReportBubble()
  }
)

// ── 部位台词（08 观察 3：以前这里只有一个没接线的占位）────────────────────────
// 现在：`handlePartUp(e)` 返回命中的部位 → 从该部位台词池里抽一句冒 3.5s 气泡（归 ST2，不计 ST5）。
/** 抽一句该部位的台词（`resolveLines` 把 sources 里的 'L:<part>:<idx>' 引用键展开成文案） */
function lineOfPart (part: string): string {
  const av = getAvatar(win.avatarId.value)
  const pool = resolveLines(av, part as never)
  if (!pool.length) return '嗯？'
  return pool[Math.floor(Math.random() * pool.length)]
}

// ── 手指/鼠标：把 click 转成部位点击（位移 <3px 才算点击，v1 口径不变）──────────
let downPt: { x: number; y: number } | null = null
/** 卡片 / 输入框内的点击**不交给宠物手势**（BUG2-03 复核）：
 *  否则真鼠标点卡片按钮时会先跑一遍「点宠物」逻辑（playTap / 部位反应 / hideBubble），
 *  按钮还没收到 click 就可能被动画/重绘抢掉。用 closest 按 target 拦截，与菜单的 BUG-11 修法一致。 */
function inOverlayUi (e: Event): boolean {
  const t = e.target as (HTMLElement & { closest?: (s: string) => Element | null }) | null
  return !!t && typeof t.closest === 'function' && !!t.closest('.pw-watchcard, .pw-input-wrap')
}
function onWinDown (e: PointerEvent) {
  if (inOverlayUi(e)) return
  downPt = { x: e.screenX, y: e.screenY }
  onPointerDown(e)
}
async function onWinUp (e: PointerEvent) {
  if (inOverlayUi(e)) { downPt = null; return }
  const d = downPt
  downPt = null
  await onPointerUp(e)
  if (!d) return
  if (Math.hypot(e.screenX - d.x, e.screenY - d.y) >= 3) return
  if (win.animState.value === 'st3') return
  // ★ BUG-01（PM Q6 / 09 缺陷单方案 B 的段 A 写法）：**值守卡片在屏 → 视同 isBusy 早退**
  //   （不冒 part-line / 不播 tap / 不报 interaction / 不开框；**在 handlePartUp 之前** return → 不调 noteClick，不污染双击状态）
  //   卡片收起后行为自动恢复。注：**未把 cardVisible 写进 usePetWindow.isBusy()** —— 那会连带改
  //   stageBusy（ST1 idle 暂停）/ behavior.getBlocked（不走动 + proactiveTick 不跑）三条既有已验收行为，超出本单范围（06 §8）。
  if (watch.cardVisible.value) return
  // ── 段 A（**同步判定**，REQ-20261220-003 · PC-1~PC-4）：不冒气泡、不起播 tap ─────────────
  const { part, dbl } = handlePartUp(e)                  // = usePetStage 的 judgePartUp（**唯一 noteClick 调用点**）
  if (!part) return                                      // ★ 守卫①：未命中/被挡 → 不挂起、不冒、不上报
  reportInteraction()                                    // ★ 守卫②：仅 part != null，且**在 if (dbl) 之前**（双击也算一次交互）
  if (dbl) { cancelPendingPart(); await openInput(); return }   // 双击：取消挂起 + 开框（每链只 1 次，不冒台词/不播 tap）
  const item: PendingPart = { part, timerId: 0, canceled: false }
  item.timerId = window.setTimeout(() => runPendingPart(item), PART_DELAY_MS)
  pendingParts.add(item)                                 // 按击独立：**新一击不取消旧挂起项**（PC-4-2）
}

/* ── 延迟判决（REQ-20261220-003 · PC-1~PC-5）：段 A 同步判定 → 段 B +300ms 动作 ───────────── */
/** 挂起项：按击独立；`canceled` 只被 `cancelPendingPart()` 的 6 个时点置真 */
interface PendingPart { part: string; timerId: number; canceled: boolean }
const pendingParts = new Set<PendingPart>()
/** 300ms：沿用 `PET_DOUBLE_CLICK_MS`（PC-1：写死、不可配） */
const PART_DELAY_MS = PET_DOUBLE_CLICK_MS

/** 清掉所有挂起项（**6 个时点**：双击命中 / 进 ST3 / 菜单开 / 输入框开 / 桌宠隐藏 / 组件卸载） */
function cancelPendingPart (): void {
  for (const it of pendingParts) {
    it.canceled = true
    window.clearTimeout(it.timerId)
  }
  pendingParts.clear()
}

/** 段 B（+300ms）：起播部位动作 + 冒该部位台词（**不调 noteClick、不 reportInteraction**） */
function runPendingPart (it: PendingPart): void {
  pendingParts.delete(it)
  if (it.canceled) return                                // 只认 cancelPendingPart()；不是「被新一击顶掉」
  if (!it.part) return                                   // ★ 守卫③（保留原 `if (part)` 守卫语义）
  handlePartUp.playAction(it.part)                       // = usePetStage 的 playPartAction（pickAction + activeTap/tapSeq）
  pushBubble('part-line', [lineOfPart(it.part)], PET_PART_LINE_MS)
}

// ── 订阅与生命周期（订阅放在根组件，符合"订阅属于生命周期"的职责划分）──────────
const offs: Array<() => void> = []
onMounted(() => {
  const api = getPetApi()
  const w = window as unknown as { __petDebug?: unknown }
  // ★ 让调试函数**如实**反映上报内容（BUG2-03 复核：上一轮它只回本体矩形，导致看不出 卡片矩是否已报）
  w.__petDebug = {
    ...win.__debug,
    hitRects: () => [...win.__debug.hitRects(), ...(watch.cardVisible.value ? [hitCardRect.value] : [])],
    /** 08 观察 3：补上「五部位命中」探针（与真实判定同一实现 hitPartAt；坐标 = 宠物窗本地 CSS px） */
    hitPart: (x: number, y: number) => {
      const raw = win.__debug.bboxLocal as unknown as { value?: { x: number; y: number; w: number; h: number } }
      const b = raw && raw.value ? raw.value : (raw as unknown as { x: number; y: number; w: number; h: number })
      return hitPartAt(win.avatarId.value, b, x, y)
    },
    /**
     * ★ S-10（动着节奏）：ST1 两子态探针 —— 07/08 拿它找 **ST1-p 起播点**（反作弊时机 = 起播后 0.4s 起取 1.0s 窗），
     * 也拿来对账「静止期 4~6s」「每次只播 1 段」与「该不动的场合不动」。
     *   state: 'idle-still'（ST1-s）/ 'idle'（ST1-p）/ 'walk' / 'drag'；playing = 当前是否在播 idle 段
     */
    idle: () => ({ state: frameState.value, playing: frameState.value === 'idle' }),
    /** ★ REQ-20261220-003 探针（**只读**）：气泡日志（环形 20，PA-1/PA-2/PA-4/PA-5 判据） */
    bubbleLog: () => bubbleLogs.map(b => ({ kind: b.kind, lines: b.lines.slice(), at: b.at, ttl: b.ttl })),
    /** ★ REQ-20261220-003 探针（**只读**）：tap 起播日志（`kind: 'part' | 'talk'`；**PA-1 只看 `kind === 'part'`**） */
    tapLog: () => petTapLog(),
    /** ★ REQ-20261220-003 探针（**只读**）：输入框成功打开次数（PA-1 口径；替选 = 主进程日志 pet:inputOpen） */
    inputOpenCount: () => inputOpenCountValue,
    /**
     * ★ REQ-20261220-001（PM 追加裁定 Q-8）：**仅调试 / 验收探针** —— 实机造 2 行 / 4 行折行气泡用
     *   （活体里 `part-line` 文案最长 13 字、LLM 回复非确定 → AC-8 / AC-9 原本无法实机留证）。
     *   · 直接复用产品路径同一个 `pushBubble`（不新增第二条冒泡逻辑，**不改变正常路径行为**）
     *   · **不得被业务代码调用、不得当产品 API**（与 hitRects / hitPart / idle / bboxLocal 同性质）
     *   · 参数兜底：kind 缺省 'part-line'；lines 缺省 ['…']；ttl 缺省按该 kind 的既有默认时长
     *     （part-line 3500ms）；reply / proactive / watch 6000ms）
     *   · 例：`__petDebug.pushBubble('part-line', ['<60 字长句>'])` → 走 §2.3④ 的 wrap 判定
     */
    pushBubble: (kind?: BubbleItem['kind'], lines?: string[], ttl?: number) => {
      const k = kind || 'part-line'
      const ls = Array.isArray(lines) && lines.length ? lines.map(String) : ['…']
      const t = typeof ttl === 'number' && ttl > 0 ? ttl : (k === 'part-line' ? PET_PART_LINE_MS : PET_REPLY_MS)
      pushBubble(k, ls, t)
    }
  }
  void snap
  watch.bind()
  if (!api) return
  // ★ REQ-20261220-002：token 统一走 http-client 的同一口径（含经典版兑底 / 判废标记），不再裸读 localStorage。
  //   PC-4 —— 桌宠窗**只做兜底**：读到非空即幂等推；**读到空不推、不清**（空值由主窗权威推）
  refillPetAuthIfAny()
  offs.push(addWinListener('visibilitychange', () => { if (!document.hidden) refillPetAuthIfAny() }))
  offs.push(addWinListener('focus', refillPetAuthIfAny))
  offs.push(api.onWalkState(({ phase }) => {
    setWalking(phase === 'out' || phase === 'back' || phase === 'turn')
  }))
  offs.push(api.onTalk(({ kind, text }) => {
    pushBubble(kind === 'proactive' ? 'proactive' : 'reply', [text], PET_REPLY_MS)
    playTalkAction()
  }))
  offs.push(api.focusChatInput(() => { void openInput() }))
  // 值守卡片在屏时把它的矩形报进命中集（BUG2-03：否则 160 窗口外/命中区外的按钮点不到）
  win.setExtraHit(() => (watch.cardVisible.value ? hitCardRect.value : null))
})

// 卡片显示/消失 → 重报命中矩形；显示时**另外直发一次**（不依赖 extraHitFn 是否已接上）
vueWatch(() => watch.cardVisible.value, (v) => {
  if (v) cancelPendingPart()               // ★ BUG-01（Q6）：卡片一在屏就清挂起项 —— 防「300ms 窗口内到点冒泡/tap」（与六时点同语义的收口）
  const api = getPetApi()
  if (v && api) {
    api.setHitRects({ rects: [win.__debug.hitRects()[0], hitCardRect.value], mode: 'pet' })
  }
  win.reportHit()
  console.log('[pet-window] 卡片命中区重报 visible=' + v + ' hitCard=' + JSON.stringify(v ? hitCardRect.value : null))
}, { flush: 'post' })

// ── 挂起项的其它清理时点（REQ-20261220-003 PC-4-9）：② ST3 / ③ 菜单开 / ⑤ 桌宠隐藏 ────────
//   （① 双击命中 = onWinUp 内；④ 输入框开 = openInput 内；⑥ 组件卸载 = 下一行）
vueWatch(() => win.animState.value, (v) => { if (v === 'st3') cancelPendingPart() })
vueWatch(menuVisible, (v) => { if (v) cancelPendingPart() })
vueWatch(() => win.isVisible.value, (v) => { if (!v) cancelPendingPart() })
onUnmounted(() => { cancelPendingPart(); offs.forEach(off => off()); offs.length = 0 })
</script>

<template>
  <div
    class="pw-root"
    :class="[microClass, { 'pw-paused': !isVisible, 'pw-pre-overlay': menuPreparing, 'pw-overlay': menuVisible }]"
    @mousedown="onOverlayClick"
    @pointermove="onPointerMove"
    @pointerdown="onWinDown"
    @pointerup="onWinUp"
    @pointercancel="onWinUp"
    @contextmenu="onContextMenu"
  >
    <div ref="stageRef" class="pw-pet" :style="petStyle">
      <PetAvatar
        :avatar-id="avatarId"
        :state="frameState"
        :tap="activeTap"
        :seq="tapSeq"
        :size="avatarSize"
        :paused="!isVisible"
        ctx="window"
      />
    </div>

    <div
      v-if="bubbleVisible && !bubbles.length"
      ref="hintBubbleRef"
      class="pw-bubble"
      :class="{ 'is-leaving': bubbleLeaving }"
      :style="bubbleStyle"
      @mousedown.stop="onBubbleAction"
    >
      点我互动 · 右键更多
    </div>

    <PetBubbleLayer v-if="bubbles.length" :items="bubbles" :rect="bubbleRectNow"
                    @dismiss="dismissBubble" @resize="onBubbleResize" />

    <PetWatchCard
      v-if="watch.cardVisible.value"
      :watch="watch.cardWatch.value"
      :rect="cardRect"
      :confirm-duration-min="watch.confirm.value?.durationMin"
      @action="onWatchAction"
    />

    <PetInputBox
      v-if="inputRect"
      :rect="inputRect"
      :thinking="talk.thinking.value"
      :cooldown-ms="talk.cooldownMs.value"
      @send="sendFromInput"
      @close="closeInput"
    />

    <PetMenu
      v-if="menuVisible"
      :leaving="menuLeaving"
      :style="menuStyle"
      :llm-enabled="snap.settings.petLlmEnabled === true"
      :watching="watch.watch.value?.active === true"
      @pick="onMenuPick"
    />
  </div>
</template>
