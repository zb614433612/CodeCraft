import { computed, onBeforeUnmount, ref, type Ref } from 'vue'
import { isDelegateStale, mergeDelegateCall, toDelegateCall, type DelegateCall } from '../utils/agent-event'
import { listAgentInvokes, type AgentInvokeRecord } from '../api/agent-invoke'

/**
 * 委托调用心跳（delegate_progress）状态（从 useSubAgentTracking 拆出，2026-12-08）。
 *
 * <p><b>为什么单独拆</b>：useSubAgentTracking 原先同时管子Agent 轮询、浏览器窗口、委托心跳
 * 三个领域（合起来近 400 行），再加「委托历史 + 消息行固定入口」会变成四合一。
 * 而且两者的驱动方式本就不同：子Agent 是定时轮询读库，委托是 SSE 心跳事件驱动。
 * 拆开后各自的定时器与清理边界清晰，后续加委托历史接口也只需要动这一个文件。</p>
 *
 * <p><b>不落库、不持久化</b>：每次心跳刷新已等待秒数，超过阈值视为已结束；
 * 刷新页面后靠新的心跳重建，历史委托由后端接口回放。</p>
 */
export interface UseDelegateTrackingOptions {
  /** 当前会话 key（草稿为 draft-xxx） */
  activeConversationId: Ref<string>
}

