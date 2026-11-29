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
      <!--
        定位到当前打开的文件（IDEA 的「Scroll from Source」）：
        展开从根到目标的全部祖先 → 滚动到那一行。
        新建文件 / 文件夹已从工具栏移除：根目录现在是一行，右键它就能对项目根新建，
        工具栏再放一遍属于重复入口（右键菜单里两者都还在）。
      -->
      <button
        class="cc-icon-btn cc-icon-btn--sm"
        title="定位到当前打开的文件"
        :disabled="!highlightPath"
        @click="revealActiveFile"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-target" /></svg>
      </button>
      <button class="cc-icon-btn cc-icon-btn--sm" title="刷新文件树" @click="refresh()">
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
          :class="{ 'is-active': isActiveRow({ path: hit }) }"
          :title="hit"
          @click="onSearchPick(hit)"
        >
          <svg class="cc-i cc-i--sm cc-ftree__caret is-hidden"><use href="#i-chev" /></svg>
          <svg class="cc-i cc-i--sm" style="color: var(--text-4)"><use href="#i-file" /></svg>
          <span class="cc-ftree__name">{{ hitName(hit) }}</span>
          <span class="cc-ftree__dir">{{ hitDir(hit) }}</span>
          <!-- 当前打开的文件：与主树用同一套高亮 + 未保存小点 -->
          <span v-if="isDirtyRow(hit)" class="cc-tree__dot" title="有未保存的修改" />
        </div>
        <div class="cc-ftree__search-foot">共 {{ searchResults.length }} 个结果（最多 100 个）</div>
      </template>
      <div v-else class="cc-ftree__state">没有匹配的文件</div>
    </div>

    <template v-else>
      <!--
        容器级拖放：落点 = 当前根目录。
        此前只有每一行有 handler，用户把桌面文件拖到树的空白区域时毫无反应——
        而「拖到空白处」恰恰是最自然的操作。
      -->
      <div
        class="cc-ftree__list"
        :class="{ 'is-editing': activeFile && !externalOpen, 'is-root-drop': rootDropActive }"
        role="tree"
        :aria-label="localRoot || '项目文件树'"
        @dragover="onDragOverRoot"
        @dragleave="onDragLeaveRoot"
        @drop.prevent="onDropRoot"
      >
        <div
          v-for="row in rows"
          :key="row.path"
          class="cc-tree__row"
          :data-path="row.path"
          role="treeitem"
          :aria-expanded="row.directory ? row.expanded : undefined"
          :class="{
            'is-active': isActiveRow(row),
            'is-drop-target': dropTarget === row.path,
            'is-selected': selectedRow?.path === row.path
          }"
          :style="rowStyle(row)"
          :title="row.path"
          draggable="true"
          @click="onRowClick(row)"
          @dblclick="onRowDblClick(row)"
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
          <!--
            有图形图标就用图标（vscode-icons，viewBox 32×32）；
            覆盖不到的类型回退到文字徽章，再不认识就用通用文档图标。
            三层兜底保证任何文件名都不会渲染成空白。
          -->
          <Icon
            v-else-if="fileBadgeOf(row.name)?.icon"
            :icon="fileBadgeOf(row.name)!.icon!"
            class="cc-ftree__ficon"
            aria-hidden="true"
          />
          <span
            v-else-if="fileBadgeOf(row.name)"
            class="cc-ftree__badge"
            :style="fileBadgeStyle(fileBadgeOf(row.name)!)"
            aria-hidden="true"
          >{{ fileBadgeOf(row.name)!.label }}</span>
          <svg v-else class="cc-i cc-i--sm" style="color: var(--text-4)">
            <use href="#i-file" />
          </svg>
          <span class="cc-ftree__name">{{ row.name }}</span>
          <!--
            未保存小点：与标签栏的 .cc-wtab__dot 同一套视觉语言（橙色 6px）。
            只对文件显示 —— 目录的"未保存"没有意义（其下某个文件脏不代表目录脏）。
          -->
          <span
            v-if="!row.directory && isDirtyRow(row.path)"
            class="cc-tree__dot"
            title="有未保存的修改"
          />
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
        <!--
          重命名 / 删除必须排除「项目根」这一行：
          根目录现在是树里的真实一行，对它重命名会把工作目录搬走、
          删除会把整个项目送进回收站 —— 这两个入口一律不给根行。
        -->
        <button
          v-if="menu.row && !isRootRow(menu.row)"
          class="cc-ftree__menu-item"
          @click="askRename"
        >重命名</button>
        <button
          v-if="menu.row && !isRootRow(menu.row)"
          class="cc-ftree__menu-item is-danger"
          @click="doDelete"
        >删除（可撤销）</button>
        <button
          v-if="undoStack.length"
          class="cc-ftree__menu-item"
          @click="doUndoDelete"
        >撤销删除（Ctrl+Z）</button>
        <button
          v-if="desktopFs()?.showItemInFolder"
          class="cc-ftree__menu-item"
          @click="doRevealInExplorer"
        >在资源管理器中显示</button>
        <p class="cc-ftree__menu-hint">桌面端：直接拖出即可导出到桌面 / 资源管理器；树内移动请用剪切 → 粘贴</p>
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
import { fileBadgeOf, fileBadgeStyle } from '../utils/file-icon'
import { Icon } from '@iconify/vue'
import { ensureFileIcons } from '../utils/file-icons'

