<!--
  工作区 · 文件标签（P4 · F02）
  ----------------------------------------------------------------------------
  职责单一：读一个文件、存一个文件、把「有没有未保存的修改」上报给标签栏。

  为什么不复用 ProjectFileTree 里的编辑逻辑：
    文件树是「树 + 就地编辑」的一体结构，而多标签要求「一个标签一个文件」，
    两者状态模型不同（树里切换文件会丢编辑态，标签里每个文件各自独立）。
    读写接口完全一致（/project/read、/project/write），这里只是换了个承载方式。
-->
<template>
  <div ref="rootRef" class="cc-wsv">
    <!--
      外部改动提示条：AI 工具 / 其他编辑器改了磁盘文件，而本地还有未保存的修改时，
      不自动覆盖（会自动覆盖的实现等于默默丢弃用户刚敲的字），改由用户点。
      用 v-show 而不是 v-if：它夹在 v-if / v-else 链前面，用 v-if 会把链打断。
    -->
    <div v-show="externalChanged && !loading && !error" class="cc-wsv__banner">
      <span class="cc-wsv__banner-text">磁盘文件已被外部修改，本地还有未保存的改动</span>
      <button class="cc-wsv__banner-btn" @click="reloadFromDisk">重新加载</button>
      <button class="cc-wsv__banner-btn" @click="externalChanged = false">忽略</button>
    </div>
    <div v-if="loading" class="cc-wsv__state">读取中…</div>
    <div v-else-if="error" class="cc-wsv__state is-error">
      <p class="cc-wsv__state-text">{{ error }}</p>
      <div class="cc-wsv__state-ops">
        <button class="cc-btn cc-btn--ghost" @click="load()">重试</button>
        <!--
          解析失败时也保留「用系统程序打开」：
          路径可能是工作目录之外的绝对路径，本应用解析不到但系统能打开；
          或者 AI 写的路径少了前缀，用户想自己在资源管理器里确认。
        -->
        <button v-if="canSystem" class="cc-btn cc-btn--ghost" @click="openInSystem">用默认程序打开</button>
        <button v-if="canReveal" class="cc-btn cc-btn--ghost" @click="revealInFolder">在文件夹中显示</button>
      </div>
    </div>
    <!--
      二进制 / Office 文档占位：
      「xlsx」「docx」「压缩包」这类文件按文本打开只会得到一屏乱码（ZIP 头里的 PK、docProps 等），
      与其把乱码塞进编辑器（还可能被误保存、把原文件写坏），不如直接告诉用户该怎么办。
    -->
    <div v-else-if="blocked" class="cc-wsv__state">
      <p class="cc-wsv__blocked-title">无法以文本方式打开</p>
      <p class="cc-wsv__state-text">{{ blocked.hint }}</p>
      <div class="cc-wsv__state-ops">
        <button v-if="canSystem" class="cc-btn cc-btn--ghost" @click="openInSystem">用默认程序打开</button>
        <button v-if="canReveal" class="cc-btn cc-btn--ghost" @click="revealInFolder">在文件夹中显示</button>
      </div>
    </div>
    <CodeEditor
      v-else
      v-model="content"
      :path="path"
      :root="root"
      :original="original"
      :saving="saving"
      :reveal-line="line"
      :reveal-at="revealAt"
      :known-symbols="jumpSymbols"
      :format-tick="formatTick"
      @save="save"
      @go-definition="onGoDefinition"
      @open-file="onPreviewOpenFile"
    >
      <!-- 桌面端专属：用系统关联程序打开 / 在资源管理器中定位（浏览器环境不渲染） -->
      <template #actions>
        <!--
          格式化：Java 走后端 palantir-java-format，其余语言走前端 Prettier。
          只改写编辑器内容、不落盘 —— 用户可以 Ctrl+Z 撤销，满意了再保存。
        -->
        <button class="cc-icon-btn cc-icon-btn--sm" title="格式化文档（Shift+Alt+F）" @click="formatNow">
          <svg
            viewBox="0 0 16 16"
            width="14"
            height="14"
            fill="none"
            stroke="currentColor"
            stroke-width="1.3"
            stroke-linecap="round"
            stroke-linejoin="round"
          >
            <path d="M6 2.5c-1.1 0-1.8.7-1.8 1.8v1.4c0 .8-.5 1.3-1.4 1.3.9 0 1.4.5 1.4 1.3v1.4c0 1.1.7 1.8 1.8 1.8" />
            <path d="M10 2.5c1.1 0 1.8.7 1.8 1.8v1.4c0 .8.5 1.3 1.4 1.3-.9 0-1.4.5-1.4 1.3v1.4c0 1.1-.7 1.8-1.8 1.8" />
          </svg>
        </button>
        <!--
          还原：丢弃内存里的修改，重新从磁盘读一次。
          有未保存内容时才出现 —— 这是「黄点/未保存消不掉」时最直接的出口
          （比如外部工具已经改过文件、或撤销没回到原始字节）。
        -->
        <button
          v-if="dirty && !saving"
          class="cc-icon-btn cc-icon-btn--sm"
          title="还原（丢弃未保存的修改，重新从磁盘读取）"
          @click="revert"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-undo" /></svg>
        </button>
        <button
          v-if="canSystem"
          class="cc-icon-btn cc-icon-btn--sm"
          title="用默认程序打开（VS Code 等，由文件关联决定）"
          @click="openInSystem"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-link" /></svg>
        </button>
        <button
          v-if="canReveal"
          class="cc-icon-btn cc-icon-btn--sm"
          title="在文件夹中显示"
          @click="revealInFolder"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-folder" /></svg>
        </button>
      </template>
    </CodeEditor>
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
/**
 * 异步加载：CodeMirror 6 全家桶约 300KB（未压缩），同步引入会全部塞进首屏主 chunk。
 * 编辑器只在「打开文件」时才需要，改成异步后 CM6 单独成 chunk，
 * 首屏少下载约 300KB，打开文件的瞬间再从本地读（Electron 下几乎无感）。
 */
