/**
 * 媒体生成工具策略：image_generate / video_generate（阿里百炼，Credits 计费）
 *
 * 解析后端工具输出里的「键：值」行（文件 / 资产ID / 尺寸 / 任务ID / 实际参数）；
 * 图片用 image 卡（资产预览走 /api/files/{id}/preview，由卡片异步带鉴权拉 blob），
 * 视频用 video 卡（工作区 .codecraft/generated-media/*.mp4，由卡片经 /api/project/raw 拉 blob 播放）。
 */
import type { ToolImage, ToolModel, ToolRenderContext, ToolStrategy } from '../types'
import {
  cleanup,
  detectErrorFromText,
  firstLine,
  headlineFromModel,
  shortPath,
  truncate,
  valueOf
} from '../shared'

function errorModel(label: string, detail: string, target?: string): ToolModel | null {
  const err = detectErrorFromText(detail)
  if (!err) return null
  return {
    kind: 'error',
    label,
    target,
    badge: '失败',
    tone: 'danger',
    failed: true,
    meta: [],
    error: err
  }
}

/** 单张图片的展示信息（优先资产预览，回退生成工具输出的绝对路径） */
function buildImage(assetId: number | undefined, path: string | undefined, alt: string): ToolImage {
  const id = assetId && Number.isFinite(assetId) ? assetId : undefined
  return {
    src: id ? `/api/files/${id}/preview` : undefined,
    assetId: id,
    path: path || undefined,
    alt
  }
}

/**
 * 解析多图输出的编号块：`[2] 文件：…` / `[2] 绝对路径：…` / `[2] 资产ID：…`。
 *
 * <p>为什么用编号块而不是行首键：首张必须保持行首「键：值」（前端 valueOf 按 ^键： 取值、
 * 只扫前 16 行）；第 2 张起后端以 `[n] 键：值` 形式追加在「其余图片：」之后。</p>
 */
function parseExtraImages(lines: string[], alt: string): ToolImage[] {
  const grouped = new Map<number, { file?: string; abs?: string; assetId?: number }>()
  for (const line of lines) {
    const m = line.match(/^\s*\[(\d+)\]\s*(文件|绝对路径|资产ID)\s*[:：]\s*(.+)$/)
    if (!m) continue
    const idx = Number(m[1])
    const item = grouped.get(idx) ?? {}
    if (m[2] === '文件') item.file = m[3].trim()
    else if (m[2] === '绝对路径') item.abs = m[3].trim()
    else {
      const id = Number(m[3].replace(/[^\d]/g, ''))
      if (Number.isFinite(id) && id > 0) item.assetId = id
    }
    grouped.set(idx, item)
  }
  return [...grouped.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([, item]) => buildImage(item.assetId, item.abs || item.file, alt))
    .filter(img => !!img.src || !!img.path)
}

function parseImage(ctx: { detail: string; meta?: Record<string, unknown> }): ToolModel {
  const text = cleanup(ctx.detail)
  const lines = text.split('\n')
  const prompt = valueOf(lines, '提示词') || (typeof ctx.meta?.target === 'string' ? ctx.meta.target : '')
  const failed = errorModel('图像生成', text, prompt || undefined)
  if (failed) return failed

  const file = valueOf(lines, '文件')
  // 预览走 /api/project/raw，相对路径在 HTTP 线程会按进程工作目录解析（x 部署态≠工作区）；绝对路径才稳
  const absPath = valueOf(lines, '绝对路径') || file
  const assetRaw = valueOf(lines, '资产ID')
  const assetId = assetRaw ? Number(assetRaw.replace(/[^\d]/g, '')) : undefined
  const size = valueOf(lines, '尺寸')
  const alt = prompt || '生成的图片'
  const first = buildImage(assetId, absPath, alt)
  // 多图（n>1）：首张走行首「键：值」，第 2 张起是「其余图片：」下的 [2]/[3] 编号块
  const extra = parseExtraImages(lines, alt)
  const images = [first, ...extra].filter(img => !!img.src || !!img.path)
  const meta: string[] = ['qwen-image-3.0-pro']
  if (size) meta.push(size)
  meta.push('Credits 计费')
  return {
    kind: 'image',
    label: '图像生成',
    target: prompt ? truncate(prompt, 80) : file ? shortPath(file) : undefined,
    badge: size || 'Credits 计费',
    tone: 'accent',
    failed: false,
    meta,
    image: first,
    images: images.length > 1 ? images : undefined
  }
}

