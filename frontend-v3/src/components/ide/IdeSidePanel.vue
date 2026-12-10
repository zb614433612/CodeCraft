<!--
  代码视角 · 侧边面板
  ----------------------------------------------------------------------------
  活动栏选中哪一项，这里渲染哪个面板。四个面板全部复用项目已有组件：

    project  → ProjectFileTree（external-open：点文件交给父级开标签）
    git      → GitChangePanel（暂存 / 提交 / 分支 / 储藏）
    sessions → 会话列表（数据来自 AppShell 的 provide，点击切换会话）
    agents   → ChatAgentPicker（与左侧栏同一个组件）

  会话面板为什么是「简化版」：对话视角里会话项还有重命名 / 导出 / 删除的悬浮菜单
  （AppSidebar 的 Teleport 菜单，依赖视口坐标计算）。代码视角的侧栏宽度只有 260px、
  且会话管理不是编程主流程，这里只保留「搜索 + 切换 + 新建 + 状态徽章」；
  完整管理入口仍在对话视角，功能没有删掉，只是换了个视角去用。
-->
<template>
  <aside class="cc-ide-side" :style="{ width: sideWidth + 'px' }">
    <!--
      右边缘拖拽条：拖动调整文件树宽度，双击恢复默认 260。
      为什么做在组件内部而不是复用 WorkspacePanel 的：那个拖的是「工作区整体」，
      绑定 workspace store 的 width；代码视角侧栏宽度属于 ideLayout store，
      两套状态互不相干，挂一起会互相覆盖。
    -->
    <div
      class="cc-ide-side__resizer"
      role="separator"
      aria-orientation="vertical"
      :aria-valuenow="sideWidth"
      title="拖动调整文件树宽度，双击恢复默认"
      @pointerdown="onResizeStart"
      @dblclick="resetWidth"
    />

    <div class="cc-ide-side__head">
      <span class="cc-ide-side__title">{{ title }}</span>
      <button
        type="button"
        class="cc-icon-btn cc-icon-btn--sm"
        title="收起侧栏（Ctrl+B）"
        @click="emit('toggle-side')"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-fold" /></svg>
      </button>
    </div>

    <div class="cc-ide-side__body">
      <!-- 项目：文件树 -->
      <ProjectFileTree
        v-if="panel === 'project'"
        :root="root"
        external-open
        @open-file="onOpenFile"
      />

      <!-- 源代码管理 -->
      <GitChangePanel v-else-if="panel === 'git'" :root="root" />

      <!-- 会话 -->
      <template v-else-if="panel === 'sessions'">
        <div class="cc-ide-side__search">
          <svg class="cc-i cc-i--sm"><use href="#i-search" /></svg>
          <input v-model="convQuery" type="text" placeholder="搜索会话" @keydown.esc="convQuery = ''" />
        </div>

        <button type="button" class="cc-ide-side__new" @click="onNewChat">
          <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>新建会话
        </button>

        <div class="cc-ide-side__convs">
          <template v-for="group in filteredGroups" :key="group.title">
            <div class="cc-ide-side__group">{{ group.title }}</div>
            <button
              v-for="conv in group.items"
              :key="conv.id"
              type="button"
              class="cc-ide-conv"
              :class="{ 'is-active': conv.id === activeConvId }"
              @click="onSelectConv(conv.id)"
            >
              <span class="cc-ide-conv__name" :title="conv.title">{{ conv.title }}</span>
              <!-- 最后活动时间：与主侧栏口径一致（今天 HH:mm / 往前 N天） -->
              <span v-if="conv.updatedAt" class="cc-ide-conv__time">{{ formatConversationTime(conv.updatedAt) }}</span>
              <span
                v-if="conv.taskTotal"
                class="cc-ide-conv__tasks"
                :title="`任务清单：${conv.taskDone ?? 0} / ${conv.taskTotal} 已完成`"
              >{{ conv.taskDone ?? 0 }}/{{ conv.taskTotal }}</span>
              <span v-if="conv.pending" class="cc-ide-conv__pending" title="等待你的确认">!</span>
              <span v-else-if="conv.running" class="cc-ide-conv__dot" title="后台任务运行中" />
            </button>
          </template>

          <p v-if="!filteredGroups.length" class="cc-ide-side__empty">
            {{ convQuery ? `没有匹配「${convQuery}」的会话` : '暂无会话，点上方新建' }}
          </p>
        </div>
      </template>

      <!-- 智能体 -->
      <template v-else>
        <ChatAgentPicker :agents="agents" :current-id="currentAgentId" @switch="onSwitchAgent" />
        <p class="cc-ide-side__hint">
          切换智能体会带走当前会话上下文，建议新开一个会话再切。
        </p>
      </template>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { computed, inject, onBeforeUnmount, ref } from 'vue'
