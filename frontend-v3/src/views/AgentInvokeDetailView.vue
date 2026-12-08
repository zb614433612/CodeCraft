<!--
  委托详情页（独立路由 /agent-invoke/:callId，2026-12-08）

  展示「这一次委托」的产出，而不是 B 会话的全部历史：
  - 委托记录里有 baselineMessageId（发起前 B 会话的最大消息 id），
    只保留 id 大于它的消息，续跑过的会话也不会串味；
  - 消息聚合复用 chat-mapper（与主聊天页同一套规则：思考折叠 / 工具卡片 / Markdown）。

  数据源：GET /api/agent-invokes/{callId} + GET /api/conversation/{sessionId}/messages。
-->
<template>
  <div class="cc-idetail">
    <header class="cc-idetail__head">
      <button type="button" class="cc-idetail__back" @click="goBack">
        <svg class="cc-i cc-i--sm"><use href="#i-chev" /></svg>
        返回主智能体
      </button>
      <div class="cc-idetail__title">
        <span class="cc-idetail__name">⇄ {{ detail?.targetAgentName || callId }}</span>
        <span v-if="statusLabel" class="cc-idetail__status" :class="`is-${statusTone}`">{{ statusLabel }}</span>
        <span v-if="detail?.elapsedSec" class="cc-idetail__meta">{{ detail.elapsedSec }}s</span>
      </div>
    </header>

    <div v-if="loading" class="cc-idetail__empty">正在加载委托记录…</div>

    <div v-else-if="notFound" class="cc-idetail__empty">
      <p>委托记录不存在（可能已随该轮消息被重新生成删除）。</p>
      <button type="button" class="cc-idetail__empty-btn" @click="goBack">返回主智能体</button>
    </div>

    <template v-else>
      <section class="cc-idetail__meta">
        <p class="cc-idetail__mode">
          {{ detail?.mode === 'continue_session' ? '续跑既有会话' : '新建会话执行' }}
          <template v-if="detail?.callerTurnId"> · 归属轮次 {{ detail.callerTurnId }}</template>
        </p>
        <div v-if="detail?.errorMessage" class="cc-idetail__err">{{ detail.errorMessage }}</div>
      </section>

      <section class="cc-idetail__stream">
        <div v-if="!chatMessages.length" class="cc-idetail__empty is-inline">
          {{ isEmptyRunning ? '委托任务正在执行，暂无输出…' : '本次委托没有可展示的消息' }}
        </div>
        <ChatMessage
          v-for="msg in chatMessages"
          :key="msg.id"
          :message="msg"
          :user-name="'委托任务'"
          :agent-avatar="'AI'"
        />
      </section>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ChatMessage from '../components/ChatMessage.vue'
import type { ChatMessageModel } from '../components/ChatMessage.vue'
import { getConversationMessages } from '../api/conversation'
import { getAgentInvoke, type AgentInvokeRecord } from '../api/agent-invoke'
import { toChatMessages } from '../utils/chat-mapper'

const route = useRoute()
const router = useRouter()

const callId = computed(() => String(route.params.callId || ''))
const detail = ref<AgentInvokeRecord | null>(null)
const chatMessages = ref<ChatMessageModel[]>([])
const loading = ref(true)
const notFound = ref(false)

const statusLabel = computed(() => {
  switch ((detail.value?.status || '').toLowerCase()) {
    case 'running':
    case 'invoked':
    case 'pending': return '运行中'
    case 'completed': return '已完成'
    case 'failed': return '失败'
    case 'cancelled': return '已取消'
    case 'timeout': return '等待超时'
    default: return ''
  }
})

const statusTone = computed(() => {
  switch ((detail.value?.status || '').toLowerCase()) {
    case 'running':
    case 'invoked':
    case 'pending': return 'running'
    case 'completed': return 'ok'
    case 'failed': return 'danger'
    default: return 'warn'
  }
})