// 图标用 addIcon 离线注册（幂等）。放在模块顶层是为了在首帧渲染前就注册好，
// 否则第一批文件会先闪一下文字徽章再变成图形图标。
ensureFileIcons()
import { toast } from '../utils/toast'
import { confirm } from '../utils/confirm'
import { fsOperation, type FsAction, type FsPayload } from '../api/project'
import { useWorkspaceStore } from '../store/workspace'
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
  | {
      startDrag?: (p: string) => void
      getPathForFile?: (f: File) => string
      readClipboardFiles?: () => Promise<string[]>
      showItemInFolder?: (p: string) => Promise<boolean>
    }
  | undefined {
  if (typeof window === 'undefined') return undefined
  return (
      window as unknown as {
        electronAPI?: {
          startDrag?: (p: string) => void
          getPathForFile?: (f: File) => string
          /** 读系统剪贴板里的文件路径（Windows CF_HDROP），只在桌面客户端存在 */
          readClipboardFiles?: () => Promise<string[]>
          /** 在资源管理器 / Finder 中高亮显示文件（返回 boolean：是否成功发起定位） */
          showItemInFolder?: (p: string) => Promise<boolean>
        }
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
async function pasteInto(row: Pick<FsRow, 'path' | 'name' | 'directory'>) {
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

/**
 * 在系统资源管理器中显示选中项。
 *
 * <p><b>为什么需要它</b>：浏览器内核禁止向系统剪贴板写入文件（只能写文本 / HTML / 图片），
 * 所以「文件树 Ctrl+C → 桌面 Ctrl+V」在技术上不可能实现。这个菜单项是那条路径的替代：
 * 打开所在文件夹并高亮该文件，用户自己复制一次就完成了「把文件取到桌面」的意图。</p>
 *
 * <p>用 showItemInFolder 而不是打开文件夹根：源文件夹可能有几百个文件，
 * 不高亮的话用户还得自己找。</p>
 */
async function doRevealInExplorer() {
  const row = menu.row
  closeMenu()
  if (!row) return
  const api = desktopFs()
  if (!api?.showItemInFolder) {
    toast.error('当前环境不支持', {
      description: '需要桌面客户端；浏览器里请用文件树里的「下载」'
    })
    return
  }
  /*
   * 主进程的 handler 返回 boolean（不是 { ok, error }）——
   * 项目里原本就有 shell:showItemInFolder，签名是「成功发起定位返回 true」。
   * 我最初新写了一个同名的 { ok } 版本，导致 ipcMain.handle 重复注册，
   * Electron 在加载主进程时就抛错、应用启动即崩溃。现在统一用原有的那个。
   */
  const ok = await api.showItemInFolder(toAbsolutePath(row.path))
  if (ok === false) {
    toast.error('无法打开所在文件夹', {
      description: '文件可能已被移动或删除，请刷新文件树后重试'
    })
  }
}

/**
 * 粘贴到「当前根目录」。
 *
 * <p><b>补的是哪一块</b>：右键菜单的「粘贴」必须依托某一行，而根目录本身不是一行——
 * 用户复制/剪切一个文件后想粘到项目根下，此前根本没有入口，只能先随便粘到某个子目录、
 * 或者先建一个子目录再粘进去。工具栏这个按钮把这个缺口补上。</p>
 *
 * <p>只在剪贴板非空时显示：没复制东西时摆一个永远灰着的按钮只会让人困惑「为什么点不了」。</p>
 */
async function pasteToRoot() {
  const root = localRoot.value
  if (!root) {
    toast.error('当前没有打开的工作目录')
    return
  }
  await pasteInto({
    path: root,
    name: lastSegment(root) || root,
    directory: true
  })
}

/**
 * 粘贴「系统剪贴板」里的文件。
 *
 * <p>覆盖的场景：用户在资源管理器 / 桌面上 Ctrl+C 复制文件，回到文件树按 Ctrl+V。
 * Chromium 出于安全考虑**不会**把这种复制暴露成 `clipboardData.files`，
 * 渲染进程拿不到任何东西——所以必须走主进程按 `FileNameW`（CF_HDROP）读原始 Buffer。</p>
 *
 * <p>目标目录规则与内部粘贴保持一致：选中目录 → 粘进去；选中文件 → 粘到它旁边；
 * 什么都没选中 → 粘到当前根目录。</p>
 */
async function pasteFromSystem(target: Pick<FsRow, 'path' | 'name' | 'directory'> | null) {
  const api = desktopFs()
  if (!api?.readClipboardFiles) {
    toast.error('当前环境不支持粘贴系统文件', {
      description: '需要桌面客户端；浏览器无法读取系统剪贴板里的文件'
    })
    return
  }
  const paths = await api.readClipboardFiles()
  if (!paths.length) {
    /*
     * 走到这里说明「内部剪贴板为空 + 系统剪贴板也读不到文件」。
     *
     * 两种可能必须分开说，否则用户根本不知道该往哪个方向排查：
     *   1) 真的没复制任何文件；
     *   2) 在文件树里复制了，但内部剪贴板没拿到（多半是没选中行就按了 Ctrl+C）。
     * 原来的提示只说了第一种，用户会以为软件坏了。
     */
    console.warn('[file-tree] 系统剪贴板未读到文件路径')
    toast.error('没有可粘贴的文件', {
      description: '若要从资源管理器复制：先在那边 Ctrl+C 选中文件；' +
        '若要在文件树内复制：先单击选中一行（会高亮），再按 Ctrl+C'
    })
    return
  }
  console.log(`[file-tree] 系统剪贴板读到 ${paths.length} 个文件`)
  const dir = target ? (target.directory ? target.path : parentDirOf(target.path)) : localRoot.value
  if (!dir) {
    toast.error('当前没有打开的工作目录')
    return
  }
  const dirName = lastSegment(dir) || dir
  let okCount = 0
  const failed: string[] = []
  for (const p of paths) {
    const name = p.split(/[\\/]/).pop() || p
    const res = await execFs('copy', { source: p, targetDir: dir })
    if (res.ok) okCount++
    else failed.push(`${name}（${res.error}）`)
  }
  if (okCount > 0) {
    await refresh()
    toast.success(`已粘贴 ${okCount} 个文件到 ${dirName}`)
  }
  if (failed.length) {
    toast.error(`${failed.length} 个文件粘贴失败`, { description: failed.join('；') })
  }
}

// ---------------- 重命名 / 新建文件夹 / 删除 ----------------

function askRename() {
  const row = menu.row
  closeMenu()
  if (!row) return
  // 兜底：菜单里已隐藏入口，这里再拦一次（防止菜单状态异常时把项目根改名）
  if (isRootRow(row)) {
    toast.warning('不能重命名项目根目录', { description: row.path })
    return
  }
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
  // 兜底：根目录一旦被删，工作目录与整个会话上下文全部失效
  if (isRootRow(row)) {
    toast.warning('不能删除项目根目录', { description: row.path })
    return
  }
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

  /*
   * Ctrl+V 必须放在「必须有选中行」的检查**之前**。
   *
   * 粘贴的目标天然可以是「根目录」：用户复制了文件、点了空白处取消选中，再按 Ctrl+V，
   * 期待的是「粘到项目根」，而不是什么都不发生。原先它被挡在 if (!row) return 后面，
   * 表现为「复制完粘不了」，而且完全没有报错。
   *
   * 顺带补上了「根目录不是一行、右键菜单够不着它」的缺口——
   * 现在不再需要工具栏那个「粘贴到根」按钮。
   */
  if (mod && key === 'v') {
    ev.preventDefault()
    const target = selectedRow.value
    // 内部剪贴板为空 → 尝试系统剪贴板（在资源管理器 / 桌面复制的文件）
    if (!clipboard.value) {
      void pasteFromSystem(target)
      return
    }
    if (target) void pasteInto(target)
    else void pasteToRoot()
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

/**
 * 把树里的路径转成主进程能用的绝对路径。
 *
 * <p><b>这是一个真实 bug 的修复</b>：文件树里存的 `row.path` 是**相对项目根**的路径
 * （后端用 `resolveInside(root, path)` 拼，对 HTTP 接口完全够用），
 * 但 Electron 主进程的 `fs:startDrag` 里有这样一行：
 * {@code if (!path.isAbsolute(filePath)) return} —— 相对路径会被**静默丢弃**，
 * 前端看到一个"调用成功了"的假象，桌面上什么都没有。
 * 这就是「按住 Alt 拖拽也没反应」的真正原因。</p>
 *
 * <p>用格式判断而不是直接拼：如果后端某天改成返回绝对路径，这里也不会拼出
 * `E:\root\E:\root\src` 这种畸形结果。</p>
 */
function toAbsolutePath(p: string): string {
  // 已经是绝对路径：Windows 盘符 / UNC 共享 / POSIX 根
  if (/^[a-zA-Z]:[\\/]/.test(p) || p.startsWith('/') || p.startsWith('\\\\')) return p
  const root = localRoot.value.replace(/[\\/]+$/, '')
  if (!root) return p
  const sep = root.includes('\\') ? '\\' : '/'
  return `${root}${sep}${p.replace(/^[\\/]+/, '')}`
}

function onDragStart(row: FsRow, ev: DragEvent) {
  dragSource.value = row.path
  if (ev.dataTransfer) {
    ev.dataTransfer.effectAllowed = 'copyMove'
    // 自定义 MIME 供树内识别；text/plain 让浏览器认为这是一次合法拖拽
    ev.dataTransfer.setData('application/x-cc-tree', row.path)
    ev.dataTransfer.setData('text/plain', row.path)
  }

  /*
   * 桌面端：拖起即启动原生拖拽，文件可以直接拖到桌面 / 资源管理器。
   *
   * 【为什么不需要任何修饰键】
   * 早先的版本要求按住 Alt 才调 startDrag，理由是"startDrag 会接管整次拖拽，
   * 导致树内拖放失效"。但用一个隐藏修饰键去换这点好处是错的——
   * 用户不会知道要按 Alt，看到的就是"拖出去没反应"。
   *
   * 【代价，必须明确】
   * startDrag 启动后，Chromium 的 dragover / drop 序列不再派发，
   * 因此**桌面端的「拖到另一个目录移动」不可用**，改用右键「剪切 → 粘贴」。
   * 浏览器端没有 startDrag，仍然走标准 HTML5 拖拽，树内移动照常可用。
   * 两端的 dragover/drop handler 都保留着，正是因为浏览器端还要用。
   *
   * 【目录也能拖】
   * 不再限制 !row.directory：Electron 的 startDrag 支持目录，
   * 而"把整个文件夹拖到桌面"是完全合理的需求。
   */
  const api = desktopFs()
  if (!api?.startDrag) return          // 浏览器环境：保持 HTML5 拖拽，不报错

  /*
   * 必须 preventDefault —— 这是「拖到桌面没反应」的真正原因。
   *
   * Electron 官方的 startDrag 示例里这一步是必备的：不阻止默认行为，
   * Chromium 会继续走自己的 HTML5 拖拽流程，主进程的 startDrag 被忽略。
   * 前端看起来「调用成功了」，桌面上却什么都没有（4.0.1 / 4.0.2 都漏了这一步）。
   */
  ev.preventDefault()
  api.startDrag(toAbsolutePath(row.path))

  /*
   * 立刻清掉拖拽态。
   *
   * startDrag 把整次拖拽交给系统原生层之后，DOM 的 drop / dragend 序列**可能不再派发**，
   * onDragEnd 就不会被调用，dragSource 会一直残留成「上一次拖拽的路径」。
   * 而拖入的判断正是靠它区分「树内拖拽」和「从系统拖入」：
   *   onDragOverRoot 里 if (dragSource.value) return
   * 一旦残留，用户拖出一次之后，再从桌面往里拖就**永远没有反应**，
   * 而且症状极难联想回上一次拖拽——必须在这里主动清理。
   */
  dragSource.value = ''
  dropTarget.value = ''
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
  await importFilesInto(row.path, row.name, Array.from(ev.dataTransfer?.files ?? []))
}

/**
 * 把「从系统拖入」的文件复制进指定目录。
 *
 * <p><b>抽成公共函数的原因</b>：有两个入口——拖到某个目录行上，以及拖到列表空白处。
 * 后者原先完全没有 handler：用户把桌面上的文件拖到文件树的空白区域时，
 * 浏览器不给任何反馈，表现为「拖进去什么都没发生」。</p>
 *
 * <p>批量复制只弹一次提示、只刷新一次树：逐个 runFs 的话拖 10 个文件会连弹 10 条 toast、
 * 把目录重新拉 10 遍。</p>
 */
async function importFilesInto(targetDir: string, targetName: string, files: File[]) {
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
  let okCount = 0
  const failed: string[] = []
  for (const p of paths) {
    const name = p.split(/[\\/]/).pop() || p
    const res = await execFs('copy', { source: p, targetDir })
    if (res.ok) okCount++
    else failed.push(`${name}（${res.error}）`)
  }
  if (okCount > 0) {
    await refresh()
    toast.success(`已复制 ${okCount} 个文件到 ${targetName}`)
  }
  if (failed.length) {
    toast.error(`${failed.length} 个文件复制失败`, { description: failed.join('；') })
  }
}

/** 拖到列表空白区域时的落点高亮 */
const rootDropActive = ref(false)

/** 拖到列表空白处：落点视为当前根目录（与「粘贴到根」同一语义） */
function onDragOverRoot(ev: DragEvent) {
  // 树内拖拽交给行上的 handler，这里只接「从系统拖入」
  if (dragSource.value) return
  ev.preventDefault()
  if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'copy'
  rootDropActive.value = true
}

function onDragLeaveRoot(ev: DragEvent) {
  // 子元素之间移动会连续触发 leave，只有真正离开容器才算
  const related = ev.relatedTarget as Node | null
  if (related && (ev.currentTarget as HTMLElement)?.contains(related)) return
  rootDropActive.value = false
}

async function onDropRoot(ev: DragEvent) {
  rootDropActive.value = false
  if (dragSource.value) return          // 树内拖拽由行上的 handler 处理
  const root = localRoot.value
  if (!root) return
  await importFilesInto(root, lastSegment(root) || root, Array.from(ev.dataTransfer?.files ?? []))
}

/**
 * 拖拽结束，仅做状态清理。
 *
 * <p>原先这里有一段「拖出到系统请按住 Alt」的提示——现在拖起就启动原生拖拽，
 * 不再需要教用户按修饰键，那段提示也随之删除。</p>
 */
function onDragEnd() {
  dragSource.value = ''
  dropTarget.value = ''
  rootDropActive.value = false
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

/* ==================== 「当前文件」高亮 + 未保存小点 ==================== */

/**
 * 为什么直接读 workspace store 而不是由父级传 props：
 * 本组件有三个使用点（对话视角抽屉 / 代码视角侧栏 / 工作区「文件树」标签），
 * 逐个传参必然会漏掉一个 —— 而漏掉的那个恰好就是用户当前看不到高亮的地方。
 * 直接读全局 store，三处自动一致。
 */
const ws = useWorkspaceStore()

/** workspace 里「当前文件」的路径（主栏优先，分屏时看副栏） */
const wsActivePath = computed(() => {
  const isFileTab = (kind?: string) =>
    kind === 'file' || kind === 'image' || kind === 'diff'
  const pick = (pane: 'main' | 'side'): string => {
    const active = ws.activeTabOf(pane)
    if (active?.payload.path && isFileTab(active.kind)) return active.payload.path
    /*
     * 激活标签是「文件树 / Git / 终端」这类面板时没有 path —— 直接取它会得到空，
     * 表现就是「打开文件树标签后，定位按钮变灰、树里也没了当前文件高亮」。
     * 这里回退到同一栏里最后一个带路径的文件标签，视觉上仍是「你最后看的那份文件」。
     */
    const list = ws.tabsOf(pane)
    for (let i = list.length - 1; i >= 0; i -= 1) {
      const tab = list[i]
      if (tab.payload.path && isFileTab(tab.kind)) return tab.payload.path
    }
    return ''
  }
  return pick('main') || pick('side')
})

/**
 * 高亮哪一行：
 *   · 抽屉模式（!externalOpen）：组件内部有内嵌编辑器，activeFile 才是真相；
 *   · 代码视角 / 工作区标签：没有内嵌编辑器，跟 workspace 的激活标签走。
 * 两者同时非空的场景不存在（内嵌编辑器只在不外开时渲染），取「有值的那个」即可。
 */
const highlightPath = computed(() => activeFile.value || wsActivePath.value)

/**
 * 路径归一化：**只用于比较**，绝不回传后端。
 *
 * <p>workspace 标签的 payload.path 来自聊天里的文件链接时是正斜杠（E:/a/b），
 * 而树里的 row.path 由后端拼成反斜杠（E:\a\b）。直接 === 会把同一个文件判成两个，
 * 表现为「从聊天打开的文件在树里不高亮 / 不显示未保存小点」。</p>
 */
function normPath(path: string): string {
  return path.replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase()
}

/** 当前高亮文件（归一化），模板里的逐行比较统一走它 */
const activeNormPath = computed(() => (highlightPath.value ? normPath(highlightPath.value) : ''))

/** 该行是否是「当前打开的文件」 */
function isActiveRow(row: { path: string }): boolean {
  return !!activeNormPath.value && normPath(row.path) === activeNormPath.value
}

/**
 * 未保存的文件集合（**归一化路径**，与 isActiveRow 同一口径）。
 * 用 Set 而不是数组：模板里每行都要查一次，数组 includes 是 O(n)，文件树几百行会变慢。
 */
const dirtyNormSet = computed(() => {
  const paths = new Set<string>()
  if (activeFile.value && dirty.value) paths.add(normPath(activeFile.value))
  for (const tab of ws.tabs) {
    if (tab.dirty && tab.payload.path) paths.add(normPath(tab.payload.path))
  }
  return paths
})

/** 该文件是否有未保存的修改 */
function isDirtyRow(path: string): boolean {
  return dirtyNormSet.value.has(normPath(path))
}

/**
 * 是否是「项目根」这一行。
 * 根目录现在也是树里的一行，右键菜单必须把它排除在重命名 / 删除之外 ——
 * 否则用户右键根节点点「删除」，整个工作目录会被送进回收站。
 */
function isRootRow(row: { path: string }): boolean {
  return !!localRoot.value && normPath(row.path) === normPath(localRoot.value)
}

/**
 * 定位到当前打开的文件（IDEA 的「Scroll from Source」）。
 *
 * 三步：展开根到目标的全部祖先 → 重建行列表 → 滚动到那一行。
 * 单链压缩的中间层多展开几个路径是无害的：压缩行只认「末端路径是否在集合里」。
 */
async function revealActiveFile() {
  const target = highlightPath.value
  const root = localRoot.value
  if (!target) {
    toast.warning('还没有打开的文件')
    return
  }
  if (!root) {
    toast.warning('还没有选择目录')
    return
  }

  // 规范化后比前缀：Windows 下大小写、\\ 与 / 混用都不该影响判断
  const normTarget = normPath(target)
  const normRoot = normPath(root)
  if (normTarget !== normRoot && !normTarget.startsWith(`${normRoot}/`)) {
    toast.warning('当前打开的文件不在这个目录下', { description: target })
    return
  }

  /*
   * 逐层向下列出子目录，把**后端返回的真实 path** 塞进 expanded。
   *
   * 为什么不能自己按分隔符拼：target 来自 workspace 的 payload（正斜杠 E:/a/b），
   * 而树里的 row.path 由后端拼接 —— Windows 上用反斜杠，两者混在一棵树里时
   * 无论按谁的格式拼都会对不上，expanded 里全是无效 key，祖先一个都展不开。
   * 逐层用 entry.name 匹配、拿 entry.path 作为 key，格式问题彻底绕开。
   */
  // 目标相对根的路径段（末段是文件名，不展开）
  const parts = normTarget.slice(normRoot.length).split('/').filter(Boolean)
  const next = new Set(expanded.value)
  next.add(root)
  let current = root
  for (const part of parts.slice(0, -1)) {
    let children: DirectoryEntry[]
    try {
      children = await loadChildren(current)
    } catch {
      break
    }
    const found = children.find(entry => entry.directory && normPath(entry.name) === normPath(part))
    if (!found) break
    next.add(found.path)
    current = found.path
  }
  expanded.value = next
  await rebuild()

  // rows 刚换过、DOM 还没更新：必须等一个 tick，否则查不到目标行
  await nextTick()
  const nodes = treeRootRef.value?.querySelectorAll<HTMLElement>('.cc-tree__row')
  // 比对也要归一化：目标路径与 row.path 的分隔符方向可能不同，严格 === 会漏
  const targetEl = nodes
    ? Array.from(nodes).find(
        node => node.dataset.path && normPath(node.dataset.path) === normTarget
      )
    : null
  if (!targetEl) {
    // 已被删除 / 被忽略：明确告知，而不是「点了没反应」
    toast.warning('在文件树里找不到该文件', { description: target })
    return
  }
  targetEl.scrollIntoView({ block: 'center', behavior: 'smooth' })
  // 顺带把键盘操作目标切过去：定位完按 Ctrl+C 就作用在这个文件上
  const row = rows.value.find(item => normPath(item.path) === normTarget)
  if (row) selectedRow.value = row
}

/** 目录内容：命中缓存直接返回，否则请求一次并写入缓存 */
async function loadChildren(path: string): Promise<DirectoryEntry[]> {
  const cached = childrenCache.get(path)
  if (cached) return cached
  const res = await getDirChildren(path, true)
  const list = res.data ?? []
  childrenCache.set(path, list)
  return list
}

/**
 * 单链目录压缩（对应 IDEA / VS Code 的 compact folders）
 * ----------------------------------------------------------------------------
 * 规则：一个目录如果「只有一个子项，且子项也是目录」，就并成一行
 * （`com` + `example` + `agentdeepseek` → `com/example/agentdeepseek`）。
 * 有兄弟、有文件、空目录时立即停止合并 —— 有内容的地方必须让用户自己决定展开。
 *
 * 为什么在 rebuild 里做：两种视角（对话视角抽屉 / 代码视角侧栏）共用本组件，
 * 扁平化前统一处理一次，渲染层不需要知道自己画的是不是合并行。
 *
 * 三个保护：
 *   1) COMPACT_MAX_DEPTH   超深链（node_modules 那种）最多合 6 段，避免一行吃掉整屏；
 *   2) COMPACT_MAX_ENTRIES 单层超过 60 个目录只探测前 60 个，避免一次打几百个请求；
 *   3) compactCache        结果按起始目录缓存，刷新 / 换根目录时清空。
 *
 * 合并行的身份（path）取**链最深处**那个目录：展开、右键新建、拖拽落点都在最深层生效，
 * 与用户「我点的是 com/example/agentdeepseek」的直觉一致。
 */
const COMPACT_MAX_DEPTH = 6
const COMPACT_MAX_ENTRIES = 60
const compactCache = new Map<string, { node: DirectoryEntry; label: string }>()

/** 从 entry 一路向下合并「独占子目录」，返回末端节点与显示名 */
async function resolveCompact(entry: DirectoryEntry): Promise<{ node: DirectoryEntry; label: string }> {
  if (!entry.directory) return { node: entry, label: entry.name }
  const cached = compactCache.get(entry.path)
  if (cached) return cached

  let current = entry
  const names = [entry.name]
  for (let i = 0; i < COMPACT_MAX_DEPTH; i++) {
    let children: DirectoryEntry[]
    try {
      children = await loadChildren(current.path)
    } catch {
      // 读不到就按当前层收手：压缩只是展示优化，不能因为一次请求失败把整棵树搞挂
      break
    }
    if (children.length !== 1) break
    const only = children[0]
    if (!only.directory) break
    current = only
    names.push(only.name)
  }

  const result = { node: current, label: names.join('/') }
  compactCache.set(entry.path, result)
  return result
}

/**
 * rebuild 序号。
 * 快速连续点开多个目录时会有多次 rebuild 并发：单链压缩要预取子目录，单次 rebuild 变慢，
 * 不设序号就会出现「后发起的先完成、先发起的后完成」，旧结果把新结果覆盖 → 少展开一层。
 * 只应用最后一次的结果，过期结果直接丢弃。
 */
let rebuildSeq = 0

/** 按当前展开集合重建扁平行列表 */
async function rebuild() {
  if (!localRoot.value) {
    rows.value = []
    return
  }
  const seq = ++rebuildSeq
  loading.value = true
  error.value = ''
  try {
    const out: TreeRow[] = []
    const rootPath = localRoot.value

    /*
     * 根目录本身也占一行（level 0），与 IDEA / VSCode 的项目树一致。
     * 用户需要一个「整个项目」的锚点：
     *   · 折叠它 → 整棵树收成一行，视觉上明确「当前在看哪个项目」；
     *   · 右键它 → 对项目根新建 / 粘贴（右键菜单的新建项只对目录行显示，根行天然满足）；
     *   · 它在 expanded 集合里，所以和普通目录共用同一套展开逻辑。
     * 子项从 level 1 起，缩进自然多一层。
     */
    const rootExpanded = expanded.value.has(rootPath)
    out.push({
      path: rootPath,
      name: baseNameOf(rootPath) || rootPath,
      directory: true,
      level: 0,
      expanded: rootExpanded
    })

    const walk = async (path: string, level: number) => {
      const list = await loadChildren(path)
      /*
       * 同层并行探测压缩链：串行 await 会把「十几个子目录」放大成十几倍等待。
       * 预算按「目录个数」计（不是列表下标）：前面一堆文件不该占掉目录的探测名额。
       */
      let probeBudget = COMPACT_MAX_ENTRIES
      const metas = await Promise.all(
        list.map(entry => {
          if (!entry.directory || probeBudget <= 0) {
            return Promise.resolve({ node: entry, label: entry.name })
          }
          probeBudget -= 1
          return resolveCompact(entry)
        })
      )
      for (const meta of metas) {
        const rowPath = meta.node.path
        const isExpanded = meta.node.directory && expanded.value.has(rowPath)
        out.push({ ...meta.node, name: meta.label, level, expanded: isExpanded })
        if (isExpanded) await walk(rowPath, level + 1)
      }
    }
    // 根折叠时不加载子项：省一次目录请求，也避免折叠态下混进不可见的行
    if (rootExpanded) await walk(rootPath, 1)
    // 过期结果直接丢弃：rows 只由最后一次 rebuild 写入
    if (seq !== rebuildSeq) return
    rows.value = out
  } catch (err) {
    if (seq !== rebuildSeq) return
    error.value = err instanceof Error ? err.message : '读取目录失败'
  } finally {
    if (seq === rebuildSeq) loading.value = false
  }
}

/**
 * 刷新：清空目录缓存并重建树。
 *
 * <p><b>默认保留展开状态</b>，这一点很关键：新建 / 粘贴 / 删除 / 恢复 / 重命名之后都会调用刷新，
 * 如果顺手把 expanded 清空，用户刚往某个深层目录里粘贴一个文件，整棵树立刻全部收起——
 * 等于把用户的操作上下文也一起清掉了，还得重新一层层点开找到刚才那个目录。</p>
 *
 * <p>只有「根目录本身变了」（切换 Agent / 手动换目录）才需要清空：那时旧的展开路径
 * 全部失效，留着只会指向不存在的目录。</p>
 *
 * @param keepExpanded 是否保留展开状态，默认 true
 */
function refresh(keepExpanded = true) {
  childrenCache.clear()
  // 目录内容变了（新建 / 删除 / 重命名），单链可能变成多兄弟，压缩结果必须一起失效
  compactCache.clear()
  // 只保留「根默认展开」：清空后必须把新根重新放回集合，
  // 否则刷新 / 撤销删除后树只剩孤零零一行根目录
  if (!keepExpanded) expanded.value = new Set(localRoot.value ? [localRoot.value] : [])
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
  // 根目录已变，旧缓存与搜索结果全部失效；展开状态也必须清空——旧路径已指向不存在的目录
  resetSearch()
  refresh(false)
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
  // 文件：单击只选中，打开动作交给双击。
  // 否则「点一下就把文件打开了」，用户根本没机会选中它去 Ctrl+C。
  if (!row.directory) return
  const next = new Set(expanded.value)
  if (next.has(row.path)) next.delete(row.path)
  else next.add(row.path)
  expanded.value = next
  await rebuild()
}

/**
 * 双击文件才打开。
 *
 * <p>目录不处理双击：单击已经负责展开/收起，双击再去切换一次会变成「点两下又关上了」。</p>
 */
async function onRowDblClick(row: TreeRow) {
  if (row.directory) return
  // 多标签模式：文件交回父级开标签，本面板只当导航树用
  if (props.externalOpen) {
    emit('open-file', row.path)
    return
  }
  await openFile(row.path)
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
    compactCache.clear()
    // 换根后默认展开新根（根目录自己也是树里的一行，见 rebuild 的说明）
    expanded.value = new Set(value ? [value] : [])
    // 搜索关键字属于「旧目录」的上下文，换 Agent 后必须清掉，否则会拿新根去搜旧关键字
    resetSearch()
    closeEditor()
    void rebuild()
  },
  { immediate: true }
)
</script>
