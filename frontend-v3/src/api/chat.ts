import type { ApiResponse } from '@/store/user'
import { getAuthHeaders, authFetch, notifyUnauthorized, reportUnauthorizedOn401 } from '@/utils/http-client'
import { readSseStream } from '@/utils/sse-client'
import type { StreamChatEvent } from '@/utils/sse-client'

export { type StreamChatEvent }

export interface ChatRequest {
  message: string
  sessionId?: number
  promptFileName?: string
  executionMode?: string
  projectRoot?: string
  model?: string
  thinkingMode?: string
  turnId?: string
  agentConfigId?: number
  providerCode?: string
  contextMode?: string
  attachmentIds?: string[]
  /** M4：文件资产ID列表（图片；发送时建立引用并注入 file 内容块） */
  fileAssetIds?: number[]
  /** App 端 IANA 时区（DeepSeek latest_reminder 定位用；不传由后端回退系统时区） */
  userTimeZone?: string
  /** App 端 locale（时区无法映射国家时的语言兜底） */
  userLocale?: string
}

// 流式聊天的额外选项
export interface StreamChatOptions {
  promptFileName?: string
  executionMode?: string
  projectRoot?: string
  model?: string
  thinkingMode?: string
  turnId?: string
  agentConfigId?: number
  providerCode?: string
  contextMode?: string
  attachmentIds?: string[]
  /** M4：文件资产ID列表（图片；发送时建立引用并注入 file 内容块） */
  fileAssetIds?: number[]
}

// 聊天响应数据（非流式，用于创建会话等）
export interface ChatResponse {
  sessionId?: number
  content?: string
  thinking?: string
}

// 流式聊天请求
export async function* streamChat(
  message: string,
  sessionId?: number,
  options?: StreamChatOptions,
  abortController?: AbortController
): AsyncGenerator<StreamChatEvent, void, unknown> {
  // 开发环境模拟模式 - 通过环境变量控制
  const useMock = import.meta.env.VITE_API_MOCK === 'true'
  if (import.meta.env.DEV && useMock) {
    console.log('开发模式：模拟流式聊天，消息:', message, 'sessionId:', sessionId)

    // 模拟思考过程
    yield { type: 'thinking', data: '让我思考一下这个问题...\n用户询问了关于' + message.substring(0, 20) + '...' }
    await new Promise(resolve => setTimeout(resolve, 800))

    yield { type: 'thinking', data: '\n我需要从多个角度分析这个问题。' }
    await new Promise(resolve => setTimeout(resolve, 600))

    // 模拟内容
    yield { type: 'content', data: '你好！我收到了你的消息："' + message + '"。' }
    await new Promise(resolve => setTimeout(resolve, 300))

    yield { type: 'content', data: '\n\n这是一个模拟响应，实际会调用DeepSeek API。' }
    await new Promise(resolve => setTimeout(resolve, 200))

    yield { type: 'content', data: '\n\n思考过程已在上方展示，可以点击"思考过程"展开查看。' }

    if (!sessionId) {
      const mockSessionId = Math.floor(Math.random() * 1000) + 1
      yield { type: 'complete', data: '', sessionId: mockSessionId }
    } else {
      yield { type: 'complete', data: '' }
    }

    return
  }

  console.log('调用真实API /api/deepseek/chat/stream，消息:', message, 'sessionId:', sessionId, 'options:', options)

  const controller = abortController ?? new AbortController()

  const requestBody: ChatRequest = { message }
  // DeepSeek latest_reminder 的定位/语言来源：App 端时区与 locale（不查代理 IP）
  try {
    requestBody.userTimeZone = Intl.DateTimeFormat().resolvedOptions().timeZone
    requestBody.userLocale = navigator.language
  } catch {
    // 环境不支持时由后端回退系统时区
  }
  if (sessionId !== undefined) {
    requestBody.sessionId = sessionId
  }
  if (options?.promptFileName) {
    requestBody.promptFileName = options.promptFileName
  }
  if (options?.executionMode) {
    requestBody.executionMode = options.executionMode
  }
  if (options?.projectRoot) {
    requestBody.projectRoot = options.projectRoot
  }
  if (options?.model) {
    requestBody.model = options.model
  }
  if (options?.thinkingMode) {
    requestBody.thinkingMode = options.thinkingMode
  }
  if (options?.turnId) {
    requestBody.turnId = options.turnId
  }
  if (options?.agentConfigId !== undefined) {
    requestBody.agentConfigId = options.agentConfigId
  }
  if (options?.providerCode) {
    requestBody.providerCode = options.providerCode
  }
  if (options?.contextMode) {
    requestBody.contextMode = options.contextMode
  }
  if (options?.attachmentIds) {
    requestBody.attachmentIds = options.attachmentIds
  }
  if (options?.fileAssetIds && options.fileAssetIds.length > 0) {
    requestBody.fileAssetIds = options.fileAssetIds
  }

  try {
    yield* readSseStream('/api/deepseek/chat/stream', {
      method: 'POST',
      body: requestBody,
      signal: controller.signal
    })
  } catch (error: any) {

    if (error.name === 'AbortError' && abortController) {
      throw new Error('__USER_ABORT__')
    }

    if (error.name === 'AbortError') {
      throw new Error('请求超时，请检查网络连接或稍后重试')
    }

    if (error.message.includes('Failed to fetch') || error.message.includes('NetworkError')) {
      throw new Error('网络连接失败，请检查网络连接')
    }

    throw error
  } finally {
  }
}

