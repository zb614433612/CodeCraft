<!--
  智能体切换器（聊天页侧栏顶部）
  ----------------------------------------------------------------------------
  补齐「多个智能体在聊天页并行切换会话」：此前只有从智能体管理页点卡片才能换
  Agent（要点两次页面跳转），聊天过程中想换个 Agent 干活非常别扭。

  关键行为（与多会话并行流配合）：
    · 切换 Agent **不 abort** 任何正在跑的后台流 —— 那些流按会话 key 分片存放，
      切走只是不再显示，切回来内容还在；
    · 每个 Agent 名称旁显示「N 个会话运行中」，让用户知道换过去之后别处还在干活；
    · 切换后会话列表按新 Agent 重新拉取（后端 /conversation/list 按 agentConfigId 过滤）。

  活动可见性（agent_invoke）：
    · 头像右下角状态点 + 呼吸环，折叠态（64px 侧栏）也能看出「谁在协作」；
    · 展开态副行优先显示 actionText（被谁委托 / 在等谁），无活动才显示模型名；
    · 右侧徽章区分方向：↙N = 被委托执行中，↗N = 作为调用方在等结果，●N = 本机会话流式。
      不再出现无法区分方向的裸数字。

  数据接缝：
    agents    -> Agent 列表（id / name / avatar / model / isDefault / runningCount）
    activity  -> key=String(agentId) → AgentActivitySummary（来自 utils/agent-activity）
    currentId -> 当前 Agent id
    emit('switch') -> 用户点了另一个 Agent，参数为 id
-->
<template>
  <div ref="rootEl" class="cc-agentpick">
    <button
      type="button"
      class="cc-agentpick__trigger"
      :class="{ 'is-open': open }"
      title="切换智能体"
      @click.stop="open = !open"
    >
      <span class="cc-agentpick__avatar" :class="{ 'is-active': currentState !== 'idle' }">
        <img v-if="currentAvatarIsImage" :src="currentAvatar" :alt="currentName" />
        <template v-else>{{ currentInitial }}</template>
        <span
          v-if="currentState !== 'idle'"
          class="cc-agentpick__dot"
          :class="`is-${currentState}`"
        >{{ dotGlyph(currentState) }}</span>
        <span v-if="currentState === 'delegated' || currentState === 'running'" class="cc-agentpick__ring" />
      </span>
      <span class="cc-agentpick__text">
        <span class="cc-agentpick__name">{{ currentName }}</span>
        <!-- 有活动时副行换成活动文案（带脉冲点），否则显示模型名 -->
        <span v-if="currentAction" class="cc-agentpick__action">
          <span class="cc-sa__pulse" />{{ currentAction }}
        </span>
        <span v-else class="cc-agentpick__model">{{ currentModel || '未配置模型' }}</span>
      </span>
      <svg class="cc-i cc-i--sm cc-agentpick__chev"><use href="#i-chev" /></svg>
    </button>

    <!-- 弹层：显隐用 .is-open 类（基础态 display:none，v-show 盖不住，见踩坑经验 216） -->
    <div class="cc-agentpick__pop" :class="{ 'is-open': open }">
      <div class="cc-agentpick__pop-title">切换智能体</div>
      <button
        v-for="a in sortedAgents"
        :key="a.id"
        type="button"
        class="cc-agentpick__item"
        :class="{ 'is-active': String(a.id) === String(currentId) }"
        @click="pick(a.id)"
      >
        <span class="cc-agentpick__avatar is-sm">
          <img v-if="isImageAvatar(a.avatar)" :src="a.avatar" :alt="a.name" />
          <template v-else>{{ textAvatar(a.avatar, a.name) }}</template>
          <span
            v-if="stateOf(a) !== 'idle'"
            class="cc-agentpick__dot"
            :class="`is-${stateOf(a)}`"
          >{{ dotGlyph(stateOf(a)) }}</span>
          <span v-if="stateOf(a) === 'delegated' || stateOf(a) === 'running'" class="cc-agentpick__ring" />
        </span>
        <span class="cc-agentpick__item-text">
          <span class="cc-agentpick__item-name">
            {{ a.name }}
            <span v-if="a.isDefault" class="cc-agentpick__tag">默认</span>
          </span>
          <!-- 有活动显示活动文案，无活动显示模型名（不同时显示） -->
          <span v-if="act(a)?.actionText" class="cc-agentpick__action">
            <span class="cc-sa__pulse" />{{ act(a)?.actionText }}
          </span>
          <span v-else class="cc-agentpick__item-model">{{ a.model || '未配置模型' }}</span>
        </span>
        <!-- 方向徽章：↙ 被委托 / ↗ 等待 / ● 本机流式（三者语义不同，绝不合并成一个裸数字） -->
        <span
          v-if="act(a)?.delegatedCount"
          class="cc-agentpick__badge is-in"
          :title="`${act(a)?.delegatedCount} 个委托正在由该智能体执行`"
        >↙{{ act(a)?.delegatedCount }}</span>
        <span
          v-if="act(a)?.waitingCount"
          class="cc-agentpick__badge is-out"
          :title="`该智能体正在等待 ${act(a)?.waitingCount} 个委托结果`"
        >↗{{ act(a)?.waitingCount }}</span>
        <span
          v-if="a.runningCount"
          class="cc-agentpick__badge is-run"
          :title="`${a.runningCount} 个会话正在后台运行`"
        >●{{ a.runningCount }}</span>
      </button>
      <div v-if="!agents.length" class="cc-agentpick__empty">还没有可用的智能体</div>

      <!-- 外部 ACP Agent（二期）：**只在有可委托外部 Agent 时出现**，不影响上面的内部智能体入口。
           它们不是「当前智能体」候选（切换会带走会话上下文），所以点击不切换，只给提示。 -->
      <template v-if="externalAgents.length">
        <div class="cc-agentpick__pop-title">外部 ACP Agent（可作为委托目标）</div>
        <button
          v-for="a in externalAgents"
          :key="`acp-${a.id}`"
          type="button"
          class="cc-agentpick__item is-external"
          :disabled="!a.selectable"
          :title="a.selectable ? '已连接 —— 在对话里让它干活即可（agent_invoke 选它）' : (a.reason || '不可选')"
          @click="onExternalClick(a)"
        >
          <span class="cc-agentpick__avatar is-sm">↗</span>
          <span class="cc-agentpick__item-text">
            <span class="cc-agentpick__item-name">
              {{ a.name }}
              <span class="cc-agentpick__tag">外部</span>
              <span v-if="a.busy" class="cc-agentpick__badge is-run" title="该外部智能体正在执行任务">●执行中</span>
            </span>
            <span class="cc-agentpick__item-model">{{ a.selectable ? '可委托' : (a.reason || '不可用') }}</span>
          </span>
        </button>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { listAcpDelegatable, type AcpDelegatableVO } from '../api/acp'
