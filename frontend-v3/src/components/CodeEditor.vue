<!--
  代码编辑器（CodeMirror 6）
  ----------------------------------------------------------------------------
  ★ 2026-11-28 重构：从「自研伪富文本（pre+textarea 叠加）」换成 CodeMirror 6。

  为什么换：
    1) 伪富文本每加一个编辑器基本功（行号、当前行高亮、查找、滚动同步）都要自己实现，
       文件已经涨到 800+ 行，还是在「重新发明轮子」；
    2) 下一步要做 FIM 灰字补全，伪富文本需要**像素级光标测量**（镜像 span 测宽度），
       要处理 tab / 全角 / 折行 / 滚动四种边界，是最容易出 bug 的部分；
       CM6 的 Decoration.widget 直接锚定文档位置，完全不需要算像素。

  为什么不是 Monaco：项目用 Vite 8（很新），Monaco 依赖 worker + 构建插件，
  那类插件普遍滞后于 mainline Vite；CM6 是纯 ESM，Vite 原生支持，零构建配置。

  数据接缝保持不变（调用方零改动）：
    props.modelValue / emit('update:modelValue')
    props.original  → 未保存标记
    emit('save')    → 保存动作由父级注入（本组件不直接调接口）
    emit('close')
-->
<template>
  <div ref="rootEl" class="cc-code-ed" :class="{ 'is-readonly': effectiveReadonly }">
    <!-- 头部：路径 / 语言 / 未保存 / 只读原因 / 操作 -->
    <div class="cc-code-ed__head">
      <span class="cc-code-ed__path" :title="path">
        <template v-for="(segment, index) in pathSegments" :key="index">
          <span
            class="cc-code-ed__path-seg"
            :class="{ 'is-file': index === pathSegments.length - 1 }"
          >{{ segment }}</span>
          <svg
            v-if="index < pathSegments.length - 1"
            class="cc-i cc-code-ed__path-chev"
          ><use href="#i-chev" /></svg>
        </template>
      </span>
      <span class="cc-code-ed__lang">{{ langLabel }}</span>
      <span v-if="dirty && !effectiveReadonly" class="cc-code-ed__dirty">未保存</span>
      <span v-if="sizeVerdict.tooLarge" class="cc-code-ed__limit" :title="sizeVerdict.reason">只读</span>
      <span class="cc-code-ed__spacer" />
      <!--
        Markdown 视图切换：只在 .md 文件出现。
        和右侧的编辑操作（格式化 / 还原 / 打开）分属两组：这是「换个看法」，不是「改内容」。
      -->
      <button
        v-if="isMarkdown"
        type="button"
        class="cc-code-ed__mdv"
        :class="{ 'is-on': mdView !== 'source' }"
        :title="mdViewTitle"
        @click="cycleMarkdownView"
      >
        <svg class="cc-i cc-i--sm"><use :href="mdView === 'source' ? '#i-eye' : '#i-book'" /></svg>
        <span class="cc-code-ed__mdv-label">{{ mdViewLabel }}</span>
      </button>
      <slot name="actions" />
      <!--
        补全模式切换。放在编辑器头部而不是设置页：
        它是「随手切」的偏好——写小脚本时切手动省 token，改大文件时切自动更省事，
        进两层菜单才能切的话没人会用。
      -->
      <button
        class="cc-code-ed__fim-mode"
        :class="{ 'is-manual': settings.fimMode === 'manual' }"
        :title="settings.fimMode === 'manual'
          ? '代码补全：手动（Alt+Q 触发 · Tab 接受 · Esc 取消）｜点击切回自动'
          : '代码补全：自动（停止输入 350ms 触发）｜点击切换到手动（Alt+Q 触发）'"
        @click="toggleFimMode"
      >
        {{ settings.fimMode === 'manual' ? '手动' : '自动' }}
      </button>
      <!-- 查找交给 CM6 官方面板：比自己画一个输入框+上一个/下一个更省事，也更准 -->
      <button class="cc-icon-btn cc-icon-btn--sm" title="查找（Ctrl+F）" @click="openFind">
        <svg class="cc-i cc-i--sm"><use href="#i-search" /></svg>
      </button>
      <button
        v-if="!effectiveReadonly"
        class="cc-icon-btn cc-icon-btn--sm"
        :title="saving ? '保存中…' : '保存（Ctrl+S）'"
        :disabled="saving || !dirty"
        @click="requestSave"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-check" /></svg>
      </button>
      <button v-if="showClose" class="cc-icon-btn cc-icon-btn--sm" title="关闭" @click="emit('close')">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <!--
      主体：源码 / 对照 / 仅预览
      ----------------------------------------------------------------------------
      ★ 源码容器**始终存在**，只是「仅预览」时 display:none。
      原因是 CodeMirror 实例绑定在 .cc-code-ed__cm 这个 DOM 上，一旦被 v-if 销毁重建，
      编辑器就抓不回新节点了（表现为切回源码后一片空白）。宽度比例走 CSS 变量，
      不在 JS 里改结构。
    -->
    <div
      ref="bodyRef"
      class="cc-code-ed__body"
      :class="{ 'is-md-split': showSplit, 'is-md-only': showPreviewOnly }"
      :style="mdBodyStyle"
    >
      <div class="cc-code-ed__source">
        <!-- CM6 挂载点 -->
        <div ref="hostRef" class="cc-code-ed__cm" />
      </div>

      <div
        v-if="showSplit"
        class="cc-code-ed__mdbar"
        title="拖动调整源码与预览的宽度，双击恢复 1:1"
        @pointerdown="onMdResizeStart"
        @dblclick="resetMdRatio"
      />

      <MarkdownPreview
        v-if="showPreview"
        class="cc-code-ed__mdpv"
        :content="modelValue ?? ''"
        :path="path"
        :root="root"
        :scroll-line="mdScrollLine"
        :only="showPreviewOnly"
        @close="setMarkdownView('source')"
        @toggle-only="toggleMarkdownOnly"
        @open-file="emit('open-file', $event)"
        @scroll-to-line="onPreviewScrollLine"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Annotation, Compartment, EditorState, StateEffect, StateField, type Extension, type Range } from '@codemirror/state'
import {
  Decoration,
  type DecorationSet,
  EditorView,
  WidgetType,
  drawSelection,
  highlightActiveLine,
  highlightActiveLineGutter,
  keymap,
  lineNumbers
} from '@codemirror/view'
import { defaultKeymap, history, historyKeymap, indentWithTab } from '@codemirror/commands'
import { highlightSelectionMatches, openSearchPanel, searchKeymap } from '@codemirror/search'
import {
  HighlightStyle,
  StreamLanguage,
  bracketMatching,
  indentOnInput,
  syntaxHighlighting,
  syntaxTree
} from '@codemirror/language'
import { tags as t } from '@lezer/highlight'
import type { SyntaxNode } from '@lezer/common'
import { requestCompletion } from '../api/code'
import { useSettingsStore } from '../store/settings'
import { toast } from '../utils/toast'
import { resolveBase } from '../utils/themes'
import { formatCode } from '../utils/format'
/* Markdown 三态视图 / 分隔条拖拽 / 双向滚动联动（自带监听与持久化边界） */
import { useMarkdownView } from '../composables/useMarkdownView'