const CodeEditor = defineAsyncComponent(() => import('./CodeEditor.vue'))

import { inspectProjectFile, readProjectFile, statProjectFile, writeProjectFile } from '../api/project'
import type { ProjectFileInspect } from '../api/project'
import { absolutizePath, describeMissingFile, isPathInside, resolveFileTarget } from '../utils/file-path'
import { loadJumpSymbols } from '../utils/jump-symbols'
import { canOpenWithSystem, canRevealInFolder, openPathWithSystem, revealInFileManager } from '../utils/shell'
import { toast } from '../utils/toast'

const props = defineProps<{
  /** 文件路径：允许是 AI 输出里的相对路径，内部按工作目录解析成绝对路径后再读写 */
  path: string
  /** 当前 Agent 工作目录（解析相对路径的基准，与文件树 / 终端一致） */
  root?: string
  /** 打开后滚动到的行号（Ctrl+左键跳转写进 payload，0 表示不滚动） */
  line?: number
  /** 跳转时间戳：与 line 成对，保证「同文件同行」的重复跳转也能重新滚动 */
  revealAt?: number
}>()

const emit = defineEmits<{
  (e: 'dirty', value: boolean): void
  /** Ctrl / ⌘ + 左键点了符号：向上要跳转（路径在这里补全成绝对路径） */
  (e: 'go-definition', payload: { symbol: string; line: number; from: string }): void
  /** Markdown 预览里点了本地链接：交给标签容器开新标签 */
  (e: 'open-file', path: string): void
}>()

/**
 * Markdown 预览里点了本地链接：先确认目标在当前工作区内。
 *
 * <p>md 里的 `../../x` 会解析到工作区外；后端接口仍会做边界校验，
 * 但前端先拦一层能直接给出可读提示，而不是发一个注定被拒的请求。</p>
 */
function onPreviewOpenFile(path: string) {
  const root = props.root || ''
  if (!isPathInside(root, absolutizePath(path, root))) {
    toast.warning('链接指向当前工作区之外，已阻止打开', { description: path })
    return
  }
  emit('open-file', path)
}

/**
 * 项目内可跳转符号（类型名 + 方法名），交给编辑器判断「按住 Ctrl 时给哪些词画下划线」。
 *
 * <p>只按项目过滤：{@code String}/{@code List} 这类 JDK 类型不在索引里，不该画线。
 * 「声明处不画线」（Controller 自己的 {@code list}/{@code create}）由编辑器按语法位置判断 ——
 * 那个判断必须精确到位置，否则会把别处的同名调用一起误伤。</p>
 *
 * <p>集合为空（拉取失败 / 还没回来）时编辑器会退回「不过滤」，
 * 所以这里拿不到数据也不会让功能失效。</p>
 */
