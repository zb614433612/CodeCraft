/**
 * 工具渲染领域模型（策略化改造，2026-12-07）
 * ----------------------------------------------------------------------------
 * 旧实现的根本问题：工具名 + 自由文本是**唯一输入**，前端用首行正则猜「在干什么、成没成功」。
 * 工具已经 24 个内置名、十几个多动作工具（git 30 个动作、browser 19 个、command 7 个、
 * file_explorer 4 个），猜不动了：
 *
 *   - 任何以「【xx】」开头的**成功**输出都被判失败（task_manager list 的【任务台账】、
 *     project_info 的【模块结构】、agent_invoke 的【最终答复】、MCP 的「执行完成」）；
 *   - 后端三类异常前缀（工具调用失败: / 工具参数解析失败: / 工具执行异常:）反向漏判；
 *   - 同一个名字承载多个动作，输出形状完全不同，只能靠首行猜。
 *
 * 新分工：
 *   - **后端说事实**：tool_result 事件带 status / action / meta（ToolExecutor.ToolCallResult）；
 *   - **策略说展示**：每个工具族一个 ToolStrategy，自己决定摘要与卡片形态；
 *   - **文本只做兼容**：历史消息只有文本，用与后端一致的错误前缀表推断，绝不再「任意【】=失败」。
 */

/** 工具调用状态（与后端 status 对齐；unknown 是前端专属的「没等到结果」） */
export type ToolState = 'queued' | 'running' | 'success' | 'error' | 'cancelled' | 'unknown'

/** 色调（与 app.css 的 .cc-tr__badge.is-* 对齐） */
export type Tone = 'ok' | 'warn' | 'danger' | 'accent' | 'muted'

/** 折叠态摘要（ChatMessage 的一行展示） */
export interface ToolHeadline {
  /** 语义标签：读取 / 写入 / 执行命令 / 联网搜索 … */
  label: string
  /** 目标：路径 / 命令 / 关键词 / URL */
  target?: string
  /** 关键徽章：+12 -3 / 退出码 0 / 12 行 / 3 个文件 */
  badge?: string
  tone?: Tone
  /** 是否失败（决定图标与色调） */
  failed: boolean
}

/** 展开态卡片形态 */
export type ToolViewKind =
  | 'code'
  | 'term'
  | 'tree'
  | 'diff'
  | 'list'
  | 'table'
  | 'json'
  | 'text'
  | 'image'
  | 'video'
  | 'task'
  | 'error'
  | 'raw'

/** 通用列表项（搜索结果 / 服务列表 / 提交列表 / 元素清单 …） */
export interface ToolListItem {
  /** 主文案（文件 / 标题 / 名称） */
  title?: string
  /** 次要信息（行号 / 类型 / 坐标 / 时间） */
  subtitle?: string
  /** 正文片段（命中内容 / 摘要） */
  text?: string
  tone?: Tone
}

/** 通用表格 */
export interface ToolTable {
  columns: string[]
  rows: string[][]
  /** 表格上方的一句说明（如「查询完成，返回 12 行」） */
  caption?: string
}

/** 任务清单行（与 task-list 的 TaskItem 字段对齐） */
export interface ToolTaskRow {
  id: string
  title: string
  status: string
  priority?: string
  group?: string
  dependsOn?: string[]
}

/** 图像结果项（优先资产预览，回退生成工具输出的绝对路径） */
export interface ToolImage {
  src?: string
  assetId?: number
  path?: string
  alt?: string
}

/** 展开态模型（所有策略的产出） */
export interface ToolModel {
  kind: ToolViewKind
  /** 卡片左上角的类型名（策略自定义：文件读取 / 命令 / 数据库 / Git …） */
  label: string
  target?: string
  badge?: string
  tone?: Tone
  failed: boolean
  /** 元信息行（编码 / 行数 / 大小 / 耗时 …） */
  meta: string[]
  text?: string
  diff?: string[]
  list?: ToolListItem[]
  table?: ToolTable
  json?: unknown
  tasks?: ToolTaskRow[]
  error?: { title: string; message: string; hint?: string }
  image?: ToolImage
  /** 多图结果（n>1 时全部图片，首张与 image 相同）；单图时为空（卡片按单张渲染） */
  images?: ToolImage[]
  video?: { src?: string; path?: string; alt?: string }
}

/** 策略输入 */
export interface ToolRenderContext {
  /** 工具名（小写） */
  name: string
  /** 归一动作（后端 meta.action 优先；历史数据由策略从文本推断） */
  action?: string
  /** 工具输出原文（可能被截断到 4000 字符） */
  detail: string
  /** 后端下发的展示元数据（action / target / summary …） */
  meta?: Record<string, unknown>
}

/** 工具策略：一个工具族一个，互不干扰 */
export interface ToolStrategy {
  /** 稳定标识（日志 / 测试用） */
  id: string
  /** 名字匹配（精确名 / 历史别名） */
  match(name: string): boolean
  /** 历史数据兜底：从文本推断动作（有 meta.action 时不会被调用） */
  resolveAction?(detail: string): string | undefined
  /** 折叠摘要 */
  headline(ctx: ToolRenderContext): ToolHeadline
  /** 展开模型 */
  parse(ctx: ToolRenderContext): ToolModel
  /** 文本判错（仅在 tool_result.status 缺失时使用）；返回 null 表示成功 */
  detectError?(ctx: ToolRenderContext): { title: string; message: string; hint?: string } | null
}
