<!--
  智能体协作面板（agent_invoke 可见性）
  ------------------------------------------------------------------------------------
  两个物理隔离的 Tab，数据源 / 文案 / 空态各自独立，绝不混排、不合并计数：

    Tab 1「委托（agent_invoke）」：跨智能体委托，数据来自 GET /api/agent-activity
        （全局维度，切走会话也看得见）。这是本次改造的主体。
    Tab 2「子Agent（fork）」：进程内分身，原样复用 SubAgentPanel（数据来自
        GET /api/sub-agents 读 sub_agent_log），本组件只做容器，不改它的任何逻辑。

  为什么必须分开：`agent`（fork 分身，继承主 Agent 的 systemPrompt 与工具集）与
  `agent_invoke`（跨实例委托，另一个同事）是两个抽象层，合并展示会让用户误以为
  「子Agent」和「被委托的智能体」是同一件事。
-->
<template>
  <div class="cc-activity">
    <div class="cc-activity__head">
      <span class="cc-activity__title">
        <span class="cc-activity__emoji">⇄</span>
        智能体协作
      </span>
      <button class="cc-icon-btn cc-icon-btn--sm" title="关闭" @click="$emit('close')">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div class="cc-activity__tabs" role="tablist">
      <button
        type="button"
        class="cc-activity__tab"
        :class="{ 'is-active': tab === 'delegate' }"
        role="tab"
        :aria-selected="tab === 'delegate'"
        @click="tab = 'delegate'"
      >
        委托（agent_invoke）
        <span v-if="delegateCount" class="cc-activity__tab-count">{{ delegateCount }}</span>
      </button>
      <button
        type="button"
        class="cc-activity__tab"
        :class="{ 'is-active': tab === 'fork' }"
        role="tab"
        :aria-selected="tab === 'fork'"
        @click="tab = 'fork'"
      >
        子Agent（fork）
        <span class="cc-activity__tab-hint">进程内分身</span>
        <span v-if="runs.length" class="cc-activity__tab-count">{{ runs.length }}</span>
      </button>
    </div>

    <div v-if="disconnected" class="cc-activity__warn">连接已断开，状态可能不是最新</div>

    <!-- ============ Tab 1：跨智能体委托（agent_invoke） ============ -->
    <div v-if="tab === 'delegate'" class="cc-activity__body">
      <div v-if="loading && !mergedActivities.list.length" class="cc-activity__empty">正在加载协作状态…</div>
      <div v-else-if="!mergedActivities.list.length" class="cc-activity__empty">
        还没有跨智能体委托。某个智能体用 <code>agent_invoke</code> 委托另一个智能体干活时，会出现在这里。
      </div>
      <template v-else>
        <template v-for="group in groups" :key="group.name">
          <div v-if="group.showHead" class="cc-activity__group">{{ group.name }}</div>
          <div
            v-for="item in group.items"
            :key="item.key"
            class="cc-activity__item"
            :class="{ 'is-stale': item.status === 'STALE' }"
            :title="item.instructionBrief || ''"
          >
            <span class="cc-activity__dir" :class="`is-${statusTone(item.status)}`">↙</span>
            <span class="cc-activity__main">
              <span class="cc-activity__chain">
                <span class="cc-activity__agent">{{ item.callerAgentName || '发起方' }}</span>
                <span class="cc-activity__arrow">→</span>
                <span v-if="collapsed(item)" class="cc-activity__arrow">…</span>
                <span class="cc-activity__agent is-target">{{ item.agentName || '目标智能体' }}</span>
              </span>
              <span class="cc-activity__meta">
                <span class="cc-activity__status" :class="`is-${statusTone(item.status)}`">
                  <span v-if="isActive(item.status)" class="cc-sa__pulse" />
                  {{ statusLabel(item.status) }}
                </span>
                <span v-if="item.elapsedSec != null" class="cc-activity__elapsed">
                  {{ formatDuration((item.elapsedSec || 0) * 1000) }}
                </span>
                <span v-if="item.waitTimedOut" class="cc-activity__timeout">等待超时（B 仍在执行）</span>
                <span v-if="item.conversationName" class="cc-activity__conv">{{ item.conversationName }}</span>
              </span>
            </span>
            <button
              v-if="item.callId"
              type="button"
              class="cc-activity__more"
              title="查看本次委托的执行记录"
              @click="$emit('open-invoke', item.callId!)"
            >
              查看记录
            </button>
            <button
              v-if="item.conversationId"
              type="button"
              class="cc-activity__more"
              :title="`前往会话查看执行明细（会话 ${item.conversationId}）`"
              @click="$emit('open-session', item.conversationId!, item.agentId)"
            >
              前往会话
            </button>
          </div>
        </template>
        <!-- 部分数据来自实时心跳：后端快照未上线 / 失败 / 轮询间隙时说明数据来源 -->
        <div v-if="hasHeartbeatOnly" class="cc-activity__hint">部分数据来自实时心跳（后端快照暂不可用）</div>
      </template>
    </div>

    <!-- ============ Tab 2：fork 子Agent（原样复用 SubAgentPanel） ============ -->
    <div v-else class="cc-activity__body is-fork">
      <SubAgentPanel
        :runs="runs"
        :delegates="EMPTY_DELEGATES"
        embedded
        @open-agent="$emit('open-agent', $event)"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import SubAgentPanel from './SubAgentPanel.vue'
