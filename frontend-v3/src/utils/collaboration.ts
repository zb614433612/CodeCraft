import type { AgentInvokeRecord } from '../api/agent-invoke'
import type { SubAgentRun, SubAgentStatus } from './agent-event'
import type { DelegateCall } from './agent-event'

/**
 * 协作项统一展示模型（2026-12-08）。
 *
 * <h3>为什么需要它</h3>
 * <p>fork（子Agent）与 agent_invoke（跨智能体委托）在**存储与执行上必须分域**：
 * 前者是进程内分身（sub_agent_log，不建会话），后者是跨实例委托（agent_invoke_log / B 会话）。
 * 但用户视角的入口是同一个问题——「这一轮到底派了谁、干得怎么样」。
 * 如果入口、清单、详情页导航各自用 SubAgentRun / DelegateCall / AgentActivityItem 三套类型，
 * 字段名与状态口径很快会漂移（历史上 status 的 unknown 就出现过三处不一致）。</p>
 *
 * <p>所以：**存储分域、展示收敛**。本文件是两者转成统一结构的唯一转换点，
 * 组件只消费 {@link CollaborationRef}，不再各自 map。</p>
 */

export type CollaborationKind = 'fork' | 'invoke'

/** 统一状态口径（unknown = 后端给了本端不认识的值，展示为「状态未知」而不是成功） */
export type CollaborationStatus = 'running' | 'completed' | 'failed' | 'timeout' | 'cancelled' | 'unknown'

export interface CollaborationRef {
  kind: CollaborationKind
  /** fork = agentId；invoke = callId（详情页路由参数） */
  id: string
  /** 展示名：fork 用子Agent名，invoke 用目标智能体名 */
  name: string
  status: CollaborationStatus
  /** 归属轮次（消息行按它挂载；invoke 在 P1 落库后才有值） */
  turnId?: string
  /** 详情页路由（在这里算好，组件不拼字符串） */
  route: { path: string; query?: Record<string, string> }
  /** 耗时（毫秒；运行中为「到现在」） */
  elapsedMs?: number
  /** 文件变更数（fork 专有） */
  fileCount?: number
  /** 目标会话 id（invoke 专有，「前往会话」入口用） */
  targetSessionId?: number
}

/** 子Agent 状态 → 统一口径（unknown 保留，绝不当成功） */
export function normalizeCollaborationStatus(status?: string): CollaborationStatus {
  const s = (status || '').trim().toLowerCase()
  // 委托记录会落 INVOKED / PENDING（已派发未开跑），展示上都属于「运行中」
  if (s === 'invoked' || s === 'pending') return 'running'
  if (
    s === 'running' ||
    s === 'completed' ||
    s === 'failed' ||
    s === 'timeout' ||
    s === 'cancelled'
  ) {
    return s
  }
  return 'unknown'
}

/**
 * 子Agent 面板模型 → 协作项。
 *
 * @param from 来源会话 id（详情页「返回主智能体」用）
 */
export function fromSubAgentRun(run: SubAgentRun, from?: string): CollaborationRef {
  const fileCount =
    run.files.created.length + run.files.modified.length + run.files.deleted.length
  return {
    kind: 'fork',
    id: run.agentId || run.key,
    name: run.name || run.agentId || '子Agent',
    status: normalizeCollaborationStatus(run.status as SubAgentStatus),
    turnId: run.turnId,
    route: {
      path: `/sub-agent/${run.agentId || run.key}`,
      query: from ? { from } : undefined
    },
    elapsedMs: run.elapsedMs,
    fileCount
  }
}

/**
 * 委托心跳模型 → 协作项。
 *
 * <p>心跳本身不带轮次（后端 P1 落库后由列表接口补上），所以 turnId 通过参数传入；
 * 缺失时该项不会挂到消息行，只出现在面板里。</p>
 */
export function fromDelegateCall(call: DelegateCall, turnId?: string, from?: string): CollaborationRef {
  const query: Record<string, string> = {}
  if (from) query.from = from
  if (turnId) query.turn = turnId
  return {
    kind: 'invoke',
    id: call.callId,
    name: call.targetAgent || '目标智能体',
    status: normalizeCollaborationStatus(call.status),
    turnId,
    route: {
      path: `/agent-invoke/${call.callId}`,
      query: Object.keys(query).length ? query : undefined
    },
    elapsedMs: call.elapsedSec * 1000,
    targetSessionId: call.targetSessionId
  }
}

/**
 * 委托记录（落库）→ 协作项。
 *
 * <p>与 {@link fromDelegateCall}（实时心跳）的区别：这里带 turnId、持久化状态与
 * baselineMessageId，用于「消息行固定入口」和「委托详情页」，刷新后依然可用。</p>
 */
export function fromInvokeRecord(record: AgentInvokeRecord, from?: string): CollaborationRef {
  const query: Record<string, string> = {}
  if (from) query.from = from
  if (record.callerTurnId) query.turn = record.callerTurnId
  return {
    kind: 'invoke',
    id: record.callId,
    name: record.targetAgentName || '目标智能体',
    status: normalizeCollaborationStatus(record.status),
    turnId: record.callerTurnId,
    route: {
      path: `/agent-invoke/${record.callId}`,
      query: Object.keys(query).length ? query : undefined
    },
    elapsedMs: (record.elapsedSec ?? 0) * 1000,
    targetSessionId: record.targetSessionId
  }
}

/** 按 turnId 分组（消息行挂载用；无 turnId 的项丢弃，不虚构归属） */
export function groupByTurn(refs: CollaborationRef[]): Record<string, CollaborationRef[]> {
  const map: Record<string, CollaborationRef[]> = {}
  for (const ref of refs) {
    if (!ref.turnId) continue
    ;(map[ref.turnId] ??= []).push(ref)
  }
  return map
}
