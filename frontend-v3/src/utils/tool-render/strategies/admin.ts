/**
 * 管理与检索策略：mcp_server_manager / schedule_task / project_info /
 * query_tool_history / chat_attachment / ask_clarification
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

function textModel(label: string, text: string, badge?: string): ToolModel {
  const failed = isErrorText(text)
  return {
    kind: 'text',
    label,
    target: truncate(firstLine(text), 80),
    badge,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    text
  }
}

/* ============================================================================
 * mcp_server_manager
 * ========================================================================== */

function parseMcpManager(ctx: { detail: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const count = text.match(/MCP 服务器列表：共 (\d+) 个/)?.[1]
  return textModel('MCP 服务器', text, count ? `${count} 个` : undefined)
}

export const mcpManagerStrategy: ToolStrategy = {
  id: 'mcp_server_manager',
  match: name => name === 'mcp_server_manager',
  headline: ctx => headlineFromModel(parseMcpManager(ctx)),
  parse: parseMcpManager,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * schedule_task
 * ========================================================================== */

function parseSchedule(ctx: { detail: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const m = text.match(/定时任务列表：共 (\d+) 个（启用 (\d+) \/ 禁用 (\d+)）/)
  return textModel('定时任务', text, m ? `${m[1]} 个（${m[2]} 启用）` : undefined)
}

export const scheduleStrategy: ToolStrategy = {
  id: 'schedule_task',
  match: name => name === 'schedule_task',
  headline: ctx => headlineFromModel(parseSchedule(ctx)),
  parse: parseSchedule,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * project_info：【模块结构】/【依赖列表】是**成功**标题
 * ========================================================================== */

function parseProjectInfo(ctx: { detail: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const modules = (text.match(/^[-*]\s+\S+/gm) || []).length
  const deps = text.match(/依赖列表[\s\S]{0,20}?共 (\d+) 个/)?.[1]
  const badge = deps ? `${deps} 依赖` : modules ? `${modules} 模块` : undefined
  return textModel('项目信息', text, badge)
}

export const projectInfoStrategy: ToolStrategy = {
  id: 'project_info',
  match: name => name === 'project_info',
  headline: ctx => headlineFromModel(parseProjectInfo(ctx)),
  parse: parseProjectInfo,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * query_tool_history
 * ========================================================================== */

export const toolHistoryStrategy: ToolStrategy = {
  id: 'query_tool_history',
  match: name => name === 'query_tool_history',
  headline: ctx => headlineFromModel(parseToolHistory(ctx)),
  parse: parseToolHistory,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

function parseToolHistory(ctx: { detail: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const count = (text.match(/^=== /gm) || []).length
  return textModel('历史工具调用', text, count ? `${count} 条` : undefined)
}

/* ============================================================================
 * chat_attachment：按文件类型返回不同形态，统一 text（Word/PDF/Excel 已是结构化文本）
 * ========================================================================== */

function parseAttachment(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const size = text.match(/共 (\d+) 字符/)?.[1]
  return textModel('附件读取', text, size ? `${size} 字符` : undefined)
}

export const attachmentStrategy: ToolStrategy = {
  id: 'chat_attachment',
  match: name => name === 'chat_attachment',
  headline: ctx => headlineFromModel(parseAttachment(ctx)),
  parse: parseAttachment,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * ask_clarification：提问本身不会「执行失败」
 * ========================================================================== */

export const askStrategy: ToolStrategy = {
  id: 'ask_clarification',
  match: name => name === 'ask_clarification',
  headline: ctx => headlineFromModel(textModel('向用户提问', cleanup(ctx.detail))),
  parse: ctx => textModel('向用户提问', cleanup(ctx.detail)),
  detectError: () => null
}
