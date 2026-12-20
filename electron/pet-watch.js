/**
 * 值守引擎（Electron 主进程 · 唯一真值）
 * ----------------------------------------------------------------------------
 * 为什么整体放在主进程（04 D2-4）：
 *   ① 「桌宠不可见 = 不干活」必须在实现层成立 —— 主进程知道可见性，且它独占提交权；
 *   ② 审计要落 userData（只有主进程有 app.getPath）；
 *   ③ 宠物窗与 /pet 页是两个渲染进程，值守状态只能有一份真值。
 *
 * 六条不变量（06/07 逐条断言）：
 *   1. active === true  ⇒  scope.length > 0 && expiresAt > startedAt
 *   2. pollTimer !== null  ⟺  active && visible && !paused        （同布，不是"跳过逻辑"）
 *   3. pendingReview !== null  ⇒  active && !paused && visible
 *   4. 提交答复的代码路径全项目唯一：本文件 commitAnswer() → api.answer()
 *   5. scope ⊆ allowedScope（服务端 watch-scopes 交集），否则 SCOPE_INVALID 且不进入
 *   6. 轮询结果再按 conversationId ∈ scope && askType === 'permission' 过滤（双保险）
 */

const path = require('path')
const fs = require('fs')

const POLL_MS = 2000
const SCOPE_LIMIT = 50
const SCOPE_TTL_MS = 60 * 1000
const GRACE_DEFAULT_MS = 3000
const AUDIT_FILE = 'pet-watch-audit.json'
const AUDIT_WATCH_MAX = 5
const AUDIT_RECORD_MAX = 50
const DURATIONS = [15, 30, 60, 120]

