<!--
  聊天页右侧抽屉 · 文件（文件树 + 文件编辑器）
  ----------------------------------------------------------------------------
  数据接缝：
    props.root        -> 当前 Agent 的工作目录（chatProjectRoot），作为默认根目录
    GET  /project/children?path=&includeFiles=true   目录懒加载
    GET  /project/read?path=                         读取文件文本
    POST /project/write { path, content }            保存

  可切换根目录（v3 补充）：
    抽屉里的文件夹不局限于 Agent 的工作目录——点顶部的路径条即可打开 DirectoryPicker，
    浏览任意本地目录（如只读的日志目录、另一个仓库）。切换只影响本面板的浏览范围，
    不改 Agent 配置；点「跟随 Agent」可退回 props.root。

  设计要点：
    1) 树是「扁平渲染 + 展开集合」而非递归组件：SFC 递归自身要写 name，
       扁平化后行高、缩进、键盘可达都更好控制；
    2) 目录内容按 path 缓存在 Map 里，折叠再展开不重复请求；
    3) 编辑区只支持文本文件；二进制/超大文件由后端 read 的返回值决定，
       读失败就在头部提示，不静默显示空白。
-->
<template>
  <!--
    tabindex="0" 是为了接键盘快捷键（Ctrl+C / Ctrl+V / Delete / F2）。
    必须让树自己能聚焦：如果在 document 上全局监听，用户在聊天输入框里按 Ctrl+C
    也会被当成「复制文件」。聚焦隔离是这里唯一可靠的做法。
  -->
  <div
    ref="treeRootRef"
    class="cc-ftree"
    tabindex="0"
    @keydown="onTreeKeydown"
  >
    <div class="cc-ftree__bar">
      <!-- 路径条本身就是「切换目录」入口：点击打开目录选择器 -->
      <button
        class="cc-ftree__root is-btn"
        :title="localRoot ? `${localRoot}（点击切换目录）` : '点击选择要浏览的目录'"
        @click="pickerOpen = true"
      >
        <svg class="cc-i cc-i--sm cc-ftree__root-icon"><use href="#i-folder" /></svg>
        <span class="cc-ftree__root-text">{{ localRoot || '选择目录' }}</span>
      </button>
      <button
        v-if="!isAgentRoot"
        class="cc-ftree__follow"
        title="回到当前 Agent 的工作目录"
        @click="followAgentRoot"
      >
        跟随 Agent
      </button>
      <!--
        新建入口放在工具栏上（不只藏在右键菜单里）：
        用户第一次用这个面板时不会想到「右键试试」，工具栏上的按钮是唯一可见的发现路径。
        作用目标是「选中的目录」，没有选中或选中的是文件时落到当前浏览根。
      -->
      <button class="cc-icon-btn cc-icon-btn--sm" title="新建文件" @click="askNewFileHere">
        <svg class="cc-i cc-i--sm"><use href="#i-file" /></svg>
      </button>
      <button class="cc-icon-btn cc-icon-btn--sm" title="新建文件夹" @click="askNewFolderHere">
        <svg class="cc-i cc-i--sm"><use href="#i-folder" /></svg>
      </button>
      <button class="cc-icon-btn cc-icon-btn--sm" title="刷新文件树" @click="refresh">
        <svg class="cc-i cc-i--sm"><use href="#i-refresh" /></svg>
      </button>
    </div>

    <!--
      搜索行：树是「按目录懒加载」的，只有已展开的部分在内存里，
      本地过滤必然漏（深层文件搜不到），所以走 /project/search 全量搜索。
      输入即搜（250ms 防抖），命中后点击结果 → 打开文件（与文件树点击同一条链路）。
    -->
    <div class="cc-ftree__search">
      <svg class="cc-i cc-i--sm cc-ftree__search-icon"><use href="#i-search" /></svg>
      <input
        ref="searchInput"
        v-model="keyword"
        class="cc-ftree__search-input"
        type="text"
        placeholder="搜索文件…（Esc 清空）"
        spellcheck="false"
        @keydown.esc.prevent="clearSearch"
      />
      <button v-if="keyword" class="cc-icon-btn cc-icon-btn--sm" title="清空搜索（Esc）" @click="clearSearch">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div v-if="!localRoot" class="cc-ftree__state">还没有选择目录，点上方路径条挑一个要浏览的目录</div>
    <div v-else-if="error" class="cc-ftree__state is-error">{{ error }}</div>

    <!-- 搜索结果：命中列表（文件名 + 所在目录），点击直接打开 -->
    <div v-else-if="searching" class="cc-ftree__list is-search">
      <div v-if="searchLoading" class="cc-ftree__state">搜索中…</div>
      <div v-else-if="searchError" class="cc-ftree__state is-error">{{ searchError }}</div>
      <template v-else-if="searchResults.length">
        <div
          v-for="hit in searchResults"
          :key="hit"
          class="cc-tree__row cc-tree__row--search"
          :title="hit"
          @click="onSearchPick(hit)"
        >
          <svg class="cc-i cc-i--sm cc-ftree__caret is-hidden"><use href="#i-chev" /></svg>
          <svg class="cc-i cc-i--sm" style="color: var(--text-4)"><use href="#i-file" /></svg>
          <span class="cc-ftree__name">{{ hitName(hit) }}</span>
          <span class="cc-ftree__dir">{{ hitDir(hit) }}</span>
        </div>
        <div class="cc-ftree__search-foot">共 {{ searchResults.length }} 个结果（最多 100 个）</div>
      </template>
      <div v-else class="cc-ftree__state">没有匹配的文件</div>
    </div>

    <template v-else>
      <div class="cc-ftree__list" :class="{ 'is-editing': activeFile && !externalOpen }">
        <div
          v-for="row in rows"
          :key="row.path"
          class="cc-tree__row"
          :class="{
            'is-active': row.path === activeFile,
            'is-drop-target': dropTarget === row.path,
            'is-selected': selectedRow?.path === row.path
          }"
          :style="rowStyle(row)"
          :title="row.path"
          draggable="true"
          @click="onRowClick(row)"
          @contextmenu.prevent="openMenu(row, $event)"
          @dragstart="onDragStart(row, $event)"
          @dragover="onDragOverRow(row, $event)"
          @dragleave="onDragLeaveRow(row)"
          @drop.prevent="onDropRow(row, $event)"
          @dragend="onDragEnd"
        >
          <svg v-if="row.directory" class="cc-i cc-i--sm cc-ftree__caret" :class="{ 'is-open': row.expanded }">
            <use href="#i-chev" />
          </svg>
          <svg v-else class="cc-i cc-i--sm cc-ftree__caret is-hidden"><use href="#i-chev" /></svg>
          <!--
            图标：文件夹用 sprite；文件按扩展名显示彩色徽章，未知类型回退通用文件图标。
            换掉原来「所有文件同一个灰图标」的做法——那是文件树「看不出层次」的主因。
          -->
          <svg v-if="row.directory" class="cc-i cc-i--sm" style="color: var(--warn)">
            <use href="#i-folder" />
          </svg>
          <span
            v-else-if="fileBadgeOf(row.name)"
            class="cc-ftree__badge"
            :style="{ background: fileBadgeOf(row.name)!.color }"
            aria-hidden="true"
          >{{ fileBadgeOf(row.name)!.label }}</span>
          <svg v-else class="cc-i cc-i--sm" style="color: var(--text-4)">
            <use href="#i-file" />
          </svg>
          <span class="cc-ftree__name">{{ row.name }}</span>
        </div>
        <div v-if="loading" class="cc-ftree__state">加载中…</div>
        <div v-else-if="!rows.length" class="cc-ftree__state">该目录为空</div>
      </div>

      <div v-if="activeFile && !externalOpen" class="cc-ftree__editor">
        <div v-if="fileLoading" class="cc-ftree__state">读取中…</div>
        <div v-else-if="fileError" class="cc-ftree__state is-error">{{ fileError }}</div>
        <CodeEditor
          v-else
          v-model="fileContent"
          :path="activeFile"
          :original="fileOriginal"
          :saving="saving"
          show-close
          @save="save"
          @close="tryCloseEditor"
        />
      </div>
    </template>

    <!--
      右键菜单。
      Teleport 到 body 是为了不被文件树的 overflow 裁掉（树是滚动容器），
      坐标用 position:fixed 直接取自鼠标位置。
    -->
    <Teleport to="body">
      <div
        v-if="menu.open"
        class="cc-ftree__menu"
        :style="{ left: menu.x + 'px', top: menu.y + 'px' }"
        @mousedown.stop
        @click.stop
        @contextmenu.prevent
      >
        <button class="cc-ftree__menu-item" @click="doCopy">复制</button>
        <button class="cc-ftree__menu-item" @click="doCut">剪切</button>
        <button
          v-if="clipboard"
          class="cc-ftree__menu-item"
          @click="doPaste"
        >粘贴{{ menu.row?.directory ? '到此处' : '到此目录' }}</button>
        <button
          v-if="menu.row?.directory"
          class="cc-ftree__menu-item"
          @click="askNewFile"
        >新建文件</button>
        <button
          v-if="menu.row?.directory"
          class="cc-ftree__menu-item"
          @click="askNewFolder"
        >新建文件夹</button>
        <button
          v-if="menu.row && !menu.row.directory && !externalOpen"
          class="cc-ftree__menu-item"
          @click="openRowInTab"
        >在标签中打开</button>
        <button class="cc-ftree__menu-item" @click="askRename">重命名</button>
        <button class="cc-ftree__menu-item is-danger" @click="doDelete">删除（可撤销）</button>
        <button
          v-if="undoStack.length"
          class="cc-ftree__menu-item"
          @click="doUndoDelete"
        >撤销删除（Ctrl+Z）</button>
        <p class="cc-ftree__menu-hint">拖文件到目录上可移动；按住 Alt 拖出到系统</p>
      </div>
    </Teleport>

    <!-- 重命名 / 新建文件夹的输入浮层（Electron 里 window.prompt 不可用，只能自绘） -->
    <Teleport to="body">
      <div v-if="promptState.open" class="cc-ftree__mask" @click.self="closePrompt">
        <div class="cc-ftree__dialog">
          <p class="cc-ftree__dialog-title">{{ promptState.title }}</p>
          <input
            ref="promptInput"
            v-model="promptState.value"
            class="cc-ftree__dialog-input"
            spellcheck="false"
            @keydown.enter.prevent="confirmPrompt"
            @keydown.esc.prevent="closePrompt"
          />
          <div class="cc-ftree__dialog-actions">
            <button class="cc-btn cc-btn--ghost" @click="closePrompt">取消</button>
            <button class="cc-btn" :disabled="!promptState.value.trim()" @click="confirmPrompt">确定</button>
          </div>
        </div>
      </div>
    </Teleport>

    <DirectoryPicker
      v-model:open="pickerOpen"
      title="选择浏览的目录"
      :initial-path="localRoot"
      @pick="onPickRoot"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, inject, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import {
  getDirChildren,
  readProjectFile,
  searchProjectFiles,
  writeProjectFile,
  type DirectoryEntry
} from '../api/project'
import { absolutizePath, baseNameOf } from '../utils/file-path'
import { fileBadgeOf } from '../utils/file-icon'
import { toast } from '../utils/toast'
import { confirm } from '../utils/confirm'
import { fsOperation, type FsAction, type FsPayload } from '../api/project'
import DirectoryPicker from './DirectoryPicker.vue'
/**
 * 异步加载：与 WorkspaceFileView 同理，把 CodeMirror 6 移出首屏主 chunk。
 * 文件树本身在首屏（侧栏），但它内嵌的编辑器只有点开文件才用得上。
 */
