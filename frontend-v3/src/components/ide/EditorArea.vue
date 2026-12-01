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
  <main ref="rootRef" class="cc-ide-editor">
    <div class="cc-ide-editor__main">
      <SplitPane
        v-if="ws.split"
        :direction="ws.layout === 'split-h' ? 'h' : 'v'"
        :ratio="ws.ratio"
        @update:ratio="ws.setRatio"
      >
        <template #first>
          <WorkspacePane pane="main" :root="root">
            <template #actions>
              <EditorActions
                :chat-collapsed="chatCollapsed"
                @toggle-chat="emit('toggle-chat')"
                @toggle-zen="emit('toggle-zen')"
              />
            </template>
          </WorkspacePane>
        </template>
        <template #second>
          <WorkspacePane pane="side" :root="root" />
        </template>
      </SplitPane>
      <WorkspacePane v-else pane="main" :root="root">
        <template #actions>
          <EditorActions
            :chat-collapsed="chatCollapsed"
            @toggle-chat="emit('toggle-chat')"
            @toggle-zen="emit('toggle-zen')"
          />
        </template>
      </WorkspacePane>
    </div>

    <!--
      终端：「挂载与否」和「显示与否」拆成两个开关。
        v-if="termMounted"  —— 只要打开过一次就一直挂载；
        v-show="termOpen"   —— 最小化只是 display:none，xterm 实例和 PTY 会话都还在。

      ★ 2026-12-01 修「最小化后任务断了」：原来用 v-if="termOpen"，
      收起即销毁组件 → xterm dispose + PTY 断开，再打开等于重开一个 shell，
      正在跑的命令直接没了。首次打开仍走真实挂载（xterm 需要非零尺寸才能初始化）。
    -->
    <div
      v-if="termMounted"
      v-show="layout.termOpen"
      class="cc-ide-editor__term"
      :style="{ height: layout.bottomHeight + 'px', maxHeight: termMaxHeight + 'px' }"
    >
      <div
        class="cc-ide-editor__term-resizer"
        title="拖动调整终端高度，双击恢复默认"
        @pointerdown="onTermResizeStart"
        @dblclick="layout.setBottomHeight(190)"
      />
      <div class="cc-ide-editor__term-head">
        <span class="cc-ide-editor__term-title">终端</span>
        <!--
          最小化：只是把面板收起来（v-show → display:none），
          xterm 实例和 PTY 会话原样保留，正在跑的任务不受影响；
          状态栏的「终端」按钮或 Ctrl+J 可再展开。
        -->
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          title="最小化终端（保留会话，Ctrl+J 再展开）"
          @click="layout.setTermOpen(false)"
        >
          <svg class="cc-i cc-i--sm" style="transform: rotate(90deg)"><use href="#i-chev" /></svg>
        </button>
        <!-- 最大化 / 还原：向上箭头=拉满，向下箭头=回原高度 -->
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          :class="{ 'is-on': termMaxed }"
          :title="termMaxed ? '还原终端高度' : '最大化终端'"
          @click="toggleTermMax"
        >
          <svg
            class="cc-i cc-i--sm"
            :style="{ transform: termMaxed ? 'rotate(90deg)' : 'rotate(-90deg)' }"
          ><use href="#i-chev" /></svg>
        </button>
        <!-- 关闭：销毁组件、结束会话（下次打开是全新的 shell） -->
        <button
          type="button"
          class="cc-icon-btn cc-icon-btn--sm"
          title="关闭终端（结束当前会话）"
          @click="closeTerm"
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
import { defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import SplitPane from '../SplitPane.vue'
import WorkspacePane from '../WorkspacePane.vue'
import EditorActions from './EditorActions.vue'
import EditorStatusBar from './EditorStatusBar.vue'
import { MAX_BOTTOM_H, useLayoutStore } from '../../store/layout'
import { useWorkspaceStore } from '../../store/workspace'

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

/* ---------------- 终端高度上限（按实际可用空间算） ---------------- */

/**
 * 终端最多能有多高 = 容器高度 − 180px（编辑区最小 120 + 状态栏 + 一点余量）。
 *
 * <p><b>为什么用 JS 量而不是 CSS 的 max-height: calc(100% - 180px)</b>：
 * 百分比 max-height 要求父级有「确定高度」，而 .cc-ide-editor 的高度由外层 flex/grid
 * 决定，某些布局下会被解析成 auto，规则直接失效 —— 表现为终端按内联 height 撑开、
 * 把底部状态栏压掉半截（就是这次反馈的现象）。ResizeObserver 量出来的是像素值，
 * 不依赖任何百分比语义，量到多少就是多少。</p>
 *
 * <p>下限 120px：窗口极小时也别让终端彻底没掉，标题栏得能点到。</p>
 */
const rootRef = ref<HTMLElement | null>(null)
const termMaxHeight = ref(MAX_BOTTOM_H)
let rootObserver: ResizeObserver | null = null

onMounted(() => {
  const el = rootRef.value
  if (!el) return
  const sync = () => {
    termMaxHeight.value = Math.max(120, el.clientHeight - 180)
  }
  sync()
  rootObserver = new ResizeObserver(sync)
  rootObserver.observe(el)
})

/* ---------------- 终端最大化 / 还原 ---------------- */

/**
 * 终端是否「挂载过」。
 *
 * <p>一旦打开过就一直为 true，配合模板里的 v-show 实现「最小化保留会话」：
 * 收起只是 display:none，xterm 实例和 PTY 进程都还在；再展开时 ResizeObserver
 * 感知到尺寸恢复会重新 fit，接着用。</p>
 *
 * <p>首次打开才需要真实挂载 —— xterm 在 0 尺寸容器里 open() 会算错行列。</p>
 */
const termMounted = ref(false)
watch(
  () => layout.termOpen,
  open => {
    if (open) termMounted.value = true
  },
  { immediate: true }
)

/** 关闭终端：卸载组件 = 销毁 xterm 与 PTY 会话（下次打开是全新的 shell） */
function closeTerm() {
  termMounted.value = false
  layout.setTermOpen(false)
}

/** 是否处于「最大化」状态（按钮选中态，再点一次还原） */
const termMaxed = ref(false)
/** 最大化之前的高度：还原时回到用户自己拖出来的值，而不是写死的 190 */
let termHeightBeforeMax = 190

/**
 * 最大化 = 把高度拉到 store 允许的上限（480px）。
 * 真正的「不超过窗口」交给 .cc-ide-editor__term 的 max-height 兜底，
 * 所以窗口很小时也不会把编辑区和状态栏挤没。
 */
function toggleTermMax() {
  if (termMaxed.value) {
    layout.setBottomHeight(termHeightBeforeMax)
    termMaxed.value = false
    return
  }
  termHeightBeforeMax = layout.bottomHeight
  layout.setBottomHeight(MAX_BOTTOM_H)
  termMaxed.value = true
}

/*
 * 布局切换 / 聊天 / 终端 / 全屏按钮 + 面包屑 Computed 已随「工具条合并」下线：
 *   · 按钮搬进 EditorActions（挂到标签栏右侧的 actions slot）；
 *   · 面包屑删掉——它显示的是路径末 4 段，而编辑器头部本来就显示完整路径，
 *     两处重复。未打开文件时的提示由标签栏空状态承担。
 */

/* ---------------- 终端高度拖拽 ---------------- */

/** 视口最小保留高度：终端拖再高也要给编辑区留出可读空间 */
const MIN_EDITOR_H = 160

/** 拖拽中切视角会卸载本组件：监听挂在 window 上，卸载时必须主动解绑 */
let stopDrag: (() => void) | null = null
onBeforeUnmount(() => {
  stopDrag?.()
  // 量高度的观察器同样要断，否则切视角后还盯着一个已卸载的 DOM
  rootObserver?.disconnect()
  rootObserver = null
})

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
