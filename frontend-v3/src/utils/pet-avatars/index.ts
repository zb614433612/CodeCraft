/**
 * 桌宠形象清单（**唯一真源** · S-9 真动画 video 形态）
 * ----------------------------------------------------------------------------
 * 加第 6 套形象 = 新增 1 个 `sources/<id>.ts` + 本文件加 1 行 import + AVATAR_IDS 加一个 id
 * （页面 / 宠物窗 / 命中 / 状态机全部零改动 —— 「清单单一真源」的收益）。
 *
 * 注意：本文件与 `PetAvatar*.vue` **不得 import 任何 CSS** —— 否则 Vite 会把样式拽进共享 chunk，
 * 破坏宠物窗「不加载 tokens.css / app.css」的约束（红线 10）。
 */
import { dafeiyu } from './sources/dafeiyu'
import { gpt } from './sources/gpt'
import { claude } from './sources/claude'
import { doubao } from './sources/doubao'
import { gemini } from './sources/gemini'
import type {
  Part, PetAnimState, PetAvatarId, PetAvatarMeta, PetSegName, PetTapAsset, ResolvedAsset
} from './types'
import { lineOf } from './part-lines'

export type {
  Part, PetAnimState, PetAvatarId, PetAvatarForm, PetAvatarMeta, PetCredit, PetFrames,
  PetPartMeta, PetSegName, PetStateAsset, PetTapAsset, Rect, ResolvedAsset
} from './types'
export { PART_LINES, PROACTIVE_LINES, SPEAK_ACTIONS } from './part-lines'

/**
 * 兼容别名：`usePetWindow.ts` 既有 import 里写的是 `PetFrameState`（红线 17 要求该文件零改动）
 * —— S-9 起“帧名”已变成“段名”，故直接导成 PetSegName。
 */
export type PetFrameState = PetSegName

/** 与 electron/pet-manager.js 的 AVATAR_IDS 同源（check:pet ⑩ 强制一致） */
export const AVATAR_IDS: PetAvatarId[] = ['dafeiyu', 'gpt', 'claude', 'doubao', 'gemini']

/**
 * ★ BUG2-09：`walk` 段的**素材原生朝向**（5 套统一为 `'left'`）。
 *
 * 实测依据（逐套看 walk 首帧，2026-12-20）：
 *   · 大肥鱼（order 1，默认形象）：侧身跑，**面朝左**（脸在左、尾鳍在右）—— 不镜像就向右走 = 看着倒退；
 *   · GPT / Claude / 豆包 / Gemini：正面朝向（近对称），镜像对观感无影响。
 * 因此：**向右移动（dir=+1）时统一镜像 `scaleX(-1)`；向左不镜像**。
 * （主进程 `pet:walkState` 带 `dir`；撞边折返时 dir 取反 → 自然转身。）
 */
export const WALK_NATIVE_FACING: 'left' | 'right' = 'left'

export const AVATARS: PetAvatarMeta[] = [dafeiyu, gpt, claude, doubao, gemini].sort((a, b) => a.order - b.order)

/** 取一套形象；非法 id 回落到第一套（不崩、不空白） */
export function getAvatar (id: string | undefined | null): PetAvatarMeta {
  const hit = AVATARS.find(a => a.id === id)
  return hit || AVATARS[0]
}

/** 「换一个形象（下一个）」的循环顺序：大肥鱼→GPT→Claude→豆包→Gemini→大肥鱼 */
export function nextAvatarId (id: PetAvatarId): PetAvatarId {
  const idx = AVATAR_IDS.indexOf(id)
  return AVATAR_IDS[(idx + 1) % AVATAR_IDS.length]
}

/** 点击动作池（shuffle-bag 由 usePetPart 持有；本函数只负责取池） */
export function getTapPool (avatar: PetAvatarMeta): PetTapAsset[] {
  return avatar.states.tap
}

