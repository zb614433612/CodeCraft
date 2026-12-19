/**
 * 桌宠形象清单（**唯一真源** · 480/360 档 + 点击动作池）
 * ----------------------------------------------------------------------------
 * 加第 6 套形象 = 新增 1 个 `sources/<id>.ts` + 在本文件加 1 行 import + 在 AVATAR_IDS 加一个 id
 * （页面 / 宠物窗 / 命中 / 状态机全部零改动 —— 这就是「清单单一真源」的收益）。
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
  PetAnimState, PetAnimStateLegacy, PetAvatarId, PetAvatarMeta, PetTapAsset, ResolvedAsset
} from './types'

export type {
  PetAnimState, PetAnimStateLegacy, PetAvatarId, PetAvatarForm, PetAvatarMeta,
  PetStateAsset, PetTapAsset, ResolvedAsset, PetCredit
} from './types'

/** 与 electron/pet-manager.js 的 AVATAR_IDS 同源（check:pet ⑩ 强制一致） */
export const AVATAR_IDS: PetAvatarId[] = ['dafeiyu', 'gpt', 'claude', 'doubao', 'gemini']

export const AVATARS: PetAvatarMeta[] = [dafeiyu, gpt, claude, doubao, gemini].sort((a, b) => a.order - b.order)

/** 取一套形象；非法 id 回落到第一套（不崩、不空白 —— 04 §11.2） */
export function getAvatar (id: string | undefined | null): PetAvatarMeta {
  const hit = AVATARS.find(a => a.id === id)
  return hit || AVATARS[0]
}

/** 「换一个形象（下一个）」的循环顺序：大肥鱼→GPT→Claude→豆包→Gemini→大肥鱼（EX-27） */
export function nextAvatarId (id: PetAvatarId): PetAvatarId {
  const idx = AVATAR_IDS.indexOf(id)
  return AVATAR_IDS[(idx + 1) % AVATAR_IDS.length]
}

/** 点击动作池（shuffle-bag 由 usePetWindow 持有；本函数只负责取池） */
export function getTapPool (avatar: PetAvatarMeta): PetTapAsset[] {
  return avatar.states.tap
}

/** 把 tap 项转成形态无关的解析结果（`anim` = 要挂的 CSS 动效类） */
export function resolveTap (tap: PetTapAsset): ResolvedAsset {
  return {
    form: 'image',
    src: tap.src,
    loop: false,
    durationMs: tap.durationMs,
    bboxBase: tap.bboxBase,
    natural: tap.natural,
    fill: tap.fill,
    anim: tap.anim,
    credit: tap.credit
  }
}

/**
 * 形态无关解析：页面 / 宠物窗 / 卡片都只调它，不直接碰 `form`（红线 18）。
 * `state === 'st2'` 是**兼容别名**（= `tap[0]`，1 轮后移除；不计文件数/预算）。
 * `ctx === 'card'` 时才用 `card` 低载素材（本期无 card 素材 → 与 window 同源）。
 */
export function resolveState (
  avatar: PetAvatarMeta,
  state: PetAnimState | PetAnimStateLegacy,
  ctx: 'window' | 'card'
): ResolvedAsset {
  if (state === 'st2') {
    // 兼容别名：st2 ≡ 点击池第 1 项（E-04a jump）。池为空时兜底回 st1（不该发生，check:pet ⑨ 卡）
    const first = avatar.states.tap[0]
    return first ? resolveTap(first) : resolveState(avatar, 'st1', ctx)
  }
  const asset = avatar.states[state]
  const override = ctx === 'card' ? asset.card : undefined
  return {
    form: override ? override.form : asset.form,
    src: override ? override.src : asset.src,
    loop: asset.loop,
    durationMs: asset.durationMs,
    bboxBase: asset.bboxBase,
    natural: asset.natural,
    fill: asset.fill,
    frames: asset.frames,
    credit: asset.credit
  }
}

/**
 * 预加载清单（04 §4.5 的预加载口径）：
 *  · `window`（宠物窗）= **当前形象全量**：st1 + st3 + tap 池（4 套 6 张 / 大肥鱼 7 张）
 *  · `page`（/pet 页）= **5 × st1 + 5 × tap[0] = 10 张**（卡片常态播 st1、hover 播 tap[0]，其余不加载）
 */
export function preloadSrcs (avatar: PetAvatarMeta, scope: 'window' | 'page'): string[] {
  const st1 = avatar.states.st1.src
  const tap0 = avatar.states.tap[0]?.src
  if (scope === 'page') return tap0 ? [st1, tap0] : [st1]
  const list = [avatar.states.st1.src, avatar.states.st3.src]
  for (const t of avatar.states.tap) list.push(t.src)
  return list
}

/**
 * 预加载 + 解码（`decode()` 双缓冲：先解码完再换 `src` → 无空白帧，AC13 / E-13）。
 * 幂等：同一 src 只解码一次（模块级 Set）。
 */
const decoded = new Set<string>()
export function preloadAssets (srcs: string[]): void {
  if (typeof Image === 'undefined') return
  for (const src of srcs) {
    if (!src || decoded.has(src)) continue
    decoded.add(src)
    const img = new Image()
    img.src = src
    if (typeof img.decode === 'function') img.decode().catch(() => { /* 解码失败不阻塞（降级为直切） */ })
  }
}

/**
 * 页脚署名行（04 SUG-8）：**由清单的 credit 渲染，页面里不得写死形象名 / 作者 / 许可**。
 * 商业化（Q12）时只要换 sources/*.ts 的 credit，页面自然不再出现 CC 字样。
 */
export function creditLine (avatar: PetAvatarMeta): string {
  return avatar.credit.text
}

/** 全部形象的署名行（`/pet` 页脚逐行渲染用） */
export function allCredits (): Array<{ name: string; text: string; url?: string }> {
  return AVATARS.map(a => ({ name: a.name, text: a.credit.text, url: a.credit.url }))
}
