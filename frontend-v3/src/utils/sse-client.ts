import { getAuthHeaders, notifyUnauthorized } from './http-client'

// ============================================================
// 流式聊天响应的事件类型
// ============================================================
export interface SkillMatchInfo {
  id: number
  name: string
  confidence: number
  usageCount: number
  triggerWords: string
  description: string
}

/**
 * 单个工具调用条目（tool_call_start.calls[]，2026-12-07）。
 *
 * <p>callId 是归并键（结果按它回填，不再按工具名猜）；action 只有后端知道
 * （结果文本里通常不写动作），前端靠它选择渲染策略。</p>
 */
export interface ToolCallInfo {
  callId: string
  name: string
  action?: string
  summary?: string
}

/** 工具调用开始事件数据（后端 tool_call_start JSON事件） */
export interface ToolCallStartData {
  /** 旧字段：工具名列表（保留向后兼容） */
  tools: string[]
  /** 旧字段：与 tools 等长的摘要列表（无摘要为 null） */
  summaries: Array<string | null>
  /** 新字段：结构化调用列表（权威数据） */
  calls?: ToolCallInfo[]
}

/**
 * 工具参数生成进度（后端 tool_call_progress JSON 事件，2026-12-18 新增）。
 *
 * <p>模型把大段内容（写大文件时的正文等）当工具参数一帧帧吐出来的期间，后端发的
 * 节流瞬时心跳：只推当下、不落库、重连不重放。前端据此先立一张「准备中」占位卡，
 * 等正式的工具调用开始事件到达时原地升级成常规卡片。</p>
 */
export interface ToolCallProgressData {
  /** 工具调用编号（Provider 给了才有） */
  callId?: string
  /** 参数序号（没有 callId 时做归并键） */
  index?: number
  name?: string
  action?: string
  /** 参数里能提前抠出来的目标（文件路径 / 命令 / URL） */
  target?: string
  /** 已生成的参数字符数 */
  chars?: number
}

/**
 * 媒体生成进度（后端 media_progress JSON 事件，2026-12-29 新增）。
 *
 * <p>图像/视频生成执行期间的瞬时进度：只推当下、不落库、重连不重放。
 * 前端据此把正文区加载卡片的文案换成真实阶段（如「视频生成中 · 已等待 12 秒」）。</p>
 */
export interface MediaProgressData {
  /** 工具调用编号（与 tool_call_start / tool_result 的 callId 对应） */
  callId?: string
  name?: string
  /** 机器可读阶段：submitting / submitted / generating / running / downloading 等 */
  stage?: string
  /** 展示文案 */
  message?: string
}

/**
 * 结构化工具结果（tool_result 事件，2026-12-07）。
 *
 * <p>status 由后端 {@code ToolCallResult.isError()} 等权威判据给出，
 * 前端不再用「首行是不是【…】」猜成败。</p>
 */
export interface ToolResultData {
  callId: string
  name: string
  action?: string
  /**
   * 结果状态：三态 + unknown。
   *
   * <p>unknown = 后端给了本端不认识的值（如未来新增 timeout）。与历史链路
   * {@code chat-mapper.toToolState} 口径一致——未知值绝不当成功，展示「未返回」。</p>
   */
  status: 'success' | 'error' | 'cancelled' | 'unknown'
  /**
   * 结构化错误码（2026-12-07）：INVALID_ARGS / NOT_FOUND / PERMISSION_DENIED / TIMEOUT /
   * BUSINESS_ERROR / INTERNAL / NOT_EXECUTED 等。
   * 与历史链路 MessageResponse.toolErrorCode 同源——两条链路字段必须一致，否则同一条
   * 调用在实时卡片与历史卡片上表现不同。
   */
  errorCode?: string
  summary?: string
  content: string
  meta?: Record<string, unknown>
}

/** 委托进度心跳事件数据（后端 delegate_progress JSON事件，2026-09-21）：
 *  A 会话在 await 阻塞期间每 ~5s 收到一次，用于委托工具卡展示「已等待时长」与跳转 B 会话。
 *  ⚠️ 目标会话用 targetSessionId 字段（sessionId 被解析器占用为「当前会话 ID」）。 */
