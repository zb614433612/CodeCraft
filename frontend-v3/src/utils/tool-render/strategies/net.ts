/**
 * 网络类工具策略：web_search / web_fetch / http_request / check_network
 */
import type { ToolListItem, ToolModel, ToolStrategy } from '../types'
import {
  cleanup,
  detectErrorFromText,
  firstLine,
  headlineFromModel,
  safeJsonParse,
  shortPath,
  truncate,
  toNumber,
  valueOf
} from '../shared'

/* ============================================================================
 * web_search / web_fetch
 * ========================================================================== */

function parseWebSearch(text: string): ToolModel {
  const lines = text.split('\n')
  const results: ToolListItem[] = []
  let current: ToolListItem | null = null
  for (const line of lines) {
    const t = line.trim()
    const head = t.match(/^(\d+)\.\s+(.+)$/)
    if (head && !/^链接[:：]/.test(t)) {
      current = { title: head[2], subtitle: undefined, text: undefined }
      results.push(current)
      continue
    }
    if (!current) continue
    const link = t.match(/^链接[:：]\s*(\S+)/)
    if (link) {
      current.subtitle = shortPath(link[1])
      continue
    }
    const source = t.match(/^来源[:：]\s*(.+)$/)
    if (source) {
      current.subtitle = current.subtitle || source[1].trim()
      continue
    }
    if (!current.text && t && !/^---|^（检索源状态|^检索源状态/.test(t)) current.text = truncate(t, 200)
  }
  const count = results.length
  return {
    kind: 'list',
    label: '联网搜索',
    target: valueOf(lines, '搜索关键词', 'query') || undefined,
    badge: count ? `${count} 条` : undefined,
    tone: count ? 'accent' : 'warn',
    failed: false,
    meta: [],
    list: results.slice(0, 12)
  }
}

function parseWebFetch(text: string): ToolModel {
  const lines = text.split('\n')
  const url = text.match(/^---\s*网页内容:\s*(.+?)\s*---/)?.[1] || ''
  const bodyStart = lines.findIndex(l => /^---\s*网页内容:/.test(l.trim()))
  const body = bodyStart === -1 ? text : lines.slice(bodyStart + 1).join('\n').trim()
  return {
    kind: 'text',
    label: '抓取网页',
    target: url ? shortPath(url) : undefined,
    badge: body ? `${body.length} 字符` : undefined,
    tone: 'accent',
    failed: false,
    meta: [],
    text: body
  }
}

function parseWeb(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const isFetch = ctx.action === 'fetch' || /^---\s*网页内容:/.test(firstLine(text))
  return isFetch ? parseWebFetch(text) : parseWebSearch(text)
}

export const webStrategy: ToolStrategy = {
  id: 'web',
  match: name => name === 'web_search' || name === 'web_fetch',
  resolveAction: detail => (/^---\s*网页内容:/.test(firstLine(cleanup(detail))) ? 'fetch' : 'search'),
  headline: ctx => headlineFromModel(parseWeb(ctx)),
  parse: parseWeb,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * http_request：响应体是裸 JSON（没有工具前缀），成败看前缀表
 * ========================================================================== */

function parseHttp(ctx: { detail: string; action?: string; meta?: Record<string, unknown> }): ToolModel {
  const text = cleanup(ctx.detail)
  const trimmed = text.trimStart()
  const json = trimmed.startsWith('{') || trimmed.startsWith('[') ? safeJsonParse(trimmed) : null
  const meta: string[] = []
  // 后端 metaHttp 把方法放在 action 里（小写 http 方法），不是独立字段
  const method = ctx.action || (typeof ctx.meta?.method === 'string' ? ctx.meta.method : '')
  const url = typeof ctx.meta?.target === 'string' ? ctx.meta.target : ''
  if (method) meta.push(String(method).toUpperCase())
  if (url) meta.push(truncate(String(url), 120))
  return {
    kind: json ? 'json' : 'text',
    label: 'HTTP 请求',
    target: url ? shortPath(String(url)) : undefined,
    badge: json ? 'JSON' : undefined,
    tone: 'accent',
    failed: false,
    meta,
    json: json || undefined,
    text: json ? undefined : text
  }
}

export const httpStrategy: ToolStrategy = {
  id: 'http_request',
  match: name => name === 'http_request',
  headline: ctx => headlineFromModel(parseHttp(ctx)),
  parse: parseHttp,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * check_network：检测本身总有结果，不判失败
 * ========================================================================== */

function parseNetworkCheck(text: string): ToolModel {
  const lines = text.split('\n')
  /*
    站点行格式（后端 CheckResult#toString）：
      `  ✅ 可达 https://... (123ms)`
      `  ❌ 不可达 https://... (10000ms) - error`

    ★ 不能用「包含 可达」计数——"不可达" 里也含 "可达"，会把失败站点算成成功；
    ★ 也不能用 markdown 列表符统计总数——实际输出是两空格缩进的 emoji 行，不是 `- ` 列表。
  */
  const siteLines = lines.filter(l => /^\s*(?:✅|❌)\s*(?:可达|不可达)\s+\S+/.test(l))
  const total = siteLines.length
  const reachable = siteLines.filter(l => /✅\s*可达/.test(l) && !/不可达/.test(l)).length
  // 单目标检测没有站点列表，用「状态: ✅ 可达」兜底
  const singleStatus = valueOf(lines, '状态')
  return {
    kind: 'text',
    label: '网络检测',
    target: valueOf(lines, '检测目标', '目标') || undefined,
    badge: total ? `${reachable}/${total} 可达` : singleStatus || undefined,
    tone: 'accent',
    failed: false,
    meta: [],
    text
  }
}

export const networkCheckStrategy: ToolStrategy = {
  id: 'check_network',
  match: name => name === 'check_network',
  headline: ctx => headlineFromModel(parseNetworkCheck(cleanup(ctx.detail))),
  parse: ctx => parseNetworkCheck(cleanup(ctx.detail)),
  // 检测工具的「不可达」是结论，不是执行失败
  detectError: () => null
}

export { toNumber }
