import { request } from '@/utils/http-client'

/**
 * 跨智能体委托记录（后端 `GET /api/agent-invokes` 的返回项）。
 *
 * <p>数据源是 {@code agent_invoke_log} 表（2026-12-08 新增）：之前调用记录只在内存注册表里
 * （30 分钟 TTL），进程重启或切走会话就查不到。本接口提供「哪一轮、谁委托了谁、B 的会话、
 * 本次产出的消息边界」，供消息行的固定入口与委托详情页使用。</p>
 */
export interface AgentInvokeRecord {
  id?: number
  /** invoke 返回的 callId（详情页路由参数） */
  callId: string
  /** 发起该委托的轮次（消息行按它挂载） */
  callerTurnId?: string
  /** 目标智能体名称 */
  targetAgentName?: string
  /**
   * 目标类型：AGENT（内部智能体，默认）/ ACP_AGENT（外部 ACP Agent，2026-12-17 二期）。
   * 外部目标没有 B 会话（targetSessionId 为空）→ 前端按它隐藏「前往 B 会话」入口并显示「外部」标签。
   */
  targetKind?: string
  /** B 的会话 ID（查看聊天记录入口） */
  targetSessionId?: number
  /** 本次委托开始前的最后一条消息 ID（前端截取本次产出） */
  baselineMessageId?: number
  /** create_session / continue_session */
  mode?: string
  /** INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT */
  status?: string
  errorMessage?: string
  elapsedSec?: number
  /** yyyy-MM-dd HH:mm:ss */
  createdAt?: string
  updatedAt?: string
}

/**
 * 查询某个会话下发起过的委托记录（按创建时间升序）。
 *
 * @param conversationId 发起方 A 的会话 ID
 * @param turnId         可选：只取某一轮发起的委托
 */
export async function listAgentInvokes(conversationId: number, turnId?: string) {
  const query = new URLSearchParams({ conversationId: String(conversationId) })
  if (turnId) query.set('turnId', turnId)
  return request<AgentInvokeRecord[]>(`/agent-invokes?${query.toString()}`)
}

/** 查询单条委托记录；不存在或无权时后端返回 404（request 会抛出，调用方自行兜底） */
export async function getAgentInvoke(callId: string) {
  return request<AgentInvokeRecord>(`/agent-invokes/${encodeURIComponent(callId)}`)
}
