/**
 * 媒体生成工具策略：image_generate / video_generate（阿里百炼，Credits 计费）
 *
 * 解析后端工具输出里的「键：值」行（文件 / 资产ID / 尺寸 / 任务ID / 实际参数）；
 * 图片用 image 卡（资产预览走 /api/files/{id}/preview，由卡片异步带鉴权拉 blob），
 * 视频用 video 卡（工作区 .codecraft/generated-media/*.mp4，由卡片经 /api/project/raw 拉 blob 播放）。
 */
import type { ToolModel, ToolStrategy } from '../types'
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
    image: {
      src: assetId ? `/api/files/${assetId}/preview` : undefined,
      assetId: assetId && Number.isFinite(assetId) ? assetId : undefined,
      path: absPath || undefined,
      alt: prompt || '生成的图片'
    }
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
