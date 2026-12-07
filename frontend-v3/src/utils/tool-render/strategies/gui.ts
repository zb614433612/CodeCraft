/**
 * GUI 策略：browser（19 个动作）/ desktop（capture + 键鼠动作 + 语义动作）。
 *
 * <p>desktop_control / screen_capture 已合并进 desktop（InternalTool，不注册），
 * 只作为历史别名处理。</p>
 */
import type { ToolListItem, ToolModel, ToolStrategy } from '../types'
import {
  cleanup,
  detectErrorFromText,
  extractErrorTitle,
  firstLine,
  headlineFromModel,
  isCancelledText,
  isErrorText,
  truncate
} from '../shared'

/* ============================================================================
 * browser
 * ========================================================================== */

function parseBrowserConsole(text: string): ToolListItem[] {
  const items: ToolListItem[] = []
  for (const line of text.split('\n')) {
    const t = line.trim()
    if (!t) continue
    if (/^(❌|⚠️)/.test(t)) {
      items.push({ text: t, tone: t.startsWith('❌') ? 'danger' : 'warn' })
      continue
    }
    if (items.length && items.length < 50) items.push({ text: t })
  }
  return items.slice(0, 50)
}

function parseBrowser(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const action = ctx.action || ''
  // browser 的所有失败都走 fail() → "❌ ..."；正常结果不带 ❌ 前缀
  const failed = text.trimStart().startsWith('❌')
  const label = action ? `浏览器 · ${action}` : '浏览器'
  const isConsole = action === 'console' || /console\.(error|warn)|未捕获异常/.test(text)
  return {
    kind: isConsole ? 'list' : 'text',
    label,
    target: truncate(firstLine(text), 80),
    badge: action || undefined,
    tone: failed ? 'danger' : 'accent',
    failed,
    meta: [],
    list: isConsole ? parseBrowserConsole(text) : undefined,
    text: isConsole ? undefined : text
  }
}

export const browserStrategy: ToolStrategy = {
  id: 'browser',
  match: name => name === 'browser',
  headline: ctx => headlineFromModel(parseBrowser(ctx)),
  parse: parseBrowser,
  detectError: ctx => {
    const text = cleanup(ctx.detail)
    if (text.trimStart().startsWith('❌')) {
      return { title: extractErrorTitle(text), message: text.replace(/^❌\s*/, '') }
    }
    return null
  }
}

/* ============================================================================
 * desktop（含历史名 desktop_control / screen_capture）
 * ========================================================================== */

function parseDesktop(ctx: { detail: string; action?: string }): ToolModel {
  const text = cleanup(ctx.detail)
  const cancelled = isCancelledText(text)
  // 双层标题（【错误类型】【参数错误】…）的「错误类型」不在前缀表里，必须单独认
  const failed = !cancelled && (isErrorText(text) || text.trimStart().startsWith('【错误类型】'))
  const action = ctx.action || ''
  const label = action === 'capture' ? '桌面截图' : action ? `桌面 · ${action}` : '桌面自动化'
  const meta: string[] = []
  const elementCount = text.match(/【元素清单】本次截图自动检测到 (\d+) 个/)
  if (elementCount) meta.push(`${elementCount[1]} 个可交互元素`)
  return {
    kind: 'text',
    label,
    target: truncate(firstLine(text), 80),
    badge: cancelled ? '已取消' : action || undefined,
    tone: cancelled ? 'warn' : failed ? 'danger' : 'accent',
    failed,
    meta,
    text
  }
}

export const desktopStrategy: ToolStrategy = {
  id: 'desktop',
  match: name => name === 'desktop' || name === 'desktop_control' || name === 'screen_capture',
  headline: ctx => headlineFromModel(parseDesktop(ctx)),
  parse: parseDesktop,
  detectError: ctx => {
    if (isCancelledText(ctx.detail)) return null
    const text = cleanup(ctx.detail)
    // 双层标题：【错误类型】【参数错误】… → extractErrorTitle 取第二个括号
    if (text.trimStart().startsWith('【错误类型】')) {
      return { title: extractErrorTitle(text), message: text }
    }
    return detectErrorFromText(text)
  }
}
