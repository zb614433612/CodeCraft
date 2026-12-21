/**
 * 桌宠对话状态（Electron 主进程 · 单一真值）
 * ----------------------------------------------------------------------------
 * 为什么放主进程（04 D2-13）：
 *   A（宠物窗）与 B（/pet 页）是两个渲染进程，必须有一处共享真值 —— 01 §6.7 要求「同一条上下文」，
 *   且「全局同一时刻只有 1 个请求在途」（A/B 互斥）。放渲染进程就会出现两份上下文。
 *
 * 上下文只在内存（重启清空，01 §7.3）；配额计数也不落盘（04 R5 默认口径）。
 */

const MAX_MESSAGES = 20            // 10 轮 = 20 条
const COOLDOWN_MS = 10 * 1000      // 同一用户连续发送 10 秒内最多 1 次
const PROACTIVE_MIN_INTERVAL_MS = 10 * 60 * 1000
const PROACTIVE_MAX_PER_HOUR = 6
const FIRST_SHOW_SILENCE_MS = 60 * 1000
const IDLE_BEFORE_PROACTIVE_MS = 5 * 60 * 1000

function initPetTalk ({ api, log = () => {}, now = () => Date.now() } = {}) {
  let messages = []                // { role:'user'|'pet', text, at }
  let inFlight = false
  let cooldownUntil = 0
  let lastBubbleAt = 0
  let lastInteractionAt = 0
  let firstShownAt = 0
  let hourKey = ''
  let hourCount = 0
  let todayCount = 0

  function currentHourKey () {
    const d = new Date(now())
    // ★ REQ-20261220-001（D-4）：必须是 YYYYMMDDHH（含小时，10 位）—— 原来只到日 →「每小时 ≤6」退化成「每天 ≤6」
    return d.getFullYear() + ''
      + String(d.getMonth() + 1).padStart(2, '0')
      + String(d.getDate()).padStart(2, '0')
      + String(d.getHours()).padStart(2, '0')
  }

  function rollCounters () {
    const key = currentHourKey()
    if (key.slice(0, 8) !== hourKey.slice(0, 8)) {
      todayCount = 0          // 跨日
    }
    if (key !== hourKey) {
      hourKey = key
      hourCount = 0           // 跨小时
    }
  }

  function pushMessage (role, text) {
    messages.push({ role, text, at: now() })
    if (messages.length > MAX_MESSAGES) {
      messages = messages.slice(-MAX_MESSAGES)
    }
  }

  function toHistory () {
    return messages.map(m => ({ role: m.role === 'pet' ? 'assistant' : 'user', content: m.text }))
  }

  /** provider / model：桌宠设置里选中的模型（可空 → 后端沿用默认） */
  async function chatSend ({ text, scene, provider, model } = {}) {
    const t = String(text == null ? '' : text).trim()
    if (!t) return { ok: false, error: 'EMPTY' }
    if (t.length > 200) return { ok: false, error: 'TEXT_TOO_LONG' }
    if (inFlight) return { ok: false, error: 'IN_FLIGHT' }
    const left = cooldownUntil - now()
    if (left > 0) return { ok: false, error: 'COOLDOWN', cooldownRemainingMs: left }

    inFlight = true
    cooldownUntil = now() + COOLDOWN_MS
    try {
      const r = await api.chat({ text: t, scene: scene || 'chat', history: toHistory(), provider, model })
      if (!r || !r.ok) {
        return { ok: false, error: (r && r.code) || 'UPSTREAM' }
      }
      if (r.degraded) {
        // 降级：不写上下文（这次没有真的说过话），由渲染进程用预设句库兜
        log('[pet] talk chat degraded=' + (r.reason || 'UNKNOWN'))
        return { ok: true, reply: '', degraded: true, reason: r.reason || null }
      }
      const isProactive = scene === 'proactive'
      if (!isProactive) pushMessage('user', t)     // 主动短句不把"用户消息"塞进上下文
      pushMessage('pet', r.reply)
      if (isProactive) {
        rollCounters()
        hourCount += 1
        todayCount += 1
        lastBubbleAt = now()
      }
      return { ok: true, reply: r.reply, degraded: false }
    } finally {
      inFlight = false
    }
  }

  /** 主动短句闸门：allow 才真正去发（scene=proactive） */
  function proactiveGate () {
    const t = now()
    if (inFlight) return { allow: false, reason: 'inFlight' }
    if (!firstShownAt) { firstShownAt = t }
    if (t - firstShownAt < FIRST_SHOW_SILENCE_MS) return { allow: false, reason: 'first60s' }
    rollCounters()
    if (hourCount >= PROACTIVE_MAX_PER_HOUR) return { allow: false, reason: 'hourly' }
    const lastTouch = Math.max(lastInteractionAt, lastBubbleAt)
    if (lastTouch && t - lastTouch < PROACTIVE_MIN_INTERVAL_MS) return { allow: false, reason: 'interval' }
    // ★ BUG2-17：`lastInteractionAt` 为空（刚启动/还没人交互）时，原实现**跳过了「无交互 ≥5min」这道闸门**
    //   → 实测启动后 ~65s（刚过首 60s）就冒第一句。现改为：**无交互基准 = 最后一次交互 || 首次显示时刻**
    const idleBase = lastInteractionAt || firstShownAt
    if (!idleBase || t - idleBase < IDLE_BEFORE_PROACTIVE_MS) return { allow: false, reason: 'idle' }
    return { allow: true }
  }

  function snapshot () {
    rollCounters()
    return {
      messages: messages.slice(),
      inFlight,
      cooldownRemainingMs: Math.max(0, cooldownUntil - now()),
      todayProactive: todayCount,
      hourProactive: hourCount,
      // 每小时上限的单一真值（/pet 「试说一句」的禁用阀值必须读它，渲染层不另算配额）
      proactiveMaxPerHour: PROACTIVE_MAX_PER_HOUR
    }
  }

  function clear () {
    messages = []
    return { ok: true }
  }

  function reportActivity ({ type } = {}) {
    const t = now()
    if (type === 'bubble') lastBubbleAt = t
    else lastInteractionAt = t
    if (!firstShownAt) firstShownAt = t
    return { ok: true }
  }

  function dispose () {
    messages = []
    inFlight = false
    cooldownUntil = 0
  }

  return { chatSend, proactiveGate, snapshot, clear, reportActivity, dispose }
}

module.exports = { initPetTalk }