import { isImageAvatar } from '../utils/avatar'
import { sortAgentsByActivity, type AgentActivityState, type AgentActivitySummary } from '../utils/agent-activity'

/**
 * 文本头像优先用 Agent 自己配的 emoji / 单字，没配才退回名字首字。
 * 不用 avatarFallback：它取的是「传入字符串的首字符」，emoji 会截断代理对变乱码。
 */
function textAvatar(avatar: string | undefined, name: string): string {
  const text = (avatar || '').trim()
  if (text) return text
  return (name || '?').slice(0, 1)
}

export interface AgentPickerItem {
  id: number | string
  name: string
  avatar?: string
  model?: string
  isDefault?: boolean
  /** 该 Agent 名下正在后台运行的会话数（0 / 不传不显示） */
  runningCount?: number
  /** ↙ 被其他智能体委托执行中的数量 */
  delegatedCount?: number
  /** ↗ 作为调用方在等结果的数量 */
  waitingCount?: number
  /** 聚合后的活动状态（同一 Agent 只暴露一个） */
  state?: AgentActivityState
  /** 副行活动文案 */
  actionText?: string
  /** 对端智能体名（被谁委托 / 在等谁） */
  peerName?: string
}

const props = withDefaults(
  defineProps<{
    agents?: AgentPickerItem[]
    currentId?: number | string
    /** key = String(agentId) → 活动摘要（来自 utils/agent-activity 的 summarizeAgentActivity） */
    activity?: Record<string, AgentActivitySummary>
  }>(),
  { agents: () => [], currentId: '', activity: () => ({}) }
)

