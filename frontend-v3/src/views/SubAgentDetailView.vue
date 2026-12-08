<!--
  子Agent详情页（独立路由 /sub-agent/:agentId，2026-12-08）

  为什么是独立页面而不是抽屉：
  1) 子Agent 的执行过程是一整段对话（思考 + 工具 + 正文），塞进抽屉高度不够，
     用户要不停内部滚动；独立页面可以正常滚动、也能刷新/收藏。
  2) 顶部有「返回主智能体」，回退时优先 router.back()（App 是根布局，聊天页内存态还在），
     没有历史栈时用 sessionStorage 传会话 id，回到聊天页后由 App 消费。

  数据源：GET /api/sub-agents/{id}/detail + /messages（运行中读内存快照，结束后读库）。
  消息渲染直接复用 ChatMessage（Markdown / 代码块 / 工具卡片都与聊天页一致）。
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
          它和下面的用户气泡是同一份内容（fork 时的 instructions），
          两条并排出现等于「同一条需求显示两遍」；只保留用户气泡（消息序列里的那一条）。
        -->
        <div v-if="detail?.errorMessage" class="cc-sadetail__err">{{ detail.errorMessage }}</div>
        <div class="cc-sadetail__chips">
          <span v-for="tool in detail?.tools ?? []" :key="tool" class="cc-sadetail__chip">{{ tool }}</span>
        </div>
        <p v-if="fileSummary" class="cc-sadetail__files">{{ fileSummary }}</p>
      </section>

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

      <!-- 实时输出（2026-12-08 P3）：运行中边跑边显示，结束后自动清空并换成正式消息 -->
      <section v-if="isLoadingStatus" class="cc-sadetail__live">
        <div class="cc-sadetail__live-head">
          <span class="cc-sadetail__live-dot"></span>
          实时输出
        </div>
        <!--
          渲染分层（2026-12-08 修复「流式输出很乱」）：
            思考 → 折叠块（默认收起，只显示字数；点开看全文）
            正文 → 与主聊天气泡同源的 .cc-md + renderMarkdownLight
          旧实现把两者都塞进 <pre>，模型描述工具调用的文字与正文糊成一团，看着非常乱。
        -->
        <!--
          思考折叠条（2026-12-08 用户反馈「要像主 Agent 一样」）：
          直接复用主聊天页的全局折叠样式（.cc-proc*，定义在 assets/app.css）——
          同为「▶ 思考 N 字」胶囊按钮、默认收起、展开后左侧主色光圈 + markdown 渲染。
          旧实现是独立 details 块把思考全文铺在正文上方，与主 Agent 视觉割裂。
        -->
        <div v-if="liveThinking" class="cc-proc">
          <button
            type="button"
            class="cc-proc__btn"
            :class="{ 'is-open': liveThinkOpen }"
            @click="liveThinkOpen = !liveThinkOpen"
          >
            <svg class="cc-i cc-i--sm cc-proc__caret"><use href="#i-chev" /></svg>
            思考 {{ liveThinking.length }} 字
          </button>
        </div>
        <div v-if="liveThinking && liveThinkOpen" class="cc-proc__body is-open">
          <div class="cc-proc__item">
            <div class="cc-md cc-proc__text" v-html="liveThinkingHtml" />
          </div>
        </div>
        <div v-if="liveContent" class="cc-md cc-sadetail__live-text" v-html="liveContentHtml"></div>
        <div v-if="!liveContent && !liveThinking" class="cc-sadetail__live-wait">等待子Agent输出…</div>
      </section>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ChatMessage from '../components/ChatMessage.vue'
import { getSubAgentDetail, getSubAgentMessages, subAgentStream, type SubAgentDetail, type SubAgentMessage } from '../api/sub-agent'
import { toSubAgentChatMessages } from '../utils/sub-agent-mapper'
import { renderMarkdownLight } from '../utils/markdown'

const route = useRoute()
const router = useRouter()

const agentId = computed(() => String(route.params.agentId || ''))
const detail = ref<SubAgentDetail | null>(null)
const rawMessages = ref<SubAgentMessage[]>([])
const status = ref('')
const iteration = ref(0)
const loading = ref(true)
const notFound = ref(false)