const CodeEditor = defineAsyncComponent(() => import('./CodeEditor.vue'))

/**
 * 行的内联样式：左侧缩进 + 把层级交给 CSS。
 *
 * <p>为什么要把 level 传成 CSS 变量：缩进引导线要「每层一条竖线」，
 * 线的条数必须等于层级。CSS 自己拿不到 level，只能由模板传进去，
 * 然后按 `width = depth × 14px` 限制渐变重复的次数（见 .cc-tree__row::before）。</p>
 */
function rowStyle(row: { level: number }): Record<string, string> {
  return {
    paddingLeft: `${6 + row.level * 14}px`,
    '--depth': String(row.level)
  }
}

const props = withDefaults(
  defineProps<{
    root?: string
    /**
     * 外部打开模式（P4 多标签用）：点文件时不就地打开编辑器，
     * 而是 emit('open-file') 交给父级开一个新标签。此时本组件退化为纯导航树。
     */
    externalOpen?: boolean
  }>(),
  { root: '', externalOpen: false }
)

const emit = defineEmits<{ (e: 'open-file', path: string): void }>()

/* ==================== 文件操作：右键菜单 + 拖拽 ==================== */
/*
 * 这一整块的定位：文件树从「只能看」变成「能管」。
 *
 * 四个方向的交互，实现难度差别很大，代码里都标了原因：
 *   1. 树内复制/剪切/粘贴   —— 纯前端状态 + 后端 fs 接口，最简单；
 *   2. 树内拖拽移动         —— 拖拽事件 + 后端 move；
 *   3. 从系统拖入           —— 需要 Electron webUtils 拿真实路径（浏览器拿不到）；
 *   4. 拖出到系统           —— 需要主进程 webContents.startDrag（浏览器做不到）。
 *
 * 剪贴板不碰系统剪贴板：浏览器无法把「一个文件」放进系统剪贴板（只能放文本）。
 * 所以这里用组件内状态记路径，跨应用粘贴由「拖出」承担。
 */