// ===== 后台任务重连 =====

/**
 * 检查会话是否有正在运行的后台任务
 */
export async function checkActiveTask(conversationId: number): Promise<{
  active: boolean
  taskId?: number
  status?: string
  iteration?: number
  eventCount?: number
  /**
   * 本轮任务真实开始时间（后端 agent_task.created_at，`yyyy-MM-dd HH:mm:ss`）。
   *
   * <p>刷新页面 / 切页回来时用它恢复「执行用时」，而不是从 0 重新计时。
   * 无活跃任务时后端显式返回 null。</p>
   */
  startedAt?: string | null
  /** 当前最新事件序号：重连时作为 cursor 传给 taskStream，只接收增量事件 */
  seq?: number
  pendingQuestionUuid?: string
  pendingQuestionText?: string
  /** 最近一次失败任务摘要（active=false 时可能返回）：
   *  任务异常停止（错误停止，非人为停止/非正常完成）后，前端据此恢复
   *  「任务中断」提示与「一键继续」入口（刷新页面/切换会话场景） */
  lastTask?: {
    id?: number
    status?: string
    errorMessage?: string
  } | null
  /**
   * 本次探测是否失败（网络不通 / 接口异常）。
   *
   * <p>失败时也返回 active=false，但这个 false 是「不知道」而不是「确认没任务」。
   * 调用方必须区分：重连逻辑若把它当成「任务已结束」，就会在真实的断网场景下
   * 直接放弃重连 —— 那正是需要重连的时候。</p>
   */
  probeFailed?: boolean
}> {
  try {
    const response = await authFetch(`/api/deepseek/task/${conversationId}`)
    return await response.json()
  } catch (e) {
    console.warn('检查活跃任务失败:', e)
    return { active: false, probeFailed: true }
  }
}

/**
 * 订阅后台任务的事件流（用于页面刷新后重连）
 * 返回 SSE 事件流，格式与 streamChat 一致。
 * @param cursor 已消费的事件序号游标：后端跳过 seq <= cursor 的历史事件只推增量（游标续传），
 *               历史内容由前端 fetchMessages(force=true) 从数据库兜底，避免历史重放导致重复弹窗/重复追加
 */