const jumpSymbols = ref<Set<string>>(new Set())
watch(
  () => props.root,
  async root => {
    jumpSymbols.value = root ? await loadJumpSymbols(root) : new Set<string>()
  },
  { immediate: true }
)

/**
 * 格式化触发计数：点一次按钮 +1，编辑器监听这个值执行格式化。
 *
 * <p>用计数器而不是布尔开关 —— 「连续点两次」时布尔值第二次没有变化，watch 不会触发。</p>
 */
const formatTick = ref(0)
function formatNow() {
  formatTick.value++
}

/**
 * 把编辑器上报的点击转成「跳转请求」。
 *
 * <p>为什么在这里补 from 路径：CodeEditor 只知道被点的符号，而「当前文件是谁」
 * 是这个组件的知识（resolvedPath 可能是解析后的绝对路径，props.path 可能还是相对路径）。
 * 后端打分需要绝对路径才能判断「同文件优先」。</p>
 */
function onGoDefinition(payload: { symbol: string; line: number }) {
  emit('go-definition', { ...payload, from: targetPath.value })
}

const loading = ref(false)
const error = ref('')
/**
 * 不能按文本打开的判定结果（二进制 / Office 文档 / 超大文件）。
 *
 * <p>有值时模板用占位卡片代替编辑器：乱码不但看不了，还可能被用户误编辑后保存回去。
 * 判定由后端统一给出（/project/inspect），前端不自己按扩展名猜 —— 否则两边口径迟早分叉。</p>
 */
const blocked = ref<ProjectFileInspect | null>(null)
/** 根元素：轮询据此判断「这个标签当前是不是真的显示着」 */
const rootRef = ref<HTMLElement | null>(null)
const content = ref('')
/** 读取到的原始内容：与 content 不同即为「未保存」 */
const original = ref('')
const saving = ref(false)
/** 解析后的真实路径（读 / 写都用它，避免相对路径被后端按 user.dir 拼接） */
const resolvedPath = ref('')

/**
 * 交给系统壳的路径：优先用解析后的路径。
 * 相对路径只有拼上工作目录才可能被系统打开（主进程只接受绝对路径），
 * 所以这里绝不能直接传 props.path。
 */
const targetPath = computed(() => resolvedPath.value || props.path)

/** 桌面端专属能力判定（浏览器环境两者皆 false → 对应按钮不渲染） */
const canSystem = canOpenWithSystem()
const canReveal = canRevealInFolder()

/** 用系统默认程序打开（VS Code / 系统编辑器，取决于文件关联） */
async function openInSystem() {
  const ok = await openPathWithSystem(targetPath.value)
  if (!ok) {
    toast.warning('无法用默认程序打开', {
      description: '文件不存在、路径不是绝对路径，或系统没有关联程序'
    })
  }
}

/** 在资源管理器 / Finder 中定位该文件 */
async function revealInFolder() {
  const ok = await revealInFileManager(targetPath.value)
  if (!ok) {
    toast.warning('无法在文件夹中定位', { description: '文件不存在或路径不是绝对路径' })
  }
}

/* 与下面的上报口径保持一致：比较前先统一换行，否则 CRLF 文件会被误判成「有修改」 */
const dirty = computed(() => normalizeNewlines(content.value) !== normalizeNewlines(original.value))

/*
 * 标签栏 / 文件树据此亮圆点。
 *
 * 直接监听源（content / original），而不是监听 dirty 这个 computed：
 * 撤销（Ctrl+Z）时两者几乎同时变化，computed 的中间态可能被合并掉，
 * true → false 这一跳实测会漏（表现为撤销后圆点不消失）。
 * 监听源数组则每次写入后都重算，不会丢状态。
 */
/** 还原：丢弃内存中的修改，重新从磁盘读一遍（load 的 finally 会把 dirty 置回 false） */
async function revert() {
  if (saving.value || loading.value) return
  await load()
}

/**
 * 统一换行再比较。
 *
 * <p>CodeMirror 会把 CRLF 规范成 LF（见 CodeEditor 的 normalize），于是 CRLF 文件
 * 只要动过一次再撤销回来，content（LF）≠ original（CRLF），黄点和状态栏的「未保存」
 * 就永远消不掉 —— 这正是「改动都取消了、黄点还在」的根因。这里用同一口径比较。</p>
 */