/**
 * 树节点类型别名。
 *
 * <p>直接复用组件内部的 {@code TreeRow}，不再单独声明一份结构——两份形状一旦漂移
 * （比如 TreeRow 改了字段名），类型检查会在这边静默通过，运行时才崩。</p>
 */
type FsRow = TreeRow

/**
 * preload 注入的桌面文件能力（浏览器环境返回 undefined）。
 *
 * <p>类型断言写法沿用项目惯例（见 {@code utils/shell.ts}）：不随手写 {@code (window as any)}，
 * 因为 IPC 通道名与参数是主进程的契约，在这里写清形状，改错时能被类型检查立刻拦住。</p>
 */
function desktopFs():
  | { startDrag?: (p: string) => void; getPathForFile?: (f: File) => string }
  | undefined {
  if (typeof window === 'undefined') return undefined
  return (
    window as unknown as {
      electronAPI?: { startDrag?: (p: string) => void; getPathForFile?: (f: File) => string }
    }
  ).electronAPI
}

/** 剪贴板：记路径 + 是复制还是剪切 */
const clipboard = ref<{ path: string; name: string; cut: boolean } | null>(null)

/** 撤销栈上限：够覆盖「手滑连删几个」的场景，又不至于无限涨 */
const MAX_UNDO = 20

/**
 * 撤销栈：本次打开面板后删除过的条目。
 *
 * <p><b>为什么用栈而不是只记最后一个</b>：用户删错三个文件会连按三次 Ctrl+Z，
 * 只记最后一个等于后两次白按。</p>
 *
 * <p><b>为什么只放内存</b>：删除本身已经落盘到 {@code .codecraft/trash/} 了，
 * 栈只是「这一会儿删了哪些」的快捷入口。关掉面板再打开，栈清空，
 * 但文件仍在回收站里，并没有丢。</p>
 */
const undoStack = ref<Array<{ trashId: string; name: string; path: string }>>([])
/** 当前拖拽经过的目录（用于高亮落点） */
const dropTarget = ref('')
/** 树内拖拽的源路径 */
const dragSource = ref('')

const menu = reactive<{ open: boolean; x: number; y: number; row: FsRow | null }>({
  open: false,
  x: 0,
  y: 0,
  row: null
})

/** 输入浮层（重命名 / 新建文件夹）。Electron 禁用了 window.prompt，只能自绘 */
const promptState = reactive<{
  open: boolean
  title: string
  value: string
  action: 'rename' | 'mkdir' | 'touch' | ''
  /*
   * 只声明用得到的字段，不直接用 FsRow(=TreeRow)：
   * 工具栏的「新建」需要一个「当前浏览根」的虚拟目标，它没有 level / expanded 这些树行专有字段。
   * 结构类型让真实的 TreeRow 依然能直接赋进来。
   */
  target: { path: string; name: string; directory: boolean } | null
}>({ open: false, title: '', value: '', action: '', target: null })
const promptInput = ref<HTMLInputElement | null>(null)

/** 树容器：键盘快捷键要先把焦点放进来，否则 keydown 根本不会到树上 */
const treeRootRef = ref<HTMLElement | null>(null)
/** 键盘操作的目标行（点击 / 右键 / 方向键都会更新它） */
const selectedRow = ref<FsRow | null>(null)

/**
 * 把焦点交给文件树。
 *
 * <p>行本身不是可聚焦元素，所以点击时必须手动 focus 容器——
 * 否则用户点完一行直接按 Ctrl+C，事件会落到 body 上，快捷键静默失效。</p>
 */
function focusTree() {
  treeRootRef.value?.focus()
}

// ---------------- 右键菜单 ----------------