export interface DelegateProgressData {
  callId?: string
  targetSessionId?: number
  targetAgent?: string
  status?: string
  elapsedSec?: number
  /** 2026-12-17 二期：可选增量字段（外部 ACP 任务用；旧字段语义不变） */
  phase?: string
  textDelta?: string
  /** AGENT（内部智能体）/ ACP_AGENT（外部 ACP Agent，2026-12-17 二期） */
  targetKind?: string
}

/**
 * 上下文压缩状态事件（后端 compaction_status JSON 事件，2026-11-26）。
 *
 * <p>守卫压缩期间后端每 15s 推一条 running（elapsedSec 递增），结束时推 done。
 * 前端按会话只保留「最新一条」，用它顶掉旧状态 —— 不要再走 thinking 通道累加，
 * 否则会显示成「已用 15 秒 / 已用 30 秒…」一长串。</p>
 */
export interface CompactionStatusData {
  conversationId?: number
  /** running = 正在压缩；done = 已结束；failed = 失败（本次放弃，按原上下文继续） */
  status: 'running' | 'done' | 'failed'
  elapsedSec?: number
  message?: string
  /** 当前第几批（2026-12-05：分批进度，0/缺省表示无批次信息） */
  batch?: number
  /** 总批数 */
  totalBatches?: number
}

/** 任务错误事件数据（后端 task_error JSON事件）：LLM 接口错误的用户友好反馈
 *  任务因错误停止（非人为停止、非正常完成）时由后端下发：
 *  前端在聊天区展示错误详情（标题+原因+解决建议），并在输入区提供「一键继续」任务恢复入口。
 *  映射自 DeepSeek 官方错误码表：https://api-docs.deepseek.com/zh-cn/quick_start/error_codes */
export interface TaskErrorData {
  /** 简短标题（如「余额不足（HTTP 402）」） */
  title?: string
  /** 完整说明（原因 + 解决建议 + 原始信息） */
  message: string
  /** HTTP 状态码（网络类异常无） */
  status?: number
  /** 错误分类键（如 insufficient_balance / rate_limit / network_error / context_length_exceeded） */
  errorKey?: string
  /** 是否建议稍后重试（429/5xx/网络类为 true） */
  retryable?: boolean
  /** 原始错误详情（截断） */
  raw?: string
}

export type StreamChatEvent = {
  type: 'thinking' | 'content' | 'complete' | 'resume'
  data: string
  sessionId?: number
} | {
  type: 'ask_user'
  data: { uuid: string; question: string; askType?: string; toolName?: string; filePath?: string; fullDetail?: string }
  sessionId?: number
} | {
  /** ask_user 已被答复（可能是桌宠「授权值守」自动提交的）→ 聊天页据此收掉授权卡 */
  type: 'ask_user_answered'
  data: { uuid: string }
  sessionId?: number
} | {
  type: 'agent_event'
  data: AgentStreamEvent
  sessionId?: number
} | {
  type: 'tool_call_start'
  data: ToolCallStartData
  sessionId?: number
} | {
  type: 'tool_call_progress'
  data: ToolCallProgressData
  sessionId?: number
} | {
  type: 'media_progress'
  data: MediaProgressData
  sessionId?: number
} | {
  type: 'tool_result'
  data: ToolResultData
  sessionId?: number
} | {
  type: 'delegate_progress'
  data: DelegateProgressData
  sessionId?: number
} | {
  type: 'compaction_status'
  data: CompactionStatusData
  sessionId?: number
} | {
  type: 'task_error'
  data: TaskErrorData
  sessionId?: number
} | {
  type: 'error'
  data: string
  sessionId?: number
}

/**
 * 子Agent流式事件（与SSE事件格式对应）
 */
export interface AgentStreamEvent {
  event: 'agent_forked' | 'agent_thinking' | 'agent_tool_call'
       | 'agent_status' | 'agent_completed' | 'agent_skill_match'
  agent_id: string
  name?: string
  status?: string
  tool_name?: string
  file_path?: string
  result?: string
  reasoning_content?: string
  skills?: SkillMatchInfo[]
  summary?: string
}