/** 补全模式（auto / manual）就存在 settings store 里，随 persist 记住 */
const settings = useSettingsStore()
import { closeBrackets, closeBracketsKeymap } from '@codemirror/autocomplete'
import { javascript } from '@codemirror/lang-javascript'
import { json } from '@codemirror/lang-json'
import { autoCloseTags, html } from '@codemirror/lang-html'
import { css } from '@codemirror/lang-css'
import { markdown } from '@codemirror/lang-markdown'
import { python } from '@codemirror/lang-python'
import { java } from '@codemirror/lang-java'
import { sql } from '@codemirror/lang-sql'
import { xml } from '@codemirror/lang-xml'
/*
 * CodeMirror 6 只为常见语言出了独立包，脚本 / 配置类没有对应的 lang-*，
 * 统一走 legacy-modes（CM5 时代的高亮规则，用 StreamLanguage 包一层）。
 * 精度不如官方包，但足以把注释 / 字符串 / 关键字 / 数字区分开，
 * 比「整份纯文本不显示颜色」强得多。
 */
import { shell } from '@codemirror/legacy-modes/mode/shell'
import { powerShell } from '@codemirror/legacy-modes/mode/powershell'
import { dockerFile } from '@codemirror/legacy-modes/mode/dockerfile'
import { diff } from '@codemirror/legacy-modes/mode/diff'
import { yaml as yamlMode } from '@codemirror/legacy-modes/mode/yaml'
import { properties } from '@codemirror/legacy-modes/mode/properties'
import { c, cpp, csharp, kotlin } from '@codemirror/legacy-modes/mode/clike'
import { go } from '@codemirror/legacy-modes/mode/go'
import { ruby } from '@codemirror/legacy-modes/mode/ruby'
import { swift } from '@codemirror/legacy-modes/mode/swift'
import { groovy } from '@codemirror/legacy-modes/mode/groovy'
import {
  checkFileSize,
  detectLanguage,
  languageLabel
} from '../utils/language-detect'

const props = withDefaults(
  defineProps<{
    /** 文件路径（用于语言推断与头部展示） */
    path?: string
    /**
     * 当前 Agent 工作目录：预览解析 Markdown 里的相对图片 / 链接时作基准。
     * 不传也能打开文件，只是相对路径解析不出来。
     */
    root?: string
    /** 当前内容（v-model） */
    modelValue?: string
    /** 磁盘上的原始内容：与 modelValue 不同即视为未保存 */
    original?: string
    /** 强制只读（只读模式下不显示保存按钮） */
    readonly?: boolean
    /** 保存中：禁用保存按钮并改文案 */
    saving?: boolean
    /** 是否显示右上角关闭按钮（抽屉内嵌时用） */
    showClose?: boolean
    /**
     * 滚动并高亮到这一行（1 起，0 表示不需要）。
     * Ctrl+左键跳转定义时由父级写进来；值变化就滚一次。
     */
    revealLine?: number
    /**
     * 跳转时间戳：与 revealLine 成对变化。
     * 没有它的话「第二次跳到同一文件的同一行」值不变，watch 不触发，用户会觉得点了没反应。
     */
    revealAt?: number
    /**
     * 项目内可跳转的符号集合（类型名 + 方法名），由后端索引提供。
     * 空集合表示「不知道」（拉取中/失败），此时不做过滤，保留启发式判断。
     */
    knownSymbols?: Set<string>
    /**
     * 格式化触发计数：父级每 +1 就执行一次格式化。
     *
     * <p>用计数器而不是布尔开关，是为了「连续点两次也能各自生效」——
     * 布尔值第二次点没有变化，watch 不会触发。</p>
     */
    formatTick?: number
  }>(),
  {
    path: '',
    root: '',
    modelValue: '',
    original: '',
    readonly: false,
    saving: false,
    showClose: false,
    revealLine: 0,
    revealAt: 0,
    knownSymbols: () => new Set<string>(),
    formatTick: 0
  }
)

/**
 * 路径分段：完整绝对路径太长——一行铺满整个头部，还会把语言标签和操作按钮挤到边缘。
 * 这里只取末 4 段（与旧版顶部面包屑同口径），完整路径仍放在 title 上，悬停即可确认。
 * 反斜杠统一成正斜杠再拆，Windows 路径也能正确分段。
 */
const pathSegments = computed(() => {
  const raw = props.path || ''
  if (!raw) return []
  return raw.replace(/\\/g, '/').split('/').filter(Boolean).slice(-4)
})

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'save'): void
  (e: 'close'): void
  /** Ctrl / ⌘ + 左键点了某个标识符：交给父级去查定义并跳转 */
  (e: 'go-definition', payload: { symbol: string; line: number }): void
  /** Markdown 预览里点了本地链接：交给父级打开（工作区开标签 / 文件树切换文件） */
  (e: 'open-file', path: string): void
}>()

/* ---------------- 派生状态 ---------------- */

