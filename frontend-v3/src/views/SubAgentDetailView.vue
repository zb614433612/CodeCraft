<!--
  子Agent详情页（独立路由 /sub-agent/:agentId，2026-12-08）

  为什么是独立页面而不是抽屉：
  1) 子Agent 的执行过程是一整段对话（思考 + 工具 + 正文），塞进抽屉高度不够，
     用户要不停内部滚动；独立页面可以正常滚动、也能刷新/收藏。
  2) 顶部有「返回主智能体」，回退时优先 router.back()（App 是根布局，聊天页内存态还在），
     没有历史栈时用 sessionStorage 传会话 id，回到聊天页后由 App 消费。

  数据源：GET /api/sub-agents/{id}/detail + /messages（运行中读内存快照，结束后读库）。
  消息渲染直接复用 ChatMessage（Markdown / 代码块 / 工具卡片都与聊天页一致）。

  ★ 2026-12-08 改版：流式输出不再有独立的「实时输出」窗口。
    运行中的增量直接写进消息流最后一条 assistant 消息（streaming 标记 + 思考折叠 +
    正文 markdown），与主 Agent 的渲染完全同一条链路——旧实现把实时内容放到底部独立区块，
    与上方历史消息割裂，用户反复反馈「和主 Agent 一模一样」才是指这个。

  ★ 2026-12-16 改版（对齐主聊天页）：不再维护「实时气泡 + 历史快照」两份数据。
    消息流本身就是唯一数据源，流式增量直接追加到当前那条 assistant 上（与
    useChatStream 操作同一条消息对象）。旧实现把两者当两个对象再写一套「合并还是追加」
    的判断，而那个判据只看正文——模型先出思考、后出正文，正文还是空的那一刻判定失效，
    同一轮就被拆成「上面一条历史 + 下面一条只有思考」两块。
-->
<template>
  <div class="cc-sadetail">
    <header class="cc-sadetail__head">
      <button type="button" class="cc-sadetail__back" @click="goBack">
        <svg class="cc-i cc-i--sm"><use href="#i-chev" /></svg>
        返回主智能体
      </button>
      <div class="cc-sadetail__title">
        <span class="cc-sadetail__name">{{ detail?.name || agentId }}</span>
        <span v-if="statusLabel" class="cc-sadetail__status" :class="`is-${statusTone}`">{{ statusLabel }}</span>
        <span v-if="iterationText" class="cc-sadetail__meta">{{ iterationText }}</span>
      </div>
    </header>

    <div v-if="loading" class="cc-sadetail__empty">正在加载子Agent执行记录…</div>

    <div v-else-if="notFound" class="cc-sadetail__empty">
      <p>子Agent记录不存在（可能已随该轮消息被重新生成删除）。</p>
      <button type="button" class="cc-sadetail__empty-btn" @click="goBack">返回主智能体</button>
    </div>

    <template v-else>
      <section class="cc-sadetail__meta">
        <!--
          任务描述不再单独渲染（2026-12-08 用户反馈「页面渲染了两次主Agent发的消息」）：
          它和消息流里的用户气泡是同一份内容（fork 时的 instructions），
          只保留用户气泡（由 sub-agent-mapper 用 instructions 补出来）。
        -->
        <div v-if="detail?.errorMessage" class="cc-sadetail__err">{{ detail.errorMessage }}</div>
        <div class="cc-sadetail__chips">
          <span v-for="tool in detail?.tools ?? []" :key="tool" class="cc-sadetail__chip">{{ tool }}</span>
        </div>
        <p v-if="fileSummary" class="cc-sadetail__files">{{ fileSummary }}</p>
      </section>

      <!--
        单一消息流（唯一数据源）：历史快照与运行中增量写在同一份数据上，
        流式期间直接长在「当前那条 assistant」里，视觉上与主 Agent 流式气泡完全一致。
      -->
      <section class="cc-sadetail__stream">
        <div v-if="!chatMessages.length" class="cc-sadetail__empty is-inline">
          {{ isLoadingStatus ? '子Agent 正在启动，暂无输出…' : '没有可展示的消息' }}
        </div>
        <ChatMessage
          v-for="msg in chatMessages"
          :key="msg.id"
          :message="msg"
          :user-name="'子Agent'"
          :agent-avatar="'AI'"
        />
      </section>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ChatMessage from '../components/ChatMessage.vue'
