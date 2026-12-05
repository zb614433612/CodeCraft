import { computed, ref, watch, type Ref } from 'vue'
import { getUsageSummary, getUsageTurns, type TokenUsageSummary, type TokenUsageTurn } from '../api/token-usage'
import { getProviderBalance } from '../api/llm-provider'
import { getConversationContextStats } from '../api/conversation'
import { estimateTokenCount } from '../utils/tokenCalculator'
import type { ProviderBalanceModel } from '../components/ProviderEditDrawer.vue'
import type { ChatMessageModel } from '../components/ChatMessage.vue'

/**
 * 聊天页「上下文用量 + 真实用量 + 余额」状态（从 App.vue 拆出，2026-12-05）。
 *
 * <p><b>为什么拆</b>：App.vue 长期 8000+ 行、20+ 页面状态集中在一个作用域，
 * 定位与改动成本越来越高。这里搬的是「输入区底部那几段小字」相关的状态：
 * 上下文 token 估算、会话累计用量、按轮成本、Provider 余额 —— 它们与聊天主流程
 * （消息/SSE）耦合最低，是「先拆数据、再拆页面」的第一块。</p>
 *
 * <p><b>行为不变</b>：所有方法签名、默认参数、静默失败策略与拆前完全一致；
 * 调用方（App.vue）解构同名变量，模板与 pageView 接线零改动。</p>
 *
 * <p><b>会话生命周期</b>：删除会话 / 草稿转正时，调用方需要调
 * {@link dropUsageState} / {@link migrateUsageKey} —— 等价于拆前直接操作这几个 Map。</p>
 */
export interface UseChatUsageOptions {
  /** 当前会话 key（草稿为 draft-xxx） */
  activeConversationId: Ref<string>
  /** 当前 Provider code（余额查询按它走） */
  chatProviderCode: Ref<string>
  /** 当前上下文模式（full / balanced / compact） */
  chatContextMode: Ref<string>
  /** 会话 → 消息列表（按轮用量要贴到消息对象上；上下文估算也要读它） */
  messagesMap: Ref<Record<string, ChatMessageModel[]>>
  /** 会话 key → 落库 id（草稿返回 null） */
  keyToSessionId: (key: string) => number | null
  /** 压缩边界：已折叠进摘要的最后一条消息 id（含） */
  compactedUpToMap: Ref<Record<string, number | null>>
  /** 压缩边界：被折叠那段历史压缩成摘要后占用的 token */
  compactedSummaryTokensMap: Ref<Record<string, number>>
}

/** 后端透传的上下文统计（按上下文模式区分，2026-11-25） */
export interface RealContextStat {
  /** 后端按「当前上下文模式」现算的 token 数（含 tools 固定地板） */
  tokens: number
  /** 数值来源：mode=按模式现算（新）；real/estimate=旧后端兼容值 */
  source: string
  /** 最近一次真实请求的 prompt_tokens（含 tools），0 表示该会话从未请求过 */
  lastPromptTokens?: number
  /** 该数字对应的上下文模式（full / balanced / compact），用于校验与当前选择是否一致 */
  mode?: string
}