const isEmptyRunning = computed(() => {
  const s = (detail.value?.status || '').toLowerCase()
  return s === 'running' || s === 'invoked' || s === 'pending'
})

/** 回退：与子Agent详情页同一套策略（历史栈优先，其次 ?focus= 带回会话 id） */
function goBack() {
  const from = typeof route.query.from === 'string' ? route.query.from : ''
  if (window.history.length > 1) {
    router.back()
    return
  }
  void router.push({ path: '/chat', query: from ? { focus: from } : undefined })
}

/** 加载详情 + 本次委托产出（首次与轮询共用） */
async function load(): Promise<boolean> {
  try {
    const res = await getAgentInvoke(callId.value)
    detail.value = res.data ?? null
    const sessionId = detail.value?.targetSessionId
    if (sessionId) {
      const baseline = Number(detail.value?.baselineMessageId ?? 0)
      const msgRes = await getConversationMessages(sessionId)
      // 只保留本次委托产生的消息：续跑场景下之前的产出不能混进来
      const filtered = (msgRes.data ?? []).filter(m => Number(m.id ?? 0) > baseline)
      chatMessages.value = toChatMessages(filtered)
    }
    return true
  } catch {
    return false
  }
}

/*
  运行中自动刷新（2026-12-08 P3）：委托在 B 会话里执行，A 侧拿不到它的流，
  这里用 3 秒轮询详情 + 产出；进入终态后自动停。
*/
let pollTimer: number | null = null

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function startPollingIfRunning() {
  if (!isEmptyRunning.value || pollTimer !== null) return
  pollTimer = window.setInterval(async () => {
    const ok = await load()
    if (!ok || !isEmptyRunning.value) stopPolling()
  }, 3000)
}

onMounted(async () => {
  if (!callId.value) {
    notFound.value = true
    loading.value = false
    return
  }
  if (!(await load())) notFound.value = true
  loading.value = false
  startPollingIfRunning()
})

onBeforeUnmount(stopPolling)
</script>

<style scoped>
.cc-idetail {
  height: 100%;
  overflow: auto;
  padding: 16px 20px 40px;
  background: var(--bg-sub, #fafafa);
}

.cc-idetail__head {
  display: flex;
  align-items: center;
  gap: 14px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border);
}

.cc-idetail__back {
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

.cc-idetail__back .cc-i {
  transform: rotate(90deg);
}

.cc-idetail__title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.cc-idetail__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1, #111827);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-idetail__status {
  font-size: 11.5px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--bg-sub, #f3f4f6);
  color: var(--text-2, #4b5563);
}

/* 状态色一律走语义变量：旧版硬编码浅色底在暗色主题下是刺眼的白色块 */
.cc-idetail__status.is-running { color: var(--accent, #2563eb); }
.cc-idetail__status.is-ok { color: var(--ok, #059669); }
.cc-idetail__status.is-danger { color: var(--danger, #dc2626); }
.cc-idetail__status.is-warn { color: #d97706; }

.cc-idetail__meta {
  font-size: 11.5px;
  color: var(--text-2, #6b7280);
}

.cc-idetail__mode {
  margin: 10px 0;
}

.cc-idetail__empty {
  padding: 48px 16px;
  text-align: center;
  font-size: 12.5px;
  color: var(--text-2, #6b7280);
}

.cc-idetail__empty.is-inline {
  padding: 20px 0;
}

.cc-idetail__empty-btn {
  margin-top: 12px;
  border: 1px solid var(--border, #e5e7eb);
  background: transparent;
  border-radius: 7px;
  padding: 5px 12px;
  font-size: 12px;
  color: var(--text-2, #4b5563);
  cursor: pointer;
}

.cc-idetail__err {
  margin: 8px 0;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--bg-sub, #fef2f2);
  border: 1px solid var(--danger, #fca5a5);
  color: var(--danger, #b91c1c);
  font-size: 12px;
  line-height: 1.6;
}

.cc-idetail__stream {
  margin-top: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
</style>