// ============================================================
// SSE 流解析器
// ============================================================
export class SseParser {
  private inThinking = false
  private thinkingContent = ''
  sessionId?: number

  /**
   * 解析数据块并生成事件
   */
  processDataChunk(dataChunk: string): StreamChatEvent | null {
    /*
      心跳保活帧直接丢弃（后端 SseBatchUtil.HEARTBEAT_PAYLOAD = {"event":"heartbeat"}）。
      为什么仍要显式判断：这类载荷即使落到下方「非 JSON 当正文」分支也会被丢弃，
      但那依赖「单键 JSON 恰好无 sessionId」这一隐含前提；将来若给心跳加字段
      （如 ts / seq），隐含前提会破，心跳就可能被当正文渲染进界面。
      显式判断把这件事变成契约，而不是巧合。
    */
    if (dataChunk.trim() === '{"event":"heartbeat"}') {
      return null
    }

    // 尝试解析为JSON
    try {
      const parsed = JSON.parse(dataChunk)
      if (parsed.sessionId !== undefined) {
        this.sessionId = parsed.sessionId
      }
      // 处理 ask_user 事件
      if (parsed.event === 'ask_user') {
        return { type: 'ask_user', data: { uuid: parsed.uuid, question: parsed.question, askType: parsed.askType, toolName: parsed.toolName, filePath: parsed.filePath, fullDetail: parsed.fullDetail }, sessionId: this.sessionId }
      }
      // 2026-12-21：ask_user 已被答复（典型：桌宠值守自动批准）→ 前端收掉对应授权卡
      if (parsed.event === 'ask_user_answered') {
        return { type: 'ask_user_answered', data: { uuid: parsed.uuid }, sessionId: this.sessionId }
      }
      // 处理 tool_call_start 事件（工具调用开始，前端显示加载动画）
      if (parsed.event === 'tool_call_start') {
        return {
          type: 'tool_call_start',
          data: {
            tools: parsed.tools || [],
            summaries: parsed.summaries || [],
            calls: Array.isArray(parsed.calls) ? parsed.calls : undefined
          },
          sessionId: this.sessionId
        }
      }
      // 处理工具参数生成进度事件（tool_call_progress：大参数期间的节流心跳）
      if (parsed.event === 'tool_call_progress') {
        return {
          type: 'tool_call_progress',
          data: {
            callId: typeof parsed.callId === 'string' && parsed.callId ? parsed.callId : undefined,
            index: typeof parsed.index === 'number' ? parsed.index : undefined,
            name: typeof parsed.name === 'string' ? parsed.name : '',
            action: typeof parsed.action === 'string' ? parsed.action : undefined,
            target: typeof parsed.target === 'string' ? parsed.target : undefined,
            chars: typeof parsed.chars === 'number' ? parsed.chars : 0
          },
          sessionId: this.sessionId
        }
      }
      // 处理媒体生成进度事件（media_progress：图像/视频生成中的阶段与等待文案）
      if (parsed.event === 'media_progress') {
        return {
          type: 'media_progress',
          data: {
            callId: typeof parsed.callId === 'string' && parsed.callId ? parsed.callId : undefined,
            name: typeof parsed.name === 'string' ? parsed.name : '',
            stage: typeof parsed.stage === 'string' ? parsed.stage : undefined,
            message: typeof parsed.message === 'string' ? parsed.message : undefined
          },
          sessionId: this.sessionId
        }
      }
      // 处理 tool_result 事件（结构化结果：成败 / 动作 / 元数据，2026-12-07）
      if (parsed.event === 'tool_result') {
        return {
          type: 'tool_result',
          data: {
            callId: parsed.callId || '',
            name: parsed.name || '',
            action: parsed.action,
            /*
              只认三态；未知值给 'unknown'（2026-12-08 审查修复）。
              旧实现把未知值强转 'success'，与历史链路「未知不得当成功」的口径相反：
              后端将来新增状态（如 timeout）时，同一次调用实时卡显示「已完成」、历史卡显示推断结果。
             */
            status: parsed.status === 'success' || parsed.status === 'error' || parsed.status === 'cancelled'
              ? parsed.status
              : 'unknown',
            // 原样透传（后端新增码不阻断展示）；消费方按码判断语义，不做闭集校验
            errorCode: typeof parsed.errorCode === 'string' ? parsed.errorCode : undefined,
            summary: parsed.summary,
            content: typeof parsed.content === 'string' ? parsed.content : '',
            meta: parsed.meta && typeof parsed.meta === 'object' ? parsed.meta : undefined
          },
          sessionId: this.sessionId
        }
      }
      // 处理 delegate_progress 事件（委托进度心跳：A 会话 await 阻塞期间每 ~5s 一次，2026-09-21）
      // ⚠️ 目标会话用 targetSessionId 字段（sessionId 被解析器占用为「当前会话 ID」，不可占用）
      if (parsed.event === 'delegate_progress') {
        return {
          type: 'delegate_progress',
          data: {
            callId: parsed.callId,
            targetSessionId: parsed.targetSessionId,
            targetAgent: parsed.targetAgent,
            status: parsed.status,
            elapsedSec: parsed.elapsedSec
          },
          sessionId: this.sessionId
        }
      }
      // 上下文压缩状态（2026-11-26）：running 每 15s 一条（elapsedSec 递增），done 收尾。
      // 前端按会话只存最新一条 → 新状态天然顶掉旧状态，不再像 thinking 那样累加。
      if (parsed.event === 'compaction_status') {
        return {
          type: 'compaction_status',
          data: {
            conversationId: parsed.conversationId,
            status: parsed.status === 'done' || parsed.status === 'failed' ? parsed.status : 'running',
            elapsedSec: typeof parsed.elapsedSec === 'number' ? parsed.elapsedSec : 0,
            message: parsed.message || '',
            batch: typeof parsed.batch === 'number' ? parsed.batch : 0,
            totalBatches: typeof parsed.totalBatches === 'number' ? parsed.totalBatches : 0
          },
          sessionId: this.sessionId
        }
      }
      // 处理子Agent事件（agent_forked / agent_thinking / agent_tool_call 等）
      if (typeof parsed.event === 'string' && parsed.event.startsWith('agent_')) {
        return {
          type: 'agent_event',
          data: parsed as AgentStreamEvent,
          sessionId: this.sessionId
        }
      }
      // 处理 resume 事件
      if (parsed.event === 'resume') {
        return { type: 'resume', data: '', sessionId: this.sessionId }
      }
      // 处理 task_error 事件（任务因 LLM 接口错误停止：标题+原因+解决建议，
      // 供前端展示错误详情并提供「一键继续」任务恢复入口）——映射自 DeepSeek 官方错误码表
      if (parsed.event === 'task_error') {
        return {
          type: 'task_error',
          data: {
            title: parsed.title,
            message: parsed.message || '任务因错误中断，可点击「继续任务」重试。',
            status: parsed.status,
            errorKey: parsed.errorKey,
            retryable: parsed.retryable,
            raw: parsed.raw
          },
          sessionId: this.sessionId
        }
      }
      // 处理新的DeepSeek流式格式 (choices[0].delta)
      if (parsed.choices && Array.isArray(parsed.choices) && parsed.choices.length > 0) {
        const choice = parsed.choices[0]
        if (choice.delta) {
          if (choice.delta.reasoning_content !== undefined && choice.delta.reasoning_content !== null && choice.delta.reasoning_content !== '') {
            return { type: 'thinking', data: choice.delta.reasoning_content, sessionId: this.sessionId }
          } else if (choice.delta.content !== undefined && choice.delta.content !== null && choice.delta.content !== '') {
            return { type: 'content', data: choice.delta.content, sessionId: this.sessionId }
          }
          return null
        }
      }
      // 向后兼容：处理旧的字段格式
      if (parsed.thinking !== undefined) {
        return { type: 'thinking', data: parsed.thinking, sessionId: this.sessionId }
      } else if (parsed.content !== undefined) {
        return { type: 'content', data: parsed.content, sessionId: this.sessionId }
      } else if (typeof parsed === 'string') {
        return { type: 'content', data: parsed, sessionId: this.sessionId }
      } else if (this.sessionId !== undefined && Object.keys(parsed).length <= 2 && 'sessionId' in parsed) {
        // 纯 sessionId 事件（后端在第一个事件中发送的真实会话 ID）
        // 返回一个空 content 事件将 sessionId 传递给上层，不要丢弃
        return { type: 'content', data: '', sessionId: this.sessionId }
      } else {
        return null
      }
    } catch {
      // 不是JSON，继续处理
    }

    // 处理 [DONE] 标记
    if (dataChunk.trim() === '[DONE]') {
      return { type: 'complete', data: '', sessionId: this.sessionId }
    }

    // 处理 <think> 标签
    let chunk = dataChunk

    const thinkStartIndex = chunk.indexOf('<think>')
    if (thinkStartIndex !== -1) {
      this.inThinking = true
      this.thinkingContent = ''
      chunk = chunk.substring(thinkStartIndex + 7)
      if (chunk) {
        this.thinkingContent += chunk
        return { type: 'thinking', data: this.thinkingContent, sessionId: this.sessionId }
      } else {
        return null
      }
    }

    const thinkEndIndex = chunk.indexOf('</think>')
    if (thinkEndIndex !== -1) {
      const beforeEnd = chunk.substring(0, thinkEndIndex)
      if (beforeEnd) {
        this.thinkingContent += beforeEnd
      }
      const result: StreamChatEvent = { type: 'thinking', data: this.thinkingContent, sessionId: this.sessionId }
      this.inThinking = false
      this.thinkingContent = ''
      return result
    }

    if (this.inThinking) {
      this.thinkingContent += chunk
      return { type: 'thinking', data: this.thinkingContent, sessionId: this.sessionId }
    }

    if (chunk) {
      return { type: 'content', data: chunk, sessionId: this.sessionId }
    }

    return null
  }

