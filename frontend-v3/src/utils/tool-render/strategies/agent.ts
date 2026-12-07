/**
 * 子 Agent 策略：agent（fork / collect / batch_collect / inspect）与
 * agent_invoke（invoke / poll / wait / cancel）。
 *
 * <p>这两个工具的成功输出大量使用【】标题：【上下文模式】【最大迭代】【最终答复】
 * 【工具轨迹摘要】【B 会话 ID】——旧实现把它们全部当失败。策略里必须显式判成功。</p>
 */
import type { ToolModel, ToolStrategy } from '../types'
import {
  cleanup,
  detectErrorFromText,
  firstLine,
  headlineFromModel,
  isErrorText,
  truncate
} from '../shared'

const AGENT_ACTION_LABEL: Record<string, string> = {
  fork: '创建子任务',
  collect: '收集结果',
  batch_collect: '批量收集',
  inspect: '查看详情'
}

const INVOKE_ACTION_LABEL: Record<string, string> = {
  invoke: '发起委托',
  poll: '查询委托',
  wait: '等待委托',
  cancel: '取消委托'
}

function inferAgentAction(text: string): string {
  const head = firstLine(text)
  if (/已创建.*后台运行|已在后台运行|子Agent已创建/.test(text)) return 'fork'
  if (/批量收集|batch_collect/.test(text)) return 'batch_collect'
  if (/执行完毕|收集|【最终答复】/.test(text)) return 'collect'
  if (/详情|inspect|【工具轨迹摘要】/.test(head)) return 'inspect'
  return 'fork'
}

function inferInvokeAction(text: string): string {
  const head = firstLine(text)
  if (/委托已受理|已发起|B 会话 ID/.test(text)) return 'invoke'
  if (/等待|wait_mode/.test(head)) return 'wait'
  if (/已取消|cancel/.test(head)) return 'cancel'
  return 'poll'
}

function parseAgent(ctx: { name: string; detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const failed = isErrorText(text) || text.trimStart().startsWith('❌')
  const action = ctx.action || (ctx.name === 'agent' ? inferAgentAction(text) : inferInvokeAction(text))
  const label = ctx.name === 'agent'
    ? `子 Agent · ${AGENT_ACTION_LABEL[action] || '协作'}`
    : `智能体互调 · ${INVOKE_ACTION_LABEL[action] || '委托'}`
  return {
    kind: 'text',
    label,
    target: truncate(firstLine(text), 80),
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    text
  }
}

export const agentStrategy: ToolStrategy = {
  id: 'agent',
  match: name => name === 'agent',
  resolveAction: inferAgentAction,
  headline: ctx => headlineFromModel(parseAgent(ctx)),
  parse: parseAgent,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

export const agentInvokeStrategy: ToolStrategy = {
  id: 'agent_invoke',
  match: name => name === 'agent_invoke',
  resolveAction: inferInvokeAction,
  headline: ctx => headlineFromModel(parseAgent(ctx)),
  parse: parseAgent,
  detectError: ctx => detectErrorFromText(ctx.detail)
}
