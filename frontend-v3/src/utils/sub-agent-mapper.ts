import type { ChatMessageModel, ToolCallItem } from '../components/ChatMessage.vue'
import type { SubAgentMessage } from '../api/sub-agent'

/**
 * 子Agent消息 → 聊天消息模型（详情页复用 ChatMessage 渲染，2026-12-08）。
 *
 * <h3>为什么要转换</h3>
 * <p>后端返回的是「LLM 消息序列」（user / assistant / tool 三种角色，工具结果单独成条），
 * 而聊天组件消费的是「一条 AI 回复 = 正文 + 思考 + 工具卡片」的聚合模型。
 * 直接丢给组件会出现三类问题：工具结果单独成气泡、tool_calls 与结果对不上、
 * 中途多轮 assistant 被拆成好几条消息。所以聚合必须在一处完成（本文件），
 * 组件与页面都不各自处理。</p>
 *
 * <h3>配对规则</h3>
 * <p>工具结果按 {@code toolCallId} 回填到对应卡片（不按顺序猜）。配不上的结果
 * 降级为正文追加，宁可展示得丑一点，也不静默丢内容。</p>
 */
export function toSubAgentChatMessages(messages: SubAgentMessage[], agentName: string): ChatMessageModel[] {
  const out: ChatMessageModel[] = []
  let current: ChatMessageModel | null = null
  const toolIndex = new Map<string, number>()

  const pushAssistant = (): ChatMessageModel => {
    const msg: ChatMessageModel = {
      id: `sa-a-${out.length}`,
      role: 'assistant',
      content: '',
      agentName,
      process: [],
      tools: []
    }
    out.push(msg)
    current = msg
    return msg
  }

  for (const msg of messages) {
    if (msg.role === 'user') {
      current = null
      out.push({
        id: `sa-u-${out.length}`,
        role: 'user',
        content: msg.content || ''
      })
      continue
    }

    if (msg.role === 'assistant') {
      const target = current ?? pushAssistant()
      if (msg.reasoning) {
        /*
          思考合并成一段（2026-12-08 用户反馈「思考渲染一节一节的」）：
          主 Agent（chat-mapper）是整轮 thinking 合并成一条 ProcessItem；
          这里旧实现每个 iteration 各推一条，展开后就是满屏「思考」小标签。
          用 \n\n 拼接保持段落分隔，视觉上与主 Agent 一致。
         */
        const existing = target.process!.find(p => p.tag === '思考')
        if (existing) {
          existing.text += `\n\n${msg.reasoning}`
        } else {
          target.process!.push({ tag: '思考', text: msg.reasoning })
        }
      }
      if (msg.content) {
        target.content = target.content ? `${target.content}\n${msg.content}` : msg.content
      }
      for (const call of msg.toolCalls ?? []) {
        const index = target.tools!.length
        const tool: ToolCallItem = {
          key: call.id,
          callId: call.id,
          name: call.name,
          summary: summarizeArgs(call.arguments),
          detail: call.arguments,
          state: 'running'
        }
        target.tools!.push(tool)
        if (call.id) toolIndex.set(call.id, index)
      }
      continue
    }

    if (msg.role === 'tool') {
      const target = current ?? pushAssistant()
      const index = msg.toolCallId ? toolIndex.get(msg.toolCallId) : undefined
      const tool = index !== undefined ? target.tools![index] : undefined
      if (tool) {
        tool.detail = [tool.detail, msg.content || ''].filter(Boolean).join('\n\n---\n\n')
        tool.state = msg.status === 'error' ? 'failed' : 'done'
      } else {
        // 配不上调用项：作为正文追加，避免工具输出被静默丢弃
        target.content = `${target.content ? `${target.content}\n\n` : ''}${msg.content || ''}`
      }
    }
  }

  return out
}

/** 工具参数摘要：折叠态只显示前 120 字（完整参数在展开后的工具卡片里） */
function summarizeArgs(args?: string): string {
  if (!args) return ''
  const text = args.trim()
  if (text.length <= 120) return text
  return `${text.slice(0, 120)}…`
}