import { formatDuration, isDelegateStale, type DelegateCall, type SubAgentRun } from '../utils/agent-event'
import type { AgentActivityItem } from '../api/agent-activity'

/**
 * 稳定的空数组：避免每次渲染新建 [] 触发子组件无谓更新。
 *
 * <p>⚠️ 不能直接用作 `defineProps` 的默认值 —— `defineProps` 会被提升到 setup 之外，
 * 引用本地变量会编译报错（cannot reference locally declared variables）。
 * 所以只用在模板里。</p>
 */
const EMPTY_DELEGATES: DelegateCall[] = []

const props = withDefaults(
  defineProps<{
    /** 全局委托（agent_invoke），来自 GET /api/agent-activity */
    activities?: AgentActivityItem[]
    /** fork 子Agent（原样透传给 SubAgentPanel） */
    runs?: SubAgentRun[]
    /** 本会话实时委托心跳（SSE delegate_progress）；与全局快照按 callId 去重合并 */
    delegates?: DelegateCall[]
    loading?: boolean
    /** 连接断开：状态可能不是最新 */
    disconnected?: boolean
  }>(),
  {
    activities: () => [],
    runs: () => [],
    delegates: () => [],
    loading: false,
    disconnected: false
  }
)

const emit = defineEmits<{
  (e: 'close'): void
  /**
   * 前往会话。
   *
   * @param sessionId 目标会话 id
   * @param agentId   目标会话所属智能体（来自全局快照的 agentId）。
   *                  心跳合成的项没有该字段，传 undefined —— 父级会回退到
   *                  conversationAgentMap 判断归属。
   */
  (e: 'open-session', sessionId: number, agentId?: number): void
  /** 打开子Agent详情页（进程内分身，agentId 为 fork 时指定的唯一标识） */
  (e: 'open-agent', agentId: string): void
  /** 打开委托详情页（callId 为 agent_invoke 返回的调用 ID） */
  (e: 'open-invoke', callId: string): void
}>()

/**
 * 有没有 fork 子 Agent 正在跑。
 *
 * <p>大小写不敏感：后端可能给 {@code RUNNING} / {@code running}，也可能在
 * 排队阶段给 {@code PENDING} —— 这两种都属于「用户点开就想看的那一拨」。</p>
 */
function hasRunningFork(): boolean {
  return (props.runs ?? []).some(run => {
    const status = String((run as { status?: unknown }).status ?? '').toUpperCase()
    return status === 'RUNNING' || status === 'PENDING'
  })
}

/**
 * 默认标签页：优先展示「正在干活的那一拨」（2026-12-06 调整）。
 *
 * <p>原来固定为「委托」，于是子 Agent 执行期间点开面板，看到的是一片
 * 「还没有跨智能体委托」—— 用户必须再切一次 Tab 才能找到真正在跑的东西。
 * 现在只有「没有 fork 在跑」时才回到「委托」。</p>
 *
 * <p>面板是 {@code v-if} 挂载的，每次打开都是新实例，所以这个初始值就是
 * 「打开那一刻」的快照，不会出现「开着开着自动跳 Tab」。</p>
 */
