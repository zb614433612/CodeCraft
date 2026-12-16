/**
 * 工具渲染公共工具
 * ----------------------------------------------------------------------------
 * 这里只放「跨策略复用」的东西：文本清理、键值提取、错误判定、JSON/表格转换。
 *
 * ★ 错误判定表必须与后端保持一致（2026-12-07）：
 *   后端 `ToolExecutor.BUSINESS_ERROR_PREFIXES` 是权威判据，前端在
 *   `tool_result.status` 缺失时（历史消息 / 旧后端）才用它兜底。
 *   绝对不要再写「以【xx】开头就是失败」——那是「正常完成显示失败」的根因。
 */
import type { Tone, ToolListItem, ToolModel, ToolTable } from './types'

/** 业务错误前缀（与后端 ToolExecutor.BUSINESS_ERROR_PREFIXES 逐条一致） */
export const BUSINESS_ERROR_PREFIXES = [
  '【参数缺失】',
  '【缺少参数】',
  '【参数错误】',
  '【命令未找到】',
  '【执行异常】',
  '【启动失败】',
  '【权限不足】',
  '【文件不存在】',
  '【收集失败】',
  '【错误】'
] as const

/** 执行器兜底异常前缀（与后端 ToolExecutor 的四个分支一致） */
export const EXECUTOR_ERROR_PREFIXES = [
  '工具调用失败:',
  '工具参数解析失败:',
  '工具执行异常:',
  '错误：未知工具'
] as const

/**
 * 运行时前缀表：注册表下发（ToolRegistryController 的 errorPrefixes）后覆盖本地快照。
 *
 * <p>后端是判据权威，本文件的常量只用于「注册表未加载 / 加载失败」时兜底。
 * 只接受非空表——后端升级后若字段缺失，空表会把判据清空、历史消息全判成功。</p>
 */
let runtimeErrorPrefixes: readonly string[] | null = null

/** 注册表下发后覆盖本地快照（与后端 BUSINESS_ERROR_PREFIXES 同源） */
export function setBusinessErrorPrefixes(prefixes?: readonly string[] | null): void {
  if (prefixes && prefixes.length) runtimeErrorPrefixes = [...prefixes]
}

/** 当前生效的业务错误前缀表（后端下发优先，本地快照兜底） */
function activeErrorPrefixes(): readonly string[] {
  return runtimeErrorPrefixes ?? BUSINESS_ERROR_PREFIXES
}

/**
 * 失败标题关键词（与后端 ToolExecutor.FAILURE_TITLE_WORDS 逐条一致）。
 *
 * <p>固定前缀表覆盖不到 file_writer 的【匹配失败】【安全拦截】、excel 的【格式不支持】、
 * project_info 的【文件未找到】……只认标题里带失败语义的【】块，不退回「以【】开头就是失败」。</p>
 */
export const FAILURE_TITLE_WORDS = [
  '失败', '错误', '异常', '不支持', '不存在', '超限', '拦截', '冲突',
  '未授权', '拒绝', '无法', '非法', '无效', '缺少', '过大', '为空', '未找到'
] as const

/** 40 个连字符 / 制表符构成的分隔线（后端工具输出头部固定带一条） */
const SEP_RE = /^[-─—━=]{6,}$/
/** 工具名前缀行：`> **file_writer**` */
const TOOL_HEAD_RE = /^>\s*\*\*.+\*\*$/

/** 去掉 CRLF、头部标记行与首尾空行 */
export function cleanup(raw: string): string {
  const lines = String(raw || '')
    .replace(/\r\n/g, '\n')
    .split('\n')
  while (lines.length) {
    const l = lines[0].trim()
    if (!l || SEP_RE.test(l) || TOOL_HEAD_RE.test(l)) {
      lines.shift()
      continue
    }
    break
  }
  while (lines.length && !lines[lines.length - 1].trim()) lines.pop()
  return lines.join('\n')
}

/** 首行 */
export function firstLine(text: string): string {
  return text.split('\n')[0]?.trim() || ''
}

