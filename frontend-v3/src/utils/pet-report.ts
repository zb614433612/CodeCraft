/**
 * 桌宠对外文案（值守汇报模板 + 失败说明）—— REQ-20261220-003 新增
 * ----------------------------------------------------------------------------
 * · `resultTextOf` / `buildReportLines`：**从 `PetWindowApp.vue` 原样搬出**（REQ-20261219-001 已验收的汇报格式，
 *   文案一字不改）。入口 A 的汇报气泡与 `/pet` 的汇报消息共用这一份 —— PC-15「同源」。
 *   文案逐字：`值守期间没人要授权，一次都没批` / `替你自动批准了 N 次：` + ≤5 行（HH:mm · 工具 · 会话 · 摘要≤20 · 结果）
 *   + `其余在「桌宠」页看`（模板拼装，**不走 LLM**）。
 * · `failLine` / `failCodeOf` / `shouldExplain`：失败时那句可读说明（PC-7 / PC-8 映射表，**唯一一份**）。
 *   · 文案红线（PA-6）：≤40 字、无 emoji、不出现 `402` / `HTTP` / `API` / `Insufficient`。
 *   · 去处写「模型配置」= 页面实际称呼（01 §8 Q-2 走查结论：侧栏标签「模型配置（Provider）」，
 *     「模型服务商」全仓只在引导页标题里）——只改称呼、不改语义。
 */

/** 值守记录结果 → 人话（= 改前 `PetWindowApp.vue` 的 `resultTextOf`，一字不改） */
export function resultTextOf (r: string): string {
  if (r === 'approved') return '已批准'
  if (r === 'failed') return '失败'
  if (r === 'rejected_by_user') return '已拒绝'
  return r || '-'
}

/** 汇报气泡 / 汇报消息的正文（= 改前 `PetWindowApp.vue` 的 `buildReportLines`，一字不改） */
export function buildReportLines (recs: Array<Record<string, unknown>>, n: number): string[] {
  if (!n) return ['值守期间没人要授权，一次都没批']
  const lines: string[] = [`替你自动批准了 ${n} 次：`]
  for (const x of recs.slice(0, 5)) {
    const at = String(x.at || '')
    const hhmm = at.length >= 16 ? at.slice(11, 16) : '--:--'
    const sum = String(x.summary || '').slice(0, 20) || '-'
    lines.push(`${hhmm} · ${String(x.toolName || '-')} · ${String(x.conversationTitle || '-')} · ${sum} · ${resultTextOf(String(x.result || ''))}`)
  }
  lines.push('其余在「桌宠」页看')
  return lines
}

/**
 * 失败原因 → 一句人话（PC-7 的 5 个 degraded reason + PC-8 的 ok:false 错误码）。
 * 硬要求：**能看懂是「模型用不了」不是「桌宠坏了」+ 告诉去哪儿处理**；每条 ≤40 字。
 */
const FAIL_LINES: Record<string, string> = {
  // ── degraded=true 的 5 个 reason（PC-7）──
  INSUFFICIENT_BALANCE: '模型这会儿用不了：账户余额不足，去「模型配置」充一下值，或换一个模型。',
  NO_PROVIDER: '模型这会儿用不了：还没配好能用的模型，去「模型配置」配一个。',
  TIMEOUT: '模型这会儿用不了：等它回话超时了，过会儿再跟我说一句。',
  EMPTY_REPLY: '模型这会儿用不了：它这次没说出话来，过会儿再问我一次。',
  UPSTREAM_ERROR: '模型这会儿用不了：上游服务出错了，过会儿再试，或者换个模型。',
  // ── ok:false 的错误码（PC-8）──
  NO_TOKEN: '现在还没连上账号（登录状态没同步），把桌宠关掉再打开一次；还不行就重启应用。',
  AUTH: '登录过期了，重新登录一下再跟我说。',
  UPSTREAM: '模型这会儿用不了：上游服务出错了，过会儿再试，或者换个模型。'
}

/** 码 → 失败说明（**未列出的一律走 `UPSTREAM_ERROR` 文案：永不静默**，PC-10） */
export function failLine (code?: string | null): string {
  return FAIL_LINES[String(code || '')] || FAIL_LINES.UPSTREAM_ERROR
}

/** 从 `usePetTalk.send()` 的返回里取「该用哪条文案」的码：`ok:false` → `error`；`degraded` → `reason` */
export function failCodeOf (r: { ok?: boolean; error?: string; reason?: string | null }): string {
  return r.ok === false ? (r.error || 'UPSTREAM') : (r.reason || 'UPSTREAM_ERROR')
}

/**
 * PC-8 / IMP-1(A)：这些码**不追加**第二行（照旧只冒 1 条预设句、行为不变）。
 * `IN_FLIGHT` / `COOLDOWN` / `EMPTY` / `TEXT_TOO_LONG` / `NO_API`
 */
const SILENT_CODES = ['IN_FLIGHT', 'COOLDOWN', 'EMPTY', 'TEXT_TOO_LONG', 'NO_API']

/** 是否要追加那句可读说明（false = 只冒预设句，行为与改前一致） */
export function shouldExplain (code: string): boolean {
  return !SILENT_CODES.includes(code)
}
