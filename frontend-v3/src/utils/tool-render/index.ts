/**
 * 工具渲染策略门面（对外 API）
 * ----------------------------------------------------------------------------
 * 调用方只需要这三件事：
 *   1. `toolHeadline(name, detail, action?)` —— 折叠态一行摘要；
 *   2. `renderToolModel(name, detail, action?, meta?)` —— 展开态模型；
 *   3. `inferToolState(name, detail, action?)` —— 历史消息（只有文本）的成败推断。
 *
 * 旧 API 兼容：`renderToolModel(name, detail)` 与 `toolHeadline(name, detail)` 仍然可用。
 */
import type { ToolHeadline, ToolModel, ToolRenderContext, ToolState, ToolStrategy } from './types'
import { resolveStrategy } from './registry'
import { clipToolDetail, cleanup, isCancelledText, isErrorText, truncate } from './shared'

export * from './types'
export { resolveStrategy, fallbackStrategy, mcpToolStrategy } from './registry'
export {
  BUSINESS_ERROR_PREFIXES,
  EXECUTOR_ERROR_PREFIXES,
  cleanup,
  clipToolDetail,
  detectErrorFromText,
  extractErrorTitle,
  firstLine,
  isCancelledText,
  isErrorText,
  setBusinessErrorPrefixes,
  shortPath,
  splitToolWrapper,
  truncate
} from './shared'

/** 折叠摘要缓存（一个会话里工具可能有几百条，流式追加时只解析新条目） */
const HEADLINE_CACHE = new Map<string, ToolHeadline>()

function contextOf(name: string, detail?: string, action?: string, meta?: Record<string, unknown>): ToolRenderContext {
  return {
    name: (name || '').trim().toLowerCase(),
    action: action || (typeof meta?.action === 'string' ? meta.action : undefined),
    detail: detail || '',
    meta
  }
}

/**
 * 折叠态摘要。
 *
 * <p>只走策略的 headline（轻量：只解析首行 / 关键行），不做完整 parse。</p>
 */
export function toolHeadline(
  name: string,
  detail?: string,
  action?: string,
  meta?: Record<string, unknown>,
  /** 注册表来源（'mcp' 时走 MCP 专属策略；空或 builtin 走名字匹配） */
  source?: string
): ToolHeadline {
  const ctx = contextOf(name, detail, action, meta)
  const cacheKey = `${ctx.name}\u0000${ctx.action || ''}\u0000${source || ''}\u0000${ctx.detail.length}\u0000${ctx.detail.slice(0, 120)}`
  const hit = HEADLINE_CACHE.get(cacheKey)
  if (hit) return hit
  const strategy = resolveStrategy(ctx.name, ctx.action, source)
  let result: ToolHeadline
  try {
    result = strategy.headline(ctx)
  } catch {
    result = { label: '工具输出', target: ctx.detail.split('\n')[0]?.slice(0, 60), failed: false, tone: 'muted' }
  }
  // 策略没认出目标时，优先用后端的 target（路径/命令/URL），其次用摘要
  if (!result.target) {
    if (typeof ctx.meta?.target === 'string' && ctx.meta.target) {
      result.target = truncate(ctx.meta.target, 80)
    } else if (typeof ctx.meta?.summary === 'string') {
      result.target = truncate(ctx.meta.summary, 80)
    }
  }
  if (HEADLINE_CACHE.size > 400) HEADLINE_CACHE.clear()
  HEADLINE_CACHE.set(cacheKey, result)
  return result
}

/**
 * 展开态模型。
 *
 * <p>解析失败一律降级为原文卡片，不抛异常（工具输出是自由文本，不能假设格式）。</p>
 */
export function renderToolModel(
  name: string,
  detail?: string,
  action?: string,
  meta?: Record<string, unknown>,
  /** 已确定的状态（来自 tool_result / 历史推断）；'failed'/'error' 时强制渲染错误卡 */
  state?: string,
  /** 注册表来源（'mcp' 时走 MCP 专属策略） */
  source?: string
): ToolModel {
  const ctx = contextOf(name, detail, action, meta)
  if (!ctx.detail.trim()) {
    return {
      kind: 'text',
      label: '工具输出',
      target: undefined,
      tone: 'muted',
      failed: false,
      meta: [],
      text: '（无输出）'
    }
  }
  const strategy = resolveStrategy(ctx.name, ctx.action, source)
  try {
    const model = strategy.parse(ctx)
    if (!model.target) {
      if (typeof ctx.meta?.target === 'string' && ctx.meta.target) {
        model.target = truncate(ctx.meta.target, 80)
      } else if (typeof ctx.meta?.summary === 'string') {
        model.target = truncate(ctx.meta.summary, 80)
      }
    }
    /*
      状态优先：后端已经判定失败 / 已取消时，不要让策略的「文本形态」盖过去。
      - failed  → 统一渲染成错误卡（标题 + 建议），而不是继续铺原文；
      - cancelled → 不显示成失败（权限拒绝 / 任务取消）。
    */
    if (state === 'cancelled') {
      model.failed = false
      model.tone = 'warn'
      model.badge = model.badge || '已取消'
      return model
    }
    if (state === 'failed' || state === 'error') {
      const error = strategy.detectError?.(ctx) || { title: '执行失败', message: ctx.detail }
      return {
        kind: 'error',
        label: '执行失败',
        target: model.target,
        badge: '失败',
        tone: 'danger',
        failed: true,
        meta: model.meta,
        error
      }
    }
    return model
  } catch {
    return {
      kind: 'raw',
      label: '工具输出',
      failed: false,
      meta: [],
      text: cleanup(ctx.detail)
    }
  }
}

/**
 * 历史消息的成败推断（只有文本时用）。
 *
 * <p>判据与后端 `ToolExecutor.isError()` 一致：只认固定前缀表，不认「任意【】」。
 * 返回 'unknown' 表示没有内容可判断（不是失败）。</p>
 */
export function inferToolState(name: string, detail?: string, action?: string, source?: string): ToolState {
  const text = (detail || '').trim()
  if (!text) return 'unknown'
  // 取消不是失败：权限拒绝 / 任务取消必须与真实报错分开（与后端 deriveStatus 同序：先判取消）
  if (isCancelledText(text)) return 'cancelled'
  const ctx = contextOf(name, text, action)
  const strategy = resolveStrategy(ctx.name, ctx.action, source)
  try {
    const error = strategy.detectError?.(ctx)
    if (error) return 'error'
  } catch {
    // 策略解析异常不影响状态推断，退回文本判据
  }
  return isErrorText(text) ? 'error' : 'success'
}

/** 供测试 / 调试：拿到当前工具对应策略 */
export function strategyOf(name: string, action?: string, source?: string): ToolStrategy {
  return resolveStrategy(name, action, source)
}