/** 从「键：值」行里取值（兼容半角/全角冒号） */
export function valueOf(lines: string[], ...keys: string[]): string | undefined {
  for (const key of keys) {
    for (const line of lines.slice(0, 16)) {
      const m = line.match(new RegExp(`^\\s*${key}\\s*[:：]\\s*(.+)$`))
      if (m) return m[1].trim()
    }
  }
  return undefined
}

/** 数字抽取（`185` / `1,234`） */
export function toNumber(text?: string | null): number | undefined {
  if (text == null) return undefined
  const raw = String(text).replace(/[^\d.-]/g, '')
  // 空串不当作 0：否则缺少 additions/deletions 的工具会显示成「+0 -0」
  if (!raw) return undefined
  const n = Number(raw)
  return Number.isFinite(n) ? n : undefined
}

/** 取分隔线之后的正文；没有分隔线则返回全文 */
export function afterSeparator(text: string): string {
  const lines = text.split('\n')
  for (let i = 0; i < lines.length; i += 1) {
    if (SEP_RE.test(lines[i].trim())) return lines.slice(i + 1).join('\n').replace(/^\n+/, '')
  }
  return text
}

/** 提取 `[TOOL_RESULT]…[/TOOL_RESULT]` 里的 JSON（截断导致解析失败时静默忽略） */
export function readToolResultBlock(text: string): Record<string, unknown> | null {
  const start = text.indexOf('[TOOL_RESULT]')
  if (start === -1) return null
  const end = text.indexOf('[/TOOL_RESULT]', start)
  const json = text.slice(start + '[TOOL_RESULT]'.length, end === -1 ? undefined : end).trim()
  if (!json) return null
  try {
    const parsed = JSON.parse(json)
    return parsed && typeof parsed === 'object' ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
}

/** 路径压缩：只保留最后两段（`…/utils/tool-render.ts`） */
export function shortPath(path: string): string {
  const clean = String(path || '').trim().replace(/\\/g, '/')
  const parts = clean.split('/').filter(Boolean)
  if (parts.length <= 2) return clean
  return `…/${parts.slice(-2).join('/')}`
}

/** 截断长文本 */
export function truncate(text: string | undefined | null, max = 80): string {
  const value = String(text ?? '').replace(/\s+/g, ' ').trim()
  return value.length > max ? `${value.slice(0, max)}…` : value
}

/**
 * 工具输出展示截断：**保头去尾**（与后端统一工具结果截断 ToolResultBudget 同语义）。
 *
 * <p>旧实现保头又保尾（「中间省略」），会让人误以为模型也拿到了头尾两段；
 * 模型侧已统一为「去尾保留头部 + 剩余字符数提示」，展示侧保持一致。
 * 仅保留两个必须完整存在的尾部特殊块：`[TOOL_RESULT]…[/TOOL_RESULT]`（差异卡片徽章）
 * 与 `---TASK_JSON---`（任务清单）。</p>
 */
export function clipToolDetail(text: string, max = 4000): string {
  const raw = String(text || '')
  if (raw.length <= max) return raw
  const original = raw.length
  let tail = extractPreservedTailBlocks(raw, max)
  const markerReserve = 120
  let head = Math.max(0, max - markerReserve - (tail.length > 0 ? tail.length + 1 : 0))
  if (head <= 0) {
    tail = ''
    head = Math.max(0, max - markerReserve)
  }
  const marker = `\n…（显示已截断：原文共 ${original} 字符，已显示前 ${head} 字符，后面还有 ${Math.max(0, original - head)} 字符未在卡片展示）…\n`
  return `${raw.slice(0, head)}${marker}${tail}`
}

/** 提取必须完整保留的尾部特殊块（[TOOL_RESULT] 块 / ---TASK_JSON--- 块），上限取展示预算的 2/5 */
function extractPreservedTailBlocks(raw: string, max: number): string {
  let preserveStart = -1
  const toolResultStart = raw.lastIndexOf('[TOOL_RESULT]')
  if (toolResultStart >= 0) preserveStart = toolResultStart
  const taskJsonStart = raw.lastIndexOf('---TASK_JSON---')
  if (taskJsonStart >= 0 && (preserveStart < 0 || taskJsonStart < preserveStart)) preserveStart = taskJsonStart
  if (preserveStart < 0) return ''
  const tail = raw.slice(preserveStart)
  const tailCap = Math.floor(max * 0.4)
  return tail.length > tailCap ? tail.slice(tail.length - tailCap) : tail
}

/**
 * 拆开工具结果的「展示包装」：`> **工具名**` 标题行 + 正文。
 *
 * <p><b>为什么必须统一剥掉这行</b>：后端为同一次工具调用发两份数据 ——
 * 结构化结果（content 就是干净正文）与文本包装（thinking 通道的
 * `----工具调用:----` 段，正文前多一行 `> **工具名**`）。前端靠「正文前 200 字符」
 * 判断两份是不是同一条，带着这行名字去比对永远对不上，于是每条调用被建成两张卡片，
 * 用户看到的就是「同一次工具调用显示两次」。</p>
 *
 * <p>因此凡是拿正文做比对 / 存储 / 渲染的地方，都要先过这个函数，
 * 保证文本包装与结构化结果产出同一份 body（同类问题只保留这一种写法）。</p>
 */
export function splitToolWrapper(text: string): { name: string; body: string } {
  const raw = String(text || '')
  const m = raw.match(/^\s*>\s*\*\*(.+?)\*\*[^\n]*\n?/)
  if (!m) return { name: '', body: raw.trim() }
  return { name: m[1].trim(), body: raw.slice(m[0].length).trim() }
}

/* ============================================================================
 * 错误判定
 * ========================================================================== */

/** 是否是明确的业务/执行错误（只认前缀表，不认任意【】） */
export function isErrorText(text: string): boolean {
  const head = firstLine(cleanup(text))
  if (!head) return false
  if (head.startsWith('❌')) return true
  if (head.startsWith('错误：')) return true
  if (activeErrorPrefixes().some(p => head.startsWith(p))) return true
  if (EXECUTOR_ERROR_PREFIXES.some(p => head.startsWith(p))) return true
  /*
    标题失败词（与后端一致）：【匹配失败】【格式不支持】【安全拦截】【文件未找到】……
    成功标题（【任务台账】【项目记录】【模块结构】【最终答复】【技能详情】）不含这些词。
  */
  if (head.startsWith('【')) {
    const end = head.indexOf('】')
    if (end > 1 && end <= 25) {
      const title = head.slice(1, end)
      if (FAILURE_TITLE_WORDS.some(word => title.includes(word))) return true
    }
  }
  return false
}

/** 是否是「已取消」（权限拒绝 / 任务取消），不是失败 */
export function isCancelledText(text: string): boolean {
  const head = firstLine(cleanup(text))
  return head.includes('未获批准') || head.startsWith('⛔ 任务已取消')
}

/**
 * 错误标题：去掉「【错误类型】【参数错误】」的**第一层分类**，取真正的错误类型。
 *
 * <p>desktop / screen_capture 用双层标题，旧实现只取第一个括号，界面上就显示成
 * 「错误类型」，用户根本不知道发生了什么。</p>
 */
export function extractErrorTitle(text: string): string {
  const head = firstLine(cleanup(text))
  if (!head) return '执行失败'
  const matches = [...head.matchAll(/【([^】]{1,24})】/g)].map(m => m[1]).filter(Boolean)
  const meaningful = matches.filter(m => m !== '错误类型' && m !== '错误')
  if (meaningful.length) return meaningful[meaningful.length - 1]
  if (head.startsWith('❌')) return head.replace(/^❌\s*/, '').slice(0, 24) || '执行失败'
  if (head.startsWith('错误：')) return head.replace(/^错误：\s*/, '').slice(0, 24) || '执行失败'
  if (head.startsWith('工具执行异常:')) return '工具执行异常'
  if (head.startsWith('工具调用失败:')) return '工具调用失败'
  if (head.startsWith('工具参数解析失败:')) return '工具参数解析失败'
  return head.slice(0, 24)
}

/** 从文本判定错误（策略 detectError 的默认实现） */
export function detectErrorFromText(text: string): { title: string; message: string; hint?: string } | null {
  if (!isErrorText(text)) return null
  const head = firstLine(cleanup(text))
  const title = extractErrorTitle(text)
  const rest = head.replace(/^【[^】]*】\s*/, '').replace(/^❌\s*/, '').replace(/^错误：\s*/, '').trim()
  const body = cleanup(text)
  const message = rest && body !== head ? `${rest}\n${body.split('\n').slice(1).join('\n')}`.trim() : body
  return { title, message }
}

/* ============================================================================
 * JSON / 表格 / 列表
 * ========================================================================== */

/** 安全 JSON 解析 */
export function safeJsonParse(text: string): unknown {
  const trimmed = String(text || '').trim()
  if (!trimmed) return null
  try {
    return JSON.parse(trimmed)
  } catch {
    return null
  }
}

/** 找到文本里第一个能解析的 JSON 数组（容忍前后杂质） */
export function extractJsonArray(text: string): unknown[] | null {
  const start = text.indexOf('[')
  if (start === -1) return null
  let depth = 0
  let inString = false
  let escaped = false
  for (let i = start; i < text.length; i += 1) {
    const ch = text[i]
    if (inString) {
      if (escaped) escaped = false
      else if (ch === '\\') escaped = true
      else if (ch === '"') inString = false
      continue
    }
    if (ch === '"') {
      inString = true
      continue
    }
    if (ch === '[') depth += 1
    else if (ch === ']') {
      depth -= 1
      if (depth === 0) {
        const parsed = safeJsonParse(text.slice(start, i + 1))
        return Array.isArray(parsed) ? parsed : null
      }
    }
  }
  return null
}

/** 对象数组 → 表格（列取第一行键，最多 12 列 / 200 行） */
export function toTable(value: unknown, caption?: string): ToolTable | null {
  if (!Array.isArray(value) || !value.length) return null
  const objects = value.filter((v): v is Record<string, unknown> => !!v && typeof v === 'object' && !Array.isArray(v))
  if (!objects.length) return null
  const columns = Object.keys(objects[0]).slice(0, 12)
  if (!columns.length) return null
  const rows = objects.slice(0, 200).map(obj => columns.map(col => formatCell(obj[col])))
  return { columns, rows, caption }
}

function formatCell(value: unknown): string {
  if (value == null) return ''
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return String(value)
    }
  }
  return String(value)
}

