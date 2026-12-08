<!--
  工作区 · 单栏容器（P4 · F02 / F03）
  ----------------------------------------------------------------------------
  一个 pane = 一条标签栏 + 一块内容区。分屏时同时存在两个 pane（main / side）。

  状态直接读写 workspace store（而不是层层 emit 到 ChatView）：
    pane 本身就是 store 的视图，把 activate/close/reorder 再往上转发一层
    只会让 ChatView 多出十几个和它无关的处理函数。
-->
<template>
  <div class="cc-wsp">
    <WorkspaceTabs
      :tabs="tabs"
      :active-id="activeId"
      :pane="pane"
      @activate="ws.activate"
      @close="onClose"
      @close-pane="onClosePane"
      @add="menuOpen = !menuOpen"
      @reorder="payload => ws.reorderTab(payload.id, payload.toIndex)"
      @move-pane="payload => ws.moveTab(payload.id, payload.pane)"
    >
      <!-- 只转发生效的那个：副栏没有这些按钮，标签栏右侧保持干净 -->
      <template v-if="$slots.actions" #actions>
        <slot name="actions" />
      </template>
    </WorkspaceTabs>

    <!-- 新建菜单：开在本栏（分屏时两个 pane 各管各的） -->
    <div v-if="menuOpen" class="cc-wsp__menu">
      <div class="cc-wsp__menu-head">在本栏打开</div>
      <button v-for="item in MENU_ITEMS" :key="item.kind" class="cc-wsp__menu-item" @click="onMenuPick(item.kind)">
        <svg class="cc-i cc-i--sm"><use :href="'#' + item.icon" /></svg>
        {{ item.label }}
      </button>
      <button class="cc-wsp__menu-item" @click="onAddWeb">
        <svg class="cc-i cc-i--sm"><use href="#i-link" /></svg>
        浏览网页…
      </button>
    </div>

    <div class="cc-wsp__body">
      <template v-if="tabs.length">
        <!--
          所有标签都实例化、只显示激活的那个（v-show）：切回来时滚动位置、
          未保存的编辑内容都还在。终端例外，见 WorkspaceTabView 里的说明。
        -->
        <div v-for="tab in tabs" v-show="tab.id === activeId" :key="tab.id" class="cc-wsp__view">
          <WorkspaceTabView
            :tab="tab"
            :root="root"
            :active="tab.id === activeId"
            @dirty="onDirty"
            @open-file="onOpenFile"
            @navigate="onNavigate"
            @go-definition="onGoDefinition"
          />
        </div>
      </template>

      <div v-else class="cc-wsp__empty">
        <svg class="cc-i cc-i--lg" style="color: var(--text-4)"><use href="#i-folder" /></svg>
        <p class="cc-wsp__empty-title">这一栏还没有标签</p>
        <p class="cc-wsp__empty-desc">点右上角 + 打开文件树、Git 变更、终端或网页</p>
        <button class="cc-btn cc-btn--primary" @click="menuOpen = true">打开面板</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import WorkspaceTabs from './WorkspaceTabs.vue'
import WorkspaceTabView from './WorkspaceTabView.vue'
import { searchProjectDefinition } from '../api/project'
import { confirm } from '../utils/confirm'
import { toast } from '../utils/toast'
import { prompt } from '../utils/prompt'
import { describeWebUrlError, normalizeWebUrl } from '../utils/web-url'
import { hostOf, MAX_TABS, useWorkspaceStore, type PaneId, type TabKind, type WorkspacePayload } from '../store/workspace'

const props = defineProps<{
  pane: PaneId
  /** 当前 Agent 工作目录 */
  root: string
}>()

const ws = useWorkspaceStore()

/**
 * 菜单项：tree / git 是无参单例面板；
 * term 是多实例的 —— 每点一次就新开一个终端标签（会话与标签一一对应）。
 */
const MENU_ITEMS: Array<{ kind: TabKind; label: string; icon: string }> = [
  { kind: 'tree', label: '文件树', icon: 'i-folder' },
  { kind: 'git', label: 'Git 变更', icon: 'i-git' },
  { kind: 'term', label: '终端', icon: 'i-term' }
]

const menuOpen = ref(false)

const tabs = computed(() => ws.tabsOf(props.pane))
const activeId = computed(() => ws.activeOf(props.pane))

function closeMenu() {
  menuOpen.value = false
}

function onMenuPick(kind: TabKind) {
  closeMenu()
  const id = ws.openTab(kind, {}, { pane: props.pane })
  if (!id) toast.warning(`标签最多 ${MAX_TABS} 个，请先关闭几个`)
}

async function onAddWeb() {
  closeMenu()
  const input = await prompt({
    title: '打开网页',
    label: '仅支持 http / https，被站点安全头拒绝时可改用系统浏览器',
    placeholder: 'https://example.com',
    okText: '打开',
    // 非法地址直接在弹窗里拦下，不让用户白跑一趟
    validate: value => (normalizeWebUrl(value) ? '' : describeWebUrlError(value))
  })
  if (input == null) return
  const url = normalizeWebUrl(input)
  if (!url) {
    toast.error(describeWebUrlError(input))
    return
  }
  ws.openTab('web', { url, host: hostOf(url) }, { pane: props.pane })
}