export async function* taskStream(
  conversationId: number,
  abortController?: AbortController,
  cursor = 0
): AsyncGenerator<StreamChatEvent, void, unknown> {
  const controller = abortController ?? new AbortController()

  /*
    断线自动重连（2026-12-06）。

    <p>这条流存在的意义就是「把正在跑的后台任务接回来」，所以中断后静默 return 是最差的处理：
    用户看到回答停在半截、输入框锁着，而任务其实仍在后端跑，只能手动刷新页面才能接回。</p>

    <p>重连前用 checkActiveTask 取一次最新 seq 作为新游标：断线期间丢掉的那几条过程事件
    由数据库历史兜底（与页面刷新同一机制），既不会重复追加，也不会重复弹审批框。</p>

    <p>三道刹车：① 用户主动停止（signal.aborted）立即退出；② 任务已结束（active=false）不再重连；
    ③ 最多 3 次、1s / 2s / 4s 退避，避免后端长时间不可用时打成请求风暴。</p>

    <p>边界：空闲超时（90s 无任何数据含心跳）不在此处重连 —— 那是 sse-client 的既有收尾语义，
    正常情况由后端 15s 心跳保证不会触发；若真触发，说明后端已长时间无响应，靠这里的重连也接不回来。</p>
  */
  const MAX_RETRIES = 3
  const BASE_DELAY_MS = 1000
  let attempt = 0
  let currentCursor = cursor

  while (true) {
    try {
      yield* readSseStream(`/api/deepseek/task/${conversationId}/stream?cursor=${currentCursor}`, {
        signal: controller.signal
      })
      // 流正常收尾（后端关闭连接）：任务已结束，不再重连
      return
    } catch (e) {
      if (controller.signal.aborted) return

      if (attempt >= MAX_RETRIES) {
        console.warn(`任务流中断，已重试 ${MAX_RETRIES} 次仍失败，停止重连:`, e)
        return
      }
      attempt++

      // 重连前确认任务仍在跑：已结束或不存在就不要再拉（也避免对 404 反复重试）
      const info = await checkActiveTask(conversationId)
      /*
        注意区分「确认没任务」与「没查到」。网络断开时这次探测本身也会失败（probeFailed），
        若把它当成 active=false 直接 return，重连就永远不会发生 —— 而那正是最需要重连的
        场景（断网/后端重启）。所以只在「确实拿到了响应且明确 active=false」时才停止。
       */
      if (!info.probeFailed && !info.active) {
        console.warn('任务流中断，但任务已结束，停止重连')
        return
      }
      if (!info.probeFailed && typeof info.seq === 'number' && info.seq > currentCursor) {
        currentCursor = info.seq
      }

      const delay = BASE_DELAY_MS * Math.pow(2, attempt - 1)
      console.warn(`任务流中断，${delay}ms 后第 ${attempt}/${MAX_RETRIES} 次重连（cursor=${currentCursor}）`)
      await new Promise((resolve) => setTimeout(resolve, delay))
    }
  }
}

/**
 * 取消正在运行的后台任务
 */
export async function cancelTask(conversationId: number): Promise<boolean> {
  try {
    const res = await authFetch(`/api/deepseek/task/${conversationId}/cancel`, {
      method: 'POST'
    })
    return res.ok
  } catch (e) {
    console.warn('取消任务失败:', e)
    return false
  }
}

/**
 * 查询会话的上下文压缩状态。
 *
 * <p>异步预压缩发生在一次请求结束之后，SSE 已关闭，前端收不到事件；
 * 只能轮询该接口感知「压缩仍在进行」，并在此期间锁定该会话输入，
 * 直到 {@code compacting=false} 再解锁。</p>
 */
export async function getCompactionStatus(conversationId: number): Promise<{
  compacting: boolean
  elapsedSec: number
  phase?: string
  /** 当前第几批（0 表示无批次信息） */
  batch?: number
  /** 总批数（0 表示无批次信息） */
  totalBatches?: number
}> {
  try {
    const res = await authFetch(`/api/deepseek/compaction/status?conversationId=${conversationId}`)
    if (!res.ok) return { compacting: false, elapsedSec: 0 }
    const data = await res.json()
    return {
      compacting: Boolean(data?.compacting),
      elapsedSec: Number(data?.elapsedSec) || 0,
      phase: typeof data?.phase === 'string' ? data.phase : '',
      batch: Number(data?.batch) || 0,
      totalBatches: Number(data?.totalBatches) || 0
    }
  } catch (e) {
    // 查询失败按「未压缩」处理：不能让一个可选的可观测性接口把输入永久锁死
    console.warn('查询压缩状态失败:', e)
    return { compacting: false, elapsedSec: 0 }
  }
}