function openMenu(row: FsRow, ev: MouseEvent) {
  menu.open = true
  menu.row = row
  // 右键同时选中：让「菜单操作」和「键盘操作」始终指向同一行
  selectedRow.value = row
  // 靠近右下角时往回挪，避免菜单出屏
  menu.x = Math.min(ev.clientX, window.innerWidth - 180)
  menu.y = Math.min(ev.clientY, window.innerHeight - 220)
}

function closeMenu() {
  menu.open = false
  menu.row = null
}

/** 任意点击 / 滚动 / Esc 收起菜单 */
function onGlobalPointerDown() {
  if (menu.open) closeMenu()
}

onMounted(() => {
  document.addEventListener('mousedown', onGlobalPointerDown)
  document.addEventListener('scroll', onGlobalPointerDown, true)
  document.addEventListener('keydown', onMenuEsc)
})
onBeforeUnmount(() => {
  document.removeEventListener('mousedown', onGlobalPointerDown)
  document.removeEventListener('scroll', onGlobalPointerDown, true)
  document.removeEventListener('keydown', onMenuEsc)
})

function onMenuEsc(ev: KeyboardEvent) {
  if (ev.key === 'Escape') closeMenu()
}

// ---------------- 统一调用后端 ----------------

/*
 * 动作类型直接复用 api 层导出的 FsAction，不在组件里另抄一份：
 * 抄一份的下场就是这次 —— 后端加了 restore，本地那份没跟上，
 * 编译期才发现「'restore' 不能赋给 FsAction」。
 */

/**
 * 执行一次操作，返回结果但<b>不弹提示、不刷新树</b>。
 *
 * <p>与 {@link runFs} 拆开的原因是批量场景：一次拖入 10 个文件时，
 * 逐个 toast + 逐个 refresh 会连弹 10 条提示、把树刷 10 遍（每次都重新拉目录，明显卡顿）。
 * 批量入口自己聚合结果与错误，单次入口用 runFs 这个便利封装。</p>
 */
async function execFs(
  action: FsAction,
  payload: Omit<FsPayload, 'root'>
): Promise<{ ok: boolean; error?: string; data?: Record<string, string> | null }> {
  const root = localRoot.value
  if (!root) return { ok: false, error: '未设置工作目录' }
  try {
    const res = await fsOperation(action, { root, ...payload })
    if (res.code !== 200) return { ok: false, error: res.message || '操作失败' }
    return { ok: true, data: res.data ?? null }
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : '请稍后重试' }
  }
}

/**
 * 执行一次操作 + 成功提示 + 刷新树（单次操作的便利封装）。
 *
 * <p>失败时把后端 message 透出（例如「目标已存在同名文件」「路径超出工作目录范围」）——
 * 统一显示成「操作失败」会让用户完全不知道该怎么办。</p>
 */
async function runFs(
  action: FsAction,
  payload: Omit<FsPayload, 'root'>,
  okText: string
): Promise<boolean> {
  const res = await execFs(action, payload)
  if (!res.ok) {
    toast.error('操作失败', { description: res.error })
    return false
  }
  toast.success(okText)
  await refresh()
  return true
}

// ---------------- 复制 / 剪切 / 粘贴 ----------------

/** 复制一个节点（菜单与 Ctrl+C 共用） */
function copyRow(row: FsRow) {
  clipboard.value = { path: row.path, name: row.name, cut: false }
  toast.success('已复制', { description: `${row.name}（Ctrl+V 或右键「粘贴到此处」）` })
}

/** 剪切一个节点（菜单与 Ctrl+X 共用） */
function cutRow(row: FsRow) {
  clipboard.value = { path: row.path, name: row.name, cut: true }
  toast.success('已剪切', { description: `${row.name}（Ctrl+V 或右键「粘贴到此处」）` })
}

/** 取父目录（Windows 下 C:\a 的父目录是 C:\，不能返回 C:） */
function parentDirOf(p: string): string {
  const i = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'))
  if (i <= 0) return p
  const parent = p.slice(0, i)
  return /^[A-Za-z]:$/.test(parent) ? parent + '\\' : parent
}

/** 路径最后一段的名字 */
function lastSegment(p: string): string {
  return p.split(/[\\/]/).filter(Boolean).pop() || p
}

/**
 * 把剪贴板内容粘贴到目标节点。
 *
 * <p>目标是目录 → 放进目录；目标是文件 → 放进它所在的目录。
 * 用户在某个文件上按 Ctrl+V，期待的是「放到这个文件旁边」，而不是什么也不发生。</p>
 */
async function pasteInto(row: FsRow) {
  const clip = clipboard.value
  if (!clip) {
    toast.error('剪贴板为空', { description: '先用 Ctrl+C 或右键「复制」选一个文件' })
    return
  }
  const targetDir = row.directory ? row.path : parentDirOf(row.path)
  const targetName = row.directory ? row.name : lastSegment(targetDir)
  if (clip.cut) {
    const ok = await runFs('move', { source: clip.path, targetDir }, `已移动到 ${targetName}`)
    if (ok) clipboard.value = null
  } else {
    await runFs('copy', { source: clip.path, targetDir }, `已复制到 ${targetName}`)
  }
}

/* 菜单入口：从 menu.row 取目标，再转交给上面的 row 版本 */
function doCopy() {
  const row = menu.row
  closeMenu()
  if (row) copyRow(row)
}

function doCut() {
  const row = menu.row
  closeMenu()
  if (row) cutRow(row)
}

function doPaste() {
  const row = menu.row
  closeMenu()
  if (row) void pasteInto(row)
}

// ---------------- 重命名 / 新建文件夹 / 删除 ----------------