/** 消息聚合（LLM 消息 → 聊天气泡 + 工具卡片） */
const chatMessages = computed(() =>
  toSubAgentChatMessages(rawMessages.value, detail.value?.name || agentId.value)
)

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
    rawMessages.value = messagesRes.data?.messages ?? []
    status.value = messagesRes.data?.status || detail.value?.status || ''
    iteration.value = messagesRes.data?.iteration ?? 0
    return true
  } catch {
    return false
  }
}

/*
  实时订阅（2026-12-08 P3）：运行中的子Agent 边跑边推正文/思考增量。
  增量先写 pending，再每 150ms 刷进 ref —— 一次 LLM 流每秒几十帧，
  每帧都改 ref 会触发同样次数的整页渲染。
*/
const liveContent = ref('')
const liveThinking = ref('')
/** 实时思考折叠态：默认收起，与主 Agent 一致（展开才创建 DOM） */
const liveThinkOpen = ref(false)
const liveRunning = ref(false)
let liveController: AbortController | null = null
let liveTimer: number | null = null
let pendingContent = ''
let pendingThinking = ''
/** 最后一次收到增量的时间（流卡死看门狗用） */
let lastDeltaAt = 0

/**
 * 正文实时区 HTML（2026-12-08）：与主聊天气泡同源的轻量 markdown 渲染。
 * 用 Light 版（跳过代码高亮）避免长文本每 150ms 重解析时占满主线程。
 */
const liveContentHtml = computed(() => (liveContent.value ? renderMarkdownLight(liveContent.value) : ''))

/** 实时思考 HTML（展开时才参与渲染，默认收起不创建 DOM） */
const liveThinkingHtml = computed(() => (liveThinking.value ? renderMarkdownLight(liveThinking.value) : ''))

function flushLiveDeltas() {
  if (pendingContent) {
    liveContent.value += pendingContent
    pendingContent = ''
    lastDeltaAt = Date.now()
  }
  if (pendingThinking) {
    liveThinking.value += pendingThinking
    pendingThinking = ''
    lastDeltaAt = Date.now()
  }
}

/**
 * 定时器：刷增量 + 流卡死兜底。
 * 后端在 Agent 结束时会移除 sink；若前端恰好在 complete 之后才订阅，会拿到一条
 * 永不完成的空流（新 sink 没有历史也没有结束信号）→ 页面一直显示「实时输出」。
 * 60 秒无任何增量就主动断开并按结束处理（正常子Agent 不会静默这么久）。
 */
function onLiveTick() {
  flushLiveDeltas()
  if (liveRunning.value && lastDeltaAt > 0 && Date.now() - lastDeltaAt > 60_000) {
    liveController?.abort()
  }
}

async function startLiveStream() {
  if (liveRunning.value || !agentId.value) return
  liveRunning.value = true
  liveContent.value = ''
  liveThinking.value = ''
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
    flushLiveDeltas()
    // 流结束：重拉详情/消息，切到完整内容（live 区块随之清空，避免与正式消息重复）
    if (await reload()) liveContent.value = ''
  }
}

onMounted(async () => {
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
})

onBeforeUnmount(() => {
  liveController?.abort()
  if (liveTimer !== null) {
    window.clearInterval(liveTimer)
  }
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

.cc-sadetail__task {
  margin: 10px 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--text-2, #4b5563);
  white-space: pre-wrap;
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
.cc-sadetail__live {
  margin-top: 14px;
  border: 1px dashed var(--border, #e5e7eb);
  border-radius: 10px;
  padding: 10px 12px;
  background: var(--bg-sub, #fafafa);
}

.cc-sadetail__live-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text-2, #6b7280);
  margin-bottom: 6px;
}

.cc-sadetail__live-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #22c55e;
  animation: cc-sadetail-pulse 1.2s infinite;
}

@keyframes cc-sadetail-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}

.cc-sadetail__live-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-1, #111827);
}

 .cc-sadetail__live-wait {
  font-size: 12px;
  color: var(--text-2, #6b7280);
}
</style>
