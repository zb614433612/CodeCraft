/**
 * 执行类工具策略：command / execute_sql
 *
 * <p>这两个工具的「成败主判据」不是文本前缀，而是结构化结果：
 * command 看退出码，execute_sql 看是否抛异常。前者尤其重要 ——
 * 构建日志里全是 error 字样，但退出码 0 就是成功。</p>
 */
import type { ToolModel, ToolStrategy } from '../types'
import {
  afterSeparator,
  cleanup,
  detectErrorFromText,
  extractJsonArray,
  firstLine,
  headlineFromModel,
  isCancelledText,
  toNumber,
  toTable,
  truncate,
  valueOf
} from '../shared'

/* ============================================================================
 * command：exec / start / logs / list / stop / wait
 * ========================================================================== */

function inferCommandAction(detail: string): string {
  const head = firstLine(cleanup(detail))
  if (/^执行命令[:：]/.test(head)) return 'exec'
  if (/后台服务已启动|服务 #\d+|启动服务/.test(head)) return 'start'
  if (/服务列表|后台服务列表/.test(head)) return 'list'
  if (/服务日志|最后 \d+ 行/.test(head)) return 'logs'
  if (/已停止|停止服务/.test(head)) return 'stop'
  if (/^等待|已结束|仍在运行/.test(head)) return 'wait'
  return 'exec'
}

function parseCommand(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const head = firstLine(text)
  const lines = text.split('\n')
  const action = ctx.action || inferCommandAction(text)
  const service = action !== 'exec'
  const cmd = valueOf(lines, '执行命令', '命令') || ''
  const exitText = valueOf(lines, '退出码')
  const exitCode = exitText && /^\d+$/.test(exitText) ? Number(exitText) : exitText === '未知' ? null : undefined
  const duration = valueOf(lines, '耗时')
  const cancelled = isCancelledText(text)
  // 正文：分隔线之后，剥掉已在头部展示过的退出码/耗时
  const body = afterSeparator(text)
    .split('\n')
    .filter(line => !/^\s*(退出码|耗时)[:：]/.test(line))
    .join('\n')
    .replace(/^\n+/, '')
    .replace(/\n+$/, '')
  const failed = !cancelled && exitCode != null && exitCode !== 0
  const meta: string[] = []
  const workDir = valueOf(lines, '工作目录')
  if (workDir) meta.push(`目录 ${workDir}`)
  if (duration) meta.push(`耗时 ${/\d+\.\d+$/.test(duration) ? `${duration} 秒` : duration}`)
  return {
    kind: service && action === 'list' ? 'list' : 'term',
    label: service ? '服务' : '命令',
    target: cmd ? truncate(cmd, 100) : truncate(head, 80),
    badge: exitCode != null ? `退出码 ${exitCode}` : cancelled ? '已取消' : undefined,
    tone: cancelled ? 'warn' : exitCode == null ? 'accent' : exitCode === 0 ? 'ok' : 'danger',
    failed,
    meta,
    text: body || text
  }
}

export const commandStrategy: ToolStrategy = {
  id: 'command',
  match: name => name === 'command',
  resolveAction: inferCommandAction,
  headline: ctx => headlineFromModel(parseCommand(ctx)),
  parse: parseCommand,
  detectError: ctx => {
    // 取消不是失败
    if (isCancelledText(ctx.detail)) return null
    const text = cleanup(ctx.detail)
    const exitText = valueOf(text.split('\n'), '退出码')
    if (exitText && /^\d+$/.test(exitText) && Number(exitText) !== 0) {
      return { title: `命令执行失败（退出码 ${exitText}）`, message: afterSeparator(text) }
    }
    return detectErrorFromText(text)
  }
}

/* ============================================================================
 * execute_sql：查询 / 写入 / DDL
 * ========================================================================== */

function inferSqlAction(detail: string): string {
  const text = cleanup(detail)
  if (/查询完成，返回 \d+ 行/.test(text)) return 'query'
  if (/执行成功，影响 \d+ 行/.test(text)) return 'write'
  return 'sql'
}

function parseSql(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const lines = text.split('\n')
  const action = ctx.action || inferSqlAction(text)
  const db = valueOf(lines, '目标库') || ''
  const summaryLine = lines.find(l => /查询完成|执行成功/.test(l)) || firstLine(text)
  const body = afterSeparator(text)
  const rows = extractJsonArray(body)
  const table = toTable(rows, summaryLine)
  const rowCount = summaryLine.match(/返回 (\d+) 行|影响 (\d+) 行/)
  const count = rowCount ? Number(rowCount[1] ?? rowCount[2]) : undefined
  const truncated = /结果可能不完整/.test(text)
  const label = action === 'query' ? 'SQL 查询' : action === 'write' ? 'SQL 写入' : 'SQL'
  return {
    kind: table ? 'table' : 'text',
    label,
    target: db || label,
    badge: count != null ? `${count} 行` : truncated ? '已截断' : undefined,
    tone: truncated ? 'warn' : action === 'query' ? 'accent' : 'warn',
    failed: false,
    meta: [summaryLine].filter(Boolean),
    table: table || undefined,
    text: table ? undefined : body
  }
}

export const sqlStrategy: ToolStrategy = {
  id: 'execute_sql',
  match: name => name === 'execute_sql',
  resolveAction: inferSqlAction,
  headline: ctx => headlineFromModel(parseSql(ctx)),
  parse: parseSql,
  detectError: ctx => detectErrorFromText(ctx.detail)
}
