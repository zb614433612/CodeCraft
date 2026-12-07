<!--
  Markdown 预览面板
  ----------------------------------------------------------------------------
  职责：把编辑器里的 Markdown 内容渲染成排版后的文档，并与源码双向联动。

  为什么单独一个组件而不是塞进 CodeEditor：
    · 渲染、图片加载、滚动锚点各有自己的状态与生命周期，混进编辑器会让那个文件继续膨胀；
    · 预览也可以被「仅预览」模式单独使用，边界更清晰。

  安全：正文由 utils/markdown-document 渲染（html: false），所有 HTML 一律转义。
  链接：外链交给系统浏览器；本地相对链接 emit 给父级打开标签，绝不让 Electron 导航走。
-->
<template>
  <section class="cc-mdpv" :class="{ 'is-only': only }">
    <div class="cc-mdpv__head">
      <svg class="cc-i cc-i--sm cc-mdpv__icon"><use href="#i-book" /></svg>
      <span class="cc-mdpv__title">预览</span>
      <span
        v-if="hasFrontmatter"
        class="cc-mdpv__badge"
        title="文档开头的元信息已折叠，不参与排版"
      >元信息</span>
      <span class="cc-mdpv__spacer" />
      <button
        type="button"
        class="cc-mdpv__act"
        :title="only ? '回到源码与预览左右对照' : '隐藏源码，只看排版后的文档'"
        @click="emit('toggle-only')"
      >
        {{ only ? '对照' : '仅预览' }}
      </button>
      <button
        type="button"
        class="cc-icon-btn cc-icon-btn--sm"
        title="关闭预览（Ctrl+Alt+P 可再次打开）"
        @click="emit('close')"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-close" /></svg>
      </button>
    </div>

    <div ref="scrollRef" class="cc-mdpv__body" @scroll.passive="onScroll">
      <div v-if="tooLarge" class="cc-mdpv__state">
        <p class="cc-mdpv__state-title">文档较大，预览已暂停</p>
        <p class="cc-mdpv__state-desc">{{ sizeText }} · 一次性排版会明显卡顿，建议先看源码</p>
        <button type="button" class="cc-btn cc-btn--ghost" @click="forceRender">仍然渲染</button>
      </div>
      <div v-else-if="!html" class="cc-mdpv__state">
        <p class="cc-mdpv__state-desc">这个文档还没有内容</p>
      </div>
      <article v-else ref="docRef" class="cc-md cc-mdpv__doc" v-html="html" @click="onDocClick" />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useMarkdownPreview } from '../composables/useMarkdownPreview'
import { toast } from '../utils/toast'

const props = withDefaults(
  defineProps<{
    /** 当前编辑器内容（含未保存修改） */
    content?: string
    /** 当前文件路径（用于解析相对图片 / 链接） */
    path?: string
    /** 当前 Agent 工作目录 */
    root?: string
    /** 编辑器可视区首行（源码 → 预览单向同步） */
    scrollLine?: number
    /** 是否处于「仅预览」（按钮文案与样式跟着变） */
    only?: boolean
  }>(),
  {
    content: '',
    path: '',
    root: '',
    scrollLine: 0,
    only: false
  }
)

const emit = defineEmits<{
  (e: 'close'): void
  /** 在「对照 / 仅预览」之间切换 */
  (e: 'toggle-only'): void
  /** 点了文档里的本地链接：父级负责解析并打开 */
  (e: 'open-file', path: string): void
  /** 预览滚动到了新的源码行：父级据此滚动源码 */
  (e: 'scroll-to-line', line: number): void
}>()

/**
 * 超大文档保护。
 *
 * <p>30 万字符是实测的「同步渲染肉眼可感」阈值：再大的文档一次性排版会让点击后
 * 明显停顿。这里不静默关掉，而是给一个「仍然渲染」的出口 —— 用户自己决定值不值。</p>
 */
const MAX_PREVIEW_CHARS = 300_000
const forceOn = ref(false)
const tooLarge = computed(() => !forceOn.value && (props.content || '').length > MAX_PREVIEW_CHARS)
const sizeText = computed(() => {
  const count = (props.content || '').length
  return count >= 1000 ? `${Math.round(count / 1000)} 千字符` : `${count} 字符`
})

const {
  html,
  hasFrontmatter,
  scheduleRender,
  hydrateImages,
  releaseBlobs,
  collectAnchors,
  topLineOf,
  scrollToLine,
  lockScroll,
  isLocked,
  resolveAssetPath
} = useMarkdownPreview({
  content: () => props.content,
  path: () => props.path,
  root: () => props.root,
  enabled: () => !tooLarge.value
})

const scrollRef = ref<HTMLElement | null>(null)
const docRef = ref<HTMLElement | null>(null)
/** 预览宽度变化（分栏 ↔ 仅预览）后重建锚点用 */
let resizeObserver: ResizeObserver | null = null
let resizeTimer = 0