/** 统一换行：CRLF / CR 一律当 LF，否则同一份内容会被判成「改动过」 */
function normalize(text: string): string {
  return (text ?? '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
}

const language = computed(() => detectLanguage(props.path))
const langLabel = computed(() => languageLabel(language.value))
const sizeVerdict = computed(() => checkFileSize(props.modelValue ?? ''))
const effectiveReadonly = computed(() => props.readonly || sizeVerdict.value.tooLarge)
const dirty = computed(() => normalize(props.modelValue ?? '') !== normalize(props.original ?? ''))

/* ---------------- Markdown 视图（源码 / 左右对照 / 仅预览） ---------------- */

/**
 * 预览组件异步加载：预览只在 .md 文件里用到，
 * 静态引入会让所有打开文本文件的人都多下载一份渲染代码。
 */
const MarkdownPreview = defineAsyncComponent(() => import('./MarkdownPreview.vue'))

const isMarkdown = computed(() => language.value === 'markdown')

/**
 * 容器宽度：太窄时分栏会把两边都压成一条缝（文件树内嵌编辑器尤其明显）。
 * 具体阈值与三态切换在 useMarkdownView 里（500px = 每边至少 240px 正文）。
 */
const rootEl = ref<HTMLElement | null>(null)
const containerWidth = ref(0)

/* ---------------- CM6 实例 ---------------- */
/* 声明放在 composable 之前：getter 虽是惰性调用，但不依赖声明顺序更稳（避免以后加 immediate 时踩 TDZ） */
const hostRef = ref<HTMLElement | null>(null)
const bodyRef = ref<HTMLElement | null>(null)
let view: EditorView | null = null
let widthObserver: ResizeObserver | null = null

/**
 * Markdown 视图状态机下沉到 composable：三态切换、分隔条拖拽、双向滚动联动
 * 各自都有 window 监听 / rAF / 持久化边界，留在组件里既难清理也难复用。
 */
const {
  mdView,
  mdScrollLine,
  showSplit,
  showPreviewOnly,
  showPreview,
  mdBodyStyle,
  mdViewTitle,
  mdViewLabel,
  setMarkdownView,
  cycleMarkdownView,
  toggleMarkdownOnly,
  resetMdRatio,
  onMdResizeStart,
  onSourceScroll,
  onPreviewScrollLine
} = useMarkdownView({
  isMarkdown: () => isMarkdown.value,
  containerWidth: () => containerWidth.value,
  body: () => bodyRef.value,
  view: () => view
})

/**
 * 可重配置槽位：语言、只读状态会随文件变化，用 Compartment 单独换掉，
 * 不必销毁重建编辑器（重建会丢撤销栈和滚动位置）。
 */
const langSlot = new Compartment()
const readonlySlot = new Compartment()
/**
 * 自动折行：只对 Markdown 生效。
 * 分栏后源码侧只有几百像素，长段落横向滚动会完全没法边改边看；
 * 其他语言保持不折行（缩进与对齐是代码语义的一部分）。
 */
const wrapSlot = new Compartment()

/** 按 detectLanguage 的结果挑语言扩展；不认识的返回空数组（纯文本） */
function languageExtension() {
  switch (language.value) {
    case 'javascript':
      return javascript()
    case 'typescript':
      return javascript({ typescript: true })
    case 'json':
      return json()
    // Vue SFC 没有官方 CM6 语言包，按 HTML 处理（template/script/style 三段都能正确高亮）
    case 'vue':
    case 'html':
      return html()
    case 'xml':
      return xml()
    case 'css':
    case 'scss':
    case 'less':
      return css()
    case 'markdown':
      return markdown()
    case 'python':
      return python()
    case 'java':
      return java()
    case 'sql':
      return sql()
    /* 以下没有官方 lang-* 包，统一用 legacy-modes（StreamLanguage 包装） */
    case 'bash':
      return StreamLanguage.define(shell)
    case 'powershell':
      return StreamLanguage.define(powerShell)
    case 'yaml':
      return StreamLanguage.define(yamlMode)
    case 'ini':
      return StreamLanguage.define(properties)
    case 'dockerfile':
      return StreamLanguage.define(dockerFile)
    case 'diff':
      return StreamLanguage.define(diff)
    case 'c':
      return StreamLanguage.define(c)
    case 'cpp':
      return StreamLanguage.define(cpp)
    case 'csharp':
      return StreamLanguage.define(csharp)
    case 'kotlin':
      return StreamLanguage.define(kotlin)
    case 'go':
      return StreamLanguage.define(go)
    case 'ruby':
      return StreamLanguage.define(ruby)
    case 'swift':
      return StreamLanguage.define(swift)
    case 'groovy':
      return StreamLanguage.define(groovy)
    // CM6 与 legacy-modes 都没有 Rust：用 C-like 近似（关键字 / 字符串 / 注释大体对得上）
    case 'rust':
      return StreamLanguage.define(c)
    default:
      return []
  }
}

/** 只读配置：两种都要设——readOnly 拦住修改，editable 让光标不再显示 */
function readonlyExtension(readonly: boolean) {
  return [EditorState.readOnly.of(readonly), EditorView.editable.of(!readonly)]
}

/** Markdown 折行，其余语言不折行 */
function wrapExtension() {
  return language.value === 'markdown' ? EditorView.lineWrapping : []
}

/* ---------------- Ghost text（FIM 灰字补全） ---------------- */

/**
 * 灰字补全的实现——选 CM6 而不是自己拼伪富文本，最大理由就在这里。
 *
 * <p>伪富文本方案要先算出「光标在屏幕上第几像素」，再叠一个绝对定位的 span。
 * 那要处理 tab 宽度、全角字符、折行、横向滚动四种边界，每种都会错位。
 * CM6 的 widget 直接挂在**文档位置**上，位置由编辑器自己算，不需要任何像素测量。</p>
 */
class GhostWidget extends WidgetType {
  constructor(readonly text: string) {
    super()
  }

  /** 文本相同则复用同一个 DOM，避免每次 dispatch 都重建节点导致闪烁 */
  eq(other: GhostWidget): boolean {
    return other.text === this.text
  }

  toDOM(): HTMLElement {
    const span = document.createElement('span')
    span.className = 'cc-ghost'
    span.textContent = this.text
    return span
  }

  /** 事件不穿透到 widget 内部，否则点灰字会像点了正文 */
  ignoreEvent(): boolean {
    return true
  }
}

/** 设置灰字：传 null 表示清除 */
const setGhost = StateEffect.define<string | null>()

/**
 * 标记「这次文档变化来自外部回写」，不是用户在打字。
 *
 * <p>用途：打开文件、父级更新 modelValue 时，我们会 dispatch 一次全文替换。
 * 那也是一次 docChanged，如果不区分，就会在「用户还没碰键盘」的时候
 * 白发一次补全请求（而且前缀是整份文件，白花 token）。</p>
 */
const ExternalSync = Annotation.define<boolean>()

/**
 * 当前灰字文本。
 *
 * <p>一旦文档或选区变化就自动清空——灰字是对「某个确定光标位置」的预测，
 * 用户一动，那个预测就不再对应任何东西了，继续显示会误导。</p>
 */
const ghostField = StateField.define<string | null>({
  create: () => null,
  update(value, tr) {
    for (const effect of tr.effects) {
      if (effect.is(setGhost)) return effect.value
    }
    if (tr.docChanged || tr.selection) return null
    return value
  }
})

/** 把 ghostField 里的文本渲染成光标处的一个 widget */
const ghostDecoration: Extension = EditorView.decorations.compute([ghostField], state => {
  const text = state.field(ghostField)
  if (!text) return Decoration.none
  const head = state.selection.main.head
  // side: 1 让 widget 排在光标右侧，不会被光标本身挤到前面
  return Decoration.set([
    Decoration.widget({ widget: new GhostWidget(text), side: 1 }).range(head)
  ])
})

/**
 * Tab 接受 / Esc 取消。
 *
 * <p>必须排在 indentWithTab **之前**：CM6 的快捷键按数组顺序试探，先注册的赢得这次按键。
 * 否则 Tab 会先被缩进吃掉，灰字永远接受不了。</p>
 */
const ghostKeymap = keymap.of([
  {
    // 手动触发补全。Alt+Q 是单手键位（左拇指 + 左无名指），高频操作不用换手。
    // 两种模式下都生效：自动模式下按它可以立刻打断 350ms 等待、马上请求。
    key: 'Alt-q',
    preventDefault: true,
    run: () => {
      // 先取消待触发的自动补全，避免和这次手动触发撞在一起
      window.clearTimeout(completionTimer)
      void fetchCompletion()
      return true
    }
  },
  {
    key: 'Tab',
    run: view => {
      const text = view.state.field(ghostField)
      if (!text) return false
      const head = view.state.selection.main.head
      view.dispatch({
        changes: { from: head, insert: text },
        effects: setGhost.of(null),
        selection: { anchor: head + text.length }
      })
      return true
    }
  },
  {
    key: 'Escape',
    run: view => {
      if (!view.state.field(ghostField)) return false
      view.dispatch({ effects: setGhost.of(null) })
      return true
    }
  }
])

/**
 * 后端明确说「没启用 / 没配置」时，本会话不再请求。
 *
 * <p>否则用户每敲一个字都会往一个必然失败的接口发请求——
 * 既浪费带宽，也会把控制台刷满失败的 XHR。</p>
 */
let fimDisabled = false

/* ==================== 语法高亮：VSCode 风格配色 ==================== */

/**
 * 为什么不用 {@code defaultHighlightStyle}：
 * 它是为**浅色背景**设计的（关键字 #708 紫、字符串 #a11 深红、类型 #085 墨绿），
 * 放到深色底上（#1e1e1e 级）对比度过剩，满屏荧光色 —— 用户反馈「太浮夸」。
 *
 * 这里换成 VSCode 默认主题的取色（Dark+ / Light+），特点是：
 *   1) 色相少：关键字蓝、控制流紫、类型青、字符串橙、数字浅绿、函数黄、变量浅蓝；
 *   2) 饱和度低，深色下不刺眼、浅色下不脏；
 *   3) 标点 / 运算符 / 普通标识符**不额外上色**（跟随正文前景），层次靠缩进与字重。
 *
 * 说明：tags 里没有「Java 注解」这个语义，lezer-java 会把 `@Xxx` 归到 meta/annotation，
 * 两者都取函数的黄色（与 VSCode 一致）。
 */
const darkHighlight = HighlightStyle.define([
  { tag: t.comment, color: '#6A9955' },
  { tag: [t.keyword, t.modifier, t.definitionKeyword], color: '#569CD6' },
  { tag: [t.controlKeyword, t.moduleKeyword, t.operatorKeyword], color: '#C586C0' },
  { tag: [t.typeName, t.className, t.namespace], color: '#4EC9B0' },
  { tag: [t.number, t.bool, t.null, t.atom], color: '#B5CEA8' },
  { tag: [t.string, t.special(t.string), t.regexp], color: '#CE9178' },
  { tag: [t.function(t.variableName), t.function(t.propertyName), t.labelName], color: '#DCDCAA' },
  { tag: [t.variableName, t.propertyName, t.attributeName], color: '#9CDCFE' },
  { tag: [t.annotation, t.meta], color: '#DCDCAA' },
  { tag: [t.constant(t.variableName), t.standard(t.variableName)], color: '#4FC1FF' },
  /*
   * 以下是「多语言共用」的补充：
   *   · tagName / attributeValue —— HTML、Vue、XML 用。之前配色表漏了这两项，
   *     标签名与属性值只落到默认前景色，看起来就像「没高亮」；
   *   · markdown 的标题 / 强调 / 链接 —— 编辑器里直接看 .md 源码时靠它区分层级。
   */
  { tag: [t.tagName], color: '#569CD6' },
  { tag: [t.attributeValue], color: '#CE9178' },
  { tag: [t.heading], color: '#569CD6', fontWeight: 'bold' },
  { tag: [t.emphasis], fontStyle: 'italic' },
  { tag: [t.strong], fontWeight: 'bold' },
  { tag: [t.link, t.url], color: '#569CD6', textDecoration: 'underline' },
  { tag: [t.strikethrough], textDecoration: 'line-through' },
  { tag: [t.quote], color: '#6A9955' },
  { tag: t.invalid, color: '#F44747' }
])

const lightHighlight = HighlightStyle.define([
  { tag: t.comment, color: '#008000' },
  { tag: [t.keyword, t.modifier, t.definitionKeyword], color: '#0000FF' },
  { tag: [t.controlKeyword, t.moduleKeyword, t.operatorKeyword], color: '#AF00DB' },
  { tag: [t.typeName, t.className, t.namespace], color: '#267F99' },
  { tag: [t.number, t.bool, t.null, t.atom], color: '#098658' },
  { tag: [t.string, t.special(t.string), t.regexp], color: '#A31515' },
  { tag: [t.function(t.variableName), t.function(t.propertyName), t.labelName], color: '#795E26' },
  { tag: [t.variableName, t.propertyName, t.attributeName], color: '#001080' },
  { tag: [t.annotation, t.meta], color: '#795E26' },
  { tag: [t.constant(t.variableName), t.standard(t.variableName)], color: '#0070C1' },
  /* 与深色版一一对应的多语言补充（VSCode Light+ 取值：HTML 标签深红、属性值同字符串） */
  { tag: [t.tagName], color: '#800000' },
  { tag: [t.attributeValue], color: '#A31515' },
  { tag: [t.heading], color: '#0000FF', fontWeight: 'bold' },
  { tag: [t.emphasis], fontStyle: 'italic' },
  { tag: [t.strong], fontWeight: 'bold' },
  { tag: [t.link, t.url], color: '#0000FF', textDecoration: 'underline' },
  { tag: [t.strikethrough], textDecoration: 'line-through' },
  { tag: [t.quote], color: '#008000' },
  { tag: t.invalid, color: '#CD3131' }
])

/**
 * 实际是否深色：与 AppShell 共用同一套解析（utils/themes 的 resolveBase，皮肤取自带基底）。
 * 不读 `<html data-theme>`：首屏渲染时该属性可能还没写入，编辑器会先按浅色高亮闪一下。
 */
const mediaQuery =
  typeof window === 'undefined' ? null : window.matchMedia('(prefers-color-scheme: dark)')
const systemDark = ref(mediaQuery ? mediaQuery.matches : false)
const isDark = computed(() => resolveBase(settings.theme, systemDark.value) === 'dark')

/** 高亮样式放进 Compartment：主题切换只重配这一项，不重建编辑器（不丢 undo 历史与光标） */
const highlightSlot = new Compartment()

/**
 * 主题：全部走 CSS 变量，自动跟随浅色/深色，不需要维护两套配色。
 * 注意 font-family / line-height 必须与 .cm-content 一致，否则行号与正文会错位。
 */
const theme = EditorView.theme({
  '&': {
    height: '100%',
    fontSize: '13px',
    backgroundColor: 'transparent',
    color: 'var(--text-1)'
  },
  '&.cm-focused': { outline: 'none' },
  '.cm-scroller': {
    fontFamily: 'var(--mono)',
    lineHeight: '20px',
    overflow: 'auto'
  },
  '.cm-content': { padding: '8px 0', caretColor: 'var(--text-1)' },
  '.cm-gutters': {
    backgroundColor: 'transparent',
    border: 'none',
    color: 'var(--text-4)',
    paddingLeft: '4px'
  },
  '.cm-activeLine': { backgroundColor: 'var(--card-2)' },
  '.cm-activeLineGutter': { backgroundColor: 'transparent', color: 'var(--text-2)' },
  /*
   * 选区颜色。
   *
   * <p><b>必须用这条超长选择器</b>：CodeMirror 的 drawSelection baseTheme 里写的是
   * {@code &.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground}
   * —— 4 个类的子选择器，特异性远高于普通的 {@code .cm-selectionBackground}。
   * 上一版就是因为特异性不够被 baseTheme 覆盖，颜色一直没变（用户反馈「还是没颜色」）。</p>
   *
   * <p>三组选择器分别覆盖：聚焦态（drawSelection 绘制的层）、非聚焦态、以及
   * 浏览器原生选区（输入法预编辑等场景）。色值用 32% 的 accent：
   * 浅色主题下是明显的淡紫，深色主题下是明显的紫灰。</p>
   */
  '&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground, .cm-selectionBackground, .cm-content ::selection': {
    backgroundColor: 'color-mix(in srgb, var(--accent) 32%, transparent)'
  },
  '.cm-cursor': { borderLeftColor: 'var(--text-1)' },
  /* Ctrl 按住时的「可跳转」下划线（Decoration 由 jumpableField 提供） */
  '.cm-jumpable': {
    textDecoration: 'underline',
    textDecorationStyle: 'dotted',
    textUnderlineOffset: '2px',
    cursor: 'pointer'
  },
  '.cm-panels': { backgroundColor: 'transparent', color: 'var(--text-2)', border: 'none' },
  /*
   * 查找 / 替换面板（Ctrl+F）——
   * 官方面板默认是「占一整行高度的顶栏 + 浏览器原生按钮」，深色主题下很突兵，
   * 还会把正文挤下一行。这里改成浮层卡片：绝对定位靠右上，不占编辑区高度；
   * 输入框 / 按钮 / 复选框全部走设计 token，与面板其余控件一致。
   * 官方用 <br> 分「查找」「替换」两行，隐掉后交给 flex 自动换行：
   * 宽屏就是一行两个输入框，窄面板（400px 代码视角）自动塔成两行。
   */
  '.cm-panels-top': {
    position: 'absolute',
    top: '0',
    right: '14px',
    left: 'auto',
    zIndex: '30',
    border: 'none'
  },
  '.cm-search': {
    display: 'flex',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: '6px',
    margin: '8px 0',
    padding: '8px 10px',
    border: '1px solid var(--border)',
    borderRadius: 'var(--r-md)',
    background: 'var(--card)',
    boxShadow: 'var(--shadow-lg)',
    fontFamily: 'var(--font)',
    fontSize: 'var(--fs-xs)'
  },
  '.cm-search br': { display: 'none' },
  '.cm-search input.cm-textfield': {
    height: '26px',
    padding: '0 8px',
    minWidth: '150px',
    border: '1px solid var(--border-strong)',
    borderRadius: 'var(--r-xs)',
    background: 'var(--card-2)',
    color: 'var(--text-1)',
    fontSize: 'var(--fs-xs)',
    outline: 'none'
  },
  '.cm-search input.cm-textfield:focus': {
    borderColor: 'var(--accent)',
    boxShadow: '0 0 0 3px var(--accent-ring)'
  },
  '.cm-search button': {
    height: '24px',
    padding: '0 8px',
    border: '1px solid transparent',
    borderRadius: 'var(--r-xs)',
    background: 'transparent',
    color: 'var(--text-2)',
    fontSize: 'var(--fs-xs)',
    cursor: 'pointer'
  },
  '.cm-search button:hover': { background: 'var(--card-2)', color: 'var(--text-1)' },
  '.cm-search button[name=close]': { color: 'var(--text-3)', fontWeight: '600' },
  '.cm-search button[name=close]:hover': { color: 'var(--danger)' },
  '.cm-search label': {
    display: 'inline-flex',
    alignItems: 'center',
    gap: '4px',
    color: 'var(--text-3)',
    fontSize: 'var(--fs-xs)'
  },
  '.cm-search input[type=checkbox]': { accentColor: 'var(--accent)', width: '12px', height: '12px' },
  /*
   * 搜索命中高亮：42% 在暗色主题下偏暗（与深底混完只剩深棕，扫一眼看不出来），
   * 提到 55% + 一圈 outline —— 背景只负责「有我」，描边负责「在哪」，两重才够醒目。
   */
  '.cm-searchMatch': {
    backgroundColor: 'color-mix(in srgb, var(--warn) 55%, transparent)',
    outline: '1px solid color-mix(in srgb, var(--warn) 78%, transparent)',
    borderRadius: '2px'
  },
  /*
   * 当前命中的那一个用主色高亮、其余命中用告警色：
   * 全部同色时用户看不出「回车跳到了哪一个」，长文件里尤其明显。
   * 这也是 VS Code / Chrome 的惯例配色分工。
   */
  '.cm-searchMatch-selected': {
    backgroundColor: 'color-mix(in srgb, var(--accent) 62%, transparent)',
    outline: '1px solid var(--accent)'
  },
  /*
   * 选中文本后其余相同文本的淡色标记（highlightSelectionMatches）：
   * 默认是淡绿色，与全站紫色主色不搭，也偏弱，统一改成主色系。
   */
  '.cm-selectionMatch': {
    backgroundColor: 'color-mix(in srgb, var(--accent) 26%, transparent)',
    outline: '1px solid color-mix(in srgb, var(--accent) 34%, transparent)'
  }
})

/**
 * Ctrl / ⌘ + 左键：跳转到定义。
 *
 * <p>走 domEventHandlers 而不是 keymap —— keymap 管键盘，鼠标事件在 DOM 层更直接，
 * 还能顺手 preventDefault 掉浏览器默认的「按住 Ctrl 拖选」行为，避免点一下就选中一片。</p>
 *
 * <p>取词用 {@code state.wordAt(pos)}：CodeMirror 按语言规则识别标识符边界，
 * 比自己用正则从行里抠更准（能正确处理 $、_ 等字符）。</p>
 */
const goDefinition = EditorView.domEventHandlers({
  mousedown(event, view) {
    if (event.button !== 0 || (!event.ctrlKey && !event.metaKey)) return false
    const pos = view.posAtCoords({ x: event.clientX, y: event.clientY })
    if (pos == null) return false
    const word = view.state.wordAt(pos)
    if (!word) return false
    const symbol = view.state.sliceDoc(word.from, word.to)
    if (!/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(symbol)) return false
    event.preventDefault()
    emit('go-definition', { symbol, line: view.state.doc.lineAt(pos).number })
    return true
  }
})

/* ---------------- Ctrl 按住时的「可跳转」下划线 ---------------- */

/** 这些词即使命中也不画下划线：跳过去没有意义，只会把整屏改成虚线海 */
const NOT_JUMPABLE = new Set([
  'public', 'private', 'protected', 'static', 'final', 'abstract', 'synchronized', 'native', 'transient',
  'class', 'interface', 'enum', 'record', 'extends', 'implements', 'package', 'import', 'return',
  'void', 'int', 'long', 'short', 'byte', 'char', 'float', 'double', 'boolean', 'var', 'let', 'const',
  'if', 'else', 'for', 'while', 'switch', 'case', 'catch', 'try', 'throw', 'throws', 'finally',
  'this', 'super', 'null', 'true', 'false', 'new', 'instanceof',
  'function', 'export', 'default', 'async', 'await', 'type', 'interface'
])

const setJumpable = StateEffect.define<DecorationSet>()

const jumpableField = StateField.define<DecorationSet>({
  create: () => Decoration.none,
  update(value, tr) {
    for (const effect of tr.effects) {
      if (effect.is(setJumpable)) return effect.value
    }
    // 文档一改，旧位置全部错位：直接清空，下次按键重算
    return tr.docChanged ? Decoration.none : value
  },
  provide: field => EditorView.decorations.from(field)
})

/**
 * 这个词是不是「声明本身的名字」（而不是被使用的地方）。
 *
 * <p><b>为什么必须按语法位置判断，而不是按名字过滤</b>：
 * {@code LogController} 自己声明了 {@code getAvailableDates()}，
 * 同时第 29 行又调用 {@code logService.getAvailableDates()}。
 * 如果按名字把 {@code getAvailableDates} 从符号表里删掉，声明处和调用处会一起消失 ——
 * 而调用处恰恰是真正需要跳转的地方。</p>
 *
 * <p>Lezer 语法里声明名被包在 {@code definition} 节点里（方法名 / 类型名 / 变量名都是），
 * 使用处则是普通的 {@code identifier} / {@code PropertyName}。</p>
 */
function isDeclarationName(state: EditorState, from: number, to: number): boolean {
  const tree = syntaxTree(state)
  if (!tree.length) return false
  const node: SyntaxNode | null = tree.resolveInner(from, 1)
  if (!node) return false
  if (node.name === 'definition') return true
  // 名字 token 通常是 identifier，外面再包一层 definition
  return /^(identifier|Identifier)$/.test(node.name) && node.parent?.name === 'definition'
}

/**
 * 这段文本是否落在「真正的代码」上（而不是注释 / 字符串里）。
 *
 * <p>用语法树判断而不是正则：注释里写 {@code // 返回 List}、字符串里写 {@code "update("}
 * 都太常见，正则区分不出来，画上虚线却没有任何可跳的目标。</p>
 *
 * <p>只探测词的首尾两个位置：整段在注释里时首尾必然都在注释节点内，够用且省。</p>
 */
function isPlainCode(state: EditorState, from: number, to: number): boolean {
  const tree = syntaxTree(state)
  // 没有语法树（纯文本 / 未识别语言）就不做限制，保持原行为
  if (!tree.length) return true
  const probes = to - from > 1 ? [from, to - 1] : [from]
  for (const pos of probes) {
    for (let node: SyntaxNode | null = tree.resolveInner(pos, 1); node; node = node.parent) {
      if (/comment|string|regexp|char|textblock/i.test(node.name)) return false
    }
  }
  return true
}

/**
 * 重新计算「可视区内哪些符号可以跳」。
 *
 * <p>只看视口范围而不是全文：大文件全文扫描 + 上千个 Decoration 会把按键变成卡顿。</p>
 *
 * <p>三道过滤，从粗到细：</p>
 * <ol>
 *   <li><b>符号表</b>：不在项目索引里的词（{@code String}/{@code List}/{@code HttpServletRequest}
 *       这类 JDK / 三方库类型）本来就跳不过去，画线等于骗人。符号表为空时跳过这道，
 *       退回纯启发式，保证「拉取失败也不至于全都没线」。</li>
 *   <li><b>语法</b>：注释、字符串里的词不画（靠 CodeMirror 语法树判断）。</li>
 *   <li><b>形态</b>：只保留「后面紧跟 ( 的方法」和「首字母大写的类型」。</li>
 * </ol>
 */
function refreshJumpable(view: EditorView, active: boolean) {
  if (!active) {
    view.dispatch({ effects: setJumpable.of(Decoration.none) })
    return
  }
  const ranges: Array<Range<Decoration>> = []
  const { from, to } = view.viewport
  const text = view.state.doc.sliceString(from, to)
  const re = /[A-Za-z_$][A-Za-z0-9_$]*/g
  const known = props.knownSymbols
  const filterBySymbols = !!known && known.size > 0
  let match: RegExpExecArray | null
  while ((match = re.exec(text)) !== null) {
    const word = match[0]
    if (word.length < 2 || NOT_JUMPABLE.has(word)) continue
    // ① 项目里没有这个符号 → 跳不了，不画
    if (filterBySymbols && !known.has(word)) continue
    const start = from + match.index
    const end = start + word.length
    // ② 注释 / 字符串里 → 不画
    if (!isPlainCode(view.state, start, end)) continue
    // ③ 声明处本身（方法名/类名）→ 点了还是这一行，不画；
    //    但同一个名字在别处的**调用**仍然会画（按位置判断，不是按名字）
    if (isDeclarationName(view.state, start, end)) continue
    const tail = text.slice(match.index + word.length, match.index + word.length + 2)
    const looksLikeMethod = tail.startsWith('(') || tail.startsWith(' (')
    const looksLikeType = /^[A-Z]/.test(word)
    // ③ 形态不符 → 不画
    if (!looksLikeMethod && !looksLikeType) continue
    ranges.push(Decoration.mark({ class: 'cm-jumpable' }).range(start, end))
  }
  view.dispatch({ effects: setJumpable.of(Decoration.set(ranges, true)) })
}

/**
 * 修饰键的按下 / 松开 / 失焦。
 *
 * <p>挂在编辑器自己的 DOM 事件上而不是 window：只有编辑器聚焦时按住 Ctrl 才有意义，
 * 也省去了手动管理 window 监听的生命周期（组件销毁时会自动失效）。</p>
 */
const jumpableHint = EditorView.domEventHandlers({
  keydown(event, view) {
    if (event.key === 'Control' || event.key === 'Meta') refreshJumpable(view, true)
    return false
  },
  keyup(event, view) {
    if (event.key === 'Control' || event.key === 'Meta') refreshJumpable(view, false)
    return false
  },
  blur(_event, view) {
    // 切走窗口时 keyup 可能收不到，靠 blur 兜住，避免下划线残留
    refreshJumpable(view, false)
    return false
  }
})

/** 保存 / 格式化快捷键：CM6 不会自动接管，必须显式拦截 */
const saveKeymap = keymap.of([
  {
    key: 'Mod-s',
    preventDefault: true,
    run: () => {
      requestSave()
      return true
    }
  },
  {
    // Shift+Alt+F：VS Code 的「格式化文档」
    key: 'Shift-Alt-f',
    preventDefault: true,
    run: () => {
      doFormat()
      return true
    }
  },
  {
    // Ctrl+Alt+L：IDEA 的「重新格式化代码」，照顾从 IDEA 迁过来的手感
    key: 'Mod-Alt-l',
    preventDefault: true,
    run: () => {
      doFormat()
      return true
    }
  },
  {
    /*
     * Markdown 视图切换：Ctrl / ⌘ + Alt + P（P = preview）。
     *
     * 刻意避开 Ctrl+Shift+V：那个键在 Chromium 里是「粘贴为纯文本」，
     * 占掉它会让用户在 .md 里丢掉一个常用编辑动作，代价不值。
     * 非 Markdown 文件返回 false，不拦截，原行为保留。
     */
    key: 'Mod-Alt-p',
    run: () => {
      if (!isMarkdown.value) return false
      cycleMarkdownView()
      return true
    }
  }
])

/**
 * CodeMirror 内置面板的中文文案。
 *
 * <p>CM6 的查找 / 替换面板默认是英文（Find / Replace / next / previous…），
 * 通过 {@link EditorState.phrases} 覆盖 —— 官方支持的本地化入口，
 * 不需要自己重写面板 DOM（重写就会与 searchKeymap、下一个/上一个行为脱节）。</p>
 */
const CM_PHRASES: Record<string, string> = {
  Find: '查找',
  Replace: '替换',
  next: '下一个',
  previous: '上一个',
  all: '全部',
  'match case': '区分大小写',
  regexp: '正则',
  'by word': '全词',
  replace: '替换',
  'replace all': '全部替换',
  close: '关闭',
  'current match': '当前匹配',
  'on line': '所在行',
  'Go to line': '跳转到行',
  go: '跳转',
  'select all': '全选'
}

function buildState(doc: string) {
  return EditorState.create({
    doc,
    extensions: [
      lineNumbers(),
      highlightActiveLineGutter(),
      highlightActiveLine(),
      drawSelection(),
      history(),
      indentOnInput(),
      bracketMatching(),
      /*
       * 规则式自动配对（不依赖 AI）：
       *   · 输入 ( [ { ' " 自动补上对应的闭符号，光标停在中间；
       *   · 在后括号前输入同一个闭符号时只移动光标（不会变成 ()) ）；
       *   · 在空对里按 Backspace 会把两个一并删掉。
       * 连打两个 { 就是 Vue 的 {{ }}（第二个 { 会在上一步插入的 } 前面再补一层）。
       * 具体行为由各语言包的 closeBrackets 配置决定（字符串 / 注释里不乱补）。
       */
      closeBrackets(),
      /*
       * HTML / Vue 模板里的标签闭合：输入 <div> 回车或 > 时自动补 </div>，
       * 删开标签时也一并删闭标签。只对 html 系语法生效，其他语言不受影响。
       */
      autoCloseTags,
      highlightSelectionMatches(),
      // 语法高亮：VSCode 风格配色（深色 Dark+ / 浅色 Light+），见上方 darkHighlight
      highlightSlot.of(syntaxHighlighting(isDark.value ? darkHighlight : lightHighlight)),
      // ghostKeymap 必须排在含 indentWithTab 的 keymap 之前：CM6 按键按注册顺序试探，
      // 先注册的先响应。反过来的话 Tab 会先被缩进吃掉，灰字永远接受不了。
      ghostKeymap,
      // closeBracketsKeymap 排在前面：它要优先接管 Backspace（删空对时成对删除）
      keymap.of([...closeBracketsKeymap, ...defaultKeymap, ...historyKeymap, ...searchKeymap, indentWithTab]),
      // 查找 / 替换面板中文化（面板本体仍是 CM6 官方实现，行为与本插件完全一致）
      EditorState.phrases.of(CM_PHRASES),
      saveKeymap,
      ghostField,
      ghostDecoration,
      theme,
      // Ctrl / ⌘ + 左键跳转定义
      goDefinition,
      // Ctrl 按住时的「可跳转」下划线（Field 存装饰，Handler 管按键）
      jumpableField,
      jumpableHint,
      // 内容变化 → 抛给父级（不直接改 props，避免单向数据流被打穿）
      EditorView.updateListener.of(update => {
        if (!update.docChanged) return
        emit('update:modelValue', update.state.doc.toString())
        // 外部回写（打开文件 / 父级同步）不是用户输入，不触发补全
        if (update.transactions.some(tr => tr.annotation(ExternalSync))) return
        scheduleCompletion()
      }),
      langSlot.of(languageExtension()),
      wrapSlot.of(wrapExtension()),
      readonlySlot.of(readonlyExtension(effectiveReadonly.value))
    ]
  })
}

onMounted(() => {
  if (!hostRef.value) return
  view = new EditorView({ state: buildState(normalize(props.modelValue)), parent: hostRef.value })
  // 源码滚动 → 预览跟随（passive：滚动回调绝不阻塞渲染线程）
  view.scrollDOM.addEventListener('scroll', onSourceScroll, { passive: true })
  // 容器宽度：低于阈值时不允许分栏（文件树内嵌编辑器只有两三百像素）
  const el = rootEl.value
  if (el) {
    containerWidth.value = el.clientWidth
    if (typeof ResizeObserver !== 'undefined') {
      widthObserver = new ResizeObserver(() => {
        containerWidth.value = rootEl.value?.clientWidth || 0
      })
      widthObserver.observe(el)
    }
  }
  /*
   * 新建标签往往带着「跳转目标行」一起挂载 —— 那时 props.revealLine 在 watch 建立前
   * 就已经是终值，watch 不会再触发，所以这里主动补一次。
   * 放到下一帧：CodeMirror 首次布局（测量行高、算视口）没完成时，
   * scrollIntoView 会量错位置、滚不到位。
   */
  if (props.revealLine > 0) {
    requestAnimationFrame(() => revealTo(props.revealLine))
  }
})

/**
 * 主题切换：只重配高亮 Compartment，不重建编辑器。
 * 重建会丢 undo 历史、光标与滚动位置 —— 用户只是切了深色模式，不该丢这些。
 */
watch(isDark, dark => {
  view?.dispatch({
    effects: highlightSlot.reconfigure(syntaxHighlighting(dark ? darkHighlight : lightHighlight))
  })
})

/**
 * 一键格式化当前文件。
 *
 * <p><b>只替换编辑器内容、不落盘</b>：这次替换会进 undo 历史，用户 Ctrl+Z 就能撤销，
 * 满意后再保存。避免「一键把整个文件改乱，还撤不回来」。</p>
 *
 * <p>Java 走后端（palantir-java-format），其余语言走前端 Prettier —— 分工见 utils/format.ts。</p>
 */
async function doFormat() {
  if (!view) {
    return
  }
  if (props.readonly) {
    toast.warning('只读文件不支持格式化')
    return
  }
  const current = view.state.doc.toString()
  if (!current.trim()) {
    return
  }
  try {
    const formatted = await formatCode(props.path, current)
    if (formatted === current) {
      toast.info('已经是最新格式')
      return
    }
    // 整篇替换：CM6 会把它记为一次可撤销的变更
    view.dispatch({
      changes: { from: 0, to: view.state.doc.length, insert: formatted }
    })
    toast.success('格式化完成（Ctrl+Z 可撤销）')
  } catch (err) {
    toast.error('格式化失败', {
      description: err instanceof Error ? err.message : '请稍后重试'
    })
  }
}

/**
 * 滚动到指定行并把光标放过去。
 *
 * @return false 表示 view 还没建好（onMounted 里会补一次）
 */
function revealTo(lineNo: number): boolean {
  if (!view || !lineNo || lineNo < 1) return false
  // 行号 clamp：目标文件可能刚被外部改短，旧行号会越界
  const target = view.state.doc.line(Math.min(lineNo, view.state.doc.lines))
  view.dispatch({
    selection: { anchor: target.from },
    effects: EditorView.scrollIntoView(target.from, { y: 'center' })
  })
  view.focus()
  return true
}

/**
 * 跳转定义：revealLine / revealAt 任一变化就滚一次。
 *
 * <p>带 revealAt 是为了「跳到同一文件的同一行」也能重新滚动 ——
 * 只看 line 时值没变、watch 不触发，用户看到的就是「点了完全没反应」。</p>
 */
watch(
  () => [props.revealLine, props.revealAt] as const,
  ([lineNo]) => {
    revealTo(lineNo)
  }
)

/** 父级点「格式化」按钮：计数器变化即执行 */
watch(
  () => props.formatTick,
  tick => {
    if (tick) {
      doFormat()
    }
  }
)

/** auto 模式下跟随系统深浅色：只在 systemDark 变化时影响 isDark（见其 computed） */
function onSystemThemeChange(event: MediaQueryListEvent) {
  systemDark.value = event.matches
}
mediaQuery?.addEventListener('change', onSystemThemeChange)
onBeforeUnmount(() => mediaQuery?.removeEventListener('change', onSystemThemeChange))

onBeforeUnmount(() => {
  // 必须先取消待触发的补全：否则组件卸载后定时器仍会醒来，
  // 拿着已经置空的 view 去发一次没人要的请求（fetchCompletion 会早退，但请求本身已发出）
  window.clearTimeout(completionTimer)
  // 让在途请求的结果回来后被丢弃
  completionSeq++
  // 滚动监听挂在 CM6 的滚动容器上：先解绑再销毁，否则销毁过程中还可能触发一次回调
  // （拖拽监听与滚动 rAF 已随 useMarkdownView 的 scope 一起释放，这里不再重复清理）
  view?.scrollDOM.removeEventListener('scroll', onSourceScroll)
  widthObserver?.disconnect()
  widthObserver = null
  view?.destroy()
  view = null
})

/**
 * 外部内容变化 → 写回编辑器。
 *
 * <p>必须先比较「当前文档内容」，否则会死循环：
 * 用户输入 → emit → 父级更新 modelValue → 这里再 dispatch → 又触发 updateListener → …</p>
 */
watch(
  () => props.modelValue,
  value => {
    if (!view) return
    const next = normalize(value ?? '')
    if (next === view.state.doc.toString()) return
    view.dispatch({
      changes: { from: 0, to: view.state.doc.length, insert: next },
      // 打上标记：这是外部回写，updateListener 见到就不会触发补全
      annotations: ExternalSync.of(true)
    })
  }
)

/**
 * 切换文件：换语言 + 回到顶部 + **清掉灰字**。
 *
 * <p>最后一点是必需的，而且当初漏了：这里只重配语言、不动文档内容，
 * 所以 ghostField 的「文档变了就失效」保护不会触发。结果是——在文件 A 的光标处
 * 出现了补全，切到文件 B 后，那段灰字会**原样出现在文件 B 的光标位置**，
 * 看起来就像 B 里本来就有这段内容。</p>
 *
 * <p>撤销栈同理不用清：history 是按文档状态隔离的，切文件后自然走不到上一个文件的步骤。</p>
 */
watch(
  () => props.path,
  () => {
    // 换文件后预览从文档顶部开始，旧行号对新文件没有意义
    mdScrollLine.value = 0
    if (!view) return
    view.dispatch({
      effects: [
        setGhost.of(null),
        langSlot.reconfigure(languageExtension()),
        // 换文件要同步换折行策略（Markdown 折行、代码不折行）
        wrapSlot.reconfigure(wrapExtension()),
        EditorView.scrollIntoView(0, { y: 'start' })
      ]
    })
  }
)

/** 只读状态变化：重配置（大文件被判定只读时需要即时生效） */
watch(effectiveReadonly, readonly => {
  view?.dispatch({ effects: readonlySlot.reconfigure(readonlyExtension(readonly)) })
})

/* ---------------- 补全触发 ---------------- */

/** debounce 定时器；用 number 而不是 NodeJS.Timeout，浏览器环境只有前者 */
let completionTimer: number | undefined

/** 请求序号：回来的响应如果不是最新一发，直接丢弃 */
let completionSeq = 0

/**
 * 用户停止输入 350ms 后请求一次补全。
 *
 * <p>350ms 是取舍：更短会在打字中间疯狂发请求（每次都白花钱）；
 * 更长用户会觉得自己已经打完才看到灰字。VS Code 的默认值也在 300~400ms 区间。</p>
 */
/**
 * 文档里是否含 NUL 字节（二进制内容最可靠的特征）。
 *
 * <p>只抽查前 8KB：真正的文本文件不会带 NUL，带 NUL 的也不需要看得更深；
 * 而全文扫描在几 MB 的文档上等于每次按键都遍历一遍。</p>
 */
function hasNulBytes(): boolean {
  const instance = view
  if (!instance) return false
  const doc = instance.state.doc
  return doc.sliceString(0, Math.min(doc.length, 8192)).includes('\u0000')
}

function scheduleCompletion(): void {
  if (effectiveReadonly.value) return
  /*
   * 二进制内容一律不请求补全。
   *
   * <p>正常路径上 Office / 压缩包这类文件已经被后端拦在编辑器之外（见 /project/inspect），
   * 走到这里的只可能是「扩展名认不出来 + 字节探测漏掉」的边缘文件。
   * 对这种乱码文档做补全既白花一次模型调用，回来的灰字也只会把内容搅得更乱。</p>
   */
  if (hasNulBytes()) return
  /*
   * 手动模式：输入完全不触发补全，只有 Alt+Q 才请求。
   *
   * 放在这里而不是 onChange 的最外层，是因为「只读」和「手动」是同一类前置条件——
   * 都是「这次输入根本不该产生请求」，早退越早越省事。
   * 手动模式的价值就在于省 token：用户不按 Alt+Q，就一个请求都不发。
   */
  if (settings.fimMode === 'manual') return
  window.clearTimeout(completionTimer)
  completionTimer = window.setTimeout(() => void fetchCompletion(), 350)
}

/**
 * 真正发请求。
 *
 * <p>三个早退条件：没有编辑器实例 / 只读 / 有选区（选中状态下补全没有意义）。
 * prefix 截最近 4000 字符、suffix 截 1000 字符——再长对 FIM 也没有增益，
 * 只会拖慢响应、抬高成本。</p>
 */
async function fetchCompletion(): Promise<void> {
  if (fimDisabled) return
  const instance = view
  if (!instance || effectiveReadonly.value) return

  const main = instance.state.selection.main
  if (main.from !== main.to) return

  const doc = instance.state.doc.toString()
  const head = main.head
  const prefix = doc.slice(Math.max(0, head - 4000), head)
  // 只有空白的前缀不补全：此时模型没有上下文，只会瞎编
  if (!prefix.trim()) return
  const suffix = doc.slice(head, head + 1000)

  const seq = ++completionSeq
  /*
   * 手动模式下先放一个 "…" 占位。
   *
   * 按 Alt+Q 到拿到结果有 200~1500ms，如果屏幕上完全没有变化，
   * 用户会以为按键没生效、反复按——这比没有反馈更糟。
   */
  if (settings.fimMode === 'manual') {
    instance.dispatch({ effects: setGhost.of('…') })
  }

  const result = await requestCompletion(prefix, suffix, language.value)
  // 期间又输入过 → 这次的补全已经对不上光标了，丢弃
  if (seq !== completionSeq || !view) return

  // 后端明确说「没配好」时本会话彻底停手，别让用户每敲一个字都发一次注定失败的请求。
  // 关键词要覆盖后端的几种 disabled 文案：未启用 / 未配置 / 未找到 Provider / 未填写 API Key。
  // 刻意不用「只要 reason 非空就停用」——超时和限流是暂时的，恢复后应该自动能补全。
  if (result.reason && /未启用|未配置|未找到|未填写/.test(result.reason)) {
    // 后端没开就彻底停手，别让用户每敲一个字都发一次注定失败的请求
    fimDisabled = true
    view.dispatch({ effects: setGhost.of(null) })
    return
  }
  if (!result.text) {
    // 必须显式清掉：手动模式的占位 "…" 否则会一直挂在光标后面
    view.dispatch({ effects: setGhost.of(null) })
    return
  }

  // 只取第一行：多行补全在行内 widget 里会把整段文档的排版顶乱
  const singleLine = result.text.split('\n')[0]
  if (!singleLine) {
    view.dispatch({ effects: setGhost.of(null) })
    return
  }
  view.dispatch({ effects: setGhost.of(singleLine) })
}

/* ---------------- 动作 ---------------- */

/**
 * 切换补全模式（自动 ↔ 手动）。
 *
 * <p>切到手动时**必须**弹一次提示：否则用户切完发现打字不再出灰字，
 * 会以为补全坏了。切回自动则不必——那是「恢复默认」，用户本来就知道自动是什么样。</p>
 */
function toggleFimMode(): void {
  const next = settings.fimMode === 'manual' ? 'auto' : 'manual'
  settings.setFimMode(next)
  if (next === 'manual') {
    // 取消可能正在等待的自动请求，避免切完还冒出一个旧结果
    window.clearTimeout(completionTimer)
    toast.info('已切换到手动补全', {
      description: '按 Alt+Q 触发，Tab 接受，Esc 取消；输入时不再自动请求'
    })
  } else {
    toast.success('已切换到自动补全', { description: '停止输入 350ms 后自动请求' })
  }
}

function requestSave(): void {
  if (effectiveReadonly.value || props.saving) return
  emit('save')
}

function openFind(): void {
  if (view) openSearchPanel(view)
}
</script>