function parseVideo(ctx: { detail: string; meta?: Record<string, unknown> }): ToolModel {
  const text = cleanup(ctx.detail)
  const lines = text.split('\n')
  const taskId = valueOf(lines, '任务ID')
  const prompt = typeof ctx.meta?.target === 'string' ? ctx.meta.target : ''
  const failed = errorModel('视频生成', text, taskId || prompt || undefined)
  if (failed) return failed

  // 仍在生成中（异步任务超时 / 等待中断）：当普通文本展示，保留 task_id 供稍后查询
  if (firstLine(text).startsWith('【视频生成中】')) {
    return {
      kind: 'text',
      label: '视频生成中',
      target: taskId || undefined,
      badge: '生成中',
      tone: 'warn',
      failed: false,
      meta: ['happywan', 'Credits 计费（完成后抵扣）'],
      text
    }
  }

  const file = valueOf(lines, '文件')
  // 视频播放入口是 /api/project/raw：必须用绝对路径（相对路径在 HTTP 线程会按进程工作目录解析）
  const absPath = valueOf(lines, '绝对路径') || file
  const params = valueOf(lines, '实际参数') || valueOf(lines, '请求参数')
  const meta: string[] = ['happywan']
  if (params) meta.push(params)
  meta.push('Credits 计费')
  return {
    kind: 'video',
    label: '视频生成',
    target: prompt ? truncate(prompt, 80) : params ? truncate(params, 80) : taskId || undefined,
    badge: params ? truncate(params, 24) : 'Credits 计费',
    tone: 'accent',
    failed: false,
    meta,
    video: {
      path: absPath || undefined,
      alt: prompt || '生成的视频'
    }
  }
}

export const imageGenerateStrategy: ToolStrategy = {
  id: 'image_generate',
  match: name => name === 'image_generate',
  headline: ctx => headlineFromModel(parseImage(ctx)),
  parse: parseImage,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

export const videoGenerateStrategy: ToolStrategy = {
  id: 'video_generate',
  match: name => name === 'video_generate',
  headline: ctx => headlineFromModel(parseVideo(ctx)),
  parse: parseVideo,
  detectError: ctx => detectErrorFromText(ctx.detail)
}

/* ============================ render_page（AI 生成的页面） ============================ */

/**
 * 页面生成：AI 生成的 HTML 页面。
 *
 * <p>页面本体在正文里渲染（ChatMessage 的页面宿主），工具卡片只展示标题 / 编号 / 输出文本，
 * 不重复渲染页面（同一个页面在一条消息里渲染两遍既浪费又不一致）。</p>
 */
function parseRenderPage(ctx: ToolRenderContext): ToolModel {
  const text = cleanup(ctx.detail)
  const title = typeof ctx.meta?.target === 'string' ? ctx.meta.target : ''
  const failed = errorModel('生成页面', text, title || undefined)
  if (failed) return failed
  const idMatch = text.match(/cc-page:(\d+)/)
  const assetId = idMatch ? Number(idMatch[1]) : undefined
  return {
    kind: 'text',
    label: '生成页面',
    target: title || (assetId ? `#${assetId}` : undefined),
    badge: assetId ? `#${assetId}` : undefined,
    tone: 'accent',
    failed: false,
    meta: assetId ? [`页面 #${assetId}`] : [],
    text
  }
}

export const renderPageStrategy: ToolStrategy = {
  id: 'render_page',
  match: name => name === 'render_page',
  headline: ctx => headlineFromModel(parseRenderPage(ctx)),
  parse: parseRenderPage,
  detectError: ctx => detectErrorFromText(ctx.detail)
}