export function useChatUsage(options: UseChatUsageOptions) {
  const {
    activeConversationId,
    chatProviderCode,
    chatContextMode,
    messagesMap,
    keyToSessionId,
    compactedUpToMap,
    compactedSummaryTokensMap
  } = options

  /* ============================ 上下文用量（token 估算） ============================ */

  /**
   * 后端透传的真实上下文大小（按会话 key 隔离，2026-11-25 新增）。
   *
   * <p>与 compactedUpToMap / compactedSummaryTokensMap 一样，由调用方在删会话/草稿转正时
   * 通过 dropUsageState / migrateUsageKey 一起清理，否则会串会话、或草稿转正后数字突然跳大。</p>
   */
  const realContextTokensMap = ref<Record<string, RealContextStat>>({})

  /**
   * 上下文 Token 估算值（输入区下方「上下文 xx」）。
   *
   * <p>为什么不用 computed 直接算：流式期间 messages 每帧都在变，而估算要遍历
   * 全部消息 + 思考全文 + 工具返回（一个长会话可达数百万字符），每帧重算会明显掉帧。
   * 改为「时机驱动」——消息加载完 / 一轮结束 / 重新生成后各算一次。</p>
   */
  const contextTokensMap = ref<Record<string, number>>({})

  /** 当前会话的上下文估算值 */
  const chatContextTokens = computed(() => contextTokensMap.value[activeConversationId.value] ?? 0)

  /** token 数格式化：1.2K / 1.2M */
  function formatTokens(count: number): string {
    if (count >= 1_000_000) return `${(count / 1_000_000).toFixed(1)}M`
    if (count >= 1000) return `${(count / 1000).toFixed(1)}K`
    return String(count)
  }

  /**
   * 「上下文 xx」的最终展示文本（2026-11-25）。
   *
   * <p>优先后端透传的真实口径；压缩刚完成、还没发生新请求时后端返回即时估算值，
   * 前面加 `~` 明确告诉用户「这是约数，下一次请求落库后会变成精确值」。</p>
   */
  function formatContextTokens(key: string): string {
    const text = formatTokens(contextTokensMap.value[key] ?? 0)
    const real = realContextTokensMap.value[key]
    return real?.source === 'estimate' ? `~${text}` : text
  }

  /**
   * 单条消息 token 估算缓存。
   *
   * <p>指纹只取长度与条目数（O(1) 读数，不复制字符串），精度足够区分内容变化；
   * 估算值本身只用于界面展示，偶发同长度改写导致的偏差可以接受。</p>
   */
  const msgTokenCache = new Map<string, { fp: string; tokens: number }>()
  /** 缓存条目上限（超过后按插入序淘汰最旧的一批，避免整表清空造成的重算尖峰） */
  const MSG_TOKEN_CACHE_MAX = 4000

  /** 单条消息进入上下文的 token 估算（口径见 refreshContextTokens） */
  function estimateMessageTokens(
    msg: ChatMessageModel,
    compact: boolean,
    isHistoryRound: boolean
  ): number {
    const processChars = (msg.process ?? []).reduce((n, p) => n + (p.text?.length ?? 0), 0)
    const toolChars = (msg.tools ?? []).reduce(
      (n, t) => n + (t.detail?.length ?? 0) + (t.summary?.length ?? 0),
      0
    )
    const fp = `${compact ? 'c' : 'f'}:${isHistoryRound ? 'h' : 'n'}:${msg.content?.length ?? 0}:${processChars}:${toolChars}:${msg.tools?.length ?? 0}`
    const hit = msgTokenCache.get(msg.id)
    if (hit && hit.fp === fp) return hit.tokens

    let tokens = estimateTokenCount(msg.content || '')
    if (!isHistoryRound) {
      // 本轮或全量模式：思考与工具明细都进上下文
      for (const part of msg.process ?? []) tokens += estimateTokenCount(part.text || '')
      for (const tool of msg.tools ?? []) tokens += estimateTokenCount(tool.detail || tool.summary || '')
    } else {
      // 历史轮次：思考被移除，工具只留一条摘要（后端按 tool 消息整条降级）
      tokens += (msg.tools?.length ?? 0) * 30
    }

    /*
      缓存上限保护（2026-11-16 改进）。

      原实现一次性清空整张表：清空瞬间所有消息的估算都失效，下一次 refreshContextTokens /
      翻页会把整个已加载列表全部重算一遍 —— 长会话会有一次明显卡顿，形成周期性抖动。
      改成「按插入顺序淘汰最旧的一批」：Map 保持插入序，删掉最早的 1/4 即可。
    */
    if (msgTokenCache.size >= MSG_TOKEN_CACHE_MAX) {
      const evict = Math.max(1, Math.floor(MSG_TOKEN_CACHE_MAX / 4))
      const it = msgTokenCache.keys()
      for (let i = 0; i < evict; i++) {
        const next = it.next()
        if (next.done) break
        msgTokenCache.delete(next.value)
      }
    }
    msgTokenCache.set(msg.id, { fp, tokens })
    return tokens
  }

  /**
   * 重新估算某个会话的上下文 Token（正文 + 思考 + 工具明细）。
   *
   * <p>口径随上下文模式变化（对齐后端 compactHistoryMessages 的实际行为）：</p>
   * <ul>
   *   <li><b>full</b>：全部消息的正文 + 思考 + 工具返回都计入；</li>
   *   <li><b>compact</b>：只有「本轮」（最后一条 user 消息之后）完整计入，
   *       更早轮次移除思考过程、工具调用降级为约 30 token 的摘要，正文保留。</li>
   * </ul>
   */
  function refreshContextTokens(key = activeConversationId.value) {
    if (!key) return
    // 后端真实值优先（2026-11-25）：有值时直接采用，压缩完成后它会立刻变小
    const real = realContextTokensMap.value[key]
    if (real && real.tokens > 0) {
      contextTokensMap.value = { ...contextTokensMap.value, [key]: real.tokens }
      return
    }
    const list = messagesMap.value[key] ?? []
    const compact = chatContextMode.value === 'compact'
    /*
      压缩边界（2026-11-17）：与后端「重建上下文」保持同一口径 ——
      被压缩的历史不再进入请求（原文仍在 DB 可翻页查看），不计入上下文。
    */
    const compactedUpTo = compactedUpToMap.value[key] ?? null
    const compactedSummaryTokens = compactedSummaryTokensMap.value[key] ?? 0

    // compact 模式「本轮」起点：最后一条 user 消息的下标（找不到就全按历史轮次处理）
    let lastUserIdx = -1
    if (compact) {
      for (let i = list.length - 1; i >= 0; i--) {
        if (list[i].role === 'user') {
          lastUserIdx = i
          break
        }
      }
    }
    let total = 0
    for (let i = 0; i < list.length; i++) {
      // 已折叠进摘要的历史消息：不再逐条计入（其体量由下面的 summaryTokens 统一代表）
      if (compactedUpTo !== null) {
        const msgId = Number(list[i].id)
        if (!Number.isNaN(msgId) && msgId > 0 && msgId <= compactedUpTo) continue
      }
      const isHistoryRound = compact && i < lastUserIdx
      total += estimateMessageTokens(list[i], compact, isHistoryRound)
    }
    // 摘要本身仍然占上下文，且与「当前页是否包含被压缩消息」无关：发生过压缩就无条件累加
    if (compactedUpTo !== null && compactedSummaryTokens > 0) {
      total += compactedSummaryTokens
    }
    contextTokensMap.value = { ...contextTokensMap.value, [key]: total }
  }

  /**
   * 重新拉取后端真实上下文大小（轻量接口，不重置翻页游标）。
   *
   * <p>用于「每轮完成/中止/报错」与「压缩守卫/异步压缩完成」后的刷新：
   * refreshContextTokens 只是前端重算，realContextTokensMap 有值时不会更新，
   * 必须走 /context-stats 才能拿到压缩后的新值。</p>
   */
  async function refreshRealContextTokens(key = activeConversationId.value) {
    const convId = Number(key)
    if (!key || !Number.isFinite(convId) || convId <= 0) return
    try {
      const res = await getConversationContextStats(convId, chatContextMode.value)
      const page = res.data
      const next = { ...realContextTokensMap.value }
      if (!page || !page.contextTokens || page.contextTokens <= 0) {
        delete next[key]
      } else {
        next[key] = {
          tokens: page.contextTokens,
          source: page.contextTokensSource || 'mode',
          lastPromptTokens: page.lastPromptTokens ?? 0,
          mode: page.contextMode || chatContextMode.value
        }
      }
      realContextTokensMap.value = next
      refreshContextTokens(key)
    } catch {
      // 静默失败：界面沿用上一次的数字，不影响聊天
    }
  }

  /**
   * 切换上下文模式 → 立刻刷新「上下文 xx」（2026-11-25）。
   *
   * <p>三种模式的真实请求体差异巨大。切换后若不重算，用户会看到
   * 「切到精简模式数字纹丝不动」—— 比不显示更误导。
   * 走专用的 /context-stats 接口（只算不返消息）：不会重置翻页游标与已加载历史。</p>
   */
  watch(chatContextMode, async mode => {
    const key = activeConversationId.value
    const convId = Number(key)
    if (!key || !Number.isFinite(convId) || convId <= 0) return
    try {
      const res = await getConversationContextStats(convId, mode)
      /*
        ⚠️ 乱序响应保护（2026-11-25）
        用户快速连续切换模式时会有多个请求同时在飞，先发出的响应可能后到 ——
        响应回来时若模式或会话已变，直接丢弃。
      */
      if (mode !== chatContextMode.value || key !== activeConversationId.value) return
      const page = res.data
      if (!page || !page.contextTokens || page.contextTokens <= 0) {
        // 会话还没有任何消息：清掉旧值，避免显示上一个模式/上一个会话的残留数字
        const next = { ...realContextTokensMap.value }
        delete next[key]
        realContextTokensMap.value = next
        refreshContextTokens(key)
        return
      }
      realContextTokensMap.value = {
        ...realContextTokensMap.value,
        [key]: {
          tokens: page.contextTokens,
          source: page.contextTokensSource || 'mode',
          lastPromptTokens: page.lastPromptTokens ?? 0,
          mode: page.contextMode || mode
        }
      }
      refreshContextTokens(key)
    } catch {
      // 静默失败：界面沿用上一次的数字，不影响聊天本身
    }
  })

  /* ============================ 真实用量（成本 / 缓存命中 / token） ============================ */

  /** 聊天页余额文案（空串表示不显示：未查、查询失败或不支持余额查询） */
  const chatBalanceText = ref('')
  /** 已查询过余额的 Provider code，避免每次进聊天页都重复请求 */
  const chatBalanceCode = ref('')

  /**
   * 会话 → 整个会话的真实用量汇总（后端 llm_token_usage 全生命周期聚合）。
   *
   * <p>key 是会话 id 字符串（与 messagesMap 一致）。为什么不用 computed 直接算：
   * 这是服务端聚合结果，含分页之外的历史轮次与工具循环内每一轮，前端无法自行累加。</p>
   */
  const sessionUsageMap = ref<Record<string, TokenUsageSummary>>({})

  /**
   * 会话 → turnId → 本轮用量。
   *
   * <p>一轮对话在工具循环里会发起多次请求（后端按 turnId 聚合），
   * 拉到后按 turnId 贴到对应 AI 消息上，ChatMessage 底部据此展示「本轮 ¥x · 缓存 x% · x tokens」。</p>
   */
  const turnUsageMap = ref<Record<string, Record<string, TokenUsageTurn>>>({})

  /**
   * 把已拉到的按轮用量贴到消息对象上（只贴 assistant）。
   *
   * <p>就地赋值而非重建数组：消息是响应式代理，改属性即可触发视图更新；
   * 重建数组会让 ChatMessage 全部重新渲染（几十条 × 上千节点，切会话肉眼可见卡顿）。</p>
   */
  function applyTurnUsage(key: string) {
    const byTurn = turnUsageMap.value[key]
    if (!byTurn) return
    const list = messagesMap.value[key]
    if (!list?.length) return
    for (const msg of list) {
      if (msg.role !== 'assistant') continue
      const hit = msg.turnId ? byTurn[msg.turnId] : undefined
      // 命中就贴，未命中且已有值说明该轮被重新生成/删除，清掉旧数字避免张冠李戴
      if (hit) msg.usage = hit
      else if (msg.usage) msg.usage = undefined
    }
  }

  /**
   * 拉「按轮聚合」用量并贴到消息上。
   *
   * <p>一次请求覆盖整个会话（后端 GROUP BY turn_id），不是每条消息各查一次。</p>
   */
  async function refreshTurnUsage(key = activeConversationId.value) {
    if (!key) return
    const convId = keyToSessionId(key)
    if (!convId) return
    try {
      const list = await getUsageTurns(convId)
      const byTurn: Record<string, TokenUsageTurn> = {}
      for (const item of list ?? []) {
        if (item.turnId) byTurn[item.turnId] = item
      }
      turnUsageMap.value = { ...turnUsageMap.value, [key]: byTurn }
      applyTurnUsage(key)
    } catch {
      // 静默：用量是增强信息，接口异常不能让聊天页报错（后端老库无 turn_id 列时也会走这里）
    }
  }

  /**
   * 拉「会话级」汇总用量（输入区底部那行「会话 ¥x · 缓存 x% · x tokens」）。
   */
  async function refreshSessionUsage(key = activeConversationId.value) {
    if (!key) return
    const convId = keyToSessionId(key)
    if (!convId) return
    try {
      // range 传 all：会话口径由 conversationId 决定，range 只是必填参数的兜底
      const summary = await getUsageSummary('all', convId)
      if (summary) {
        sessionUsageMap.value = { ...sessionUsageMap.value, [key]: summary }
      }
    } catch {
      // 静默失败：统计不可用不该影响发消息
    }
  }

  /**
   * 一轮结束后刷新用量（立即 + 一次延时补拉）。
   *
   * <p>为什么需要延时：后端在 SSE 流终止的 doFinally 里才把 usage 落库，
   * 前端收到 done 事件时那条记录可能还没写进去 —— 立即拉会拿到「少一轮」的结果。
   * 800ms 足够覆盖一次本地 insert；补拉只在「这一轮还没数据」时才发，避免无谓请求。</p>
   */
  function refreshUsageAfterTurn(key: string) {
    void refreshTurnUsage(key)
    void refreshSessionUsage(key)
    window.setTimeout(() => {
      // 会话被删掉/切走后不再补拉
      if (!messagesMap.value[key]) return
      const list = messagesMap.value[key] ?? []
      const lastAssistant = [...list].reverse().find(m => m.role === 'assistant')
      if (lastAssistant && lastAssistant.turnId && lastAssistant.usage) return
      void refreshTurnUsage(key)
      void refreshSessionUsage(key)
    }, 800)
  }

  /** 币种符号：后端返回 CNY/USD 之类的 ISO code */
  function currencySymbol(currency?: string): string {
    const code = (currency || '').toUpperCase()
    if (!code) return '¥'
    if (code === 'CNY' || code === 'RMB') return '¥'
    if (code === 'USD') return '$'
    return `${code} `
  }

  /**
   * 把 ProviderBalanceVO 压成一行小字（输入区右下角只放得下一个短语）。
   *
   * <p>金额类取 totalBalance（火山另提供 cashBalance），额度类取剩余百分比或剩余次数，
   * 都取不到就返回空串让模板隐藏，绝不显示「余额 --」这种占位噪音。</p>
   */
  function formatBalanceText(model: ProviderBalanceModel): string {
    if (!model.isAvailable) return ''
    const info = model.balanceInfos?.[0]
    if (!info) return ''
    if (model.balanceType === 'quota') {
      if (typeof info.remainingPercent === 'number') return `剩余 ${Math.round(info.remainingPercent)}%`
      if (typeof info.remainingCount === 'number' && typeof info.totalCount === 'number') {
        return `剩余 ${info.remainingCount}/${info.totalCount}`
      }
      return ''
    }
    const amount = info.totalBalance ?? info.cashBalance
    if (!amount) return ''
    return `${currencySymbol(info.currency)}${amount}`
  }

  /**
   * 静默查询当前 Provider 余额。
   *
   * <p>聊天页的余额只是辅助信息，失败一律吞掉（不弹 toast、不写错误条）：
   * 否则后端未配 AK/SK 的 Provider 会让每次进聊天页都蹦一个错误提示。</p>
   */
  async function loadChatBalance(force = false) {
    const code = chatProviderCode.value
    if (!code) return
    if (!force && chatBalanceCode.value === code && chatBalanceText.value) return
    try {
      const res = await getProviderBalance(code)
      const data = res.data
      chatBalanceCode.value = code
      chatBalanceText.value = data
        ? formatBalanceText({
            providerCode: data.providerCode || code,
            balanceType:
              data.balanceType === 'balance' || data.balanceType === 'quota' ? data.balanceType : undefined,
            isAvailable: data.isAvailable !== false,
            balanceInfos: (data.balanceInfos || []).map(info => ({ ...info }))
          })
        : ''
    } catch {
      /*
        静默失败：不弹 toast、不写错误条（聊天页余额只是辅助信息，否则缺 AK/SK 的 Provider
        会让每次进聊天页都蹦错误提示）。

        但「保留上一次值」必须区分两种情况：
          · 同一个 Provider 查询失败（网络抖动 / 后端临时不可用）→ 保留旧值，
            避免余额从界面上凭空消失（与经典版一致）；
          · **切换了 Provider** 之后查询失败 → 必须清空。
            否则上一个 Provider 的数字会一直挂在界面上，用户会以为那是当前 Provider 的余额。
      */
      if (chatBalanceCode.value !== code) {
        chatBalanceText.value = ''
        chatBalanceCode.value = code
      }
    }
  }

  /* ============================ 会话生命周期钩子 ============================ */

  /** 删除会话：清掉该会话的上下文/用量缓存（等价于拆前直接删 Map 的 key） */
  function dropUsageState(key: string) {
    if (key in contextTokensMap.value) {
      const next = { ...contextTokensMap.value }
      delete next[key]
      contextTokensMap.value = next
    }
    if (key in realContextTokensMap.value) {
      const next = { ...realContextTokensMap.value }
      delete next[key]
      realContextTokensMap.value = next
    }
    if (key in sessionUsageMap.value) {
      const next = { ...sessionUsageMap.value }
      delete next[key]
      sessionUsageMap.value = next
    }
    if (key in turnUsageMap.value) {
      const next = { ...turnUsageMap.value }
      delete next[key]
      turnUsageMap.value = next
    }
  }

  /** 草稿转正：把上下文/用量缓存从草稿 key 迁到真实 key */
  function migrateUsageKey(from: string, to: string) {
    if (from in contextTokensMap.value) {
      const next = { ...contextTokensMap.value }
      next[to] = contextTokensMap.value[from]
      delete next[from]
      contextTokensMap.value = next
    }
    if (from in realContextTokensMap.value) {
      const next = { ...realContextTokensMap.value }
      next[to] = realContextTokensMap.value[from]
      delete next[from]
      realContextTokensMap.value = next
    }
    if (from in sessionUsageMap.value) {
      const next = { ...sessionUsageMap.value }
      next[to] = sessionUsageMap.value[from]
      delete next[from]
      sessionUsageMap.value = next
    }
    if (from in turnUsageMap.value) {
      const next = { ...turnUsageMap.value }
      next[to] = turnUsageMap.value[from]
      delete next[from]
      turnUsageMap.value = next
    }
  }

  return {
    // 上下文
    realContextTokensMap,
    contextTokensMap,
    chatContextTokens,
    formatTokens,
    formatContextTokens,
    refreshContextTokens,
    refreshRealContextTokens,
    // 真实用量 + 余额
    sessionUsageMap,
    turnUsageMap,
    refreshTurnUsage,
    refreshSessionUsage,
    refreshUsageAfterTurn,
    chatBalanceText,
    chatBalanceCode,
    loadChatBalance,
    // 生命周期
    dropUsageState,
    migrateUsageKey
  }
}
