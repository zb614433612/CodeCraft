import { request } from '@/utils/http-client'
import { readSseStream } from '@/utils/sse-client'

/**
 * 子Agent执行记录（后端 `GET /api/sub-agents` 的返回项）。
 *
 * <p>数据源是 `sub_agent_log` 表，不是 SSE 事件 —— 后端 `AgentForkManager`（fork 子Agent）
 * 从不发 `agent_event`，它的产出是以纯文本写进主Agent思考流的。因此子Agent的可视化
 * 只能读库：fork 时 INSERT（status=running），结束时 UPDATE（completed/failed/timeout）。</p>
 */
export interface SubAgentRecord {
  id?: number
  /** 主Agent fork 时指定的唯一标识，如 sub-dal-1 */
  agentId: string
  name?: string
  /** running / completed / failed / timeout */
  status?: string
  /** 完整任务描述 */
  instructions?: string
  /** inherit_summary / inherit_full / none */
  contextMode?: string
  tools?: string[]
  skills?: string[]
  /** 结构化执行摘要（完成时写入） */
  summary?: string
  /** passed / failed / not_run */
  compileResult?: string
  iterationsUsed?: number
  maxIterations?: number
  errorMessage?: string
  /** 创建该子Agent那一轮用户消息的 turnId */
  parentTurnId?: string
  createdFiles?: string[]
  modifiedFiles?: string[]
  deletedFiles?: string[]
  /** yyyy-MM-dd HH:mm:ss（服务端已格式化） */
  createdAt?: string
  completedAt?: string
}

/**
 * 查询某个会话下创建过的全部子Agent（按创建时间升序）。
 *
 * @param conversationId 主Agent会话 ID
 * @param turnId         可选：只取某一轮创建的子Agent
 */
export async function listSubAgents(conversationId: number, turnId?: string) {
  const query = new URLSearchParams({ conversationId: String(conversationId) })
  if (turnId) query.set('turnId', turnId)
  return request<SubAgentRecord[]>(`/sub-agents?${query.toString()}`)
}

// ============================================================
// 详情页（2026-12-08）：元信息 + 结构化消息
// ============================================================

/** 单条工具调用（后端已把 OpenAI 结构拍平） */
export interface SubAgentToolCall {
  id: string
  name: string
  arguments: string
}

/** 子Agent对话消息（前端直接渲染，不再解析原始 JSON） */
export interface SubAgentMessage {
  /** user / assistant / tool */
  role: string
  content?: string
  /** 思考过程（assistant 专有） */
  reasoning?: string
  /** 本轮工具调用（assistant 专有） */
  toolCalls?: SubAgentToolCall[]
  /** 工具调用 id（role=tool 时用于回填对应卡片） */
  toolCallId?: string
  /** success / error / unknown（role=tool 时） */
  status?: string
}

/** 消息列表（运行中读内存快照，结束后读库） */
export interface SubAgentMessages {
  agentId: string
  /** running / completed / failed / timeout */
  status?: string
  iteration: number
  /** true=更早的消息未返回（单次最多 200 条，尾部优先） */
  hasMore: boolean
  messages: SubAgentMessage[]
}

/** 子Agent详情（元信息，字段与列表项同构） */
export type SubAgentDetail = SubAgentRecord

/** 查询子Agent元信息；不存在或无权时后端返回 404（request 会抛出，调用方自行兜底） */
export async function getSubAgentDetail(agentId: string) {
  return request<SubAgentDetail>(`/sub-agents/${encodeURIComponent(agentId)}/detail`)
}

/** 查询子Agent消息列表（运行中读内存快照，结束后读库） */
export async function getSubAgentMessages(agentId: string) {
  return request<SubAgentMessages>(`/sub-agents/${encodeURIComponent(agentId)}/messages`)
}

// ============================================================
// 实时消息流（2026-12-08 P3）
// ============================================================

/** 实时增量（与聊天流同构：content=正文 / thinking=思考） */
export interface SubAgentDelta {
  type: 'content' | 'thinking'
  data: string
}

/**
 * 订阅子Agent实时消息流（SSE）。
 *
 * <p>后端帧用「旧格式」{@code {"content":"..."} / {"thinking":"..."}}，
 * 正好是 {@code SseParser} 认识的两个键，因此直接复用聊天流同一条解析链路，
 * 不再引入第二套 SSE 解析器。</p>
 *
 * <p>Agent 结束后后端会主动 complete，for-await 自然结束；
 * 晚订阅者会先收到最近 200 条增量（后端 replay 缓冲）。</p>
 */
export async function* subAgentStream(
  agentId: string,
  abortController?: AbortController
): AsyncGenerator<SubAgentDelta, void, unknown> {
  const controller = abortController ?? new AbortController()
  for await (const ev of readSseStream(`/api/sub-agents/${encodeURIComponent(agentId)}/stream`, {
    signal: controller.signal
  })) {
    if (ev.type === 'content' || ev.type === 'thinking') {
      if (ev.data) yield { type: ev.type, data: ev.data }
    }
  }
}