/**
 * ★ BUG2-06（根因 ①）：tap 项 → 所属形象。模块加载时登记，
 * 让 `resolveTap(tap)` 在没有 avatar 入参时也能把 `bboxBase` 填成 **该套 idle 的值**。
 *
 * 为什么必须填：`usePetWindow.bboxLocal` 读的是 `resolveState/resolveTap` 产出的 `bboxBase`；
 * tap 在播时 `resolveTap` 返回 `{w:0,h:0}` → `bboxLocal` 退化成 `{x:80,y:136,w:0,h:0}`
 * → `hitPartAt` 的 `b.w<=0 → return 'body'` → 点哪里都落 body（08 第 6 轮）。
 * 现在 tap 段也带 idle 的 bboxBase（与 04/05「分母只取 idle 首帧」一致）。
 */
const tapOwner = new WeakMap<PetTapAsset, PetAvatarMeta>()
for (const av of AVATARS) {
  for (const t of av.states.tap) tapOwner.set(t, av)
}

/**
 * ★ BUG2-21：把 `tap` 剥到**原始对象** —— `activeTap` 是个深 ref（`ref<PetTapAsset|null>`），
 *   Vue 读 `.value` 时包一层 **reactive Proxy**；而 `tapOwner` 是用**原始 tap 对象**做 key 的 WeakMap
 *   → `tapOwner.get(代理)` 永远 miss → `resolveTap` 回落 `{w:0,h:0}`。
 *   实测（vue 3）：`isReactive(v)=true` / `wm.get(v)=undefined` / `v.__v_raw` 命中。
 *   不 import vue（本文件要保持零依赖）：直接顺着 `__v_raw` 拆到原始对象（最多 5 层）。
 */
function rawTap (tap: PetTapAsset): PetTapAsset {
  let t: unknown = tap
  for (let i = 0; i < 5; i++) {
    const next = (t as { __v_raw?: unknown }).__v_raw
    if (!next) break
    t = next
  }
  return t as PetTapAsset
}

/** 把 tap 项转成形态无关的解析结果（一次性段：播完回 idle）；**bboxBase 一律取 idle 的** */
export function resolveTap (tap: PetTapAsset): ResolvedAsset {
  // ★ BUG2-21：先剥代理再查（否则每次都 miss），并且**永不再回落 {w:0,h:0}**——
  //   bboxBase 为 0 时 `bboxLocal.h=0` → 气泡 y 从 22（头顶）错到 96（胸口）、命中矩也变 w=0。
  const owner = tapOwner.get(rawTap(tap)) || tapOwner.get(tap)
  return {
    form: 'video',
    src: tap.src,
    loop: false,
    durationMs: tap.durationMs,
    // ★ tap 段不参与命中换算，但不能填 0：bboxLocal 会拿它算命中盒（BUG2-06）
    bboxBase: (owner || AVATARS[0]).states.idle.bboxBase,
    natural: tap.natural,
    once: true,
    credit: tap.credit
  }
}

/**
 * 形态无关解析：页面 / 宠物窗 / 卡片都只调它，不直接碰 `form`（红线 18）。
 * 入参可写：
 *   · 视图态名 `st1` / `st3`（`usePetWindow` 的 `animState` 用它，**映射只在这里做**）
 *   · S-9 段名 `idle` / `walk` / `drag`
 *   · 兼容别名 `st2`（= `tap[0]`，v2 遗留，保留不报错）
 */
export function resolveState (
  avatar: PetAvatarMeta,
  state: PetAnimState | PetSegName | 'st2',
  ctx: 'window' | 'card' = 'window'
): ResolvedAsset {
  const seg = segOf(avatar, state)
  // ★ S-10：`idle` 段在**宠物窗** loop=false（单次播 1 段 → 回静止）；**/pet 卡片**仍 loop=true
  //   （14 §4-04 第 1 条）。其它段（walk/drag）不变。
  const isIdle = state === 'idle' || state === 'idle-still' || state === 'st1'
  const loop = isIdle ? ctx === 'card' : seg.loop
  return {
    form: seg.form,
    src: seg.src,
    loop,
    durationMs: seg.durationMs,
    bboxBase: seg.bboxBase,
    natural: seg.natural,
    frames: seg.frames,
    once: !loop,
    still: state === 'idle-still',
    // ★ BUG2-09：'walk-flip' = walk 段 + scaleX(-1)（方向与素材朝向相反）
    flip: state === 'walk-flip',
    credit: seg.credit
  }
}

