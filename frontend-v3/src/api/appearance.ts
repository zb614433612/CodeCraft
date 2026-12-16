import type { ApiResponse } from '@/store/user'
import { request } from '@/utils/http-client'

export interface UploadBackgroundResult {
  /** 背景媒体相对 URL，形如 /api/appearance/file/xxx.png（图片）或 xxx.mp4（视频） */
  url: string
}

/**
 * 背景上传超时：30 分钟。
 *
 * <p>默认的 15 秒对几百 MB 的视频远远不够 —— 超时会抛「请求超时」，
 * 用户看到的是上传失败，实际上后端正写到一半。大文件上传必须单独放长。</p>
 */
const UPLOAD_TIMEOUT_MS = 30 * 60 * 1000

/**
 * 上传窗口背景媒体（本地存储，非云端）
 * <p>POST /api/appearance/background（multipart），返回可访问的相对 URL，写入 settingsStore.bgImageUrl。</p>
 *
 * @param file   图片或 mp4/webm 视频
 * @param oldUrl 换下来的旧背景 URL：后端在新文件落盘成功后删除它，避免本地磁盘越攒越大
 */
export async function uploadBackground(
  file: File,
  oldUrl?: string
): Promise<ApiResponse<UploadBackgroundResult>> {
  const form = new FormData()
  form.append('file', file)
  if (oldUrl) form.append('oldUrl', oldUrl)
  return request<UploadBackgroundResult>(
    '/appearance/background',
    { method: 'POST', body: form },
    UPLOAD_TIMEOUT_MS
  )
}

/**
 * 删除背景媒体文件（移除背景时调用，best-effort）
 * <p>DELETE /api/appearance/background?url=...；后端对非本前缀 / 已不存在的 URL 也按成功返回。</p>
 */
export async function deleteBackground(url: string): Promise<ApiResponse<void>> {
  return request<void>(`/appearance/background?url=${encodeURIComponent(url)}`, {
    method: 'DELETE'
  })
}
