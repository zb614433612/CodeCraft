import { computed, onBeforeUnmount, ref, type Ref } from 'vue'
import { useRoute } from 'vue-router'
import { getBrowserSessions, showBrowserSession, closeBrowserSession, type BrowserTab } from '../api/browser'
import { listSubAgents } from '../api/sub-agent'
import {
  isDelegateStale,
  mergeDelegateCall,
  toDelegateCall,
  toSubAgentRuns,
  type DelegateCall,
  type SubAgentRun
} from '../utils/agent-event'
import { toast } from '../utils/toast'

/**
 * 聊天页「子Agent / 浏览器 / 委托心跳」三套轮询（从 App.vue 拆出，2026-12-05）。
 *
 * <p><b>为什么拆</b>：App.vue 8000+ 行、20+ 页面状态集中，这三块各自持有独立定时器、
 * 只依赖「当前会话 key」，是「先拆数据、再拆页面」的第二块（第一步是 useChatUsage）。</p>
 *
 * <p><b>为什么它们是三套而不是一套</b>：</p>
 * <ul>
 *   <li><b>子Agent</b>：后端 fork 从不发 SSE 事件，只能读库 + 3s 轮询（有 running 才跑）；</li>
 *   <li><b>浏览器</b>：窗口是 Electron 进程级资源，4s 轮询（本会话有标签才跑）；</li>
 *   <li><b>委托心跳</b>：delegate_progress 事件驱动，不是轮询；但「过期剔除」靠一个 1s 时钟，
 *       否则委托结束后旧记录永远不会消失（历史 bug：子Agent浮层一直挂着）。</li>
 * </ul>
 *
 * <p><b>行为不变</b>：轮询间隔、静默失败策略、过期判定阈值与拆前完全一致；
 * 组件卸载时统一清理所有定时器（拆前散落在 App.vue，靠组件整体卸载兜底）。</p>
 */
export interface UseSubAgentTrackingOptions {
  /** 当前会话 key（草稿为 draft-xxx） */
  activeConversationId: Ref<string>
  /** 会话 key → 落库 id（草稿返回 null） */
  keyToSessionId: (key: string) => number | null
}