import type { ChatMessageModel, ProcessItem } from '../components/ChatMessage.vue'
import { getSubAgentDetail, getSubAgentMessages, subAgentStream, type SubAgentDetail } from '../api/sub-agent'
import { toSubAgentChatMessages } from '../utils/sub-agent-mapper'
import { renderMarkdownLight } from '../utils/markdown'

const route = useRoute()
const router = useRouter()

const agentId = computed(() => String(route.params.agentId || ''))
const detail = ref<SubAgentDetail | null>(null)
const status = ref('')
const iteration = ref(0)
const loading = ref(true)
const notFound = ref(false)

/**
 * 消息流（唯一数据源，2026-12-16 对齐主聊天页）。
 *
 * <p>历史快照与流式增量写在同一份数据上：运行中的增量直接追加到消息流里「最后一条
 * assistant 消息」身上（与主聊天页 useChatStream 操作的是同一个对象），不另起一条实时
 * 气泡，也不需要「实时该覆盖还是追加」的判断。旧实现正是那套判断只在正文上做——
 * 模型先出思考、后出正文，正文还是空的那一刻判断失效，于是同一轮被拆成
 * 「上面一条历史 + 下面一条只有思考」两块（用户反馈的思考单独显示在下面）。</p>
 */
const chatMessages = ref<ChatMessageModel[]>([])

/** 去掉全部空白：快照与实时流拼文本的分隔符口径不同（快照多轮之间插 \n / \n\n） */
function squash(text?: string): string {
  return (text || '').replace(/\s+/g, '')
}

/** 消息流里最后一条 assistant（正在写的那条） */
function lastAssistantOf(list: ChatMessageModel[]): ChatMessageModel | null {
  for (let i = list.length - 1; i >= 0; i--) {
    if (list[i].role === 'assistant') return list[i]
  }
  return null
}

const isLoadingStatus = computed(() => status.value === 'running' || status.value === 'pending')

const statusLabel = computed(() => {
  switch (status.value) {
    case 'running': return '运行中'
    case 'completed': return '已完成'
    case 'failed': return '失败'
    case 'timeout': return '超时'
    default: return ''
  }
})

const statusTone = computed(() => {
  switch (status.value) {
    case 'running': return 'running'
    case 'completed': return 'ok'
    case 'failed': return 'danger'
    case 'timeout': return 'warn'
    default: return 'muted'
  }
})

const iterationText = computed(() => {
  const used = detail.value?.iterationsUsed ?? iteration.value
  const max = detail.value?.maxIterations ?? 0
  if (!used && !max) return ''
  return max ? `${used}/${max} 轮迭代` : `${used} 轮迭代`
})

const fileSummary = computed(() => {
  const created = detail.value?.createdFiles?.length ?? 0
  const modified = detail.value?.modifiedFiles?.length ?? 0
  const deleted = detail.value?.deletedFiles?.length ?? 0
  const total = created + modified + deleted
  if (!total) return ''
  return `文件变更 ${total} 个（新增 ${created} · 修改 ${modified} · 删除 ${deleted}）`
})

/** 回退：优先浏览器历史（聊天页内存态保留）；否则用 ?focus= 把会话 id 带回聊天页 */
function goBack() {
  const from = typeof route.query.from === 'string' ? route.query.from : ''
  if (window.history.length > 1) {
    router.back()
    return
  }
  void router.push({ path: '/chat', query: from ? { focus: from } : undefined })
}

