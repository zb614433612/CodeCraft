<!--
  代码视角 · 编辑区工具按钮组
  ----------------------------------------------------------------------------
  内容：布局切换（单栏 / 左右 / 上下）+ 聊天面板 + 全屏。

  ★ 终端开关不在这里：已挪到状态栏做成常驻入口。
  放标签栏时它是浅色小图标（opacity .45），终端最小化后用户找不到从哪再打开；
  状态栏那一项永远可见，还带「终端」文字。

  ★ 2026-12-01 从 EditorArea 的独立工具条里搬出来
  ----------------------------------------------------------------------------
  这些按钮原本独占一条 34px 高的工具条（和面包屑挤在一起），标签栏右侧却空着。
  现在统一挂到标签栏的 actions slot 里，编辑器因此多出 34px 可视高度；
  面包屑也一并去掉 —— 它显示的是「路径末 4 段」，而编辑器头部已经显示完整路径，
  两处重复，去掉后信息量一点没少。

  为什么单独抽组件：分屏与单栏两个分支各要挂一份，写在 EditorArea 里就得复制两遍。
  样式复用 app.css 的 .cc-ide-bar-btn / .cc-ide-bar-sep（与标签栏按钮同高 22px）。
-->
<template>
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
    title="编辑器全屏（Ctrl+Alt+F，Esc 退出）"
    @click="emit('toggle-zen')"
  >
    <svg class="cc-i cc-i--sm"><use href="#i-fold" /></svg>
  </button>
</template>

<script setup lang="ts">
import { useWorkspaceStore, type WorkspaceLayout } from '../../store/workspace'

withDefaults(
  defineProps<{
    /** 聊天面板是否折叠（决定聊天图标的选中态） */
    chatCollapsed?: boolean
  }>(),
  { chatCollapsed: false }
)

const emit = defineEmits<{
  /** 折叠 / 展开右侧聊天面板（由 ChatView 控制整体布局） */
  (e: 'toggle-chat'): void
  /** 编辑器全屏（Esc 退出） */
  (e: 'toggle-zen'): void
}>()

const ws = useWorkspaceStore()

const LAYOUTS: Array<{ value: WorkspaceLayout; label: string; title: string }> = [
  { value: 'single', label: '单栏', title: '单栏编辑区' },
  { value: 'split-h', label: '左右', title: '左右分屏' },
  { value: 'split-v', label: '上下', title: '上下分屏' }
]
</script>
