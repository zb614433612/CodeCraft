import type { AgentActivityItem } from '../api/agent-activity'
import { formatDuration } from './agent-event'

/**
 * 智能体活动聚合（纯函数，便于单测）。
 *
 * <p>⚠️ 只处理 agent_invoke（跨智能体委托）与全局会话任务，**不涉及** fork 子Agent
 * （那是 `agent` 工具，数据源是 sub_agent_log，见 utils/agent-event.ts）。</p>
 */

export type AgentActivityState =
  | 'idle'
  | 'pending'
  | 'delegated'
  | 'running'
  | 'waiting'
  | 'done'
  | 'failed'
  | 'stale'

export interface AgentActivitySummary {
  agentId: number | string
  state: AgentActivityState
  /** ↙ 被其他智能体委托执行中 */
  delegatedCount: number
  /** ↗ 作为调用方在等结果 */
  waitingCount: number
  /** 本机会话流式 */
  runningCount: number
  /** 副行文案，如「被「架构师」委托 · 12s」 */
  actionText: string
  peerName?: string
}

/** 活跃状态集合：只有这三种算「正在干活」 */
export function isActivityActive(status?: string): boolean {
  return status === 'PENDING' || status === 'RUNNING' || status === 'STALE'
}

/** 状态优先级（数值越小越优先，同一 Agent 只暴露一个 state） */
const STATE_RANK: Record<AgentActivityState, number> = {
  pending: 0,
  // STALE 排在 delegated 之前：状态未知/可能卡住比「正在被委托」更需要用户注意
  stale: 1,
  delegated: 2,
  running: 3,
  waiting: 4,
  done: 5,
  failed: 6,
  idle: 7
}

/** 有活动（delegated / running / waiting）的 Agent 数超过这个值时取消分组重排 */
const SORT_ACTIVE_LIMIT = 5

function durationText(elapsedSec?: number): string {
  return formatDuration((elapsedSec || 0) * 1000)
}

/**
 * 按智能体聚合活动。
 *
 * @param items        全局活动快照
 * @param agents       智能体列表（需要 id）
 * @param localRunning key=String(agentId) → 本机会话流式数
 */