/**
 * 上下文压缩详情（聊天页「上下文」面板用）。
 *
 * <p>与 {@link getCompactionStatus} 的分工：那个只回答「是否正在压缩」（用于锁输入框），
 * 本接口回答「离上限还有多远 / 距自动压缩还差多少 / 自动压缩为什么失败」。</p>
 */
export interface CompactionDetail {
  /** 压缩开关是否开启 */
  enabled: boolean
  /** 当前 Provider 的上下文窗口上限（token） */
  maxTokens: number
  /** 触发自动压缩的阈值比例（如 0.8） */
  compactThreshold: number
  /** 危险阈值比例（超过后请求可能被模型拒绝，如 0.9） */
  dropThreshold: number
  /** 告警阈值比例（如 0.6） */
  warningThreshold: number
  /** 是否正在压缩 */
  compacting: boolean
  /** 压缩阶段：guard / async / manual */
  phase?: string
  /** 已耗时（秒） */
  elapsedSec: number
  /** 当前第几批（0 表示无批次信息） */
  batch: number
  /** 总批数（0 表示无批次信息） */
  totalBatches: number
  /** 是否处于连续失败后的熔断期 */
  circuitOpen: boolean
  /** 熔断剩余秒数 */
  circuitRemainingSec: number
  /** 当前连续失败次数（熔断时会清零，所以需同时看 circuitOpen） */
  consecutiveFailures: number
  /** 最近一次失败时间（毫秒时间戳） */
  lastFailureAt?: number | null
  /** 最近一次失败原因（一句话） */
  lastFailureReason?: string | null
}

/**
 * 查询压缩详情（阈值 / 窗口上限 / 熔断与失败原因）。
 *
 * @param conversationId 会话 ID
 * @param providerCode   Provider 编码（决定窗口上限；不传走后端默认）
 */
export async function getCompactionDetail(
  conversationId: number,
  providerCode?: string
): Promise<CompactionDetail> {
  const query = new URLSearchParams({ conversationId: String(conversationId) })
  if (providerCode) query.set('providerCode', providerCode)
  const res = await authFetch(`/api/deepseek/compaction/detail?${query.toString()}`)
  if (!res.ok) throw new Error(`查询压缩详情失败（HTTP ${res.status}）`)
  /*
    字段映射（2026-12-08 用户反馈「手动压缩没正确显示时间」）：
    后端 CompactionDetail 记录的字段是 elapsedSeconds / circuitRemainingSeconds，
    前端类型与面板模板用的是 elapsedSec / circuitRemainingSec。
    旧实现直接 res.json() 透传 → 两个字段永远 undefined（面板显示「已用 undefineds」）。
    在这里做一次显式映射，模板与类型保持原样。
   */
  const data = await res.json()
  return {
    ...data,
    elapsedSec: Number(data?.elapsedSeconds) || 0,
    circuitRemainingSec: Number(data?.circuitRemainingSeconds) || 0
  }
}

/**
 * 手动触发一次压缩（「立即整理上下文」）。
 *
 * <p>后端忽略阈值与冷却、清除失败熔断，在后台线程执行；返回 accepted=false
 * 表示压缩未启用或该会话已有压缩任务在进行中。</p>
 */
export async function triggerCompaction(
  conversationId: number,
  providerCode?: string
): Promise<{ accepted: boolean; message: string }> {
  const query = new URLSearchParams({ conversationId: String(conversationId) })
  if (providerCode) query.set('providerCode', providerCode)
  const res = await authFetch(`/api/deepseek/compaction/compact?${query.toString()}`, {
    method: 'POST'
  })
  if (!res.ok) throw new Error(`触发压缩失败（HTTP ${res.status}）`)
  return res.json()
}