function initPetWatch (deps) {
  const {
    api,
    isVisibleNow = () => true,
    getVisibleReason = () => null,
    getGraceMs = () => GRACE_DEFAULT_MS,
    getAuditDir = () => null,
    pushState = () => {},
    log = () => {}
  } = deps || {}

  const st = {
    active: false,
    watchId: null,
    scope: [],
    scopeTitles: [],
    allowedScope: [],
    allowedScopeAt: 0,
    startedAt: 0,
    expiresAt: 0,
    paused: false,
    pausedBy: null,
    graceMs: GRACE_DEFAULT_MS,
    pendingReview: null,
    autoApprovedCount: 0,
    failedCount: 0,
    skippedByPause: 0,
    rejectedByUserCount: 0,
    handledUuids: new Set(),
    /** ★ BUG2-10：人工否决过的 uuid —— **永不**自动批准；**start() 不清空**（跨值守会话也生效 = 永久） */
    rejectedUuids: new Set(),
    endedBy: null,
    uiState: 'watching',
    lastResult: null,
    pollTimer: null,
    expiryTimer: null
  }

  // ── 审计落盘（只落本机；读失败不崩、写失败只告警）─────────────────────────────
  function auditPath () {
    const dir = getAuditDir()
    return dir ? path.join(dir, AUDIT_FILE) : null
  }

  function readAudit () {
    const empty = { version: 1, watches: [], records: [] }
    const file = auditPath()
    if (!file) return empty
    try {
      if (!fs.existsSync(file)) return empty
      const parsed = JSON.parse(fs.readFileSync(file, 'utf8'))
      return {
        version: 1,
        watches: Array.isArray(parsed.watches) ? parsed.watches.slice(0, AUDIT_WATCH_MAX) : [],
        records: Array.isArray(parsed.records) ? parsed.records.slice(0, AUDIT_RECORD_MAX) : []
      }
    } catch (e) {
      log('[pet] 读取值守审计失败，按空记录处理: ' + (e && e.message))
      return empty
    }
  }

  function writeAudit (audit) {
    const file = auditPath()
    if (!file) return
    try {
      const payload = {
        version: 1,
        watches: (audit.watches || []).slice(0, AUDIT_WATCH_MAX),
        records: (audit.records || []).slice(0, AUDIT_RECORD_MAX)
      }
      const tmp = file + '.tmp'
      fs.writeFileSync(tmp, JSON.stringify(payload, null, 2), 'utf8')
      fs.renameSync(tmp, file)
    } catch (e) {
      log('[pet] 写值守审计失败（内存保留）: ' + (e && e.message))
    }
  }

  function appendRecord (rec) {
    const audit = readAudit()
    audit.records.unshift(rec)                 // 新的在前
    writeAudit(audit)
  }

  function appendWatchSummary (summary) {
    const audit = readAudit()
    audit.watches.unshift(summary)
    writeAudit(audit)
  }

  function iso (ts) {
    const d = new Date(ts || Date.now())
    const pad = (n) => String(n).padStart(2, '0')
    const off = -d.getTimezoneOffset()
    const sign = off >= 0 ? '+' : '-'
    const abs = Math.abs(off)
    return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) +
      'T' + pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds()) +
      sign + pad(Math.floor(abs / 60)) + ':' + pad(abs % 60)
  }

  function record (uuid, pr, result, error) {
    return {
      id: uuid,
      at: iso(Date.now()),
      watchId: st.watchId,
      conversationId: pr ? pr.conversationId : null,
      conversationTitle: pr ? pr.conversationTitle : null,
      toolName: pr ? (pr.toolName || null) : null,
      summary: pr ? String(pr.summary || '').slice(0, 20) : null,   // 日志/审计脱敏：摘要只留 20 字
      uuid,
      result,
      error: error || null
    }
  }

  // ── 可见性闸门（不变量 2：定时器与 active && visible && !paused 严格同布）──────
  function syncPollTimer () {
    const should = st.active && isVisibleNow() && !st.paused
    if (should && !st.pollTimer) {
      st.pollTimer = setInterval(poll, POLL_MS)
    }
    if (!should && st.pollTimer) {
      clearInterval(st.pollTimer)
      st.pollTimer = null
    }
  }

  function err (code) {
    return { ok: false, error: code, watch: snapshot() }
  }

  async function start ({ scope, scopeTitles, durationMin } = {}) {
    if (st.active) return { ok: true, watch: snapshot() }        // 幂等
    if (!Array.isArray(scope) || !scope.length) return err('SCOPE_EMPTY')
    if (scope.length > SCOPE_LIMIT) return err('SCOPE_LIMIT')
    // ★ 08 观察 2：`durationMin` 只接受白名单 [15,30,60,120]（05 §5.2 定稿）。非法值回落 30
    //   —— 08 拿 durationMin=1 测出 “被忽略”（实际 1800s）；现在落一条日志，免得再被当成 bug。
    if (durationMin !== undefined && !DURATIONS.includes(durationMin)) {
      log('[pet] watchStart durationMin=' + durationMin + ' 不在白名单 [15,30,60,120] → 回落 30（设计如此）')
    }
    const min = DURATIONS.includes(durationMin) ? durationMin : 30

    // 归属白名单（不变量 5）：缓存超 60s 先刷新；刷新失败 → 拒绝启动（绝不拿旧集合当依据）
    const now = Date.now()
    if (!st.allowedScope.length || now - st.allowedScopeAt > SCOPE_TTL_MS) {
      const r = await api.watchScopes()
      if (!r || !r.ok) return err('SCOPE_INVALID')
      st.allowedScope = (r.scopes || []).map(s => Number(s.conversationId)).filter(n => Number.isFinite(n))
      st.allowedScopeAt = Date.now()
    }
    if (!st.allowedScope.length) return err('SCOPE_INVALID')
    if (scope.some(id => !st.allowedScope.includes(Number(id)))) return err('SCOPE_INVALID')

    st.active = true
    st.paused = false
    st.pausedBy = null
    st.endedBy = null
    st.watchId = 'w_' + Date.now().toString(36)
    st.scope = scope.map(Number)
    st.scopeTitles = Array.isArray(scopeTitles) ? scopeTitles.slice(0, scope.length) : []
    st.startedAt = Date.now()
    st.expiresAt = st.startedAt + min * 60 * 1000
    st.graceMs = getGraceMs()
    st.autoApprovedCount = 0
    st.failedCount = 0
    st.skippedByPause = 0
    st.rejectedByUserCount = 0
    st.handledUuids = new Set()
    st.pendingReview = null
    st.uiState = 'watching'
    st.lastResult = null
    st.expiryTimer = setTimeout(() => { stop('expired') }, min * 60 * 1000)
    syncPollTimer()
    pushState()
    log('[pet] watch start scope=' + JSON.stringify(st.scope) + ' durationMin=' + min + ' graceMs=' + st.graceMs)
    return { ok: true, watch: snapshot() }
  }

  function cancelReview (why) {
    const pr = st.pendingReview
    if (pr && pr.timer) clearTimeout(pr.timer)
    st.pendingReview = null
    if (pr && why === 'skipped') st.skippedByPause += 1
    st.uiState = st.paused ? 'paused' : 'watching'
    return pr
  }

  async function poll () {
    if (!st.active || st.paused || !isVisibleNow()) { syncPollTimer(); return }
    const r = await api.pendingApprovals()
    if (!r || !r.ok) {
      if (r && r.code === 'AUTH') { stop('exit'); return }
      log('[pet] watch poll fail code=' + ((r && r.code) || 'UPSTREAM'))
      return
    }
    if (st.pendingReview) return                    // 单槽：一次只处理 1 条（EX2-68）
    const list = r.pending || []
    const hit = list.find(p =>
      st.scope.includes(Number(p.conversationId)) &&               // 双重过滤（服务端已按 userId 归属过滤）
      p.askType === 'permission' &&                                // 只代答 permission（acp_* 一律跳过）
      p.answerable !== false &&
      !st.handledUuids.has(p.uuid) &&
      !st.rejectedUuids.has(p.uuid))                               // ★ BUG2-10：人工否决过的不再捡回来
    if (!hit) return

    const grace = st.graceMs
    st.pendingReview = {
      uuid: hit.uuid,
      conversationId: Number(hit.conversationId),
      conversationTitle: hit.conversationTitle || '',
      toolName: hit.toolName || null,
      summary: hit.summary || '',
      until: Date.now() + grace,
      timer: setTimeout(() => { commitAnswer(hit.uuid) }, grace)
    }
    st.uiState = 'grace'
    pushState()                                     // ★ 先冒泡（H3），再由宽限窗决定提交
    log('[pet] watch pending uuid=' + String(hit.uuid).slice(0, 8) +
      ' tool=' + (hit.toolName || '-') + ' waited=' + (hit.waitedSeconds || 0) + 's')
  }

  /** ★ 全项目唯一提交点：只有这里能调到 api.answer() */
  async function commitAnswer (uuid) {
    const pr = st.pendingReview
    if (!pr || pr.uuid !== uuid) return
    if (!st.active || st.paused || !isVisibleNow()) {   // 不变量 3：闸门一关就不提交
      cancelReview('skipped')
      pushState()
      return
    }
    const r = await api.answer(uuid)
    st.handledUuids.add(uuid)
    st.pendingReview = null
    if (r && r.ok) {
      st.autoApprovedCount += 1
      st.uiState = 'approved'
      appendRecord(record(uuid, pr, 'approved', null))
      log('[pet] watch approve uuid=' + String(uuid).slice(0, 8) + ' ok')
    } else {
      st.failedCount += 1
      st.uiState = 'failed'
      appendRecord(record(uuid, pr, 'failed', (r && (r.error || r.code)) || 'FAILED'))
      log('[pet] watch approve uuid=' + String(uuid).slice(0, 8) + ' failed: ' + ((r && (r.error || r.code)) || 'FAILED'))
    }
    st.lastResult = {
      uuid,
      toolName: pr.toolName || null,
      conversationTitle: pr.conversationTitle || '',
      at: Date.now(),
      ok: !!(r && r.ok),
      error: (r && (r.error || r.code)) || null
    }
    pushState()
  }

  function reject (uuid) {
    const pr = st.pendingReview
    if (!pr || pr.uuid !== uuid) return { ok: false, error: 'NO_PENDING', watch: snapshot() }
    if (pr.timer) clearTimeout(pr.timer)
    st.pendingReview = null
    // ★ BUG2-10：人工否决必须**生效且永久**
    //   ① handledUuids：本轮值守内不再捡它（原来漏了这一句 → 下一拍 poll 又把同一 uuid 捡回来 → 11s 后自动批准）
    //   ② rejectedUuids：跨值守会话也生效（start() 不清空）→ 该 uuid 永远不会被 auto-approve
    st.handledUuids.add(uuid)
    st.rejectedUuids.add(uuid)
    if (st.rejectedUuids.size > 500) {              // 防无界增长（保留最近 500）
      const keep = Array.from(st.rejectedUuids).slice(-500)
      st.rejectedUuids = new Set(keep)
    }
    st.rejectedByUserCount += 1
    st.uiState = 'rejected'
    appendRecord(record(uuid, pr, 'rejected_by_user', null))
    pushState()
    log('[pet] watch reject-by-user uuid=' + String(uuid).slice(0, 8) + ' (已入拒绝集 → 不再自动批准)')
    return { ok: true, watch: snapshot() }
  }

  function pause (by) {
    if (!st.active) return { ok: true, watch: snapshot() }
    if (!st.paused) {
      st.paused = true
      st.pausedBy = by || 'user'
      cancelReview('skipped')
      st.uiState = 'paused'
      log('[pet] watch pause by=' + st.pausedBy + ' skipped=' + st.skippedByPause)
    }
    syncPollTimer()
    pushState()
    return { ok: true, watch: snapshot() }
  }

  function resume () {
    if (!st.active) {
      // ★ BUG2-12：没在值守时也要**把 paused 清干净**（不许残留 → 否则 S-10 待机节奏被永久阻塞）；
      //   同时不再“假成功”（原来直接返 ok:true 但什么都没做）
      const had = st.paused || st.pausedBy
      st.paused = false
      st.pausedBy = null
      if (had) pushState()
      return { ok: false, error: 'NOT_ACTIVE', watch: snapshot() }
    }
    st.paused = false
    st.pausedBy = null
    st.uiState = 'watching'
    syncPollTimer()
    pushState()
    return { ok: true, watch: snapshot() }
  }

  function stop (endedBy) {
    // ★ BUG2-12：不管在不在值守，**结束就要把 paused 清干净**（原来只在 active 时走后面，
    //   且从头到尾没清 paused → 08 实测结值后 watch.paused 残留 true → S-10 待机动一下永久不跑）
    const hadPaused = st.paused || st.pausedBy
    st.paused = false
    st.pausedBy = null
    if (!st.active) {
      if (hadPaused) pushState()
      // 幂等：未值守时也返回当前快照
      return { ok: true, watch: snapshot() }
    }
    if (st.expiryTimer) { clearTimeout(st.expiryTimer); st.expiryTimer = null }
    cancelReview('skipped')
    if (st.pollTimer) { clearInterval(st.pollTimer); st.pollTimer = null }
    st.active = false
    st.endedBy = endedBy || 'manual'
    st.uiState = 'expired'
    appendWatchSummary({
      watchId: st.watchId,
      startedAt: iso(st.startedAt),
      endedAt: iso(Date.now()),
      endedBy: st.endedBy,
      scopeTitles: st.scopeTitles.slice(),
      approved: st.autoApprovedCount,
      failed: st.failedCount,
      skipped: st.skippedByPause,
      rejectedByUser: st.rejectedByUserCount
    })
    log('[pet] watch stop endedBy=' + st.endedBy + ' approved=' + st.autoApprovedCount)
    pushState()
    return { ok: true, watch: snapshot() }
  }

  /**
   * 可见性变化：
   *   · **隐藏（本次运行）/ 关闭** → **值守立刻结束**（`endedBy='hidden'`、active=false）—— H1 / PA2-22③ / BUG2-11；
   *   · **全屏让位** → 仅**暂停**（paused；恢复可见时 paused 保持不变，EX2-81）。
   */
  function onVisibility (visible, reason) {
    if (!visible) {
      if (reason && reason !== 'fullscreen') {
        // ★ BUG2-11：隐藏 = 结束值守（不是暂停）
        if (st.active) {
          log('[pet] watch end by hidden（隐藏即结束值守）')
          stop('hidden')
        } else {
          cancelReview('skipped')
          syncPollTimer()
          pushState()
        }
        return
      }
      cancelReview('skipped')
      if (st.active && !st.paused) {
        st.paused = true
        st.pausedBy = reason || 'hidden'
        st.uiState = 'paused'
        log('[pet] watch pause by=' + st.pausedBy + ' skipped=' + st.skippedByPause)
      }
    }
    syncPollTimer()
    pushState()
  }

  function snapshot () {
    return {
      active: st.active,
      watchId: st.watchId,
      paused: st.paused,
      pausedBy: st.pausedBy,
      scope: st.scope.slice(),
      scopeTitles: st.scopeTitles.slice(),
      startedAt: st.startedAt,
      expiresAt: st.expiresAt,
      autoApprovedCount: st.autoApprovedCount,
      failedCount: st.failedCount,
      skippedByPause: st.skippedByPause,
      rejectedByUserCount: st.rejectedByUserCount,
      handledCount: st.handledUuids.size,
      endedBy: st.endedBy,
      uiState: st.uiState,
      graceMs: st.graceMs,
      pollActive: !!st.pollTimer,
      lastResult: st.lastResult,
      pendingReview: st.pendingReview
        ? {
            uuid: st.pendingReview.uuid,
            conversationId: st.pendingReview.conversationId,
            conversationTitle: st.pendingReview.conversationTitle,
            toolName: st.pendingReview.toolName,
            summary: st.pendingReview.summary,
            until: st.pendingReview.until
          }
        : null
    }
  }

  /** 退出：不落盘（EX2-96）—— 值守状态重启归 W0，但审计与 watches 保留 */
  function dispose () {
    if (st.expiryTimer) { clearTimeout(st.expiryTimer); st.expiryTimer = null }
    if (st.pendingReview && st.pendingReview.timer) clearTimeout(st.pendingReview.timer)
    st.pendingReview = null
    if (st.pollTimer) { clearInterval(st.pollTimer); st.pollTimer = null }
    st.active = false
    st.paused = false            // ★ BUG2-12：不残留
    st.pausedBy = null
  }

  return {
    start,
    stop,
    pause,
    resume,
    reject,
    snapshot,
    onVisibility,
    auditSnapshot: () => readAudit(),
    // 供 /pet 与宠物窗拿「汇报」数据
    report: () => ({ ok: true, watch: snapshot(), records: readAudit().records.slice(0, 50) }),
    dispose
  }
}

module.exports = { initPetWatch }
