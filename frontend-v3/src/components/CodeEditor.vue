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
  <div class="cc-code-ed" :class="{ 'is-readonly': effectiveReadonly }">
    <!-- 头部：路径 / 语言 / 未保存 / 只读原因 / 操作 -->
    <div class="cc-code-ed__head">
      <span class="cc-code-ed__path" :title="path">{{ path }}</span>
      <span class="cc-code-ed__lang">{{ langLabel }}</span>
      <span v-if="dirty && !effectiveReadonly" class="cc-code-ed__dirty">未保存</span>
      <span v-if="sizeVerdict.tooLarge" class="cc-code-ed__limit" :title="sizeVerdict.reason">只读</span>
      <span class="cc-code-ed__spacer" />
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

    <!-- CM6 挂载点 -->
    <div ref="hostRef" class="cc-code-ed__cm" />
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Annotation, Compartment, EditorState, StateEffect, StateField, type Extension } from '@codemirror/state'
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
  syntaxHighlighting
} from '@codemirror/language'
import { tags as t } from '@lezer/highlight'
import { requestCompletion } from '../api/code'
import { useSettingsStore } from '../store/settings'
import { toast } from '../utils/toast'

/** 补全模式（auto / manual）就存在 settings store 里，随 persist 记住 */
const settings = useSettingsStore()
import { javascript } from '@codemirror/lang-javascript'
import { json } from '@codemirror/lang-json'
import { html } from '@codemirror/lang-html'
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
  }>(),
  { path: '', modelValue: '', original: '', readonly: false, saving: false, showClose: false }
)

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'save'): void
  (e: 'close'): void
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

/* ---------------- CM6 实例 ---------------- */

const hostRef = ref<HTMLElement | null>(null)
let view: EditorView | null = null

/**
 * 可重配置槽位：语言、只读状态会随文件变化，用 Compartment 单独换掉，
 * 不必销毁重建编辑器（重建会丢撤销栈和滚动位置）。
 */
const langSlot = new Compartment()
const readonlySlot = new Compartment()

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
 * 实际是否深色：与 AppShell 同一套公式（light / dark 直接决定，auto 跟随系统）。
 * 不读 `<html data-theme>`：首屏渲染时该属性可能还没写入，编辑器会先按浅色高亮闪一下。
 */
const mediaQuery =
  typeof window === 'undefined' ? null : window.matchMedia('(prefers-color-scheme: dark)')
const systemDark = ref(mediaQuery ? mediaQuery.matches : false)
const isDark = computed(
  () => settings.theme === 'dark' || (settings.theme === 'auto' && systemDark.value)
)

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
  '.cm-selectionBackground, &.cm-focused .cm-selectionBackground': {
    backgroundColor: 'var(--accent-lt)'
  },
  '.cm-cursor': { borderLeftColor: 'var(--text-1)' },
  '.cm-panels': { backgroundColor: 'var(--card)', color: 'var(--text-2)' },
  '.cm-searchMatch': { backgroundColor: 'var(--warn-lt, rgba(230, 170, 60, 0.3))' }
})

/** 保存快捷键：CM6 不会自动接管 Mod-s，必须显式拦截 */
const saveKeymap = keymap.of([
  {
    key: 'Mod-s',
    preventDefault: true,
    run: () => {
      requestSave()
      return true
    }
  }
])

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
      highlightSelectionMatches(),
      // 语法高亮：VSCode 风格配色（深色 Dark+ / 浅色 Light+），见上方 darkHighlight
      highlightSlot.of(syntaxHighlighting(isDark.value ? darkHighlight : lightHighlight)),
      // ghostKeymap 必须排在含 indentWithTab 的 keymap 之前：CM6 按键按注册顺序试探，
      // 先注册的先响应。反过来的话 Tab 会先被缩进吃掉，灰字永远接受不了。
      ghostKeymap,
      keymap.of([...defaultKeymap, ...historyKeymap, ...searchKeymap, indentWithTab]),
      saveKeymap,
      ghostField,
      ghostDecoration,
      theme,
      // 内容变化 → 抛给父级（不直接改 props，避免单向数据流被打穿）
      EditorView.updateListener.of(update => {
        if (!update.docChanged) return
        emit('update:modelValue', update.state.doc.toString())
        // 外部回写（打开文件 / 父级同步）不是用户输入，不触发补全
        if (update.transactions.some(tr => tr.annotation(ExternalSync))) return
        scheduleCompletion()
      }),
      langSlot.of(languageExtension()),
      readonlySlot.of(readonlyExtension(effectiveReadonly.value))
    ]
  })
}

onMounted(() => {
  if (!hostRef.value) return
  view = new EditorView({ state: buildState(normalize(props.modelValue)), parent: hostRef.value })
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
    if (!view) return
    view.dispatch({
      effects: [
        setGhost.of(null),
        langSlot.reconfigure(languageExtension()),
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
function scheduleCompletion(): void {
  if (effectiveReadonly.value) return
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