const tab = ref<'delegate' | 'fork'>(hasRunningFork() ? 'fork' : 'delegate')

const delegateCount = computed(() => mergedActivities.value.list.length)

/**
 * 全局快照 + 本会话实时心跳的合并结果。
 *
 * <p>为什么要合并：后端快照接口未上线 / 请求失败 / 3s 轮询间隙时，
 * A 会话的 `delegate_progress` 心跳是唯一能反映「正在委托」的信息源，
 * 不能因为有了全局快照就把它丢掉。以快照为起点（字段更全），
 * 心跳里 callId 未出现在快照中的项补一条合成项。</p>
 *
 * <p><b>⚠️ computed 内不写 ref</b>：早先版本在这里给 `heartbeatOnlyKeys` 赋值，
 * 会触发 Vue 的「computed 内修改响应式状态」告警并可能递归更新。
 * 现在 computed 只返回纯数据（list + onlyKeys），由模板直接消费。</p>
 */
const mergedActivities = computed<{ list: AgentActivityItem[]; onlyKeys: Set<string> }>(() => {
  const base = props.activities.slice()
  const seen = new Set(base.map(item => item.callId).filter((id): id is string => !!id))
  const list = base.slice()
  const onlyKeys = new Set<string>()
  for (const call of props.delegates) {
    if (!call?.callId) continue
    // 心跳已过期（委托结束 / 会话断开）：不再补合成项，避免面板上挂假运行项
    if (isDelegateStale(call)) continue
    if (seen.has(call.callId)) continue
    seen.add(call.callId)
    const key = `delegation:${call.callId}`
    onlyKeys.add(key)
    list.push({
      key,
      kind: 'DELEGATION',
      status: 'RUNNING',
      agentName: call.targetAgent,
      conversationId: call.targetSessionId,
      elapsedSec: call.elapsedSec,
      callId: call.callId,
      instructionBrief: ''
    })
  }
  return { list, onlyKeys }
})

/** 是否存在「仅心跳、无快照」的项 */
const hasHeartbeatOnly = computed(() => mergedActivities.value.onlyKeys.size > 0)

/** 按目标智能体分组；只有一组时不显示组头（避免「一个组头 + 一条」的冗余） */
const groups = computed(() => {
  const buckets = new Map<string, AgentActivityItem[]>()
  for (const item of mergedActivities.value.list) {
    const name = item.agentName || '目标智能体'
    const list = buckets.get(name)
    if (list) list.push(item)
    else buckets.set(name, [item])
  }
  const showHead = buckets.size > 1
  return Array.from(buckets.entries()).map(([name, items]) => ({ name, items, showHead }))
})

/** 信任链深度 > 2 时中间折叠为 …（只展示「发起方 → 目标方」两端） */
function collapsed(item: AgentActivityItem): boolean {
  return (item.chainDepth ?? 0) > 2
}

function isActive(status?: string): boolean {
  return status === 'PENDING' || status === 'RUNNING' || status === 'STALE'
}

function statusTone(status?: string): string {
  switch (status) {
    case 'RUNNING':
    case 'PENDING':
      return 'running'
    case 'COMPLETED':
      return 'ok'
    case 'FAILED':
      return 'danger'
    case 'TIMEOUT':
      return 'warn'
    case 'STALE':
      return 'stale'
    default:
      return 'idle'
  }
}

function statusLabel(status?: string): string {
  switch (status) {
    case 'PENDING':
      return '排队中'
    case 'RUNNING':
      return '执行中'
    case 'COMPLETED':
      return '已完成'
    case 'FAILED':
      return '失败'
    case 'TIMEOUT':
      return '超时'
    case 'CANCELLED':
      return '已取消'
    case 'STALE':
      return '状态未知'
    default:
      return '未知'
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') emit('close')
}

onMounted(() => document.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))
</script>