function forceRender() {
  forceOn.value = true
  scheduleRender()
}

/**
 * 渲染后的收尾：重建锚点、补图片、把位置还原到源码当前行。
 *
 * <p>「还原位置」不能省：每次输入都会重渲染并替换整段 DOM，不还原的话
 * 用户边改边看时，右边会一直跳回文档顶部。</p>
 */
async function afterRender() {
  await nextTick()
  const doc = docRef.value
  const scroller = scrollRef.value
  if (!doc || !scroller) return
  collectAnchors(doc, scroller)
  // 图片撑开高度会让锚点整体下移：加载完重收一次，滚动同步才不会偏
  void hydrateImages(doc).then(() => {
    if (docRef.value !== doc || !scroller.isConnected) return
    collectAnchors(doc, scroller)
  })
  if (props.scrollLine) {
    lockScroll()
    scrollToLine(scroller, props.scrollLine)
  }
}

onMounted(() => {
  void afterRender()
  // 分栏 ↔ 仅预览会改变预览宽度，换行变化会让所有锚点位移：尺寸稳定后重建一次
  const scroller = scrollRef.value
  if (scroller && typeof ResizeObserver !== 'undefined') {
    resizeObserver = new ResizeObserver(() => {
      window.clearTimeout(resizeTimer)
      resizeTimer = window.setTimeout(() => {
        const doc = docRef.value
        const el = scrollRef.value
        if (doc && el) collectAnchors(doc, el)
      }, 120)
    })
    resizeObserver.observe(scroller)
  }
})
watch(html, () => void afterRender())

watch(
  () => props.scrollLine,
  line => {
    const scroller = scrollRef.value
    if (!line || !scroller) return
    lockScroll()
    scrollToLine(scroller, line)
  }
)

// 换文件：预览回到顶部（旧文件的位置对新文件没有意义）
watch(
  () => props.path,
  () => {
    const scroller = scrollRef.value
    if (!scroller) return
    lockScroll()
    scroller.scrollTop = 0
  }
)

/** 上次把预览位置反推给源码的时间：滚动事件按帧触发，60ms 一次已经跟得上手 */
let lastScrollEmit = 0

function onScroll() {
  // 程序自己滚的（源码驱动）不要反推回源码，否则两边会互相拽着抖
  if (isLocked()) return
  // 滚动事件按帧触发：反推源码不需要这么密，60ms 一次已经跟得上手
  const now = performance.now()
  if (now - lastScrollEmit < 60) return
  lastScrollEmit = now
  const scroller = scrollRef.value
  if (!scroller) return
  const line = topLineOf(scroller)
  if (line) emit('scroll-to-line', line)
}

/** 标题 id 里可能有中文 / 空格，进 querySelector 前必须转义 */
function cssEscape(value: string): string {
  if (typeof CSS !== 'undefined' && typeof CSS.escape === 'function') return CSS.escape(value)
  return value.replace(/["\\]/g, '\\$&')
}

function scrollToAnchor(id: string) {
  const doc = docRef.value
  const scroller = scrollRef.value
  if (!doc || !scroller || !id) return
  const el = doc.querySelector<HTMLElement>(`[id="${cssEscape(id)}"]`)
  if (!el) return
  lockScroll()
  const top =
    el.getBoundingClientRect().top - scroller.getBoundingClientRect().top + scroller.scrollTop - 8
  scroller.scrollTop = Math.max(0, top)
  el.classList.add('is-anchor-flash')
  window.setTimeout(() => el.classList.remove('is-anchor-flash'), 1000)
}

/**
 * 文档内点击委托。
 *
 * <p>只接管两类：页内锚点、本地相对链接。外链有 target=_blank，交给主进程开系统浏览器；
 * 不使用聊天的 data-cc-path，避免和消息区的点击委托搅在一起。</p>
 */
function onDocClick(event: MouseEvent) {
  const target = event.target as Element | null
  if (!target) return
  const anchor = target.closest<HTMLElement>('[data-md-anchor]')
  if (anchor) {
    event.preventDefault()
    scrollToAnchor(anchor.dataset.mdAnchor || '')
    return
  }
  const local = target.closest<HTMLElement>('[data-md-href]')
  if (!local) return
  event.preventDefault()
  const href = local.dataset.mdHref || ''
  if (!href) return
  const abs = resolveAssetPath(href)
  if (!abs) {
    toast.warning('无法解析这个链接', { description: href })
    return
  }
  emit('open-file', abs)
}

onBeforeUnmount(() => {
  window.clearTimeout(resizeTimer)
  resizeObserver?.disconnect()
  resizeObserver = null
  releaseBlobs()
})
</script>