/** 新建操作的落地目录：选中目录就用它，否则落到当前浏览根 */
function createTargetDir(): { path: string; name: string; directory: boolean } | null {
  const sel = selectedRow.value
  if (sel?.directory) return sel
  /*
   * 选中的是文件 → 建在它所在的目录。
   * 必须和 pasteInto 的规则一致：那边对文件目标也是「放到它旁边」。
   * 两处不一致会让用户遇到「粘贴在文件旁、新建却跑到根目录」的莫名跳跃。
   */
  if (sel) {
    const dir = parentDirOf(sel.path)
    return { path: dir, name: lastSegment(dir), directory: true }
  }
  const root = localRoot.value
  if (!root) return null
  // 虚拟目录行：新建只需要 path（写在哪）与 name（提示文案），不需要 level / expanded
  return { path: root, name: lastSegment(root), directory: true }
}

/** 工具栏「新建文件」 */
function askNewFileHere() {
  const dir = createTargetDir()
  if (!dir) {
    toast.error('无法新建', { description: '请先选择一个工作目录' })
    return
  }
  promptState.open = true
  promptState.title = `在「${dir.name}」下新建文件`
  promptState.value = ''
  promptState.action = 'touch'
  promptState.target = dir
  void nextTick(() => promptInput.value?.focus())
}

/** 工具栏「新建文件夹」 */
function askNewFolderHere() {
  const dir = createTargetDir()
  if (!dir) {
    toast.error('无法新建', { description: '请先选择一个工作目录' })
    return
  }
  promptState.open = true
  promptState.title = `在「${dir.name}」下新建文件夹`
  promptState.value = ''
  promptState.action = 'mkdir'
  promptState.target = dir
  void nextTick(() => promptInput.value?.focus())
}

function askRename() {
  const row = menu.row
  closeMenu()
  if (!row) return
  promptState.open = true
  promptState.title = `重命名「${row.name}」`
  promptState.value = row.name
  promptState.action = 'rename'
  promptState.target = row
  void nextTick(() => {
    promptInput.value?.focus()
    promptInput.value?.select()
  })
}

function askNewFile() {
  const row = menu.row
  closeMenu()
  if (!row) return
  promptState.open = true
  promptState.title = `在「${row.name}」下新建文件`
  promptState.value = ''
  promptState.action = 'touch'
  promptState.target = row
  void nextTick(() => promptInput.value?.focus())
}

function askNewFolder() {
  const row = menu.row
  closeMenu()
  if (!row) return
  promptState.open = true
  promptState.title = `在「${row.name}」下新建文件夹`
  promptState.value = ''
  promptState.action = 'mkdir'
  promptState.target = row
  void nextTick(() => promptInput.value?.focus())
}

function closePrompt() {
  promptState.open = false
  promptState.action = ''
  promptState.target = null
  promptState.value = ''
}

async function confirmPrompt() {
  const name = promptState.value.trim()
  const target = promptState.target
  const action = promptState.action
  if (!name || !target) return
  closePrompt()
  if (action === 'rename') {
    await runFs('rename', { source: target.path, newName: name }, `已重命名为 ${name}`)
  } else if (action === 'mkdir') {
    await runFs('mkdir', { targetDir: target.path, newName: name }, `已新建文件夹 ${name}`)
  } else if (action === 'touch') {
    await runFs('touch', { targetDir: target.path, newName: name }, `已新建文件 ${name}`)
  }
}

async function doDelete() {
  const row = menu.row
  closeMenu()
  if (!row) return
  // 用原生 confirm：Electron 只禁用 prompt，confirm 仍可用且无额外依赖
  const ok = window.confirm(
    row.directory
      ? `确定删除目录「${row.name}」及其全部内容？（会移入回收站，可用 Ctrl+Z 撤销）`
      : `确定删除「${row.name}」？（会移入回收站，可用 Ctrl+Z 撤销）`
  )
  if (!ok) return
  const res = await execFs('delete', { source: row.path })
  if (!res.ok) {
    toast.error('删除失败', { description: res.error })
    return
  }
  // 记进撤销栈：后端把内容搬进了 .codecraft/trash/，trashId 就是取回它的钥匙
  const trashId = res.data?.trashId
  if (trashId) {
    undoStack.value.push({ trashId, name: row.name, path: row.path })
    if (undoStack.value.length > MAX_UNDO) undoStack.value.shift()
  }
  await refresh()
  toast.success(`已移入回收站：${row.name}`, { description: 'Ctrl+Z 可撤销' })
  // 删掉的正是当前选中行 → 清掉，否则后续 Ctrl+C 会作用在一个已不存在的路径上
  if (selectedRow.value?.path === row.path) selectedRow.value = null
  // 焦点还给树：菜单关掉后焦点会落回 body，此时按 Ctrl+Z 根本收不到 keydown
  focusTree()
}

/**
 * 撤销最近一次删除（Ctrl+Z）。
 *
 * <p>从栈顶取一条，让后端把它从 {@code .codecraft/trash/} 搬回原路径。
 * 恢复失败时把条目塞回栈里——失败通常是「原位置已被别的文件占用」，
 * 用户腾出位置后应该还能再试一次。</p>
 */
async function undoDelete() {
  const top = undoStack.value.pop()
  if (!top) {
    toast.error('没有可撤销的删除', { description: '只能撤销本次打开文件面板之后的删除' })
    return
  }
  const res = await execFs('restore', { trashId: top.trashId })
  if (!res.ok) {
    undoStack.value.push(top)
    toast.error('撤销失败', { description: res.error })
    return
  }
  await refresh()
  toast.success(`已恢复：${top.name}`)
  // 保持焦点在树上：用户连续按 Ctrl+Z 撤销多个时，第二次的 keydown 才不会丢
  focusTree()
}

/** 菜单：在标签中打开（抽屉 → 标签；标签模式下本组件已是导航树，不需要这一项） */
function openRowInTab() {
  const row = menu.row
  closeMenu()
  if (row && !row.directory) emit('open-file', row.path)
}

