/**
 * 引导步骤机（**状态驱动**，不再做 DOM 查询）。
 * ----------------------------------------------------------------------------
 * 步骤集合来自后端 `GET /api/onboarding/status` 的 `steps` 快照（ST-2 / ST-8），
 * 前端不自己拼步骤、不自己判定「该走哪几步」。
 *
 * <h3>ST-8 的两条落地规则</h3>
 * <ul>
 *   <li><b>整体采用</b> `adoptSnapshot(vo)`：启动、S3 建号成功、收到 40901、S6 前置校验不通过；</li>
 *   <li><b>只合并 readiness</b> `mergeReadiness(vo)`：S4 保存成功（steps / 落点保持不动，
 *       所以「保存后 S4 仍在列表里」，返回上一级再刷新才消失）。</li>
 * </ul>
 *
 * <p>状态放模块级单例：引导页是单页应用里的唯一使用方，跨组件（步骤组件 / 页脚按钮）共享同一份。</p>
 */
import { computed, ref } from 'vue'
import type { OnboardingStatusVO } from '@/api/onboarding'
import { getOnboardingStatus, refreshOnboardingStatus } from '../utils/onboarding'

/** 步骤快照（'S1'..'S6'、'S4a'），按显示顺序 */
const steps = ref<string[]>([])

/** 当前所在步骤（ST-3 落点 = 快照首个可见步骤） */
const current = ref<string>('')

/** 最近一次 status 响应（accountReady / modelReady / adminSession 等都读它） */
const status = ref<OnboardingStatusVO | null>(null)

/** 用启动缓存（main.ts 已经 await 过 bootstrapOnboarding）初始化，避免首帧空白 */
export function initFromCache(): void {
  const vo = getOnboardingStatus()
  if (vo) {
    adoptSnapshot(vo)
  }
}

/** 整体采用快照（steps / 落点一起换） */
export function adoptSnapshot(vo: OnboardingStatusVO | null): void {
  if (!vo) return
  status.value = vo
  steps.value = [...vo.steps]
  current.value = vo.firstStep || vo.steps[0] || ''
}

/** 只合并 readiness（steps / 落点不动）—— S4 保存成功后用 */
export function mergeReadiness(vo: OnboardingStatusVO | null): void {
  if (!vo) return
  status.value = { ...vo, steps: steps.value, firstStep: current.value }
}

/** 重拉 status 并整体采用（重算时机 ① ② ③ 用） */
export async function reloadSnapshot(): Promise<OnboardingStatusVO | null> {
  const vo = await refreshOnboardingStatus()
  adoptSnapshot(vo)
  return vo
}

export function useOnboardingGuide() {
  const total = computed(() => steps.value.length)

  const index = computed(() => (current.value ? steps.value.indexOf(current.value) : -1))

  /** 进度线宽度 = (快照内当前下标 + 1) / 快照步骤数（UI-AC3；下限 8% 仅兜底） */
  const progressPercent = computed(() => {
    if (!total.value || index.value < 0) return 8
    return Math.min(100, Math.max(8, ((index.value + 1) / total.value) * 100))
  })

  const canPrev = computed(() => index.value > 0)
  const canNext = computed(() => index.value >= 0 && index.value < total.value - 1)

  /** 某步骤是否在当前快照内（S6 汇总项「可点 ⇔ 目标步骤在快照内」用它） */
  function has(step: string): boolean {
    return !!step && steps.value.includes(step)
  }

  function go(step: string): void {
    if (has(step)) {
      current.value = step
    }
  }

  function next(): void {
    if (canNext.value) {
      current.value = steps.value[index.value + 1]
    }
  }

  function prev(): void {
    if (canPrev.value) {
      current.value = steps.value[index.value - 1]
    }
  }

  return {
    steps,
    current,
    status,
    total,
    index,
    progressPercent,
    canPrev,
    canNext,
    has,
    go,
    next,
    prev
  }
}