export function summarizeAgentActivity(
  items: AgentActivityItem[],
  agents: { id: number | string }[],
  localRunning: Record<string, number>
): Record<string, AgentActivitySummary> {
  const map: Record<string, AgentActivitySummary> = {}
  const list = Array.isArray(items) ? items : []

  for (const agent of agents) {
    const key = String(agent.id)
    const runningCount = localRunning[key] ?? 0

    let delegatedCount = 0
    let waitingCount = 0
    let doneCount = 0
    let failedCount = 0
    let staleCount = 0
    /** 代表项：用于取文案里的对端名称与耗时（取第一条命中的活跃项） */
    let delegatedSample: AgentActivityItem | undefined
    let waitingSample: AgentActivityItem | undefined
    let staleSample: AgentActivityItem | undefined
    /** TIMEOUT 样本：A 侧等待超时，B 可能仍在执行——既不显示「失败」，也不计入活跃 */
    let timeoutSample: AgentActivityItem | undefined

    for (const item of list) {
      if (!item) continue
      const isDelegation = item.kind === 'DELEGATION'
      const active = isActivityActive(item.status)
      const isTarget = String(item.agentId ?? '') === key
      const isCaller = String(item.callerAgentId ?? '') === key

      // STALE 单独记一份样本：计数仍算活跃（delegated/waiting），但 state 要单独暴露
      if (item.status === 'STALE' && (isTarget || isCaller) && !staleSample) staleSample = item

      if (isDelegation && active && isTarget) {
        delegatedCount += 1
        if (!delegatedSample) delegatedSample = item
        continue
      }
      if (isDelegation && active && isCaller) {
        waitingCount += 1
        if (!waitingSample) waitingSample = item
        continue
      }
      // TIMEOUT 是「A 侧等待超时」，B 可能仍在执行：不能算失败，也不能算活跃
      if (item.status === 'TIMEOUT' && (isTarget || isCaller)) {
        if (!timeoutSample) timeoutSample = item
        continue
      }
      // 终态统计只针对「本 Agent 自己」的项，避免把别人的完成算到自己头上
      if (!isTarget) continue
      if (item.status === 'COMPLETED') doneCount += 1
      else if (item.status === 'FAILED') failedCount += 1
      else if (item.status === 'STALE') staleCount += 1
    }

    let state: AgentActivityState = 'idle'
    let actionText = ''
    let peerName: string | undefined

    if (staleSample) {
      /*
        状态未知优先于「被委托 / 等待」：STALE 意味着后端已无法确认该委托是否还活着，
        若仍显示「被「X」委托 · 6m」，用户会以为一切正常，看不出可能已卡住。
        计数（delegatedCount / waitingCount）仍包含 STALE —— 它确实还占着活跃位。
      */
      state = 'stale'
      const isTargetSide = String(staleSample.agentId ?? '') === key
      peerName = isTargetSide ? staleSample.callerAgentName || undefined : staleSample.agentName || undefined
      actionText = `可能已卡住 · ${durationText(staleSample.elapsedSec)}`
    } else if (delegatedCount > 0) {
      state = 'delegated'
      peerName = delegatedSample?.callerAgentName || undefined
      actionText = `被「${peerName || '其他智能体'}」委托 · ${durationText(delegatedSample?.elapsedSec)}`
    } else if (runningCount > 0) {
      state = 'running'
      actionText = `${runningCount} 个会话运行中`
    } else if (waitingCount > 0) {
      state = 'waiting'
      peerName = waitingSample?.agentName || undefined
      actionText = `等待「${peerName || '目标智能体'}」· ${durationText(waitingSample?.elapsedSec)}`
    } else if (timeoutSample) {
      /*
        A 侧等待已超时（status=TIMEOUT），但 B 可能仍在执行：
        既不能显示「执行失败」误导用户，也不能当作活跃继续转圈。
        复用 waiting 的视觉（↗），文案明确写「可能仍在执行」，由用户决定是否去看明细。
      */
      state = 'waiting'
      const isTargetSide = String(timeoutSample.agentId ?? '') === key
      peerName = isTargetSide ? timeoutSample.callerAgentName || undefined : timeoutSample.agentName || undefined
      actionText = `等待超时（对方可能仍在执行）· ${durationText(timeoutSample.elapsedSec)}`
    } else if (doneCount > 0) {
      state = 'done'
      actionText = '已完成'
    } else if (failedCount > 0) {
      state = 'failed'
      actionText = '执行失败'
    } else if (staleCount > 0) {
      state = 'stale'
      actionText = '状态未知'
    }

    map[key] = { agentId: agent.id, state, delegatedCount, waitingCount, runningCount, actionText, peerName }
  }

  return map
}

/**
 * 有活动的排前面；组内保持原序；活跃 Agent > 5 个时不重排（直接返回原数组）。
 *
 * <p>为什么活跃多就不分组：并行度很高时「谁在前面」不再有信息量，
 * 反而会让列表在每次轮询后跳动，用户找不到刚才点的那一项。</p>
 */
export function sortAgentsByActivity<T extends { id: number | string }>(
  agents: T[],
  map: Record<string, AgentActivitySummary>
): T[] {
  const list = Array.isArray(agents) ? agents : []
  const isActive = (agent: T): boolean => {
    const summary = map[String(agent.id)]
    if (!summary) return false
    return summary.state === 'delegated' || summary.state === 'running' || summary.state === 'waiting'
  }
  const activeCount = list.filter(isActive).length
  if (activeCount === 0 || activeCount > SORT_ACTIVE_LIMIT) return list
  // Array.prototype.sort 在 ES2019+ 稳定，组内原序得以保留
  return list.slice().sort((a, b) => {
    const rankA = isActive(a) ? STATE_RANK[map[String(a.id)].state] : 99
    const rankB = isActive(b) ? STATE_RANK[map[String(b.id)].state] : 99
    return rankA - rankB
  })
}