/** 菜单入口：撤销删除（与 Ctrl+Z 同一条路径，保证两种入口行为一致） */
function doUndoDelete() {
  closeMenu()
  void undoDelete()
}

// ---------------- 键盘快捷键 ----------------

/**
 * 文件树的键盘操作：Ctrl+C / Ctrl+X / Ctrl+V / Delete / F2。
 *
 * <p>三个必须注意的点：</p>
 * <ol>
 *   <li><b>焦点隔离</b>：只在树自己聚焦时响应。若挂全局监听，用户在聊天输入框按 Ctrl+C
 *       也会被当成「复制文件」——这类干扰最难排查，因为「有时好有时不好」。</li>
 *   <li><b>跳过输入控件</b>：搜索框就在这个容器内部，它的 keydown 会冒泡上来，
 *       必须在 INPUT / TEXTAREA / contentEditable 上放行，否则搜索框里没法粘贴。</li>
 *   <li><b>Ctrl+C 也拦截</b>：不拦截的话系统会同时把「当前选中文本」复制进系统剪贴板，
 *       同一个手势产生两种语义，用户下次粘贴会得到一段莫名文本。</li>
 * </ol>
 */
function onTreeKeydown(ev: KeyboardEvent) {
  const el = ev.target as HTMLElement | null
  const tag = el?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || el?.isContentEditable) return

  const mod = ev.ctrlKey || ev.metaKey
  const key = ev.key.toLowerCase()

  /*
   * Ctrl+Z 必须放在「必须有选中行」的检查之前。
   * 撤销的对象是「最近删掉的那个」，与当前选中哪一行无关——
   * 删完之后通常什么都没选中（选中行已被清空），放在后面就会静默失效。
   */
  if (mod && key === 'z') {
    ev.preventDefault()
    void undoDelete()
    return
  }

  const row = selectedRow.value
  if (!row) return

  if (mod && key === 'c') {
    ev.preventDefault()
    copyRow(row)
    return
  }
  if (mod && key === 'x') {
    ev.preventDefault()
    cutRow(row)
    return
  }
  if (mod && key === 'v') {
    ev.preventDefault()
    void pasteInto(row)
    return
  }
  if (ev.key === 'Delete') {
    ev.preventDefault()
    // 复用菜单那套函数：临时把目标塞进 menu.row，它们内部都是「先读 row 再 closeMenu」
    menu.row = row
    void doDelete()
    return
  }
  if (ev.key === 'F2') {
    ev.preventDefault()
    menu.row = row
    askRename()
  }
}

// ---------------- 拖拽 ----------------

function onDragStart(row: FsRow, ev: DragEvent) {
  dragSource.value = row.path
  if (ev.dataTransfer) {
    ev.dataTransfer.effectAllowed = 'copyMove'
    // 自定义 MIME 供树内识别；text/plain 让浏览器认为这是一次合法拖拽
    ev.dataTransfer.setData('application/x-cc-tree', row.path)
    ev.dataTransfer.setData('text/plain', row.path)
  }
  /*
   * 拖出到系统只在「按住 Alt」时启动。
   *
   * 为什么不能默认就调：Electron 的 webContents.startDrag 会直接接管，
   * 启动一次原生拖拽 —— 之后 DOM 的 dragover / drop 序列不会再派发，
   * 于是「拖到另一个目录」这个最常用的操作会变成「拖出到桌面」，且移动永远不生效。
   *
   * 用修饰键把两种拖拽分开：默认树内移动，Alt 才是拖出。
   * （title 与菜单里都有提示，避免用户不知道这个按键。）
   */
  if (!row.directory && ev.altKey) {
    desktopFs()?.startDrag?.(row.path)
  }
}

function onDragOverRow(row: FsRow, ev: DragEvent) {
  if (!row.directory) return                 // 文件不能作为落点
  if (dragSource.value && row.path === dragSource.value) return
  // 必须 preventDefault，否则浏览器不会把这里当成可放置区域
  ev.preventDefault()
  if (ev.dataTransfer) {
    ev.dataTransfer.dropEffect = dragSource.value ? 'move' : 'copy'
  }
  dropTarget.value = row.path
}

function onDragLeaveRow(row: FsRow) {
  if (dropTarget.value === row.path) dropTarget.value = ''
}

async function onDropRow(row: FsRow, ev: DragEvent) {
  dropTarget.value = ''
  if (!row.directory) return

  // ① 树内拖拽 → 移动
  const inner = ev.dataTransfer?.getData('application/x-cc-tree') || dragSource.value
  dragSource.value = ''
  if (inner) {
    if (inner === row.path) return
    await runFs('move', { source: inner, targetDir: row.path }, `已移动到 ${row.name}`)
    return
  }

  // ② 从系统拖入 → 复制进目标目录
  const files = Array.from(ev.dataTransfer?.files ?? [])
  if (!files.length) return
  const paths = files
    .map(f => desktopFs()?.getPathForFile?.(f) || '')
    .filter(Boolean)
  if (!paths.length) {
    toast.error('无法获取文件路径', {
      description: '浏览器环境拿不到本地路径，拖入文件请在桌面客户端中使用'
    })
    return
  }

  // 批量复制：只弹一次提示、只刷新一次树。
  // 逐个 runFs 的话拖 10 个文件会连弹 10 条 toast、把目录重新拉 10 遍。
  let okCount = 0
  const failed: string[] = []
  for (const p of paths) {
    const name = p.split(/[\\/]/).pop() || p
    const res = await execFs('copy', { source: p, targetDir: row.path })
    if (res.ok) okCount++
    else failed.push(`${name}（${res.error}）`)
  }
  if (okCount > 0) {
    await refresh()
    toast.success(`已复制 ${okCount} 个文件到 ${row.name}`)
  }
  if (failed.length) {
    toast.error(`${failed.length} 个文件复制失败`, { description: failed.join('；') })
  }
}

