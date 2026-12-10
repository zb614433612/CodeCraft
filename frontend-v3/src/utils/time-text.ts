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

/* ============================================================================
 * 相对/短格式时间（侧栏会话列表、消息完成时间共用）
 * ----------------------------------------------------------------------------
 * 只放「展示口径」：不解析后端时间串（那是 parseServerTime 的事），
 * 入参统一是毫秒时间戳，避免各调用点各自 new Date 出五花八门的格式。
 * ========================================================================== */

/** 当天零点（本地时区）的时间戳 */
function startOfDay(ts: number): number {
  const d = new Date(ts)
  d.setHours(0, 0, 0, 0)
  return d.getTime()
}

/**
 * 自然日差（今天=0，昨天=1）。
 *
 * <p>用「零点差值」而不是 `(now - ts) / 86400000`：后者会把「今天 00:10」算成 0 天没问题，
 * 但「昨天 23:50」在早上 00:10 会被算成 0 天（其实只差 20 分钟），列表里就会出现
 * 「昨天的时间显示成 00:10」而分组标题写着「昨天」的自相矛盾。</p>
 */
export function dayDiff(ts: number, now: number = Date.now()): number {
  return Math.round((startOfDay(now) - startOfDay(ts)) / 86_400_000)
}

function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

/** 时间戳 → `HH:mm` */
export function formatClock(ts: number): string {
  const d = new Date(ts)
  return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`
}

/**
 * 侧栏会话列表的时间：今天 `10:12`，往前 `N天`，太久远退化成日期。
 *
 * <p>为什么 30 天后不再显示「N天」：`213天` 这种数字既没有信息量也没有可读性，
 * 用户真正想知道的是「哪个月的事」。图例里 `5天` 这类短跨度仍然按天数显示。</p>
 */
export function formatConversationTime(ts: number, now: number = Date.now()): string {
  if (!Number.isFinite(ts) || ts <= 0) return ''
  const diff = dayDiff(ts, now)
  if (diff <= 0) return formatClock(ts)
  if (diff < 30) return `${diff}天`
  const d = new Date(ts)
  const sameYear = d.getFullYear() === new Date(now).getFullYear()
  return sameYear ? `${d.getMonth() + 1}月${d.getDate()}日` : `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日`
}

/**
 * 消息完成时间：今天 `17:51`，往前 `12月4日 17:51`（跨年带年份）。
 *
 * <p>当天不重复写日期：一屏里绝大多数消息都是今天的，全都带「12月8日」纯属噪音；
 * 反过来历史消息必须带日期，否则用户分不清「17:51」是今天还是上周。</p>
 */
export function formatMessageTime(ts: number, now: number = Date.now()): string {
  if (!Number.isFinite(ts) || ts <= 0) return ''
  const diff = dayDiff(ts, now)
  if (diff <= 0) return formatClock(ts)
  const d = new Date(ts)
  const md = `${d.getMonth() + 1}月${d.getDate()}日 ${formatClock(ts)}`
  return d.getFullYear() === new Date(now).getFullYear() ? md : `${d.getFullYear()}年${md}`
}
