/**
 * 桌宠 HTTP 出口（Electron 主进程）
 * ----------------------------------------------------------------------------
 * 为什么 HTTP 都在主进程：值守的「提交答复」必须只有一个闸门（D2-4/D2-5）。
 * 如果让渲染进程直连，'不可见就不干活' 就只是渲染进程的自觉；放在主进程里，
 * 只有 pet-watch.commitAnswer() 能走到 answer()，且它在不可见/暂停时会先关闸。
 *
 * 约定：
 *   · token 由渲染进程经 pet:setAuthToken 推过来，**只存内存**、不落盘；
 *     日志只允许一条布尔量 `[pet] auth hasToken=<true|false>`（仅值变化时打，绝不打 token 值/长度）；
 *   · 无 token 时**不发任何 HTTP**，统一返回 `{ ok:false, code:'NO_TOKEN' }`（REQ-20261220-002）；
 *   · 所有函数**永不抛异常**，失败以 { ok:false, code } 表达；
 *   · 本文件是**全项目唯一出现 `/api/deepseek/answer` 的地方**，
 *     且 answer(uuid) 的签名不接受 action —— action 恒为 'approve'（禁 approve_all）。
 */

const DEFAULT_TIMEOUT_MS = 8000
const ANSWER_TIMEOUT_MS = 3000
const PENDING_CACHE_MS = 2000

function initPetApi ({ getBackendUrl, log }) {
  const say = typeof log === 'function' ? log : () => {}
  let token = null                 // 只在内存
  let cache = { at: 0, data: null }
  let inFlight = null              // 同刻只允许一个 pending 请求（值守 + /pet 共用同一次）

  function headers () {
    return token ? { Authorization: 'Bearer ' + token } : {}
  }

  async function request (pathname, { method = 'GET', body, timeoutMs = DEFAULT_TIMEOUT_MS } = {}) {
    // ★ REQ-20261220-002（PC-5）：无 token 时**不发任何 HTTP**，统一返回 NO_TOKEN。
    //   code 用 NO_TOKEN 而不是 AUTH —— AUTH 只表示真实响应 401/403（见下方 res.status 判定）。
    if (!token) return { ok: false, code: 'NO_TOKEN', error: 'NO_TOKEN' }
    const base = getBackendUrl ? getBackendUrl() : ''
    if (!base) return { ok: false, code: 'UPSTREAM' }
    const ctrl = new AbortController()
    const timer = setTimeout(() => ctrl.abort(), timeoutMs)
    try {
      const res = await fetch(base + pathname, {
        method,
        headers: {
          'Content-Type': 'application/json',
          ...headers()
        },
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: ctrl.signal
      })
      if (res.status === 401 || res.status === 403) return { ok: false, code: 'AUTH', status: res.status }
      let json = null
      try {
        json = await res.json()
      } catch {
        json = null
      }
      if (!res.ok) return { ok: false, code: 'UPSTREAM', status: res.status }
      return { ok: true, status: res.status, data: json }
    } catch (e) {
      const aborted = e && (e.name === 'AbortError' || /abort/i.test(String(e.message || '')))
      return { ok: false, code: aborted ? 'TIMEOUT' : 'UPSTREAM' }
    } finally {
      clearTimeout(timer)
    }
  }

  return {
    setAuthToken (t) {
      const before = !!token
      token = typeof t === 'string' && t.trim() ? t.trim() : null
      // ★ REQ-20261220-002（PC-6 / SUG-6）：只打布尔、且仅当布尔值变化时打；
      //   **绝不打印 token 值 / 长度 / 前后几位**（幂等覆盖语义不变，PC-2④）
      if (before !== !!token) say('[pet] auth hasToken=' + (!!token))
      return { ok: true }
    },

    hasToken () {
      return !!token
    },

    stats () {
      return { hasToken: !!token, cacheAt: cache.at, pendingInFlight: !!inFlight }
    },

    /** POST /api/pet/chat（8s；降级 body 仍 200）
     *  provider / model 来自桌宠设置里选中的模型（空 → 后端沿用默认） */
    async chat ({ text, scene, history, provider, model } = {}) {
      const body = { text: text || '', scene: scene || 'chat', history: history || [] }
      if (provider) body.provider = provider
      if (model) body.model = model
      const r = await request('/api/pet/chat', {
        method: 'POST',
        body,
        timeoutMs: 8500
      })
      if (!r.ok) return r
      const payload = r.data && r.data.data
      if (!payload || typeof payload.reply !== 'string') return { ok: false, code: 'UPSTREAM' }
      const out = {
        ok: true,
        reply: payload.reply,
        degraded: !!payload.degraded,
        reason: payload.reason || null,
        provider: payload.provider || null,
        model: payload.model || null,
        elapsedMs: payload.elapsedMs || 0
      }
      say('[pet] api chat provider=' + (out.provider || '-') + ' model=' + (out.model || '-') +
        ' elapsed=' + out.elapsedMs + 'ms degraded=' + out.degraded)
      return out
    },

    /** GET /api/pet/approvals/pending（2s 内缓存；同刻只发一个请求） */
    async pendingApprovals ({ maxAgeMs = PENDING_CACHE_MS } = {}) {
      const now = Date.now()
      if (cache.data && maxAgeMs > 0 && now - cache.at <= maxAgeMs) {
        return cache.data
      }
      if (inFlight) return inFlight
      inFlight = (async () => {
        const r = await request('/api/pet/approvals/pending', { timeoutMs: 5000 })
        if (!r.ok) return { ok: false, code: r.code, error: r.code }
        const d = r.data && r.data.data
        const out = {
          ok: true,
          count: d && typeof d.count === 'number' ? d.count : 0,
          serverTime: d && d.serverTime ? d.serverTime : now,
          pending: d && Array.isArray(d.pending) ? d.pending : []
        }
        cache = { at: Date.now(), data: out }
        say('[pet] api pending count=' + out.count)
        return out
      })()
      try {
        return await inFlight
      } finally {
        inFlight = null
      }
    },

    /** GET /api/pet/watch-scopes（值守范围候选 = 归属白名单） */
    async watchScopes () {
      const r = await request('/api/pet/watch-scopes', { timeoutMs: 5000 })
      if (!r.ok) return { ok: false, code: r.code, error: r.code }
      const d = r.data && r.data.data
      return { ok: true, scopes: Array.isArray(d) ? d : [] }
    },

    /**
     * 提交答复（**全项目唯一提交点**）：POST /api/deepseek/answer。
     * ⚠️ 签名不接受 action —— 恒 'approve'，调用方无法传出 approve_all（H4 的结构性保证）。
     */
    async answer (uuid) {
      if (!uuid) return { ok: false, code: 'BAD_REQUEST' }
      const r = await request('/api/deepseek/answer', {
        method: 'POST',
        body: { uuid, action: 'approve', answer: '' },
        timeoutMs: ANSWER_TIMEOUT_MS
      })
      if (!r.ok) {
        say('[pet] api answer uuid=' + String(uuid).slice(0, 8) + ' code=' + r.code)
        return { ok: false, code: r.code, error: r.code }
      }
      const ok = !!(r.data && r.data.success === true)
      if (!ok) {
        say('[pet] api answer uuid=' + String(uuid).slice(0, 8) + ' failed')
        return { ok: false, code: 'FAILED', error: (r.data && r.data.error) || '答复失败' }
      }
      say('[pet] api answer uuid=' + String(uuid).slice(0, 8) + ' ok')
      return { ok: true, code: 'OK' }
    },

    dispose () {
      token = null
      cache = { at: 0, data: null }
      inFlight = null
    }
  }
}

module.exports = { initPetApi }