export function useSubAgentTracking(options: UseSubAgentTrackingOptions) {
  const { activeConversationId, keyToSessionId } = options
  const route = useRoute()

  /* ============================ F05 子Agent（读库 + 轮询） ============================ */

  /**
   * 会话 → 子Agent 列表。
   *
   * <p>数据源是 sub_agent_log 表：fork 时 INSERT（status=running），结束时 UPDATE。
   * 后端 fork 从不发 SSE 事件，只能读库；流式期间 3s 轮询看状态流转，
   * 切回会话时拉一次覆盖历史回放。</p>
   */
  const subAgentMap = ref<Record<string, SubAgentRun[]>>({})

  /**
   * 当前会话的子Agent列表（只展示运行中的）。
   *
   * <p>面板语义是「正在跑的子Agent进度」：终态记录（failed/completed/timeout）
   * 不该常驻，否则每次进会话都会重新出现历史卡片，用户怎么关都关不掉。</p>
   */
  const chatSubAgents = computed<SubAgentRun[]>(() =>
    (subAgentMap.value[activeConversationId.value] ?? []).filter(run => run.status === 'running')
  )

  /** 子Agent轮询定时器（会话 key → timer）。只要有 running 记录就保持轮询，全部终态自动停 */
  const subAgentTimers = new Map<string, number>()
  /** 轮询次数计数：防止后端残留 running 记录导致无限轮询 */
  const subAgentPollCount = new Map<string, number>()
  const SUB_AGENT_POLL_MS = 3000
  const SUB_AGENT_MAX_POLLS = 200

  function stopSubAgentPolling(key: string) {
    const timer = subAgentTimers.get(key)
    if (timer !== undefined) {
      window.clearInterval(timer)
      subAgentTimers.delete(key)
    }
    subAgentPollCount.delete(key)
  }

  function startSubAgentPolling(key: string) {
    if (subAgentTimers.has(key)) return
    subAgentPollCount.set(key, 0)
    const timer = window.setInterval(() => {
      const count = (subAgentPollCount.get(key) ?? 0) + 1
      subAgentPollCount.set(key, count)
      if (count > SUB_AGENT_MAX_POLLS) {
        stopSubAgentPolling(key)
        return
      }
      void loadSubAgents(key)
    }, SUB_AGENT_POLL_MS)
    subAgentTimers.set(key, timer)
  }

  /**
   * 拉取某个会话的子Agent列表。
   *
   * <p>失败静默：子Agent面板是辅助信息，拉不到就保持上一次结果，
   * 不该为此弹 toast 打断正在进行的对话。</p>
   */
  async function loadSubAgents(key: string = activeConversationId.value) {
    const sessionId = keyToSessionId(key)
    if (!sessionId) return
    try {
      const res = await listSubAgents(sessionId)
      const runs = toSubAgentRuns(res.data ?? [])
      subAgentMap.value = { ...subAgentMap.value, [key]: runs }
      if (runs.some(run => run.status === 'running')) startSubAgentPolling(key)
      else stopSubAgentPolling(key)
    } catch {
      /* 静默：见方法注释 */
    }
  }

  /* ============================ AI 浏览器窗口状态 ============================ */

  /**
   * 各会话的浏览器标签（key = 会话 id 字符串）。
   *
   * <p>为什么前端要维护：browser 工具在 Electron 主进程里开独立窗口，模型看得到、
   * 用户看不到。这里把窗口状态拉到聊天页头部，随时能看到 AI 在浏览哪个页面。
   * 数据源 GET /api/browser/sessions，后端实时问 bridge，不落库。</p>
   */
  const browserTabsMap = ref<Record<string, BrowserTab[]>>({})
  /** 通道是否可用（非桌面客户端 / 客户端刚启动为 false，此时入口不显示） */
  const browserAvailable = ref(false)
  /** 轮询定时器：只在「本会话有标签」时跑，没有标签就停，避免空转请求 */
  let browserPollTimer: number | null = null
  /** 轮询间隔：窗口可能被用户手动关掉，4 秒足以让状态自己收敛 */
  const BROWSER_POLL_MS = 4000

  /** 当前会话的浏览器标签 */
  const chatBrowserTabs = computed<BrowserTab[]>(
    () => browserTabsMap.value[activeConversationId.value] ?? []
  )

  function stopBrowserPoll() {
    if (browserPollTimer !== null) {
      window.clearInterval(browserPollTimer)
      browserPollTimer = null
    }
  }

  /** 有标签时才轮询 */
  function ensureBrowserPoll() {
    if (browserPollTimer !== null) return
    browserPollTimer = window.setInterval(() => {
      // 不在聊天页时跳过一次：浏览器标签属于会话，用户看不到就没必要刷新
      if (route.path !== '/chat' || !chatBrowserTabs.value.length) {
        if (!chatBrowserTabs.value.length) stopBrowserPoll()
        return
      }
      void loadBrowserSessions()
    }, BROWSER_POLL_MS)
  }

  /**
   * 拉一次当前会话的浏览器标签。
   *
   * <p>失败静默：这是增强能力，接口挂了不该在聊天页弹红字；
   * 把 available 置 false，入口自然消失即可。</p>
   */
  async function loadBrowserSessions() {
    const key = activeConversationId.value
    if (!key) return
    try {
      const res = await getBrowserSessions(key)
      const data = res?.data
      if (!data) return
      browserAvailable.value = !!data.available
      const tabs = data.tabs ?? []
      browserTabsMap.value = { ...browserTabsMap.value, [key]: tabs }
      if (tabs.length) {
        ensureBrowserPoll()
      } else {
        stopBrowserPoll()
      }
    } catch {
      /* 静默：下次工具调用或轮询会重试 */
    }
  }

  /** 用户点「显示 / 隐藏」：把窗口调出来看一眼，或收起来 */
  async function onBrowserShow(payload: { tabId: string; visible: boolean }) {
    const key = activeConversationId.value
    if (!key) return
    try {
      await showBrowserSession({ conversationId: key, tabId: payload.tabId, visible: payload.visible })
    } catch {
      /* 忽略：随后的状态刷新会纠正按钮状态 */
    }
    void loadBrowserSessions()
  }

  /** 用户点「关闭」：tabId 为空表示关掉本会话全部标签 */
  async function onBrowserClose(tabId: string) {
    const key = activeConversationId.value
    if (!key) return
    try {
      await closeBrowserSession({ conversationId: key, tabId: tabId || undefined, all: !tabId })
      toast.success(tabId ? '已关闭浏览器标签' : '已关闭全部浏览器标签')
    } catch (err: any) {
      toast.error('关闭失败', { description: err?.message || '' })
    }
    void loadBrowserSessions()
  }

  /**
   * 工具调用里出现 browser 时刷新一次浏览器状态。
   *
   * <p>不等到轮询：模型刚 open 完一个新窗口，用户应该立刻在头部看到入口，
   * 而不是等最多 4 秒才发现「AI 好像开了个浏览器」。</p>
   */
  function refreshBrowserOnToolCall(toolNames: string[]) {
    if (!toolNames.some(name => (name || '').trim().toLowerCase() === 'browser')) return
    void loadBrowserSessions()
  }

  /* ============================ 委托调用心跳（delegate_progress） ============================ */

  /**
   * 会话 → 委托调用列表。
   *
   * <p>不落库、不持久化：每次心跳刷新已等待秒数，超过 DELEGATE_STALE_MS 视为已结束。
   * 刷新页面后靠新的心跳重建，历史委托不再回显。</p>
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

  /** 记录一条委托进度心跳（同一 callId 只保留最新一条） */
  function noteDelegateProgress(
    key: string,
    data: { callId?: string; targetSessionId?: number; targetAgent?: string; status?: string; elapsedSec?: number }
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

  /* ============================ 会话生命周期钩子 ============================ */

  /** 删除会话：停掉该会话的子Agent轮询并清缓存 */
  function dropTrackingState(key: string) {
    stopSubAgentPolling(key)
    if (key in subAgentMap.value) {
      const next = { ...subAgentMap.value }
      delete next[key]
      subAgentMap.value = next
    }
    if (key in browserTabsMap.value) {
      const next = { ...browserTabsMap.value }
      delete next[key]
      browserTabsMap.value = next
    }
    if (key in delegateMap.value) {
      const next = { ...delegateMap.value }
      delete next[key]
      delegateMap.value = next
    }
  }

  /** 草稿转正：迁移缓存，并把子Agent轮询换到真实 key 上 */
  function migrateTrackingKey(from: string, to: string) {
    if (from in subAgentMap.value) {
      const next = { ...subAgentMap.value }
      next[to] = subAgentMap.value[from]
      delete next[from]
      subAgentMap.value = next
    }
    if (from in browserTabsMap.value) {
      const next = { ...browserTabsMap.value }
      next[to] = browserTabsMap.value[from]
      delete next[from]
      browserTabsMap.value = next
    }
    if (from in delegateMap.value) {
      const next = { ...delegateMap.value }
      next[to] = delegateMap.value[from]
      delete next[from]
      delegateMap.value = next
    }
    if (subAgentTimers.has(from)) {
      stopSubAgentPolling(from)
      startSubAgentPolling(to)
    }
  }

  /* 组件卸载：清理所有定时器（拆前散落在 App.vue，靠整体卸载兜底） */
  onBeforeUnmount(() => {
    for (const key of Array.from(subAgentTimers.keys())) stopSubAgentPolling(key)
    stopBrowserPoll()
    stopDelegateClock()
  })

  return {
    subAgentMap,
    chatSubAgents,
    loadSubAgents,
    startSubAgentPolling,
    stopSubAgentPolling,
    browserTabsMap,
    browserAvailable,
    chatBrowserTabs,
    loadBrowserSessions,
    stopBrowserPoll,
    onBrowserShow,
    onBrowserClose,
    refreshBrowserOnToolCall,
    delegateMap,
    chatDelegates,
    noteDelegateProgress,
    dropTrackingState,
    migrateTrackingKey
  }
}