  /**
   * 从一行中提取 data: 前缀后的数据块
   */
  extractDataChunks(line: string): string[] {
    const match = line.match(/^data:\s?(.*)/)
    if (match) {
      return [match[1]]
    }
    if (line.trim()) {
      return [line]
    }
    return []
  }
}

// ============================================================
// SSE 流读取器 — 将 ReadableStream 转换为 AsyncGenerator
// ============================================================
export async function* readSseStream(
  url: string,
  options: {
    method?: string
    body?: unknown
    signal?: AbortSignal
  } = {}
): AsyncGenerator<StreamChatEvent, void, unknown> {
  const { method = 'GET', body, signal } = options

  const authHeader = await getAuthHeaders()

  const fetchOptions: RequestInit = {
    method,
    headers: {
      'Content-Type': 'application/json',
      ...authHeader,
      'Accept': 'text/event-stream'
    },
    signal
  }

  if (body && method === 'POST') {
    fetchOptions.body = JSON.stringify(body)
  }

  const response = await fetch(url, fetchOptions)

  if (!response.ok) {
    if (response.status === 401) {
      /*
        token 失效（后端重启最常见的后果：TokenStore 是内存缓存，不是 Redis）。

        走统一未授权出口：清 token + 触发 router 注册的回调 → 跳 /login。
        早期这里的注释写的是「v3 没有 /login 路由，所以只清 token」——
        那是 L19 补齐显式登录之前的旧前提；现在继续只清 token，
        用户会卡在一个「发消息只报 401、又退不出去」的页面里。
      */
      notifyUnauthorized('登录已过期，请重新登录')
    }
    // ★ 尝试读取错误响应体，提取后端返回的具体错误信息
    //   （如「没有可用的 LLM Provider，请先在 LLM管理 页面配置一个 Provider」），
    //   替代只显示状态码——聊天页 catch 会把该 message 直接展示给用户
    let detail = ''
    try {
      const text = await response.text()
      if (text) {
        try {
          const json = JSON.parse(text)
          detail = json?.message || json?.error || ''
        } catch {
          detail = text.length > 200 ? text.slice(0, 200) : text
        }
      }
    } catch { /* ignore */ }
    throw new Error(detail
      ? `请求失败（HTTP ${response.status}）：${detail}`
      : `SSE请求失败，状态码: ${response.status}`)
  }

  const reader = response.body?.getReader()
  if (!reader) {
    throw new Error('响应体不可读')
  }

  const decoder = new TextDecoder()
  const parser = new SseParser()
  let buffer = ''

  /*
    ★ 空闲超时兜底（2026-11-17 修复「内容已输出完但前端仍显示生成中」）。

    现象：后端日志已打出「流式响应完成」（Controller 的 doOnComplete），
    但前端 for-await 迟迟不结束，assistant.streaming 一直为 true，用户只能手动点「停止生成」。

    根因：`await reader.read()` 没有超时保护。SSE 依赖「服务端关闭连接 → read() 返回 done」
    来收尾；但在 HTTP/2 / Electron 的 fetch 实现下，服务端正常结束时 read() 可能长期
    pending 而不返回 done（同轮日志里还出现了 HTTP/2 `ignoring DATA frame` 痕迹），
    生成器就永久挂在这一次 read 上，consumeChatStream 的 finally 永远不执行。

    修法：给每次 read() 套空闲超时（后端静默 15s 会补心跳，这里取 120s ≈ 8 倍余量）。
    2026-12-08：超时从 90s 提到 120s，且不再「静默收尾」——之前用户只看到回答突然结束、
    以为 LLM 请求莫名中断；现在先发一条提示说明原因，并告知「任务可能仍在后台，刷新可重新连接」。
    超时即判定连接已死，取消 reader 并正常跳出循环 —— 下面的 `yield { type: 'complete' }`
    照常执行，前端状态正常收尾；「用户主动停止」走上面的 signal.aborted 分支，不受影响。
  */
  const READ_IDLE_TIMEOUT_MS = 120_000

  try {
    while (true) {
      // 检查是否已被用户中止（AbortController.abort()）
      // 注意：reader.read() 在某些环境中不会因 signal abort 而抛错，
      // 所以需要显式检查 signal.aborted 来确保取消生效
      if (signal?.aborted) {
        await reader.cancel()
        throw new DOMException('The operation was aborted', 'AbortError')
      }

      // 空闲超时守卫：避免「服务端已结束但 read() 不返回 done」时永久悬挂
      let idleTimer: ReturnType<typeof setTimeout> | undefined
      const idleGuard = new Promise<'__IDLE__'>((resolve) => {
        idleTimer = setTimeout(() => resolve('__IDLE__'), READ_IDLE_TIMEOUT_MS)
      })
      const readResult = await Promise.race([reader.read(), idleGuard])
      if (idleTimer) clearTimeout(idleTimer)
      if (readResult === '__IDLE__') {
        // 长时间无任何数据（含心跳）→ 判定连接已死，主动取消并告知用户原因
        console.warn(`[sse] 连接空闲超时（${READ_IDLE_TIMEOUT_MS / 1000}s 无数据，含心跳），判定连接已死`)
        try {
          await reader.cancel()
        } catch { /* 连接已断，忽略 */ }
        yield {
          type: 'thinking',
          data: '\n\n（⚠️ 连接空闲超时，已断开；任务可能仍在后台运行。刷新页面可重新连接查看进度。）\n\n'
        }
        break
      }

      const { done, value } = readResult
      if (done) break

      // 读取到数据后再检查一次（避免在 reader.read() 阻塞期间 abort 但未抛错）
      if (signal?.aborted) {
        await reader.cancel()
        throw new DOMException('The operation was aborted', 'AbortError')
      }

      buffer += decoder.decode(value, { stream: true })

      const lines = buffer.split('\n')
      buffer = lines.pop() || ''

      for (const line of lines) {
        if (line.trim() === '') continue

        const dataChunks = parser.extractDataChunks(line)
        for (const dataChunk of dataChunks) {
          const event = parser.processDataChunk(dataChunk)
          if (event) {
            yield event
          }
        }
      }
    }

    // 处理buffer中剩余的内容
    if (buffer !== '') {
      const dataChunks = parser.extractDataChunks(buffer)
      for (const dataChunk of dataChunks) {
        const event = parser.processDataChunk(dataChunk)
        if (event) {
          yield event
        }
      }
    }

    yield { type: 'complete', data: '' }
  } finally {
    reader.releaseLock()
  }
}