/** 重新拉一次详情 + 消息（首次加载、流结束、状态收尾共用） */
async function reload(): Promise<boolean> {
  try {
    const [detailRes, messagesRes] = await Promise.all([
      getSubAgentDetail(agentId.value),
      getSubAgentMessages(agentId.value)
    ])
    detail.value = detailRes.data ?? null
    status.value = messagesRes.data?.status || detail.value?.status || ''
    iteration.value = messagesRes.data?.iteration ?? 0
    /*
      消息流整体换成服务端版本（与主聊天页「历史消息只认后端一份」同口径）：
      流结束时这一步也顺手把 streaming 标记收掉了。
    */
    chatMessages.value = toSubAgentChatMessages(
      messagesRes.data?.messages ?? [],
      detail.value?.name || agentId.value,
      detail.value?.instructions || ''
    )
    return true
  } catch {
    return false
  }
}

/*
  实时订阅（2026-12-16 对齐主聊天页）：运行中的子Agent 边跑边推正文/思考增量。
  增量先写 pending，再定时刷进「消息流里最后一条 assistant」——与主聊天页
  useChatStream 操作的是同一条消息对象，不另建实时气泡。
*/
const liveRunning = ref(false)
let liveController: AbortController | null = null
let liveTimer: number | null = null
let pendingContent = ''
let pendingThinking = ''
/** 最后一次收到增量的时间（流卡死看门狗用） */
let lastDeltaAt = 0
/**
 * 流式基线：订阅开始那一刻那条消息已有的思考/正文。
 *
 * <p>不能从空串开始累加：后端 replay 会把已经快照过的内容再发一遍（它按最近 200 条回放），
 * 无基线地接上去就是「同一段思考显示两遍」。
 */
let baseThinking = ''
let baseContent = ''
let liveThinking = ''
let liveContent = ''

/** 正在写的那条 assistant（没有就补一条，streaming=true 让 ChatMessage 显示「生成中…」） */
function ensureLiveAssistant(): ChatMessageModel {
  const exists = lastAssistantOf(chatMessages.value)
  if (exists) {
    exists.streaming = true
    return exists
  }
  const created: ChatMessageModel = {
    id: `sa-a-${chatMessages.value.length}`,
    role: 'assistant',
    content: '',
    contentHtml: '',
    agentName: detail.value?.name || agentId.value,
    process: [],
    tools: [],
    streaming: true
  }
  chatMessages.value.push(created)
  return chatMessages.value[chatMessages.value.length - 1]
}

/** 思考条目（没有就补一个） */
function thinkingItemOf(msg: ChatMessageModel): ProcessItem {
  if (!msg.process) msg.process = []
  const found = msg.process.find(p => p.tag === '思考')
  if (found) return found
  const item: ProcessItem = { tag: '思考', text: '' }
  msg.process.unshift(item)
  return msg.process[0]
}

/**
 * 合并基线文本与实时累积文本（思考、正文共用）。
 *
 * <p>两者是同一条回复在不同时刻的快照，只有一个原则：取信息更全的那一份。
 * 文本比较前一定要 squash（快照多轮之间插 `\n` / `\n\n`，实时流是增量硬接）。</p>
 */
function mergeText(base?: string, live?: string): string {
  const a = base || ''
  const b = live || ''
  if (!a) return b
  if (!b) return a
  const na = squash(a)
  const nb = squash(b)
  // 归一化后相同：取基线（它带原始换行）
  if (na === nb) return a
  if (nb.startsWith(na)) return b
  if (na.startsWith(nb)) return a
  // 无包含关系（replay 被截断等）：取更长的一份，宁多勿丢
  return nb.length > na.length ? b : a
}

/**
 * 把缓冲的增量写进正在写的那条 assistant。
 *
 * <p>思考区渲染节拍 300ms（与主聊天页一致）：思考区一旦展开，每次更新都重建一整棵
 * 子树，150ms 一次足以让页面无响应；正文仍 150ms（用户能感知打字）。</p>
 */
const THINK_RENDER_INTERVAL = 300
let lastThinkRenderAt = 0
const THINK_RENDER_LIMIT = 30000

