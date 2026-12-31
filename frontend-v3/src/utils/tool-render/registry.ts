/**
 * 策略注册表
 * ----------------------------------------------------------------------------
 * 解析顺序：MCP（按注册表 source）→ 精确工具策略 → 历史别名 → 兜底。
 *
 * 为什么不用「工具名 → 组件」的硬编码 map：MCP 工具名可以由用户自定义前缀
 * （tool_prefix，默认服务器名小写 + _），任何前缀假设都会漏；
 * 未来新增内置工具也应该「落兜底也能读」，而不是白屏。
 */
import type { ToolStrategy } from './types'
import { fileExplorerStrategy, fileWriterStrategy, officeStrategy } from './strategies/file'
import { commandStrategy, sqlStrategy } from './strategies/exec'
import { httpStrategy, networkCheckStrategy, webStrategy } from './strategies/net'
import { gitStrategy } from './strategies/git'
import { agentInvokeStrategy, agentStrategy } from './strategies/agent'
import { lessonStrategy, skillStrategy, taskManagerStrategy } from './strategies/memory'
import {
  askStrategy,
  attachmentStrategy,
  mcpManagerStrategy,
  projectInfoStrategy,
  scheduleStrategy,
  toolHistoryStrategy
} from './strategies/admin'
import { browserStrategy, desktopStrategy } from './strategies/gui'
import { imageGenerateStrategy, renderPageStrategy, videoGenerateStrategy } from './strategies/media'
import { fallbackStrategy, mcpToolStrategy } from './strategies/fallback'

/** 有明确展示策略的工具（顺序即匹配优先级，fallback 永远最后） */
const STRATEGIES: ToolStrategy[] = [
  fileExplorerStrategy,
  fileWriterStrategy,
  officeStrategy,
  commandStrategy,
  sqlStrategy,
  webStrategy,
  httpStrategy,
  networkCheckStrategy,
  gitStrategy,
  agentStrategy,
  agentInvokeStrategy,
  taskManagerStrategy,
  lessonStrategy,
  skillStrategy,
  mcpManagerStrategy,
  scheduleStrategy,
  projectInfoStrategy,
  toolHistoryStrategy,
  attachmentStrategy,
  askStrategy,
  browserStrategy,
  desktopStrategy,
  imageGenerateStrategy,
  videoGenerateStrategy,
  renderPageStrategy
]

/**
 * 按工具名（+ 可选来源）选策略。
 *
 * @param name   工具名（大小写不敏感）
 * @param _action 动作（保留给「同工具按 action 再分流」的未来扩展）
 * @param source 注册表来源（'mcp' 时走 MCP 兜底策略）
 */
export function resolveStrategy(name: string, _action?: string, source?: string): ToolStrategy {
  if (source === 'mcp') return mcpToolStrategy
  const lower = (name || '').trim().toLowerCase()
  if (!lower) return fallbackStrategy
  for (const strategy of STRATEGIES) {
    if (strategy.match(lower)) return strategy
  }
  return fallbackStrategy
}

export { fallbackStrategy, mcpToolStrategy }
