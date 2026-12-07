/**
 * 文件类工具策略：file_explorer / file_writer / word_edit / excel_edit
 *
 * <p>这四个工具的输出形状差别很大，但都是「路径 + 结构化正文」：
 * 读取是带行号正文、搜索是命中列表、树是缩进树、写入是 diff、Office 是段落/表格。</p>
 */
import type { ToolHeadline, ToolListItem, ToolModel, ToolStrategy } from '../types'
import {
  afterSeparator,
  cleanup,
  detectErrorFromText,
  firstLine,
  headline,
  headlineFromModel,
  readToolResultBlock,
  shortPath,
  toNumber,
  truncate,
  valueOf
} from '../shared'

/* ============================================================================
 * file_explorer：read / glob / grep / tree 四个动作，输出形状完全不同
 * ========================================================================== */

function inferExplorerAction(detail: string): string {
  const head = firstLine(cleanup(detail))
  if (/^路径[:：]/.test(head)) return 'read'
  if (/^项目目录[:：]/.test(head) || /【概览树】/.test(detail.slice(0, 200))) return 'tree'
  if (/^搜索模式[:：]/.test(head) || /匹配结果：共/.test(detail)) {
    return /共 \d+ 个文件/.test(detail) ? 'glob' : 'grep'
  }
  return 'read'
}

function parseFileRead(text: string): ToolModel {
  const lines = text.split('\n')
  const path = valueOf(lines, '路径') || ''
  /*
    当前 file_explorer 的输出是「总行数: 877 行」「本次显示: 第 1 - 877 行」两行；
    旧实现只找「行数:」，于是行数与范围徽章永远是空的（历史格式才带「行数: N | 显示: …」）。
  */
  const lineText = valueOf(lines, '行数')
  const totalText = valueOf(lines, '总行数') || lineText
  const total = toNumber(totalText?.match(/^(\d+)/)?.[1])
  const range =
    valueOf(lines, '本次显示') || lineText?.match(/\|\s*(?:显示[:：]\s*)?(.+)$/)?.[1]?.trim()
  const meta: string[] = []
  const encoding = valueOf(lines, '编码')
  if (encoding) meta.push(`编码 ${encoding}`)
  const type = valueOf(lines, '类型')
  if (type) meta.push(type)
  if (total != null) meta.push(`${total} 行`)
  if (range) meta.push(`显示 ${range}`)
  return {
    kind: 'code',
    label: '文件读取',
    target: path ? shortPath(path) : undefined,
    badge: total != null ? `${total} 行` : undefined,
    tone: 'accent',
    failed: false,
    meta,
    text: afterSeparator(text)
  }
}

function parseSearch(text: string): ToolModel {
  const lines = text.split('\n')
  const isGlob = /共 \d+ 个文件/.test(text)
  const totalMatch = text.match(/匹配结果：共 (\d+)/)
  const hits: ToolListItem[] = []
  let currentFile: string | undefined
  for (const line of afterSeparator(text).split('\n')) {
    const t = line.replace(/\s+$/, '')
    if (!t.trim()) continue
    // grep 命中行：`  123 > 内容` / `  120 - 上下文`
    const hitMatch = t.match(/^\s*(\d+)\s+([>-])\s(.*)$/)
    if (hitMatch) {
      hits.push({ subtitle: `第 ${hitMatch[1]} 行`, text: hitMatch[3], title: currentFile })
      continue
    }
    // glob 行：`  12.3KB   src/main/App.java`
    const globMatch = t.match(/^\s*([\d.]+\s*[KMGT]?B)\s+(.+)$/i)
    if (globMatch) {
      hits.push({ title: globMatch[2].trim(), subtitle: globMatch[1].trim() })
      continue
    }
    if (/^\s*\.\.\.\s/.test(t)) continue
    if (/^\s*（无匹配结果）/.test(t)) continue
    if (!/^[【─━=]/.test(t.trim())) currentFile = t.trim()
  }
  return {
    kind: 'list',
    label: isGlob ? '搜索文件' : '搜索内容',
    target: valueOf(lines, '搜索模式') || (isGlob ? '文件搜索' : '内容搜索'),
    badge: totalMatch ? `${totalMatch[1]} ${isGlob ? '个文件' : '处'}` : undefined,
    tone: totalMatch?.[1] === '0' ? 'warn' : 'accent',
    failed: false,
    meta: [
      valueOf(lines, '搜索目录') ? `目录 ${shortPath(valueOf(lines, '搜索目录') || '')}` : '',
      valueOf(lines, '文件过滤') ? `过滤 ${valueOf(lines, '文件过滤')}` : ''
    ].filter(Boolean),
    list: hits.slice(0, 60)
  }
}

function parseFileTree(text: string): ToolModel {
  const body = afterSeparator(text)
  // 「项目目录：…」已作为 target 展示，正文里不再重复第一行
  const outline = body.startsWith('项目目录') ? body.split('\n').slice(1).join('\n').trim() : body
  return {
    kind: 'tree',
    label: '目录树',
    target: shortPath(valueOf(text.split('\n'), '项目目录') || ''),
    tone: 'accent',
    failed: false,
    meta: [],
    text: outline
  }
}

function parseFileExplorer(ctx: { action?: string; detail: string; meta?: Record<string, unknown> }): ToolModel {
  const text = cleanup(ctx.detail)
  const action = ctx.action || inferExplorerAction(text)
  if (action === 'tree') return parseFileTree(text)
  if (action === 'glob' || action === 'grep') return parseSearch(text)
  return parseFileRead(text)
}