function flushLiveDeltas(force = false) {
  if (!pendingContent && !pendingThinking) return
  const msg = ensureLiveAssistant()
  if (pendingContent) {
    liveContent += pendingContent
    msg.content = mergeText(baseContent, liveContent)
    msg.contentHtml = renderMarkdownLight(msg.content)
    pendingContent = ''
  }
  if (pendingThinking) {
    liveThinking += pendingThinking
    pendingThinking = ''
    const now = Date.now()
    /* force=true 用于流结束那一刻：不走节流，否则最后一批思考会被节流窗口吞掉
       （随后 resetLiveState 把 pending 清空，那批字就永远丢了） */
    if (force || now - lastThinkRenderAt >= THINK_RENDER_INTERVAL) {
      lastThinkRenderAt = now
      const item = thinkingItemOf(msg)
      item.text = mergeText(baseThinking, liveThinking)
      // 超长思考不流式渲染（折叠态看不到）：清空 html，展开时由 ChatMessage 懒渲染
      item.html = item.text.length > THINK_RENDER_LIMIT ? '' : renderMarkdownLight(item.text)
      msg.processLabel = item.text ? `思考 ${item.text.length} 字` : undefined
    }
  }
  lastDeltaAt = Date.now()
}

/**
 * 定时器：刷增量 + 流卡死兜底。
 * 后端在 Agent 结束时会移除 sink；若前端恰好在 complete 之后才订阅，会拿到一条
 * 永不完成的空流（新 sink 没有历史也没有结束信号）→ 页面一直显示「生成中」。
 * 60 秒无任何增量就主动断开并按结束处理（正常子Agent 不会静默这么久）。
 */
function onLiveTick() {
  flushLiveDeltas()
  if (liveRunning.value && lastDeltaAt > 0 && Date.now() - lastDeltaAt > 60_000) {
    liveController?.abort()
  }
}

/** 重置流式累积（订阅开始与收尾共用） */
function resetLiveState() {
  pendingContent = ''
  pendingThinking = ''
  liveThinking = ''
  liveContent = ''
  lastThinkRenderAt = 0
}

async function startLiveStream() {
  if (liveRunning.value || !agentId.value) return
  const myId = agentId.value
  liveRunning.value = true
  resetLiveState()
  /* 基线 = 订阅这一刻消息流里已有的内容（后端 replay 会重发已快照的部分） */
  const snapshot = lastAssistantOf(chatMessages.value)
  baseThinking = snapshot?.process?.[0]?.text || ''
  baseContent = snapshot?.content || ''
  /* 运行中先打上「生成中」标记：第一帧增量到达前页面也能看出正在跑
     （与主聊天页发送时就建好 assistant + streaming=true 同口径） */
  if (snapshot) snapshot.streaming = true
  lastDeltaAt = Date.now()
  liveController = new AbortController()
  try {
    for await (const delta of subAgentStream(agentId.value, liveController)) {
      if (delta.type === 'content') pendingContent += delta.data
      else pendingThinking += delta.data
    }
  } catch {
    // 取消 / 网络中断都按「流结束」处理，下面统一刷新终态
  } finally {
    liveRunning.value = false
    // 已切到别的子Agent：收尾动作（重拉消息）会污染新页面，直接跳过
    if (myId !== agentId.value) return
    // force：末批增量必须落盘，不能被思考节流窗口吞掉
    flushLiveDeltas(true)
    resetLiveState()
    baseThinking = ''
    baseContent = ''
    /*
      流结束收尾（2026-12-08 修复）：无论重拉成功与否都要把「生成中」收掉。
      旧实现写成「重拉成功才收」，网络抖一下就失败 → streaming: true 永久留在页面上，
      而这时也不会再重订阅，页面就永远显示「生成中…」。
      重拉失败时手动把 streaming 标记清掉（消息流还是本地那份，至少不再卡「生成中」）。
     */
    if (!(await reload())) clearStreamingFlag()
    if (liveTimer !== null) {
      window.clearInterval(liveTimer)
      liveTimer = null
    }
  }
}