function onDragEnd() {
  dragSource.value = ''
  dropTarget.value = ''
}

/**
 * 上层（App.vue）注入的「把目录应用为会话 / Agent 工作目录」回调。
 *
 * <p>本组件只管浏览：切完目录后把选择交给上层决定（上层会弹确认框，让用户选
 * 「设为工作目录」或「仅浏览」）。没有上层 provide（组件独立使用）时拿不到，
 * 自动退化为「只切本面板浏览范围」的旧行为。</p>
 */
const applyWorkDir = inject<((path: string) => Promise<boolean>) | null>('ccApplyWorkDir', null)

interface TreeRow extends DirectoryEntry {
  level: number
  expanded: boolean
}

/** 当前浏览的根目录：默认跟随 Agent 工作目录，用户可在面板内改成任意目录 */
const localRoot = ref(props.root)
const pickerOpen = ref(false)
/** 是否仍跟随 Agent 工作目录（用于决定要不要显示「跟随 Agent」按钮） */
const isAgentRoot = computed(() => !localRoot.value || localRoot.value === props.root)

const rows = ref<TreeRow[]>([])
const loading = ref(false)
const error = ref('')
/** 目录内容缓存：key = 目录绝对路径 */
const childrenCache = new Map<string, DirectoryEntry[]>()
/** 当前展开的目录路径集合 */
const expanded = ref(new Set<string>())

/* ============================ 文件搜索 ============================ */
/*
  为什么不用「本地过滤已加载的 rows」：
    树是按目录懒加载的（点开一层拉一层），rows 里只有已展开的目录内容，
    用户搜一个没展开过的深层文件永远搜不到 —— 搜索框会变成「有时灵有时不灵」。
    所以直接走后端 /project/search 全量扫描（跳过 .git / node_modules / target）。
*/

/** 搜索关键字：trim 后非空即切到「结果视图」 */
const keyword = ref('')
const searchInput = ref<HTMLInputElement | null>(null)
const searchLoading = ref(false)
const searchError = ref('')
const searchResults = ref<string[]>([])
/** 请求序号：快速输入时旧响应可能后到，用它丢弃过期结果 */
let searchSeq = 0
/** 防抖定时器（输入每变一次都重新计时） */
let searchTimer = 0

const searching = computed(() => keyword.value.trim().length > 0)

/** 命中的文件名（结果行的主文本） */
function hitName(path: string): string {
  return baseNameOf(path)
}

/** 命中文件所在目录（结果行的次要文本；根目录下的文件返回空串） */
function hitDir(path: string): string {
  const normalized = path.replace(/\\/g, '/')
  const idx = normalized.lastIndexOf('/')
  return idx > 0 ? normalized.slice(0, idx) : ''
}

async function runSearch(kw: string) {
  if (!localRoot.value) {
    searchResults.value = []
    searchError.value = '还没有选择目录'
    return
  }
  const seq = ++searchSeq
  searchLoading.value = true
  searchError.value = ''
  try {
    const res = await searchProjectFiles(localRoot.value, kw, 100)
    if (seq !== searchSeq) return
    searchResults.value = (res?.data || []).filter((p): p is string => typeof p === 'string' && !!p)
  } catch (err) {
    if (seq !== searchSeq) return
    searchResults.value = []
    searchError.value = err instanceof Error ? err.message : '搜索失败'
  } finally {
    if (seq === searchSeq) searchLoading.value = false
  }
}

/** 清空搜索并回到文件树视图（不主动聚焦，供切目录等被动场景使用） */
function resetSearch() {
  if (searchTimer) window.clearTimeout(searchTimer)
  keyword.value = ''
  searchResults.value = []
  searchError.value = ''
  searchLoading.value = false
  searchSeq++
}

/** 用户主动清空（Esc / 点 ×）：清空后把焦点留在输入框，方便重新输入 */
function clearSearch() {
  resetSearch()
  searchInput.value?.focus()
}

/** 搜索结果点击：与树里点文件走同一条打开链路（相对路径先补成绝对路径） */
function onSearchPick(hit: string) {
  const target = absolutizePath(hit, localRoot.value)
  /*
    选中即完成：先清空搜索再打开。
    否则搜索视图会一直盖着文件树，而「就地编辑」模式下编辑器也被搜索分支挡住 ——
    表现为「点了结果却什么都没看到」。
  */
  resetSearch()
  if (props.externalOpen) {
    emit('open-file', target)
    return
  }
  void openFile(target)
}

watch(keyword, () => {
  const kw = keyword.value.trim()
  if (searchTimer) window.clearTimeout(searchTimer)
  if (!kw) {
    searchResults.value = []
    searchError.value = ''
    searchLoading.value = false
    searchSeq++
    return
  }
  searchTimer = window.setTimeout(() => void runSearch(kw), 250)
})

onBeforeUnmount(() => {
  if (searchTimer) window.clearTimeout(searchTimer)
  searchSeq++
})

const activeFile = ref('')
const fileContent = ref('')
/** 读取到的原始内容：与 fileContent 不一致即「未保存」（旧版用一个布尔 ref，切文件后容易漏重置） */
const fileOriginal = ref('')
const fileLoading = ref(false)
const fileError = ref('')
const saving = ref(false)
/** 未保存判定：内容比较，编辑器内部也用它点亮「未保存」徽章 */
const dirty = computed(() => fileContent.value !== fileOriginal.value)

/** 目录内容：命中缓存直接返回，否则请求一次并写入缓存 */
async function loadChildren(path: string): Promise<DirectoryEntry[]> {
  const cached = childrenCache.get(path)
  if (cached) return cached
  const res = await getDirChildren(path, true)
  const list = res.data ?? []
  childrenCache.set(path, list)
  return list
}

