/**
 * 任务与记忆策略：task_manager / lesson / skill
 *
 * <p>这三个工具是「成功输出以【】开头」的重灾区：
 * task_manager list 的【任务台账】、ledger 的【项目记录】、skill 的【技能详情】……
 * 旧实现全部判失败。策略里必须显式声明成功形态。</p>
 */
import type { ToolModel, ToolStrategy, ToolTaskRow } from '../types'
import {
  cleanup,
  detectErrorFromText,
  extractJsonArray,
  firstLine,
  headlineFromModel,
  isErrorText,
  truncate
} from '../shared'

/* ============================================================================
 * task_manager：create / complete / batch_complete / batch_reopen / list / ledger / note
 * ========================================================================== */

function inferTaskAction(detail: string): string {
  const head = firstLine(cleanup(detail))
  if (head.startsWith('【任务台账】')) return 'list'
  if (head.startsWith('【项目记录】') || /📒 模块记录/.test(head)) return 'ledger'
  if (head.startsWith('✅ 已记入模块')) return 'note'
  if (head.includes('批量完成')) return 'batch_complete'
  if (head.includes('重开')) return 'batch_reopen'
  if (head.includes('已完成')) return 'complete'
  return 'create'
}

/** 从 `---TASK_JSON---` 提取任务清单（取最后一个能解析的） */
function parseTasks(text: string): ToolTaskRow[] {
  const marker = '---TASK_JSON---'
  const positions: number[] = []
  let idx = text.indexOf(marker)
  while (idx !== -1) {
    positions.push(idx)
    idx = text.indexOf(marker, idx + marker.length)
  }
  for (let i = positions.length - 1; i >= 0; i -= 1) {
    const parsed = extractJsonArray(text.slice(positions[i] + marker.length))
    if (!parsed) continue
    const rows = parsed
      .filter((v): v is Record<string, unknown> => !!v && typeof v === 'object')
      .map(v => ({
        id: v.id == null ? '' : String(v.id),
        title: String(v.description ?? v.title ?? ''),
        status: String(v.status ?? ''),
        priority: v.priority == null ? undefined : String(v.priority),
        group: v.group == null ? undefined : String(v.group),
        dependsOn: Array.isArray(v.depends_on)
          ? (v.depends_on as unknown[]).map(String)
          : Array.isArray(v.dependsOn)
            ? (v.dependsOn as unknown[]).map(String)
            : undefined
      }))
      .filter(t => t.id)
    if (rows.length) return rows
  }
  return []
}

function parseTaskManager(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const action = ctx.action || inferTaskAction(text)
  const tasks = parseTasks(text)
  const failed = isErrorText(text)
  const label = action === 'ledger' ? '项目记录' : action === 'list' ? '任务台账' : action === 'note' ? '决策记录' : '任务清单'
  const done = tasks.filter(t => t.status === 'completed' || t.status === 'done').length
  return {
    kind: tasks.length ? 'task' : 'text',
    label,
    target: truncate(firstLine(text), 80),
    badge: tasks.length ? `${done}/${tasks.length}` : undefined,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    tasks: tasks.length ? tasks : undefined,
    text: tasks.length ? undefined : text
  }
}

export const taskManagerStrategy: ToolStrategy = {
  id: 'task_manager',
  match: name => name === 'task_manager',
  resolveAction: inferTaskAction,
  headline: ctx => headlineFromModel(parseTaskManager(ctx)),
  parse: parseTaskManager,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================================================================
 * lesson / skill：管理系统类，成功也是【】或 emoji 标题
 * ========================================================================== */

function parseLesson(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const failed = isErrorText(text)
  const head = firstLine(text)
  const countMatch = text.match(/经验库共 (\d+) 条|命中 (\d+) 条/)
  const count = countMatch ? Number(countMatch[1] ?? countMatch[2]) : undefined
  return {
    kind: 'text',
    label: '踩坑经验',
    target: truncate(head, 80),
    badge: count != null ? `${count} 条` : undefined,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    text
  }
}

export const lessonStrategy: ToolStrategy = {
  id: 'lesson',
  match: name => name === 'lesson',
  headline: ctx => headlineFromModel(parseLesson(ctx)),
  parse: parseLesson,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

function parseSkill(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const failed = isErrorText(text)
  const head = firstLine(text)
  const badge = text.match(/触发词[:：]\s*(.+)/)?.[1]?.trim()
  return {
    kind: 'text',
    label: '技能',
    target: truncate(head, 80),
    badge: badge ? truncate(badge, 20) : undefined,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    text
  }
}

export const skillStrategy: ToolStrategy = {
  id: 'skill',
  match: name => name === 'skill',
  headline: ctx => headlineFromModel(parseSkill(ctx)),
  parse: parseSkill,
  detectError: ctx => detectErrorFromText(ctx.detail)
}