export function useDelegateTracking(options: UseDelegateTrackingOptions) {
  const { activeConversationId } = options

  /**
   * 会话 → 委托调用列表。
   *
   * <p>⚠️ 必须主动剔除过期记录：原先只 addLast 从不删除，委托结束、心跳停止后
   * 旧记录永久留在 map 里 —— 状态栏的「子Agent」按钮和浮层一直挂着，用户怎么关都关不掉，
   * 只有刷新页面才能清掉。</p>
   */
  const delegateMap = ref<Record<string, DelegateCall[]>>({})

  /*
    ⚠️ 过期判定必须有响应式时钟驱动。

    isDelegateStale 依赖 Date.now()，而 Date.now() 不是响应式数据 —— 即使 computed 里
    做了 filter，只要没有响应式依赖变化，Vue 就不会重新求值：委托结束后不再有新心跳，
    delegateMap 不变，computed 永远返回上一次结果，按钮和浮层照样挂着。
    所以必须引入一个会「自己走」的时钟 ref，让过期判定有时间维度。
    只在确实存在委托项时才启动定时器（无委托时 0 成本），1s 粒度足够。
  */
  const delegateClock = ref(Date.now())
  let delegateClockTimer: number | undefined

  function stopDelegateClock() {
    if (delegateClockTimer !== undefined) {
      window.clearInterval(delegateClockTimer)
      delegateClockTimer = undefined
    }
  }

  /** 按当前所有会话的委托项数量，决定是否维持时钟运转 */
  function syncDelegateClock() {
    const hasAny = Object.values(delegateMap.value).some(list => list.length > 0)
    if (!hasAny) {
      stopDelegateClock()
      return
    }
    if (delegateClockTimer !== undefined) return
    delegateClockTimer = window.setInterval(() => {
      delegateClock.value = Date.now()
      // 时钟每走一格顺手清理已过期的历史记录，避免 map 无限增长（会话 key 也不会被回收）
      pruneStaleDelegates()
    }, 1000)
  }

  /** 清掉所有会话里心跳已过期的委托记录；有实际删除才写回，避免无意义的重渲染 */
  function pruneStaleDelegates() {
    const now = delegateClock.value
    let changed = false
    const next: Record<string, DelegateCall[]> = {}
    for (const [key, list] of Object.entries(delegateMap.value)) {
      const alive = list.filter(call => !isDelegateStale(call, now))
      if (alive.length !== list.length) changed = true
      if (alive.length > 0) next[key] = alive
    }
    if (changed) delegateMap.value = next
    if (Object.keys(next).length === 0) stopDelegateClock()
  }

  const chatDelegates = computed<DelegateCall[]>(() => {
    const list = delegateMap.value[activeConversationId.value] ?? []
    // 读数时也过滤一次（时钟驱动的 prune 是滞后的，这里保证「展示即准确」）
    const now = delegateClock.value
    return list.filter(call => !isDelegateStale(call, now))
  })

  /** 记录一条委托进度心跳（同一 callId 只保留最新一条；外部 ACP 任务额外带 phase / textDelta / targetKind） */
  function noteDelegateProgress(
    key: string,
    data: {
      callId?: string
      targetSessionId?: number
      targetAgent?: string
      status?: string
      elapsedSec?: number
      phase?: string
      textDelta?: string
      targetKind?: string
    }
  ) {
    if (!key) return
    const call = toDelegateCall(data)
    if (!call) return
    const current = delegateMap.value[key] ?? []
    delegateMap.value = { ...delegateMap.value, [key]: mergeDelegateCall(current, call) }
    // 有新心跳 = 存在活跃委托：确保过期判定时钟在走（否则记录永远不会被剔除）
    delegateClock.value = Date.now()
    syncDelegateClock()
  }

  /* ============================ 委托历史（落库，刷新后仍在） ============================ */

  /**
   * 会话 → 委托历史列表（后台 agent_invoke_log）。
   *
   * <p>与上面的心跳模型是两条链路：心跳只覆盖「正在跑」，历史覆盖「跑过什么」。
   * 刷新页面 / 切走会话后心跳没了，历史仍在——这正是消息行固定入口的数据源。</p>
   */
  const delegateHistoryMap = ref<Record<string, AgentInvokeRecord[]>>({})

  /** 当前会话的委托历史（消息行与委托面板共用） */
  const chatDelegateHistory = computed<AgentInvokeRecord[]>(
    () => delegateHistoryMap.value[activeConversationId.value] ?? []
  )

  /**
   * 拉取某会话的委托历史。
   *
   * @param key       会话 key（草稿为 draft-xxx）
   * @param sessionId 落库的会话 id（草稿传 0/null，直接跳过）
   */
  async function loadDelegateHistory(key: string, sessionId: number | null | undefined) {
    if (!key || !sessionId) return
    try {
      const res = await listAgentInvokes(sessionId)
      delegateHistoryMap.value = { ...delegateHistoryMap.value, [key]: res.data ?? [] }
    } catch {
      /* 静默：历史入口是增强信息，拉不到不影响聊天 */
    }
  }

  /** 删除会话：清掉该会话的委托缓存 */
  function dropDelegateState(key: string) {
    if (key in delegateMap.value) {
      const next = { ...delegateMap.value }
      delete next[key]
      delegateMap.value = next
    }
    if (key in delegateHistoryMap.value) {
      const next = { ...delegateHistoryMap.value }
      delete next[key]
      delegateHistoryMap.value = next
    }
  }

  /** 草稿转正：迁移委托缓存 */
  function migrateDelegateKey(from: string, to: string) {
    if (from in delegateMap.value) {
      const next = { ...delegateMap.value }
      next[to] = delegateMap.value[from]
      delete next[from]
      delegateMap.value = next
    }
    if (from in delegateHistoryMap.value) {
      const next = { ...delegateHistoryMap.value }
      next[to] = delegateHistoryMap.value[from]
      delete next[from]
      delegateHistoryMap.value = next
    }
  }

  /* 组件卸载：停掉过期判定时钟（拆前由 useSubAgentTracking 统一清理） */
  onBeforeUnmount(() => {
    stopDelegateClock()
  })

  return {
    delegateMap,
    chatDelegates,
    delegateHistoryMap,
    chatDelegateHistory,
    loadDelegateHistory,
    noteDelegateProgress,
    dropDelegateState,
    migrateDelegateKey
  }
}