export const fileExplorerStrategy: ToolStrategy = {
  id: 'file_explorer',
  match: name => name === 'file_explorer',
  resolveAction: inferExplorerAction,
  headline: ctx => headlineFromModel(parseFileExplorer(ctx)),
  parse: parseFileExplorer,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * file_writer：write / edit / delete；成功前缀有四种（含「批量编辑」「宽松匹配」）
 * ========================================================================== */

function inferWriterAction(detail: string): string {
  const head = firstLine(cleanup(detail))
  if (/编辑成功|文件已编辑|批量编辑成功/.test(head)) return 'edit'
  if (/写入成功/.test(head)) return 'write'
  if (/已删除|删除成功/.test(head)) return 'delete'
  return 'other'
}

/**
 * 成功首行里的路径。
 *
 * <p>旧实现要求「✅ 后紧跟 编辑成功」，而真实文案是
 * `✅ 批量编辑成功：…` / `✅ 编辑成功（宽松匹配）：…` → 路径为空、卡片只剩「编辑」。</p>
 */
function extractWriterPath(text: string): string {
  const head = firstLine(text)
  const patterns = [
    /^(?:✅\s*)?(?:部分失败|批量编辑成功|编辑成功|写入成功|文件已删除|目录已删除|删除成功)[（(][^）)]*[）)]?\s*[:：]\s*(.+)$/,
    /^(?:✅\s*)?(?:部分失败|批量编辑成功|编辑成功|写入成功|文件已删除|目录已删除|删除成功)[:：]\s*(.+)$/
  ]
  for (const re of patterns) {
    const m = head.match(re)
    if (m) return m[1].trim()
  }
  return valueOf(text.split('\n'), '路径', '文件') || ''
}

/** 变更预览：优先「变更预览」段，其次全文里的 `-|` / `+|` 行 */
function extractDiff(text: string): string[] {
  const lines = text.split('\n')
  const diff: string[] = []
  let inDiff = false
  for (const line of lines) {
    const t = line.trim()
    if (/^变更预览[:：]/.test(t)) {
      inDiff = true
      continue
    }
    if (inDiff) {
      if (/^(?:[-+]|\||@@)/.test(t)) diff.push(t)
      continue
    }
    if (/^(?:-\||\+\||@@)/.test(t)) diff.push(t)
    if (diff.length >= 300) break
  }
  return diff.slice(0, 300)
}

function parseFileWriter(ctx: { action?: string; detail: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const head = firstLine(text)
  const action = ctx.action || inferWriterAction(text)
  const path = extractWriterPath(text)
  const block = readToolResultBlock(text)
  const add = toNumber(String(block?.additions ?? ''))
  const del = toNumber(String(block?.deletions ?? ''))
  const meta: string[] = []
  const size = valueOf(text.split('\n'), '大小')
  if (size) meta.push(`大小 ${size}`)
  for (const key of ['内容长度', '操作', '匹配位置', '行数变化', '文件现总行数', '编码']) {
    const value = valueOf(text.split('\n'), key)
    if (value) meta.push(`${key} ${value}`)
  }
  // 批量编辑没有「匹配位置」，但有一行「共修改 N 处」，是最有用的规模信息
  const batchMatch = text.match(/共修改 (\d+) 处/)
  if (batchMatch) meta.push(`共修改 ${batchMatch[1]} 处`)
  const diff = extractDiff(text)
  const label = action === 'edit' ? '编辑文件' : action === 'write' ? '写入文件' : action === 'delete' ? '删除文件' : '文件改动'
  return {
    kind: diff.length ? 'diff' : 'text',
    label,
    target: path ? shortPath(path) : truncate(head, 60),
    badge: add != null || del != null ? `+${add ?? 0} -${del ?? 0}` : undefined,
    tone: (del ?? 0) > 0 ? 'warn' : 'ok',
    failed: false,
    meta,
    diff,
    text: diff.length ? undefined : afterSeparator(text)
  }
}

export const fileWriterStrategy: ToolStrategy = {
  id: 'file_writer',
  match: name => name === 'file_writer',
  resolveAction: inferWriterAction,
  headline: ctx => headlineFromModel(parseFileWriter(ctx)),
  parse: parseFileWriter,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * Office：word_edit / excel_edit
 * ========================================================================== */

function parseOffice(ctx: { detail: string; action?: string; name: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const head = firstLine(text)
  const failed = text.trimStart().startsWith('【') || text.trimStart().startsWith('❌')
  const label = ctx.name === 'word_edit' ? 'Word 文档' : 'Excel 工作簿'
  const path = text.match(/(?:文件|路径)[:：]\s*(.+)/)?.[1]?.trim() || ''
  const meta: string[] = []
  if (ctx.action) meta.push(`动作 ${ctx.action}`)
  const tableMatch = text.match(/已批量写入 (\d+) 个单元格/)
  return {
    kind: 'text',
    label,
    target: path ? shortPath(path) : label,
    badge: tableMatch ? `${tableMatch[1]} 个单元格` : undefined,
    tone: failed ? 'danger' : 'ok',
    failed,
    meta,
    text
  }
}

export const officeStrategy: ToolStrategy = {
  id: 'office',
  match: name => name === 'word_edit' || name === 'excel_edit',
  headline: ctx => headlineFromModel(parseOffice(ctx)),
  parse: parseOffice,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

export type { ToolHeadline }