/** 把视图态名 / 段名归一成 `states` 上的键（唯一一处映射） */
function segOf (avatar: PetAvatarMeta, state: PetAnimState | PetSegName | 'st2') {
  if (state === 'st2') return avatar.states.tap[0] ? tapAsSeg(avatar.states.tap[0], avatar) : avatar.states.idle
  if (state === 'st1' || state === 'idle' || state === 'idle-still') return avatar.states.idle
  if (state === 'st3' || state === 'drag') return avatar.states.drag
  if (state === 'walk' || state === 'walk-flip') return avatar.states.walk
  // tapNN：按 key 在池里找；找不到回落 idle（不空白、不报错）
  const hit = avatar.states.tap.find(t => t.key === state)
  return hit ? tapAsSeg(hit, avatar) : avatar.states.idle
}

/** tap 池项 → 段形状（供 segOf 复用 idle 的 bboxBase 占位；tap 不进命中换算） */
function tapAsSeg (tap: PetTapAsset, avatar: PetAvatarMeta) {
  return {
    form: 'video' as const,
    src: tap.src,
    loop: false,
    durationMs: tap.durationMs,
    bboxBase: avatar.states.idle.bboxBase,
    natural: tap.natural,
    frames: undefined,
    credit: tap.credit
  }
}

/** 取某部位的台词（sources 里存 'L:<part>:<idx>' 引用键，在这里展开成文案） */
export function resolveLines (avatar: PetAvatarMeta, part: Part): string[] {
  const meta = avatar.parts && avatar.parts[part]
  if (!meta || !Array.isArray(meta.lines) || !meta.lines.length) return []
  return meta.lines.map(ref => lineOf(ref, part))
}

/** 说话动作候选（找不到就回退到 tap 池前 2 个，保证不会空） */
export function talkActionKeys (avatar: PetAvatarMeta): string[] {
  const keys = Array.isArray(avatar.talkActions) ? avatar.talkActions : []
  return keys.length ? keys : avatar.states.tap.slice(0, 2).map(t => t.key)
}

/**
 * 预加载清单：
 *  · `window`（宠物窗）= **当前形象全量 13 段**（idle + walk + drag + tap01..tap10）
 *  · `page`（/pet 页）= **idle + tap01 = 2 段**（卡片常态显 idle 首帧、hover 播 tap01）
 */
export function preloadSrcs (avatar: PetAvatarMeta, scope: 'window' | 'page'): string[] {
  const idle = avatar.states.idle.src
  const tap0 = avatar.states.tap[0]?.src
  if (scope === 'page') return tap0 ? [idle, tap0] : [idle]
  const list = [idle, avatar.states.walk.src, avatar.states.drag.src]
  for (const t of avatar.states.tap) list.push(t.src)
  return list
}

/**
 * 预加载（video 形态：`new Video()` + `preload='auto'`，等到 `loadeddata`（readyState≥2）再放行）。
 * 幂等：同一 src 只预载一次（模块级 Set）。失败不阻塞（降级为直切，不卡住界面）。
 */
const preloaded = new Set<string>()
export function preloadAssets (srcs: string[]): void {
  if (typeof document === 'undefined') return
  for (const src of srcs) {
    if (!src || preloaded.has(src)) continue
    preloaded.add(src)
    try {
      const v = document.createElement('video')
      v.muted = true
      v.preload = 'auto'
      v.src = src
      v.load()
    } catch { /* 预载失败不影响播放（届时直切） */ }
  }
}

/** 页脚署名行：**由清单的 credit 渲染，页面里不得写死形象名 / 作者 / 许可** */
export function creditLine (avatar: PetAvatarMeta): string {
  return avatar.credit.text
}

/** 全部形象的署名行（`/pet` 页脚逐行渲染用） */
export function allCredits (): Array<{ name: string; text: string; url?: string }> {
  return AVATARS.map(a => ({ name: a.name, text: a.credit.text, url: a.credit.url }))
}
