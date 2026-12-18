import { request } from '@/utils/http-client'

/**
 * ACP 管理 · 方向 A（CodeCraft 作为 ACP Agent）接口。
 * 一 Controller 一文件：对应后端 `AcpConfigController`（/api/acp/server/** 与 /api/acp/tools）。
 * 全部端点要求管理员（后端已校验；前端菜单 adminOnly 只是同一规则的镜像）。
 */

export interface AcpServerConfigVO {
  /** 对外提供开关（运行时闸） */
  enabled: boolean
  /** 白名单三态：READONLY_SET / SPECIFIED / ALL */
  whitelistMode: 'READONLY_SET' | 'SPECIFIED' | 'ALL'
  toolWhitelist: string[]
  allowedDirs: string[]
  /** 权限档位：只有 manual（默认）/ readonly 两档 */
  permissionMode: 'manual' | 'readonly'
  permissionModes: string[]
  maxActiveSessions: number
  /** 当前活跃会话数（RUNNING 记录数；关闭开关时是否弹确认的判据） */
  activeSessionCount: number
  retentionMax: number
  retentionDays: number
  /** 供外部编辑器复制的启动命令；IDE 直跑后端时可能为 null */
  launchCommand?: string | null
}

export interface AcpServerConfigUpdateRequest {
  enabled?: boolean
  whitelistMode?: 'READONLY_SET' | 'SPECIFIED' | 'ALL'
  toolWhitelist?: string[]
  allowedDirs?: string[]
  permissionMode?: 'manual' | 'readonly'
  /** 开启对外提供 / 切到「全部开放」时必须为 true（二次确认） */
  riskAcknowledged?: boolean
}

export interface AcpToolVO {
  name: string
  title: string
  readOnly: boolean
  modifiesFiles: boolean
  highRisk: boolean
}

export interface AcpSessionRecordVO {
  sessionKey: string
  clientName: string
  clientVersion: string
  workDir: string
  messageCount: number
  toolCallCount: number
  /** RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED */
  resultStatus: string
  resultReason: string
  startedAt: string
  endedAt: string
}

/** A-1 读方向 A 配置 */
export function getAcpServerConfig() {
  return request<AcpServerConfigVO>('/acp/server/config')
}

/** A-2 保存方向 A 配置 */
export function updateAcpServerConfig(data: AcpServerConfigUpdateRequest) {
  return request<AcpServerConfigVO>('/acp/server/config', {
    method: 'PUT',
    body: JSON.stringify(data)
  })
}

/** A-3 可选工具清单（白名单多选的数据源） */
export function listAcpTools() {
  return request<AcpToolVO[]>('/acp/tools')
}

/** A-4 最近 ACP 会话记录 */
export function listAcpSessions(limit = 50) {
  return request<AcpSessionRecordVO[]>(`/acp/server/sessions?limit=${limit}`)
}

/** A-5 清空 ACP 会话记录（不影响正在进行的会话） */
export function clearAcpSessions() {
  return request<{ deleted: number }>('/acp/server/sessions', { method: 'DELETE' })
}

// ==================== 方向 B（二期）：外部 ACP Agent ====================

/** 连接六态（与后端 AcpConnectionState 同名） */
export type AcpConnectionState =
  | 'DISABLED'
  | 'IDLE'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'FAILED'
  | 'DISCONNECTING'

export interface AcpAgentVO {
  id: number
  name: string
  description?: string
  commandSummary?: string
  permissionLevel: 'MANUAL' | 'AUTO'
  enabled: boolean
  autoConnect: boolean
  state: AcpConnectionState
  failureKind?: string | null
  failureReason?: string | null
  connectTimeoutSec: number
  taskTimeoutSec: number
  /** env 永不回显：只给这三个统计 + envKeys（只有 key 与是否敏感） */
  hasEnv: boolean
  envCount: number
  secretCount: number
  busy: boolean
  runningCallId?: string | null
  workDir: string
  /** 仅详情回填 */
  argsLines?: string[]
  envKeys?: Array<{ key: string; secret: boolean }>
}

export interface AcpAgentSaveRequest {
  name?: string
  description?: string
  command?: string
  args?: string[]
  env?: Array<{ key: string; value?: string; secret?: boolean }>
  workDir?: string
  permissionLevel?: 'MANUAL' | 'AUTO'
  connectTimeoutSec?: number
  taskTimeoutSec?: number
  enabled?: boolean
  autoConnect?: boolean
  /** 新建时必须为 true（一次性风险确认） */
  riskAcknowledged?: boolean
}

export interface AcpTestResultVO {
  ok: boolean
  failureKind?: string
  message?: string
  elapsedMs: number
}

export interface AcpDelegatableVO {
  id: number
  name: string
  state: AcpConnectionState
  busy: boolean
  reason?: string | null
  selectable: boolean
}

/** B-1 外部 ACP Agent 列表 */
export function listAcpAgents() {
  return request<AcpAgentVO[]>('/acp/agents')
}

/** B-2 详情（回填 argsLines + envKeys） */
export function getAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}`)
}

/** B-3 新建 */
export function createAcpAgent(data: AcpAgentSaveRequest) {
  return request<AcpAgentVO>('/acp/agents', { method: 'POST', body: JSON.stringify(data) })
}

/** B-4 更新（env 的 value 留空 = 保持原值） */
export function updateAcpAgent(id: number, data: AcpAgentSaveRequest) {
  return request<AcpAgentVO>(`/acp/agents/${id}`, { method: 'PUT', body: JSON.stringify(data) })
}

/** B-5 删除（正忙需 confirm=true） */
export function deleteAcpAgent(id: number, confirm = false) {
  return request<{ ok: boolean }>(`/acp/agents/${id}?confirm=${confirm}`, { method: 'DELETE' })
}

/** B-6 启用 / 停用 */
export function enableAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}/enable`, { method: 'POST' })
}

export function disableAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}/disable`, { method: 'POST' })
}

/** B-7 连接控制 */
export function connectAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}/connect`, { method: 'POST' })
}

export function disconnectAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}/disconnect`, { method: 'POST' })
}

export function reconnectAcpAgent(id: number) {
  return request<AcpAgentVO>(`/acp/agents/${id}/reconnect`, { method: 'POST' })
}

/** B-8 测试连接（不改状态 / 不写记录） */
export function testAcpAgent(id: number) {
  return request<AcpTestResultVO>(`/acp/agents/${id}/test`, { method: 'POST' })
}

/** B-9 可委托列表（委托入口的外部目标） */
export function listAcpDelegatable() {
  return request<AcpDelegatableVO[]>('/acp/agents/delegatable')
}
