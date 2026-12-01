<!--
  代码视角 · 状态栏
  ----------------------------------------------------------------------------
  只显示「真实拿得到」的信息，不画假数据：

    Git 分支   → GET /api/git/status（失败 / 非仓库时显示 no git，不报错）
    未保存     → workspace store 的 tab.dirty（由编辑器上报）
    当前文件   → 激活标签的 payload.path（无文件时显示提示）
    语言       → utils/language-detect（与编辑器同一套扩展名映射）
    编码 / 换行 → UTF-8 / LF（项目只处理文本文件，后端固定 UTF-8 落盘）
    模型       → 聊天会话的模型名（由 ChatView 透传）
    品牌       → CodeCraft V3

  为什么没有「行:列」：CodeEditor 是 CodeMirror 6，光标位置没有对外 emit，
  硬编码一个数字就是假信息。后续若需要，给 CodeEditor 加一个 cursor 事件即可。
-->
<template>
  <footer class="cc-ide-status">
    <span
      class="cc-ide-status__item"
      :title="branch ? `当前分支：${branch}` : '未检测到 Git 仓库（或还没有初始化）'"
    >
      <svg class="cc-i cc-i--xs"><use href="#i-branch" /></svg>
      {{ branch || 'no git' }}
    </span>

    <span v-if="dirty" class="cc-ide-status__item is-warn" title="当前文件有未保存的修改">
      ● 未保存
    </span>

    <!--
      终端开关：常驻入口。
      ★ 2026-12-01 为什么放这儿：终端最小化后只剩标签栏右侧那枚低透明度图标，
      用户找不到「从哪再打开」。状态栏是屏幕常驻区域，放这里永远点得到
      （与 VS Code 把面板开关放状态栏同思路）；Ctrl+J 依然可用。
    -->
    <button
      type="button"
      class="cc-ide-status__item is-btn"
      :class="{ 'is-on': layout.termOpen }"
      :title="layout.termOpen ? '收起终端（Ctrl+J）' : '打开终端（Ctrl+J）'"
      @click="layout.toggleTerm()"
    >
      <svg class="cc-i cc-i--xs"><use href="#i-term" /></svg>
      终端
    </button>

    <span class="cc-ide-status__spacer" />

    <span class="cc-ide-status__item is-path" :title="fileLabel">{{ fileLabel }}</span>
    <span v-if="langLabel" class="cc-ide-status__item">{{ langLabel }}</span>
    <span class="cc-ide-status__item">UTF-8</span>
    <span class="cc-ide-status__item">LF</span>
    <span v-if="model" class="cc-ide-status__item" :title="`当前会话模型：${model}`">{{ model }}</span>
    <span class="cc-ide-status__item is-brand">CodeCraft V3</span>
  </footer>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { getGitStatus } from '../../api/git'
import { useLayoutStore } from '../../store/layout'
import { useWorkspaceStore } from '../../store/workspace'
import { detectLanguage, languageLabel } from '../../utils/language-detect'

const props = withDefaults(
  defineProps<{
    /** 当前 Agent 工作目录（Git 状态查询的根） */
    root?: string
    /** 当前会话模型名 */
    model?: string
  }>(),
  {
    root: '',
    model: ''
  }
)

const ws = useWorkspaceStore()
/** 终端开关（状态栏常驻入口）：只读 termOpen + toggleTerm */
const layout = useLayoutStore()

/** 激活标签：主栏优先，分屏且主栏为空时看副栏 */
const activeTab = computed(() => ws.activeTabOf('main') || ws.activeTabOf('side'))
const fileLabel = computed(() => {
  const tab = activeTab.value
  if (!tab) return '未打开文件'
  return tab.payload.path || tab.title
})
const filePath = computed(() => activeTab.value?.payload.path || '')
const dirty = computed(() => Boolean(activeTab.value?.dirty))
const langLabel = computed(() => {
  if (!filePath.value) return ''
  return languageLabel(detectLanguage(filePath.value))
})

/* ---------------- Git 分支 ---------------- */
const branch = ref('')
let seq = 0

async function loadBranch() {
  const root = props.root
  if (!root) {
    branch.value = ''
    return
  }
  const current = ++seq
  try {
    const result = await getGitStatus(root)
    // 切换工作目录后旧请求可能晚到：只认最后一次
    if (current !== seq) return
    branch.value = result.isRepo ? result.branch || '' : ''
  } catch {
    if (current !== seq) return
    // 非 Git 仓库 / 后端不可用时静默降级，不在状态栏报错（否则每条页面都挂红字）
    branch.value = ''
  }
}

onMounted(loadBranch)
watch(() => props.root, loadBranch)
</script>