function normalizeNewlines(text: string) {
  return (text ?? '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
}

watch(
  [content, original],
  ([next, base]) => emit('dirty', normalizeNewlines(next) !== normalizeNewlines(base)),
  { immediate: true }
)
onBeforeUnmount(() => emit('dirty', false))

async function load(options: { silent?: boolean } = {}): Promise<boolean> {
  const silent = options.silent === true
  /*
   * 静默重载：不置 loading。
   *
   * <p>模板里 loading 一置真，编辑器就会被 v-if 卸掉、换成「读取中…」，
   * 回来时是全新的编辑器实例 —— 光标回到文件头、滚动位置和撤销历史都没了。
   * 外部改动自动刷新每两秒就可能触发一次，绝不能让它把用户的编辑现场冲掉。</p>
   *
   * @returns 是否真的把磁盘内容装进了编辑器（false = 读失败 / 为避开用户输入而放弃）
   */
  if (!silent) loading.value = true
  error.value = ''
  blocked.value = null
  /** 是否真的应用了读到的内容：finally 里的脏标记清理要看它 */
  let applied = false
  try {
    /*
      与旧版 openLocalFileTab 一致：先拼绝对路径再读。
      后端 /api/project/read 对相对路径是用后端进程 user.dir 拼的，
      Electron 桌面端那是 jar 所在目录 —— 直接从消息里拿相对路径去读必然失败。
    */
    const target = await resolveFileTarget(props.path, props.root || '')
    resolvedPath.value = target.path
    if (!target.found) {
      error.value = describeMissingFile(target.raw || props.path, props.root || '', target.candidates)
      return false
    }
    /*
     * 二进制 / Office 文档 / 超大文件不进编辑器：先问后端一次，命中就换占位卡片。
     * 先问再读而不是直接读，是因为读接口只能回一段文本（乱码）或一句报错，
     * 而占位卡片需要「类别 + 体积 + 该怎么办」这三样信息才能给出有用的出路。
     */
    const inspect = await inspectProjectFile(target.path)
    if (silent && dirty.value) return false
    const info = inspect.data
    if (info && !info.textOpenable) {
      blocked.value = info
      return false
    }
    const res = await readProjectFile(target.path)
    const text = typeof res.data === 'string' ? res.data : ''
    // 后端读取失败时返回 Spring 默认错误页或空串，统一按「读不到」处理
    if (!text && res.code !== 200) {
      error.value = `${describeMissingFile(target.raw || props.path, props.root || '', target.candidates)}\n后端返回：${res.message || '文件内容为空或不可读取'}`
      return false
    }
    /*
     * 读取是异步的（一次 HTTP 往返）：在这几十毫秒里用户完全可能已经在编辑器里敲了字。
     * 静默重载必须让位 —— 否则刚敲的内容会被磁盘内容直接盖掉，而用户以为没发生过任何事。
     * 放弃后由调用方（轮询）改成「弹提示条让用户决定」。
     */
    if (silent && dirty.value) return false
    content.value = text
    original.value = text
    applied = true
    return true
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取文件失败'
    return false
  } finally {
    if (!silent) loading.value = false
    /*
     * 只有真的把磁盘内容装进编辑器了，才以「未修改」开局。
     *
     * 为什么不能只靠 watch(dirty)：workspace store 是持久化的，上一次会话留下的
     * dirty=true 会在刷新后原样恢复；而「刚加载完 content 与 original 相等、dirty 从
     * false 到仍是 false」不构成变化，watch 不会触发 —— 于是橙点 / 状态栏的「未保存」
     * 永久残留，用户撤销修改后也一样。
     *
     * silent 且 applied=false 的情况（读失败 / 为避开用户输入而放弃）不能清：
     * 用户的修改还在编辑器里，清了就等于把「未保存」标记抹掉，之后可能被静默覆盖。
     */
    if (applied || !silent) emit('dirty', false)
    // 加载完成 = 内存与磁盘一致，顺手记下磁盘指纹，后续轮询从这一刻开始比较
    void syncDiskStamp()
  }
}

async function save() {
  if (saving.value) return
  const target = resolvedPath.value || props.path
  saving.value = true
  try {
    await writeProjectFile(target, content.value)
    original.value = content.value
    // 自己写完也要重记磁盘指纹：不记的话下一轮轮询会把「自己刚写的内容」当成外部改动
    void syncDiskStamp()
    /*
     * 不再弹「已保存」提示框：保存是高频动作，一个占中屏的卡片每次都跳出来很扰。
     * 保存成功的信号已经足够强：标签黄点消失、保存按钮变灰、Ctrl+S 直接生效。
     * 失败仍然弹提示（见 catch）——那个必须让人看到。
     */
  } catch (err) {
    toast.error('保存失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    saving.value = false
  }
}

/* ---------------- 外部改动监听（AI 工具 / 其他编辑器写过这个文件） ---------------- */

/**
 * 轮询间隔（毫秒）。
 *
 * <p>为什么用轮询而不是后端文件监听推送：那要额外挂 WatchService + SSE 通道，
 * 再加断线重连 / 失效清理一整套逻辑；而同时打开的编辑器标签通常只有一两个，
 * 每 2 秒一次 stat（后端只是一次系统调用）的代价比那套机制小得多。</p>
 */
const POLL_INTERVAL = 2000

/** 磁盘指纹（size:mtime）——变了就说明文件被外部改过 */
const diskStamp = ref('')
/** 有本地未保存改动、同时磁盘又变了：不覆盖用户输入，改为显示提示条 */
const externalChanged = ref(false)
let pollTimer: number | null = null

async function readDiskStamp(): Promise<string | null> {
  const target = resolvedPath.value || props.path
  if (!target) return null
  try {
    const res = await statProjectFile(target)
    const data = res.data
    if (!data?.exists) return 'missing'
    return `${data.size}:${data.lastModified}`
  } catch {
    return null
  }
}

/** 记录当前磁盘状态（加载完成 / 保存完成时调用） */
async function syncDiskStamp() {
  const next = await readDiskStamp()
  if (next) diskStamp.value = next
}

async function pollExternalChange() {
  /*
   * 三类不轮询：
   *   · 页面在后台（document.hidden）；
   *   · 这个标签被别的标签盖住了（v-show 隐藏 ⇒ display:none ⇒ offsetParent 为 null）；
   *   · 正在读 / 存。
   * 第二条很关键：工作区最多能开十几个文件标签，全部都在轮询就是成倍的无效请求，
   * 而看不见的标签刷不刷新用户根本感知不到 —— 切回来的第一帧再校验一次就够了。
   */
  if (document.hidden || !rootRef.value?.offsetParent || loading.value || saving.value || !resolvedPath.value) {
    return
  }
  const next = await readDiskStamp()
  if (!next) return
  if (!diskStamp.value) {
    diskStamp.value = next
    return
  }
  if (next === diskStamp.value) return

  diskStamp.value = next
  if (next === 'missing') {
    toast.warning('文件已从磁盘上消失', { description: targetPath.value })
    return
  }
  // 没有本地改动：静默重读，用户看到的就是「AI 改完，编辑器自己跟上了」
  if (!dirty.value) {
    const applied = await load({ silent: true })
    /*
     * 刷新成功刻意不弹提示：AI 一轮可能改好几个文件，每个都弹一条卡片太吵，
     * 而「内容自己变了」本身就是最直接的反馈（与保存成功不弹提示同一个取舍）。
     * 只有一种情况需要打扰用户：读取期间他开始输入了 → 转成顶部提示条。
     */
    if (!applied) externalChanged.value = true
    return
  }
  // 有本地改动：绝不自动覆盖，留给用户决定
  externalChanged.value = true
}

async function reloadFromDisk() {
  externalChanged.value = false
  // 静默重载：用户主动放弃本地修改，但没必要把编辑器重建一次（丢光标 / 滚动位置）
  await load({ silent: true })
}

onMounted(() => {
  pollTimer = window.setInterval(() => void pollExternalChange(), POLL_INTERVAL)
  void syncDiskStamp()
})

onBeforeUnmount(() => {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
})

watch(
  () => [props.path, props.root],
  () => {
    // 换文件：指纹与提示条都归零，否则新文件会沿用上一个文件的状态误判成「被改过」
    diskStamp.value = ''
    externalChanged.value = false
    void load()
  },
  { immediate: true }
)
</script>