/* 会话行的时间口径与主侧栏共用一份实现 */
import { formatConversationTime } from '../../utils/time-text'
import ProjectFileTree from '../ProjectFileTree.vue'
import GitChangePanel from '../GitChangePanel.vue'
import ChatAgentPicker from '../ChatAgentPicker.vue'
import { APP_NAV_KEY } from './nav-injection'
import { MIN_SIDE_W, useLayoutStore, type IdeSidePanel } from '../../store/layout'

const props = withDefaults(
  defineProps<{
    /** 当前面板 */
    panel?: IdeSidePanel
    /** 当前 Agent 工作目录（文件树 / Git 的根） */
    root?: string
    /** 侧边面板宽度（由父级 store 控制，拖拽时实时变） */
    sideWidth?: number
  }>(),
  {
    panel: 'project',
    root: '',
    sideWidth: 260
  }
)

const emit = defineEmits<{
  /** 文件树里点了文件：父级负责在编辑区开标签 */
  (e: 'open-file', path: string): void
  /** 收起侧栏 */
  (e: 'toggle-side'): void
}>()

const layout = useLayoutStore()

/** 编辑区最小保留宽度：侧栏拖得再宽，也不能把编辑器压成一条缝 */
const MIN_EDITOR_W = 420

/** 双击拖拽条：恢复默认宽度（与工作区分隔条双击复位是同一个习惯） */
function resetWidth() {
  layout.setSideWidth(260)
}

/**
 * 右边缘拖拽调宽。
 * 上限取「视口 - 活动栏 - 聊天面板 - 编辑区最小宽」，再交给 store 收敛到 190~520：
 * 窗口只有 1280 时，即使 store 允许 520，也要先保证编辑器还能用。
 */
/**
 * 拖拽中切换视角 / 折叠侧栏会让本组件直接卸载（父级 v-if），而监听挂在 window 上，
 * 不主动解绑的话：鼠标继续移动会一直改写 store、body 上的拖拽光标也要等到 pointerup
 * 才恢复。保存清理函数，卸载时兜底执行一次。
 */
let stopDrag: (() => void) | null = null
onBeforeUnmount(() => stopDrag?.())

function onResizeStart(event: PointerEvent) {
  if (event.button !== 0) return
  event.preventDefault()
  const startX = event.clientX
  const startW = props.sideWidth
  document.body.classList.add('cc-split-drag-h')

  // 聊天面板折叠时不占宽度，上限可以放宽
  const chatWidth = layout.chatCollapsed ? 0 : layout.chatWidth
  const maxByView = Math.max(MIN_SIDE_W, window.innerWidth - 48 - chatWidth - MIN_EDITOR_W)

  const onMove = (moveEvent: PointerEvent) => {
    const next = startW + (moveEvent.clientX - startX)
    layout.setSideWidth(Math.min(next, maxByView))
  }
  const onUp = () => cleanup()

  /** pointerup / pointercancel / 组件卸载三条路径共用：解绑监听 + 恢复全局光标 */
  function cleanup() {
    document.body.classList.remove('cc-split-drag-h')
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    window.removeEventListener('pointercancel', onUp)
    if (stopDrag === cleanup) stopDrag = null
  }
  stopDrag = cleanup

  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
  window.addEventListener('pointercancel', onUp)
}

/** 应用导航数据由 AppShell provide；直接打开组件（如单测）时允许为空 */
const nav = inject(APP_NAV_KEY, null)

const groups = computed(() => nav?.groups.value ?? [])
const activeConvId = computed(() => nav?.activeConvId.value ?? '')
const agents = computed(() => nav?.agents.value ?? [])
const currentAgentId = computed(() => nav?.currentAgentId.value ?? '')

const TITLES: Record<IdeSidePanel, string> = {
  project: '项目',
  git: '源代码管理',
  sessions: '会话',
  agents: '智能体'
}
const title = computed(() => TITLES[props.panel])

/** 会话搜索：与 AppSidebar 同口径的本机过滤（不请求接口） */
const convQuery = ref('')
const filteredGroups = computed(() => {
  const keyword = convQuery.value.trim().toLowerCase()
  if (!keyword) return groups.value
  return groups.value
    .map(group => ({
      ...group,
      items: group.items.filter(item => (item.title || '').toLowerCase().includes(keyword))
    }))
    .filter(group => group.items.length > 0)
})

function onOpenFile(path: string) {
  emit('open-file', path)
}

function onSelectConv(id: string) {
  nav?.selectConv(id)
}

function onNewChat() {
  nav?.newChat()
}

function onSwitchAgent(id: number | string) {
  nav?.switchAgent(id)
}
</script>