const emit = defineEmits<{ (e: 'switch', id: number | string): void }>()

/**
 * 外部 ACP Agent（可委托目标，二期）：**弹层打开时才拉一次**，拉不到就静默隐藏分组
 * （外部 Agent 是可选增强，不影响内部智能体切换）。
 */
const externalAgents = ref<AcpDelegatableVO[]>([])

async function loadExternalAgents() {
  try {
    const res = await listAcpDelegatable()
    externalAgents.value = res.data || []
  } catch {
    externalAgents.value = []
  }
}

function onExternalClick(a: AcpDelegatableVO) {
  if (!a.selectable) return
  open.value = false
  // 不切换当前智能体：外部 ACP Agent 只能作为委托目标（切换会把当前会话上下文带走）
}

const open = ref(false)

/** 弹层一打开就拉一次「可委托的外部 ACP Agent」（失败静默 → 不显示分组） */
watch(open, (v) => {
  if (v) void loadExternalAgents()
})
const rootEl = ref<HTMLElement | null>(null)

/** 有活动的排前面（活跃数 > 5 时保持原序，见 sortAgentsByActivity） */
const sortedAgents = computed(() => sortAgentsByActivity(props.agents, props.activity))

/**
 * 预计算的「id → 摘要」查表。
 *
 * <p>模板里每个 item 要读 state / actionText / 两个计数，若直接调函数，
 * 一次渲染会重复计算 5~6 次（列表越长越明显）。这里一次性算好，模板只查表。</p>
 */
const summaryMap = computed<Record<string, AgentActivitySummary>>(() => {
  const map: Record<string, AgentActivitySummary> = { ...props.activity }
  for (const a of props.agents) {
    const key = String(a.id)
    if (map[key]) continue
    // 回退：item 上自带的字段（兼容只传 agents 不传 activity 的调用方）
    if (a.state || a.actionText) {
      map[key] = {
        agentId: a.id,
        state: a.state ?? 'idle',
        delegatedCount: a.delegatedCount ?? 0,
        waitingCount: a.waitingCount ?? 0,
        runningCount: a.runningCount ?? 0,
        actionText: a.actionText ?? '',
        peerName: a.peerName
      }
    }
  }
  return map
})

/** 取某个 Agent 的活动摘要（查表，O(1)） */
function act(a: AgentPickerItem): AgentActivitySummary | undefined {
  return summaryMap.value[String(a.id)]
}

function stateOf(a: AgentPickerItem): AgentActivityState {
  return act(a)?.state ?? 'idle'
}

const current = computed(() => props.agents.find(a => String(a.id) === String(props.currentId)))
const currentName = computed(() => current.value?.name || '未选择智能体')
const currentModel = computed(() => current.value?.model || '')
const currentAvatar = computed(() => current.value?.avatar || '')
const currentAvatarIsImage = computed(() => isImageAvatar(currentAvatar.value))
const currentInitial = computed(() => textAvatar(currentAvatar.value, currentName.value))

const currentState = computed<AgentActivityState>(() => {
  const a = current.value
  return a ? stateOf(a) : 'idle'
})

const currentAction = computed(() => {
  const a = current.value
  return a ? act(a)?.actionText || '' : ''
})
/** 状态点内字形：方向优先（↙ 被委托 / ↗ 等待），失败用 !，其余留空点 */
function dotGlyph(state: AgentActivityState): string {
  if (state === 'delegated') return '↙'
  if (state === 'waiting') return '↗'
  if (state === 'failed') return '!'
  return ''
}

function pick(id: number | string) {
  open.value = false
  if (String(id) === String(props.currentId)) return
  emit('switch', id)
}

function onDocClick(ev: MouseEvent) {
  if (!open.value) return
  const target = ev.target as Node | null
  if (rootEl.value && target && rootEl.value.contains(target)) return
  open.value = false
}
function onDocKeydown(ev: KeyboardEvent) {
  if (ev.key === 'Escape') open.value = false
}

onMounted(() => {
  document.addEventListener('click', onDocClick)
  document.addEventListener('keydown', onDocKeydown)
})
onBeforeUnmount(() => {
  document.removeEventListener('click', onDocClick)
  document.removeEventListener('keydown', onDocKeydown)
})
</script>