async function onClose(id: string) {
  const tab = ws.tabs.find(t => t.id === id)
  if (!tab) return
  if (tab.dirty) {
    const ok = await confirm({
      title: '放弃未保存的修改？',
      content: `${tab.title} 有未保存的修改，关闭标签会丢失这些改动。`,
      okText: '关闭并丢弃',
      type: 'danger'
    })
    if (!ok) return
    ws.markDirty(id, false)
  }
  ws.closeTab(id)
}

async function onClosePane() {
  const dirty = tabs.value.filter(t => t.dirty)
  if (dirty.length) {
    const ok = await confirm({
      title: '关闭本栏全部标签？',
      content: `${dirty.length} 个标签有未保存的修改，关闭后会丢失。`,
      okText: '全部关闭',
      type: 'danger'
    })
    if (!ok) return
    dirty.forEach(t => ws.markDirty(t.id, false))
  }
  ws.closePane(props.pane)
}

function onDirty(payload: { id: string; dirty: boolean }) {
  ws.markDirty(payload.id, payload.dirty)
}

/** 文件树里点了文件：在本栏开一个 file 标签（同路径已开则直接激活） */
function onOpenFile(path: string) {
  ws.openTab('file', { path }, { pane: props.pane })
}

function onNavigate(payload: { id: string; url: string; kind: TabKind; data: WorkspacePayload }) {
  ws.updatePayload(payload.id, payload.data)
  ws.renameTab(payload.id, hostOf(payload.url) || '网页')
}

/**
 * Ctrl / ⌘ + 左键跳转定义。
 *
 * <p>就地处理而不是继续往上抛：这一层同时握着 root（接口入参）和 ws（开标签），
 * 再转一层只会让 ChatView 多一个与它无关的处理函数。</p>
 *
 * <p>「同一个文件只开一个标签」靠 ws.openTab 的去重键保证（键里不含 line）。
 * 但 openTab 命中已有标签时不会覆盖 payload，所以行号必须单独 updatePayload 写回 ——
 * 否则第二次跳到同一文件的另一行时，标签还停在上一次的行号上。</p>
 */
async function onGoDefinition(payload: { symbol: string; line: number; from: string }) {
  if (!payload.symbol) return
  try {
    // 带上点击行号：后端据此从 `receiver.method(` 反推接收者类型，
    // 不必为一个方法名扫全项目（那是上一版点一下要等好几秒的原因）
    const res = await searchProjectDefinition(props.root, payload.from, payload.symbol, payload.line || 0, 10)
    const list = res.data || []
    if (!list.length) {
      toast.warning(`没找到「${payload.symbol}」的定义`, {
        description: '文本级匹配可能漏掉生成代码或跨模块引用，换个位置再点一次试试'
      })
      return
    }
    // 后端已按 score 降序：同文件 > 同目录 > 类型定义 > 方法定义 > 实现 > XML
    /*
     * 接口的「二次点击」：
     * 后端对 interface 返回 [接口定义, 实现类1, 实现类2...]。
     *   · 第一次点（在调用方文件里）→ 落在接口定义上；
     *   · 已经在接口文件里再点同一个名字 → 自动切到实现类。
     * 这样不需要额外快捷键（IDEA 用 Ctrl+Alt+B 跳实现），连点两下就到。
     */
    const samePath = (a: string, b: string) => a.replace(/\\/g, '/') === b.replace(/\\/g, '/')
    let target = list[0]
    /*
     * 后端对 interface 返回 [接口定义, 实现类...]。
     * 如果第一条正好是当前文件（说明你已经站在接口里点了），就换到第一个「路径不同」的候选，
     * 也就是实现类 —— 否则这次跳转等于原地不动。
     * 这里不按 kind 判断：语法树索引里实现类就是普通 class，用路径差异挑更稳。
     */
    if (list.length > 1 && samePath(target.path, payload.from)) {
      const other = list.find(d => !samePath(d.path, payload.from))
      if (other) target = other
    }

    const id = ws.openTab('file', { path: target.path }, { pane: props.pane })
    if (!id) {
      toast.warning(`标签最多 ${MAX_TABS} 个，请先关闭几个`)
      return
    }
    // 带时间戳：即使跳到同一文件的同一行，revealAt 变了也会重新滚动
    // （只写 line 时值没变，编辑器那边的 watch 不触发 → 表现为「点了没反应」）
    ws.updatePayload(id, { path: target.path, line: target.line, revealAt: Date.now() })
  } catch (err) {
    toast.error('跳转失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  }
}

/** 点击面板外关闭菜单（菜单是浮层，点别处应该收起） */
function onDocClick(event: MouseEvent) {
  if (!menuOpen.value) return
  const target = event.target as Element | null
  if (target?.closest('.cc-wsp__menu') || target?.closest('.cc-wtabs__op')) return
  closeMenu()
}

/*
  ⚠️ 监听必须挂在 onMounted 而不是 setup 顶层（2026-11-16 修复脆弱写法）。

  setup 顶层直接 addEventListener 有两个隐患：
    1) SSR / 预渲染环境没有 document，会直接抛 ReferenceError；
    2) 若组件被 <KeepAlive> 包裹或将来加上 v-if 复用，setup 只在首次创建时执行一次，
       而 onBeforeUnmount 会在每次卸载时移除 —— 复用后监听就永久丢了（菜单点外面关不掉）。
  挂在 onMounted 保证「每次真正挂载都注册」，与 onBeforeUnmount 的移除严格配对。
 */
onMounted(() => document.addEventListener('click', onDocClick))
onBeforeUnmount(() => document.removeEventListener('click', onDocClick))
</script>