// ===== 附件上传 =====

export interface FileUploadResult {
  success: boolean
  attachmentId: string
  fileName: string
  extension: string
  size: number
  type: string  // text/pdf/word/excel/image
  error?: string
}

/**
 * 上传附件文件，后端暂存并返回附件ID
 * LLM 可通过 chat_attachment 工具读取内容（支持PDF/Word/Excel）
 * @param file 要上传的文件
 */
export async function uploadAttachment(file: File): Promise<FileUploadResult> {
  const formData = new FormData()
  formData.append('file', file)

  // uploadAttachment 使用 FormData，不能设置 Content-Type（让浏览器自动设 multipart boundary）
  const authHeader = await getAuthHeaders()

  const response = reportUnauthorizedOn401(
    await fetch('/api/deepseek/upload', {
      method: 'POST',
      headers: authHeader,
      body: formData
    })
  )
  return response.json()
}

/**
 * 非流式聊天请求（一次性返回完整回复，备用）。
 *
 * 后端只有 `POST /api/deepseek/chat/stream`（SSE），**没有**非流式的 `/deepseek/chat` 端点，
 * 所以这里不能直连（旧实现会 404），改为消费 {@link streamChat} 把流式事件聚合成一次性结果。
 */
export async function chat(
  message: string,
  sessionId?: number
): Promise<ApiResponse<ChatResponse>> {
  const contents: string[] = []
  const thoughts: string[] = []
  let resultSessionId = sessionId

  for await (const event of streamChat(message, sessionId)) {
    if (event.type === 'content') {
      contents.push(event.data)
    } else if (event.type === 'thinking' || event.type === 'resume') {
      thoughts.push(event.data)
    } else if (event.type === 'complete' && typeof event.sessionId === 'number') {
      resultSessionId = event.sessionId
    }
    // ask_user / agent_event 属交互类事件，非流式聚合场景直接忽略
  }

  return {
    code: 200,
    message: 'ok',
    data: {
      sessionId: resultSessionId,
      content: contents.join(''),
      thinking: thoughts.join('')
    }
  }
}

// ===== 补充需求 =====

/**
 * 中途补充需求，发送到正在执行的 ToolLoop 中
 * @param conversationId 会话ID
 * @param message 补充的需求内容
 */
export async function supplementRequest(conversationId: number, message: string): Promise<{ success: boolean; error?: string; message?: string }> {
  const authHeader = await getAuthHeaders()

  const response = reportUnauthorizedOn401(
    await fetch('/api/deepseek/supplement', {
      method: 'POST',
      headers: { ...authHeader, 'Content-Type': 'application/json' },
      body: JSON.stringify({ conversationId: String(conversationId), message })
    })
  )
  return response.json()
}

// ===== 提示词优化 =====

/**
 * 提示词优化结果。
 *
 * <p>为什么不再「失败就返回原文」：调用方无法区分「模型认为原文已经够好」和
 * 「接口 500 / 超时 / 没配模型」，只能统一提示「没有得到更好的表述」，
 * 用户点了按钮等十几秒却看到一句无关的话。这里把成功/失败与原因分开返回。</p>
 */
export interface OptimizePromptResult {
  /** 是否拿到了可用的优化结果 */
  ok: boolean
  /** 优化后的文本；失败时回落为原文，便于调用方无脑回填 */
  optimized: string
  /** 失败原因（ok=false 时非空） */
  error?: string
  /** 本次耗时（毫秒，用于「AI 优化完成 · 3.2s」这类反馈） */
  elapsedMs: number
  /** 后端实际使用的模型（便于排查是哪个模型拖慢/截断） */
  model?: string
}

/**
 * 前端兜底超时（毫秒）。
 *
 * <p>后端 PromptOptimizeService 内部超时 15s，但 provider 侧连接池卡住、
 * 网关不返回时前端 fetch 会一直挂着 —— 按钮转了半分钟用户只会以为页面死了。
 * 这里给 30s 兜底（后端 15s + 传输余量），到点主动 abort 并给出可读提示。</p>
 */
