import type { ApiResponse } from '@/store/user'
import { getAuthHeaders } from '@/utils/http-client'

/**
 * 代码补全（FIM）接口。
 *
 * <p>editor 在用户停止输入约 350ms 后调用一次，拿回一小段应插在光标处的文本。</p>
 */

export interface CompletionResult {
  /** 补全文本；空串表示这次没有补全 */
  text: string
  /** 是否命中后端缓存（仅用于调试，前端不展示） */
  cached: boolean
  /** 非空表示没拿到补全的原因（未启用 / 未配置 / 超时），前端据此决定要不要继续请求 */
  reason: string | null
}

const EMPTY: CompletionResult = { text: '', cached: false, reason: null }

/**
 * 请求一次补全。**永不抛异常**——补全失败不该打断用户打字。
 *
 * @param prefix 光标前的文本（调用方负责裁剪）
 * @param suffix 光标后的文本
 * @param language 语言标识（后端目前只用于日志）
 */
export async function requestCompletion(
  prefix: string,
  suffix: string,
  language: string
): Promise<CompletionResult> {
  try {
    // 认证头可能是 undefined（未登录场景），用 ?? {} 兜住，避免展开时报错
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    Object.assign(headers, getAuthHeaders() ?? {})

    const response = await fetch('/api/code/complete', {
      method: 'POST',
      headers,
      body: JSON.stringify({ prefix, suffix, language })
    })
    if (!response.ok) return EMPTY

    const payload = (await response.json()) as ApiResponse<CompletionResult>
    return payload?.data ?? EMPTY
  } catch {
    // 网络断开、后端没起、被中断——都按「这次没有补全」处理
    return EMPTY
  }
}
