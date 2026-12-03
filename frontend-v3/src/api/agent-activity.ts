import { request } from '@/utils/http-client'

/**
 * 智能体互调（agent_invoke）全局活动项。
 *
 * <p>⚠️ 与 `agent` 工具的 fork 子Agent 是两套东西：本模型只描述「一个智能体委托另一个
 * 智能体执行任务」，数据来自后端 GET /api/agent-activity（agent_task 运行态 + 委托注册表聚合），
 * 与 sub_agent_log（fork 分身）无关。</p>
 */
export interface AgentActivityItem {
  /** "task:1284" | "delegation:call_xxx" */
  key: string
  /** SESSION=会话任务 / DELEGATION=跨智能体委托 */
  kind: 'SESSION' | 'DELEGATION'
  status: 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'TIMEOUT' | 'CANCELLED' | 'STALE'
  agentId?: number
  agentName?: string
  conversationId?: number
  conversationName?: string
  taskId?: number
  startedAt?: string
  updatedAt?: string
  /** 已持续秒数 */
  elapsedSec?: number
  eventCount?: number
  callerAgentId?: number
  callerAgentName?: string
  callerConversationId?: number
  callerConversationName?: string
  callId?: string
  mode?: string
  chainDepth?: number
  instructionBrief?: string
  /** A 侧等待已超时但 B 仍在执行 */
  waitTimedOut?: boolean
}

export interface AgentActivitySnapshot {
  generatedAt?: string
  ts?: number
  runningCount?: number
  delegationCount?: number
  activities?: AgentActivityItem[]
}

/** 拉取全局智能体活动快照 */
export async function fetchAgentActivity(includeRecent = false) {
  return request<AgentActivitySnapshot>(`/agent-activity?includeRecent=${includeRecent}`)
}
