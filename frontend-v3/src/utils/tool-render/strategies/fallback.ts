/**
 * 兜底策略：MCP 动态工具 / 未知工具
 *
 * <p><b>MCP 工具没有统一命名前缀</b>（tool_prefix 可自定义，默认「服务器名小写 + _」），
 * 所以不能靠名字匹配，必须由注册表的 source 字段调度（见 registry.resolveStrategy）。</p>
 */
import type { ToolModel, ToolStrategy } from '../types'
import {
  cleanup,
  firstLine,
  headlineFromModel,
  safeJsonParse,
  truncate
} from '../shared'

function parseMcpTool(ctx: { detail: string; name: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const trimmed = text.trimStart()
  const failed =
    /【MCP-[^】]*工具执行失败】/.test(trimmed) ||
    /【MCP-[^】]*】工具 [^ ]+ 调用失败/.test(trimmed) ||
    trimmed.startsWith('❌')
  const json = !failed && (trimmed.startsWith('{') || trimmed.startsWith('[')) ? safeJsonParse(trimmed) : null
  return {
    kind: json ? 'json' : 'text',
    label: 'MCP 工具',
    target: truncate(firstLine(text), 80),
    badge: json ? 'JSON' : undefined,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    json: json || undefined,
    text: json ? undefined : text
  }
}

export const mcpToolStrategy: ToolStrategy = {
  id: 'mcp_tool',
  match: () => false,
  headline: ctx => headlineFromModel(parseMcpTool(ctx)),
  parse: parseMcpTool,
  detectError: ctx => {
    const text = cleanup(ctx.detail)
    if (/【MCP-[^】]*工具执行失败】/.test(text)) {
      return { title: 'MCP 工具执行失败', message: text }
    }
    if (/【MCP-[^】]*】工具 [^ ]+ 调用失败/.test(text)) {
      return { title: 'MCP 工具调用失败', message: text }
    }
    if (text.trimStart().startsWith('❌')) {
      return { title: 'MCP 工具失败', message: text.replace(/^❌\s*/, '') }
    }
    // 注意：「执行完成，无返回内容」是成功，绝不能落进这里
    return null
  }
}

/**
 * 未知工具兜底：显示「工具名 + 首行 + 原文」，**不判失败**。
 *
 * <p>宁可显示「未标注」，也不要把成功挂在错误色上——这正是本轮要修的核心问题。</p>
 */
function parseFallback(ctx: { detail: string; name: string }): ToolModel {
  const text = cleanup(ctx.detail)
  return {
    kind: text.trimStart().startsWith('{') || text.trimStart().startsWith('[') ? 'json' : 'text',
    label: '工具输出',
    target: truncate(firstLine(text), 80),
    tone: 'muted',
    failed: false,
    meta: [],
    text
  }
}

export const fallbackStrategy: ToolStrategy = {
  id: 'fallback',
  match: () => true,
  headline: ctx => headlineFromModel(parseFallback(ctx)),
  parse: parseFallback,
  detectError: () => null
}