/** 文本行 → 列表（用于元素清单 / 提交列表 / 裸文本列表） */
export function linesToList(text: string, limit = 60): ToolListItem[] {
  const items: ToolListItem[] = []
  for (const line of String(text || '').split('\n')) {
    const t = line.trim()
    if (!t) continue
    items.push({ text: t })
    if (items.length >= limit) break
  }
  return items
}

/* ============================================================================
 * 摘要
 * ========================================================================== */

/** 构造摘要素描 */
export function headline(
  label: string,
  target?: string,
  badge?: string,
  tone: Tone = 'accent',
  failed = false
): { label: string; target?: string; badge?: string; tone: Tone; failed: boolean } {
  return {
    label,
    target: target ? truncate(target, 80) : undefined,
    badge: badge || undefined,
    tone: failed ? 'danger' : tone,
    failed
  }
}

/** 从 model 反推折叠摘要（策略没单独写 headline 时的默认实现） */
export function headlineFromModel(model: ToolModel): {
  label: string
  target?: string
  badge?: string
  tone: Tone
  failed: boolean
} {
  return {
    label: model.failed ? '失败' : model.label,
    target: model.target ? truncate(model.target, 80) : undefined,
    badge: model.badge,
    tone: model.tone || (model.failed ? 'danger' : 'accent'),
    failed: model.failed
  }
}

/** 正文首行（跳过工具名行与分隔线） */
export function firstMeaningfulLine(text: string): string {
  const line = cleanup(text)
    .split('\n')
    .map(s => s.trim())
    .find(s => s && !s.startsWith('>') && !SEP_RE.test(s))
  return line || ''
}
