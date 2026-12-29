import type { ApiResponse } from '@/store/user'
import { getAuthHeaders, reportUnauthorizedOn401 } from '@/utils/http-client'

/**
 * 申请生成视频的流式播放地址（短时票据）。
 *
 * <p>video 标签无法携带 Authorization 头，所以先用带鉴权的请求换一张短期票据，
 * 再把返回的 URL 直接给 video 标签 —— 浏览器按 Range 分段拉流，可拖动进度条，
 * 不必像 blob 方案那样把整段视频下载进内存。</p>
 */
export async function createMediaStreamUrl(path: string): Promise<string> {
  const authHeader = await getAuthHeaders()
  const res = reportUnauthorizedOn401(
    await fetch('/api/media/ticket', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...authHeader },
      body: JSON.stringify({ path })
    })
  )
  if (!res.ok) {
    throw new Error(res.status === 404 ? '视频文件不存在或无法访问' : `获取视频播放地址失败（${res.status}）`)
  }
  const json = (await res.json()) as ApiResponse<{ url?: string }>
  if (!json?.data?.url) {
    throw new Error(json?.message || '获取视频播放地址失败')
  }
  return json.data.url
}