const OPTIMIZE_TIMEOUT = 30_000

/** 读取后端错误体里的可读信息（兼容裸 Map 与 ApiResponse 两种返回） */
function readOptimizeError(data: unknown): string {
  if (!data || typeof data !== 'object') return ''
  const record = data as Record<string, unknown>
  const candidate = record.error ?? record.message ?? record.msg
  return typeof candidate === 'string' ? candidate.trim() : ''
}

/**
 * 使用 LLM 优化用户消息，使其更清晰明确。
 *
 * <p>该接口返回的是**裸结构**（`{ success, optimized, error }`，没有 code/data 包装），
 * 所以不能走 http-client 的 `request()`（它会按 `code === 200` 校验并抛错），
 * 这里保留裸 fetch，但补齐三件事：401 跳登录、超时中断、失败原因透传。</p>
 *
 * @param message 原始用户消息
 */
export async function optimizePrompt(message: string, providerCode?: string): Promise<OptimizePromptResult> {
  const startedAt = Date.now()
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), OPTIMIZE_TIMEOUT)

  try {
    const authHeader = await getAuthHeaders()

    /*
      ★ 2026-11-17：必须带上「当前会话的 providerCode」。

      后端已改为「未指定 Provider 就不执行优化」——不再回退默认 Provider。
      原因：用户 Provider 列表里 deepseek（id=1）与 huoshan（id=34）的 sortOrder 同为 0，
      "默认"实际会落到 deepseek 官网，于是点一下「✨优化」扣的是另一个账户的余额。
    */
    const response = await fetch('/api/prompt/optimize', {
      method: 'POST',
      headers: { ...authHeader, 'Content-Type': 'application/json' },
      body: JSON.stringify(providerCode ? { message, providerCode } : { message }),
      signal: controller.signal
    })

    // token 失效：与 sse-client 保持一致，清 token 并跳登录，而不是静默「优化失败」
    if (response.status === 401) {
      notifyUnauthorized('登录已过期，请重新登录')
      return { ok: false, optimized: message, error: '登录已过期，请重新登录', elapsedMs: Date.now() - startedAt }
    }

    if (!response.ok) {
      return {
        ok: false,
        optimized: message,
        error: `优化接口返回 HTTP ${response.status}`,
        elapsedMs: Date.now() - startedAt
      }
    }

    const data: unknown = await response.json()
    const record = (data ?? {}) as Record<string, unknown>
    const optimized = typeof record.optimized === 'string' ? record.optimized.trim() : ''

    if (record.success === true && optimized) {
      return {
        ok: true,
        optimized,
        elapsedMs: typeof record.elapsedMs === 'number' ? record.elapsedMs : Date.now() - startedAt,
        model: typeof record.model === 'string' ? record.model : undefined
      }
    }

    return {
      ok: false,
      optimized: message,
      error: readOptimizeError(data) || '模型没有返回可用结果，请重试',
      elapsedMs: Date.now() - startedAt,
      model: typeof record.model === 'string' ? record.model : undefined
    }
  } catch (e) {
    const aborted = e instanceof DOMException && e.name === 'AbortError'
    let error: string
    if (aborted) {
      error = `优化超时（${OPTIMIZE_TIMEOUT / 1000} 秒未响应），请稍后重试`
    } else if (e instanceof SyntaxError) {
      // 老版本后端没有该接口时，静态资源回退会返回 index.html —— 直接说「接口坏了」比抛 JSON 解析错更好懂
      error = '优化接口返回了非 JSON 响应，后端服务可能版本过旧，请更新后重启'
    } else if (e instanceof TypeError && /fetch|network/i.test(e.message)) {
      error = '网络连接失败，请确认后端服务已启动'
    } else {
      error = e instanceof Error ? e.message || '未知错误' : '未知错误'
    }
    console.warn('提示词优化失败:', error)
    return { ok: false, optimized: message, error, elapsedMs: Date.now() - startedAt }
  } finally {
    clearTimeout(timer)
  }
}
