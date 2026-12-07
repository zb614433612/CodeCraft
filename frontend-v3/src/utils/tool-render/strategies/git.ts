/**
 * Git 策略：1 个注册工具（git，30 个动作）+ 6 个历史别名。
 *
 * <p>历史别名（git_query / git_submit / git_branch / git_stash / git_tag / git_remote）
 * 实现的是 InternalTool，**不注册**，只可能出现在历史会话里；这里做一次 action 归一，
 * 不单独做卡片。</p>
 */
import type { ToolListItem, ToolModel, ToolStrategy } from '../types'
import {
  cleanup,
  detectErrorFromText,
  firstLine,
  headlineFromModel,
  isErrorText,
  truncate
} from '../shared'

const GIT_ACTION_LABEL: Record<string, string> = {
  status: '状态',
  diff: '差异',
  log: '日志',
  show: '提交详情',
  add: '暂存',
  commit: '提交',
  push: '推送',
  pull: '拉取',
  fetch: '获取远程',
  unstage: '取消暂存',
  restore: '还原改动',
  reset: '回退提交',
  revert: '撤销提交',
  branch_list: '分支列表',
  branch_create: '创建分支',
  branch_switch: '切换分支',
  branch_merge: '合并分支',
  branch_delete: '删除分支',
  stash_save: '储藏',
  stash_list: '储藏列表',
  stash_pop: '恢复储藏',
  stash_drop: '删除储藏',
  tag_list: '标签列表',
  tag_create: '创建标签',
  tag_delete: '删除标签',
  tag_push: '推送标签',
  remote_list: '远程列表',
  remote_add: '添加远程',
  remote_set_url: '修改远程',
  remote_remove: '删除远程'
}

/** 历史别名的动作名归一（create / switch / save … → branch_create / branch_switch …） */
const LEGACY_ACTION_PREFIX: Record<string, string> = {
  git_query: '',
  git_submit: '',
  git_branch: 'branch_',
  git_stash: 'stash_',
  git_tag: 'tag_',
  git_remote: 'remote_'
}

function inferGitAction(name: string, detail: string): string {
  const text = cleanup(detail)
  const explicit = text.match(/action=(\w+)/)?.[1]
  if (explicit) {
    const prefix = LEGACY_ACTION_PREFIX[name] ?? ''
    if (prefix && !explicit.startsWith(prefix) && !['list', 'status'].includes(explicit)) {
      return `${prefix}${explicit}`
    }
    return explicit
  }
  const head = firstLine(text)
  if (name === 'git_query' || /文件变更状态|工作区干净/.test(text)) return 'status'
  if (/^diff --git|^\+\+\+ |^--- /m.test(text)) return 'diff'
  if (/^commit [0-9a-f]{6,}/m.test(text)) return 'show'
  if (/暂无提交记录/.test(text)) return 'log'
  if (/暂存/.test(head)) return 'add'
  if (/提交|commit/i.test(head)) return 'commit'
  if (/推送|push/i.test(head)) return 'push'
  if (/拉取|pull/i.test(head)) return 'pull'
  if (/获取远程|fetch/i.test(head)) return 'fetch'
  if (/已还原|已取消暂存/.test(head)) return 'restore'
  if (/反向|回退|撤销/.test(head)) return 'revert'
  return 'status'
}

function parseGitStatus(text: string): ToolListItem[] {
  const items: ToolListItem[] = []
  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t) continue
    const m = t.match(/^([MADRCU?!]{1,2})\s+(.+)$/)
    if (m) {
      items.push({ title: m[2], subtitle: m[1], tone: m[1].includes('D') ? 'danger' : 'accent' })
      continue
    }
    if (/^(On branch|当前分支|工作区干净|文件变更状态)/.test(t)) continue
    if (items.length < 80) items.push({ text: t })
  }
  return items.slice(0, 80)
}

function parseGitLog(text: string): ToolListItem[] {
  const items: ToolListItem[] = []
  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t) continue
    const m = t.match(/^([0-9a-f]{6,40})\s+(.+)$/)
    if (m) {
      items.push({ title: m[1].slice(0, 8), text: m[2] })
      continue
    }
    if (items.length < 50) items.push({ text: t })
  }
  return items.slice(0, 50)
}

function parseGit(ctx: { name: string; detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const action = ctx.action || inferGitAction(ctx.name, text)
  const label = GIT_ACTION_LABEL[action] || 'Git'
  const failed = isErrorText(text) || text.includes('【合并冲突】') || text.trimStart().startsWith('❌')
  let kind: ToolModel['kind'] = 'text'
  let list: ToolListItem[] | undefined
  let diff: string[] | undefined
  let body: string | undefined = text
  if (action === 'diff' || action === 'show') {
    kind = 'diff'
    diff = text
      .split('\n')
      .filter(line => /^(?:diff --git|@@|\+\+\+|---|\+|-| )/.test(line))
      .slice(0, 400)
    body = diff.length ? undefined : text
  } else if (action === 'status') {
    kind = 'list'
    list = parseGitStatus(text)
    body = undefined
  } else if (action === 'log') {
    kind = 'list'
    list = parseGitLog(text)
    body = undefined
  }
  return {
    kind,
    label: `Git · ${label}`,
    target: truncate(firstLine(text), 80),
    tone: failed ? 'danger' : action === 'reset' || action === 'restore' || action === 'branch_delete' || action === 'stash_drop' || action === 'tag_delete' || action === 'remote_remove' ? 'warn' : 'accent',
    badge: label,
    failed,
    meta: [],
    list,
    diff,
    text: body
  }
}

export const gitStrategy: ToolStrategy = {
  id: 'git',
  match: name =>
    name === 'git' ||
    name === 'git_query' ||
    name === 'git_submit' ||
    name === 'git_branch' ||
    name === 'git_stash' ||
    name === 'git_tag' ||
    name === 'git_remote',
  resolveAction: detail => inferGitAction('git', detail),
  headline: ctx => headlineFromModel(parseGit(ctx)),
  parse: parseGit,
  detectError: ctx => {
    if (ctx.detail.includes('【合并冲突】')) {
      return { title: '合并冲突', message: cleanup(ctx.detail) }
    }
    return detectErrorFromText(ctx.detail)
  }
}
