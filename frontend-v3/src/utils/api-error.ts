/**
 * 从调用异常中读取可读错误消息。
 *
 * <p>`request()` 内部已把后端 `message` / Spring 错误页压成中文，因此直接取 `err.message` 即可；
 * 其余类型回落到调用点给定的兜底文案。</p>
 *
 * <p>2026-12-05 从 App.vue 抽出：定时任务页容器化后，页面 composable 也要用同一份，
 * 避免「App.vue 一份、composable 一份」的文案口径漂移。</p>
 */
export function readErrorMessage(err: unknown, fallback: string): string {
  if (err instanceof Error && err.message) return err.message
  if (typeof err === 'string' && err) return err
  return fallback
}