/** 按当前展开集合重建扁平行列表 */
async function rebuild() {
  if (!localRoot.value) {
    rows.value = []
    return
  }
  loading.value = true
  error.value = ''
  try {
    const out: TreeRow[] = []
    const walk = async (path: string, level: number) => {
      const list = await loadChildren(path)
      for (const entry of list) {
        const isExpanded = entry.directory && expanded.value.has(entry.path)
        out.push({ ...entry, level, expanded: isExpanded })
        if (isExpanded) await walk(entry.path, level + 1)
      }
    }
    await walk(localRoot.value, 0)
    rows.value = out
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取目录失败'
  } finally {
    loading.value = false
  }
}

/** 刷新：清空缓存与展开状态，从头再来（用户手动点刷新时用） */
function refresh() {
  childrenCache.clear()
  expanded.value = new Set()
  void rebuild()
  // 正在搜索时刷新：结果也要跟着重算（文件可能刚被新建 / 删除）
  const kw = keyword.value.trim()
  if (kw) void runSearch(kw)
}

/** 切换到用户在目录选择器里挑的目录 */
async function onPickRoot(path: string) {
  if (!path || path === localRoot.value) return
  // 换目录意味着当前编辑区会被卸载，先处理未保存的修改
  if (!(await tryCloseEditor())) return
  localRoot.value = path
  /*
   * 撤销栈必须跟着换目录清空：栈里的 trashId 属于「上一个工作目录」的
   * .codecraft/trash，拿它去新目录恢复只会得到「找不到这一项」。
   * 与其让用户点了才发现失效，不如切换时直接清掉。
   */
  undoStack.value = []
  // 根目录已变，旧缓存、展开状态与搜索结果全部失效
  resetSearch()
  refresh()
  /*
    再把选择交给上层：它知道当前 Agent 是谁，能把这目录写进会话工作目录（并通过确认框
    让用户选「设为工作目录」或「仅浏览」）。以前只改 localRoot，导致「切了工作目录，
    AI / Git / 终端还是老地方」—— 这正是用户报的那个 bug。
  */
  if (applyWorkDir && path !== props.root) void applyWorkDir(path)
}

/** 回到当前 Agent 的工作目录 */
function followAgentRoot() {
  if (!props.root) {
    toast.warning('当前 Agent 没有设置工作目录')
    return
  }
  void onPickRoot(props.root)
}

async function onRowClick(row: TreeRow) {
  // 点击即「选中」+ 抢焦点：用户点完一行直接按 Ctrl+C 时，事件必须落在树上
  // （行本身不是可聚焦元素，不手动 focus 的话 keydown 会跑到 body 上，快捷键静默失效）
  selectedRow.value = row
  focusTree()
  if (!row.directory) {
    // 多标签模式：文件交回父级开标签，本面板只当导航树用
    if (props.externalOpen) {
      emit('open-file', row.path)
      return
    }
    await openFile(row.path)
    return
  }
  const next = new Set(expanded.value)
  if (next.has(row.path)) next.delete(row.path)
  else next.add(row.path)
  expanded.value = next
  await rebuild()
}

async function openFile(path: string) {
  if (activeFile.value === path && !fileError.value) return
  // 切到另一个文件前先给未保存的修改一次机会
  if (activeFile.value && activeFile.value !== path && dirty.value) {
    if (!(await tryCloseEditor())) return
  }
  activeFile.value = path
  fileLoading.value = true
  fileError.value = ''
  fileContent.value = ''
  fileOriginal.value = ''
  try {
    const res = await readProjectFile(path)
    // 后端读取失败时返回 Spring 默认错误页或空串，统一按「读不到」处理
    const content = typeof res.data === 'string' ? res.data : ''
    if (!content && res.code !== 200) {
      fileError.value = res.message || '文件内容为空或不可读取'
      return
    }
    fileContent.value = content
    fileOriginal.value = content
  } catch (err) {
    fileError.value = err instanceof Error ? err.message : '读取文件失败'
  } finally {
    fileLoading.value = false
  }
}

/** 无条件关闭编辑区（不做脏检查，调用方自行决定是否已确认过） */
function closeEditor() {
  activeFile.value = ''
  fileContent.value = ''
  fileOriginal.value = ''
  fileError.value = ''
}

/**
 * 关闭编辑区（带未保存确认）。
 * @returns true 表示可以继续（已关闭或本来就没打开），false 表示用户取消
 */
async function tryCloseEditor(): Promise<boolean> {
  if (!activeFile.value) return true
  if (dirty.value) {
    const ok = await confirm({
      title: '放弃未保存的修改？',
      content: `${activeFile.value} 有未保存的修改，继续操作会丢失这些改动。`,
      okText: '放弃修改',
      type: 'danger'
    })
    if (!ok) return false
  }
  closeEditor()
  return true
}

async function save() {
  if (!activeFile.value || saving.value) return
  saving.value = true
  try {
    await writeProjectFile(activeFile.value, fileContent.value)
    // 目录没变，但文件大小/内容变了，无需重拉树；把基线推到当前内容即清掉「未保存」
    fileOriginal.value = fileContent.value
    toast.success('已保存', { description: activeFile.value })
  } catch (err) {
    toast.error('保存失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    saving.value = false
  }
}

/**
 * 切换 Agent（props.root 变化）时把浏览根目录重置回 Agent 的工作目录。
 * 用户在面板内手动切换过目录、但没换 Agent 的情况不受影响。
 */
watch(
  () => props.root,
  value => {
    // 换 Agent 是被动变化，弹确认框会打断切换流程，改为提示后直接丢弃
    if (dirty.value) toast.warning('已切换工作目录，未保存的编辑已丢弃')
    localRoot.value = value
    childrenCache.clear()
    expanded.value = new Set()
    // 搜索关键字属于「旧目录」的上下文，换 Agent 后必须清掉，否则会拿新根去搜旧关键字
    resetSearch()
    closeEditor()
    void rebuild()
  },
  { immediate: true }
)
</script>