/** 重拉失败时的收尾：把消息流里的 streaming 标记清掉（否则永久「生成中…」） */
function clearStreamingFlag() {
  for (const msg of chatMessages.value) {
    if (msg.streaming) msg.streaming = false
  }
}

/** 停掉实时订阅与定时器（切 Agent / 卸载共用） */
function stopLiveStream() {
  liveRunning.value = false
  liveController?.abort()
  liveController = null
  if (liveTimer !== null) {
    window.clearInterval(liveTimer)
    liveTimer = null
  }
  resetLiveState()
  baseThinking = ''
  baseContent = ''
}

/**
 * 按当前 agentId 初始化页面。
 *
 * <p>抽成函数是因为：Vue Router 参数变化会复用同一个组件实例，
 * 从 A 子Agent 直接跳到 B 时 onMounted 不会再跑 —— 旧实现会把 A 的实时内容留在 B 的页面上。</p>
 */
async function initForAgent() {
  stopLiveStream()
  detail.value = null
  chatMessages.value = []
  status.value = ''
  iteration.value = 0
  notFound.value = false
  loading.value = true

  if (!agentId.value) {
    notFound.value = true
    loading.value = false
    return
  }
  if (!(await reload())) {
    notFound.value = true
  }
  loading.value = false
  if (isLoadingStatus.value) {
    liveTimer = window.setInterval(onLiveTick, 150)
    void startLiveStream()
  }
}

onMounted(() => {
  void initForAgent()
})

/** 同一组件内切换子Agent（路由参数变化）：重置全部状态并重新订阅 */
watch(agentId, () => {
  void initForAgent()
})

onBeforeUnmount(() => {
  stopLiveStream()
})
</script>

<style scoped>
.cc-sadetail {
  height: 100%;
  overflow: auto;
  padding: 16px 20px 40px;
  background: var(--bg-sub, #fafafa);
}

.cc-sadetail__head {
  display: flex;
  align-items: center;
  gap: 14px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border);
}

.cc-sadetail__back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--border, #e5e7eb);
  background: transparent;
  border-radius: 7px;
  padding: 5px 10px;
  font-size: 12px;
  color: var(--text-2, #4b5563);
  cursor: pointer;
}

.cc-sadetail__back .cc-i {
  transform: rotate(90deg);
}

.cc-sadetail__title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.cc-sadetail__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1, #111827);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-sadetail__status {
  font-size: 11.5px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--bg-sub, #f3f4f6);
  color: var(--text-2, #4b5563);
}

/* 状态色一律走语义变量：旧版硬编码的浅色底在暗色主题下是刺眼的白色块 */
.cc-sadetail__status.is-running { color: var(--accent, #2563eb); }
.cc-sadetail__status.is-ok { color: var(--ok, #059669); }
.cc-sadetail__status.is-danger { color: var(--danger, #dc2626); }
.cc-sadetail__status.is-warn { color: #d97706; }

.cc-sadetail__meta {
  font-size: 11.5px;
  color: var(--text-2, #6b7280);
}

.cc-sadetail__empty {
  padding: 48px 16px;
  text-align: center;
  font-size: 12.5px;
  color: var(--text-2, #6b7280);
}

.cc-sadetail__empty.is-inline {
  padding: 20px 0;
}

.cc-sadetail__empty-btn {
  margin-top: 12px;
  border: 1px solid var(--border, #e5e7eb);
  background: transparent;
  border-radius: 7px;
  padding: 5px 12px;
  font-size: 12px;
  color: var(--text-2, #4b5563);
  cursor: pointer;
}

.cc-sadetail__err {
  margin: 8px 0;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--bg-sub, #fef2f2);
  border: 1px solid var(--danger, #fca5a5);
  color: var(--danger, #b91c1c);
  font-size: 12px;
  line-height: 1.6;
}

.cc-sadetail__chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 8px 0;
}

.cc-sadetail__chip {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--bg-sub, #f3f4f6);
  color: var(--text-2, #4b5563);
}

.cc-sadetail__files {
  margin: 6px 0 0;
}

.cc-sadetail__stream {
  margin-top: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>
