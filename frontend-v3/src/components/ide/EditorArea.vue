<!--
  代码视角 · 编辑区
  ----------------------------------------------------------------------------
  结构：顶部工具条（面包屑 + 布局切换 + 终端 + 全屏）
        → 标签内容（WorkspacePane，复用 P4 的多标签 / 分屏）
        → 底部终端（TerminalPanel，按需挂载）
        → 状态栏（真实 Git 分支 / 文件 / 语言）

  复用说明：
    · 标签栏、拖拽排序、未保存确认、分屏全部由 WorkspacePane / SplitPane 承担，
      本组件只负责「摆位置」；
    · 文件标签 = WorkspaceFileView（CodeMirror 6）；diff / 网页 / 图片同样按 kind 分发；
    · 终端默认收起：xterm 初始化成本高（300KB + 一次后端探测），
      用户点工具条或 Ctrl+J 时才挂载。
-->
<template>
  <main class="cc-ide-editor">
    <div class="cc-ide-editor__bar">
      <div class="cc-ide-editor__crumbs" :title="activePath || '未打开文件'">
        <template v-if="crumbs.length">
          <template v-for="(part, index) in crumbs" :key="index">
            <span :class="{ 'is-last': index === crumbs.length - 1 }">{{ part }}</span>
            <svg v-if="index < crumbs.length - 1" class="cc-i cc-i--xs"><use href="#i-chev" /></svg>
          </template>
        </template>
        <span v-else class="cc-ide-editor__crumb-empty">未打开文件 · 从左侧选择或让 AI 打开</span>
      </div>

      <div class="cc-ide-editor__actions">
        <button
          v-for="item in LAYOUTS"
          :key="item.value"
          type="button"
          class="cc-ide-bar-btn"
          :class="{ 'is-on': ws.layout === item.value }"
          :title="item.title"
          @click="ws.setLayout(item.value)"
        >{{ item.label }}</button>

        <span class="cc-ide-bar-sep" />

        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          :class="{ 'is-on': !chatCollapsed }"
          title="聊天面板（Ctrl+Alt+C）"
          @click="emit('toggle-chat')"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-chat" /></svg>
        </button>
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          :class="{ 'is-on': layout.termOpen }"
          title="终端（Ctrl+J）"
          @click="layout.toggleTerm()"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-term" /></svg>
        </button>
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          title="编辑器全屏（Ctrl+Alt+F，Esc 退出）"
          @click="emit('toggle-zen')"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-fold" /></svg>
        </button>
      </div>
    </div>

    <div class="cc-ide-editor__main">
      <SplitPane
        v-if="ws.split"
        :direction="ws.layout === 'split-h' ? 'h' : 'v'"
        :ratio="ws.ratio"
        @update:ratio="ws.setRatio"
      >
        <template #first>
          <WorkspacePane pane="main" :root="root" />
        </template>
        <template #second>
          <WorkspacePane pane="side" :root="root" />
        </template>
      </SplitPane>
      <WorkspacePane v-else pane="main" :root="root" />
    </div>

    <div
      v-if="layout.termOpen"
      class="cc-ide-editor__term"
      :style="{ height: layout.bottomHeight + 'px' }"
    >
      <div
        class="cc-ide-editor__term-resizer"
        title="拖动调整终端高度，双击恢复默认"
        @pointerdown="onTermResizeStart"
        @dblclick="layout.setBottomHeight(190)"
      />
      <div class="cc-ide-editor__term-head">
        <span class="cc-ide-editor__term-title">终端</span>
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          title="收起终端（Ctrl+J）"
          @click="layout.setTermOpen(false)"
        >
          <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
        </button>
      </div>
      <div class="cc-ide-editor__term-body">
        <TerminalPanel :root="root" />
      </div>
    </div>

    <EditorStatusBar :root="root" :model="model" />
  </main>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount } from 'vue'
import SplitPane from '../SplitPane.vue'
import WorkspacePane from '../WorkspacePane.vue'
import EditorStatusBar from './EditorStatusBar.vue'
import { useLayoutStore } from '../../store/layout'
import { useWorkspaceStore, type WorkspaceLayout } from '../../store/workspace'

/* 终端引入 xterm（约 300KB）：与 WorkspaceTabView 同口径，异步加载 */
const TerminalPanel = defineAsyncComponent(() => import('../TerminalPanel.vue'))

withDefaults(
  defineProps<{
    /** 当前 Agent 工作目录 */
    root?: string
    /** 当前会话模型（状态栏展示） */
    model?: string
    /** 聊天面板是否折叠（工具条图标的选中态） */
    chatCollapsed?: boolean
  }>(),
  {
    root: '',
    model: '',
    chatCollapsed: false
  }
)

const emit = defineEmits<{
  /** 切换编辑器全屏（由 ChatView 控制整体布局显隐） */
  (e: 'toggle-zen'): void
  /** 折叠 / 展开右侧聊天面板 */
  (e: 'toggle-chat'): void
}>()

const ws = useWorkspaceStore()
const layout = useLayoutStore()

const LAYOUTS: Array<{ value: WorkspaceLayout; label: string; title: string }> = [
  { value: 'single', label: '单栏', title: '单栏编辑区' },
  { value: 'split-h', label: '左右', title: '左右分屏' },
  { value: 'split-v', label: '上下', title: '上下分屏' }
]

/** 当前激活标签（主栏优先） */
const activeTab = computed(() => ws.activeTabOf('main') || ws.activeTabOf('side'))
const activePath = computed(() => activeTab.value?.payload.path || '')

/**
 * 面包屑：绝对路径太长，只保留最后 4 段。
 * 反斜杠统一成正斜杠再拆，Windows 路径也能正确分段。
 */
const crumbs = computed(() => {
  const tab = activeTab.value
  if (!tab) return []
  const path = tab.payload.path || ''
  if (!path) return [tab.title]
  return path.replace(/\\/g, '/').split('/').filter(Boolean).slice(-4)
})

/* ---------------- 终端高度拖拽 ---------------- */

/** 视口最小保留高度：终端拖再高也要给编辑区留出可读空间 */
const MIN_EDITOR_H = 160

/** 拖拽中切视角会卸载本组件：监听挂在 window 上，卸载时必须主动解绑 */
let stopDrag: (() => void) | null = null
onBeforeUnmount(() => stopDrag?.())

function onTermResizeStart(event: PointerEvent) {
  if (event.button !== 0) return
  event.preventDefault()
  const startY = event.clientY
  const startH = layout.bottomHeight
  document.body.classList.add('cc-split-drag-v')

  const onMove = (ev: PointerEvent) => {
    // 向上拖 = 变高
    const next = startH + (startY - ev.clientY)
    const maxByView = Math.max(120, window.innerHeight - MIN_EDITOR_H - 200)
    layout.setBottomHeight(Math.min(next, maxByView))
  }
  const onUp = () => cleanup()

  /** pointerup / pointercancel / 组件卸载三条路径共用 */
  function cleanup() {
    document.body.classList.remove('cc-split-drag-v')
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
</script>
