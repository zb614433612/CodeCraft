/**
 * 待机行为引擎（S-9 真动画后）—— **只有排期，不产生画面**
 * ----------------------------------------------------------------------------
 * 05 §17.4 / 04 §4.7.6 的作废与保留：
 *   · **已作废**：微动作排期器（眨/摆臂/踢脚的洗牌袋、占空比、`KIND_COST_MS`）——
 *     这三件事现在由 `idle` 段内嵌的帧动画承担（PA2-30/32），JS 不再排微动作。
 *   · **保留**：1s 心跳（**走动排期** 60~120s 仍用它）、`prefers-reduced-motion` 短路、`stop()`。
 *   · **互不驱动**：帧动画由 `<video>` 自己按时间推进，心跳不再「排微动作」。
 *
 * 为什么还留 1s 心跳：走动的随机排期需要一个低频节拍（主进程的走动定时器是瞬态的 16ms，不是常驻）。
 * 隐藏即 stop() → 渲染进程常驻定时器归 0（与 V5-34 / 隐藏 ≤0.3% 的判据一致）。
 */
import { PET_WALK_MIN_MS, PET_WALK_MAX_MS } from '../utils/pet'

export interface BehaviorOptions {
  isVisible: () => boolean
  /** 菜单 / 输入框 / 值守卡片 / 拖动 / ST2 任一为真 → 不排走动（也不排 ST1 动一下） */
  getBlocked: () => boolean
  /** 到点该走一段了（由 usePetStage 发 pet:walkStart） */
  onWalkDue: () => void
  /**
   * ★ S-10（动着节奏）：每一拍把**同一个 1s 心跳**交给舞台，用来判「ST1 静止期到点 → 播 1 段 idle」。
   *   不新增定时器（渲染进程常驻仍 **1**）。
   *   `blocked=true` 时也会调（很重要：输入框开着这类**非响应式**的接管态靠这一拍才能停播 + 重排）。
   */
  onTick?: (now: number, blocked: boolean) => void
}

const TICK_MS = 1000

export function usePetBehavior (opts: BehaviorOptions) {
  let timer: number | null = null
  let nextWalkAt = 0
  let walkCount = 0

  function rand (lo: number, hi: number): number {
    return Math.round(lo + Math.random() * (hi - lo))
  }

  function isReduced (): boolean {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return false
    try {
      return window.matchMedia('(prefers-reduced-motion: reduce)').matches
    } catch {
      return false
    }
  }

  function tick () {
    // ★ BUG2-18：不可见了就**自己停表**（不依赖上层 watch 一定触发）——
    //   隐藏态渲染层常驻定时器归 0（TC2-106）；再次可见时由上层 `behavior.start()` 重新拉起
    if (!opts.isVisible()) { stop(); return }
    // 减少动效偏好：本拍不动。
    // ★ 不得 latch（旧实现：`if (reduced || isReduced()) { reduced = true; return }`）——
    //   一旦某拍读到 true 就永远为 true，系统设置来回切（或瞬时误报）后 idle / 走动 / 主动短句永久失效；
    //   现在每拍动态判定，偏好恢复后自动继续。
    if (isReduced()) { return }
    const now = Date.now()
    // ★ S-10：被接管（菜单/输入框/拖动/点击动作/走动）→ **不排走动、不排 idle 动**，
    //   但仍把这一拍给舞台（`blocked=true`）—— 它靠这一拍把正在播的 idle 段停掉并重排静止期
    if (opts.getBlocked()) { opts.onTick?.(now, true); return }
    if (now >= nextWalkAt) {
      walkCount += 1
      opts.onWalkDue()
      nextWalkAt = now + rand(PET_WALK_MIN_MS, PET_WALK_MAX_MS)
    }
    // ★ S-10：同一拍里把「ST1 动一下」的判定也跑了（静止期 4~6s）
    opts.onTick?.(now, false)
  }

  function start () {
    if (timer !== null) return
    nextWalkAt = Date.now() + rand(PET_WALK_MIN_MS, PET_WALK_MAX_MS)
    timer = window.setInterval(tick, TICK_MS)
  }

  function stop () {
    if (timer !== null) {
      window.clearInterval(timer)
      timer = null
    }
  }

  return {
    start,
    stop,
    forceWalk: () => opts.onWalkDue(),
    /** S-9：微动作已下线 → 只剩 walkCount / reduced */
    stats: () => ({ walkCount, reduced: isReduced() })
  }
}
