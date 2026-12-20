/**
 * 五部位命中判定 + 部位动作/台词洗牌袋 + 双击识别（第二版）
 * ----------------------------------------------------------------------------
 * 为什么判定在渲染进程（04 D2-9）：主进程只关心"可点 / 不可点"（setIgnoreMouseEvents）；
 * 部位对 OS 层没有意义，把 25 条矩形搬去主进程就是第二份数据。
 * ★ 分母固定取 st1 的 bboxBase（blink / walk* 不参与命中换算）。
 * ★ 主进程的 hitRects 一字不改（它仍是「本体 bbox ± 4」的联合矩形）。
 */
import { getAvatar, resolveLines } from '../utils/pet-avatars'
import type { Part, PetPartMeta } from '../utils/pet-avatars/types'
import type { PetRect } from '../utils/pet'
import { PET_DOUBLE_CLICK_MS } from '../utils/pet'

/** 命中优先级：手 > 脚 > 脸 > 头 > 身体（命中第一个即停） */
export const PART_ORDER: Part[] = ['hand', 'foot', 'face', 'head', 'body']

export interface PetPartDeps {
  getAvatarId: () => string
  bboxLocal: () => PetRect
}

function hitRectsOf (meta: PetPartMeta): Array<{ x: number; y: number; w: number; h: number }> {
  const hit = meta.hit
  return Array.isArray(hit) ? hit : [hit]
}

/**
 * 纯函数版命中判定（**唯一实现**）：`usePetPart.hitPart` 与 08 的 `__petDebug.hitPart` 探针
 * 都走这里 —— 避免探针与真实判定各写一套（以前就是因为没探针，08 无法量化五部位命中）。
 *
 * @param avatarId 当前形象 id
 * @param b   本体包围盒（窗口本地 CSS px；由 `usePetWindow.__debug.bboxLocal` 给）
 * @param px  击点 x（窗口本地 CSS px）
 * @param py  击点 y
 */
export function hitPartAt (
  avatarId: string,
  b: { x: number; y: number; w: number; h: number },
  px: number,
  py: number
): Part {
  const av = getAvatar(avatarId)
  let box = b
  // ★ BUG2-06（根因 ②）：bbox 退化（w/h ≤ 0）时**不再直接回 body**，
  //   而是用该套 `states.idle.bboxBase` 以 (b.x, b.y) 为中心重建一个盒（md 档 1:1 精确）。
  //   根因 ①（tap 段 bboxBase = 0）已在 `resolveTap` 里修掉；这里是第二道保险，
  //   万一将来又有别的路径把 bboxLocal 算成 0，也不会退化成“点哪里都是 body”。
  if (!box || !(box.w > 0) || !(box.h > 0)) {
    const idle = av.states.idle.bboxBase
    const cx = box && isFinite(box.x) ? box.x : 80
    const cy = box && isFinite(box.y) ? box.y : 136
    box = { x: cx - idle.w / 2, y: cy - idle.h / 2, w: idle.w, h: idle.h }
    console.warn('[pet] hitPartAt: bboxLocal 退化(w/h<=0)，已用 idle bboxBase 重建盒', JSON.stringify(box))
  }
  const u = (px - box.x) / box.w
  const v = (py - box.y) / box.h
  for (const part of PART_ORDER) {
    const meta = av.parts && av.parts[part]
    if (!meta) continue
    if (hitRectsOf(meta).some(r => u >= r.x && u <= r.x + r.w && v >= r.y && v <= r.y + r.h)) {
      return part
    }
  }
  return 'body'
}

export function usePetPart (deps: PetPartDeps) {
  const bags: Record<Part, string[]> = { head: [], face: [], body: [], hand: [], foot: [] }
  const bagLast: Record<Part, string> = { head: '', face: '', body: '', hand: '', foot: '' }
  let lineBag: string[] = []
  let lineLast = ''
  let lastClick: { part: Part; at: number } | null = null

  function metaOf (part: Part): PetPartMeta | null {
    const av = getAvatar(deps.getAvatarId())
    const meta = av.parts && av.parts[part]
    return meta || null
  }

  /** (px, py) 是窗口本地 CSS px；返回命中部位，全不命中 → body 兜底（覆盖 5% 留白 / ±4 边距带） */
  function hitPart (px: number, py: number): Part {
    return hitPartAt(deps.getAvatarId(), deps.bboxLocal(), px, py)
  }

  function shuffle (pool: string[]): string[] {
    const arr = pool.slice()
    for (let i = arr.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      const t = arr[i]
      arr[i] = arr[j]
      arr[j] = t
    }
    return arr
  }

  /** 该部位的动作用独立洗牌袋（相邻不重复） */
  function pickAction (part: Part): string {
    const meta = metaOf(part)
    const pool = meta && meta.actions && meta.actions.length ? meta.actions : ['tap1']
    if (!bags[part].length) {
      bags[part] = shuffle(pool)
      if (bags[part].length > 1 && bags[part][0] === bagLast[part]) {
        bags[part].push(bags[part].shift() as string)
      }
    }
    const pick = bags[part].shift() as string
    bagLast[part] = pick
    return pick
  }

  /** 台词用全局洗牌袋（相邻不重复）；来源是 resolveLines（'L:<part>:<idx>' → 全局台词池） */
  function pickLine (part: Part): string {
    const av = getAvatar(deps.getAvatarId())
    const pool = resolveLines(av, part)
    const use = pool.length ? pool : ['嗯？']
    if (!lineBag.length) {
      lineBag = shuffle(use)
      if (lineBag.length > 1 && lineBag[0] === lineLast) {
        lineBag.push(lineBag.shift() as string)
      }
    }
    const pick = lineBag.shift() as string
    lineLast = pick
    return pick
  }

  /** 双击：同部位且 ≤300ms。第 1 击的部位反应照常发生，第 2 击由调用方去开输入框 */
  function noteClick (part: Part, at: number): boolean {
    const dbl = !!lastClick && lastClick.part === part && at - lastClick.at <= PET_DOUBLE_CLICK_MS
    lastClick = dbl ? null : { part, at }
    return dbl
  }

  return { hitPart, pickAction, pickLine, noteClick }
}
