/**
 * 后端时间串 → `YYYY-MM-DD HH:mm:ss`。
 *
 * <p>后端实体用 LocalDateTime，Jackson 序列化为 ISO-8601（`2026-10-17T10:59:45.462346`），
 * 而列表行组件的 formatTime 走 `new Date(v.replace(/-/g, '/'))` —— 斜杠替换后 ISO 的 `T`
 * 仍在，部分浏览器会解析失败并原样显示长串。这里统一压成人类可读的本地时间。</p>
 *
 * <p>2026-12-05 从 App.vue 抽出，供页面 composable 复用。</p>
 */
export function normalizeTimeText(value?: string | null): string | undefined {
  if (!value) return undefined
  const m = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})/.exec(value)
  if (m) return `${m[1]}-${m[2]}-${m[3]} ${m[4]}:${m[5]}:${m[6]}`
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return value
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
