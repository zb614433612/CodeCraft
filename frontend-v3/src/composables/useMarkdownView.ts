/**
 * Markdown 视图状态机（源码 / 左右对照 / 仅预览）
 * ----------------------------------------------------------------------------
 * 从 CodeEditor 抽出来的原因：三态切换、分隔条拖拽、双向滚动联动各自都有状态与
 * 生命周期（定时器、window 监听、rAF、ResizeObserver 回写），继续堆在组件里会让
 * 那个文件突破 1400 行（与项目规范「逻辑超 150 行抽 composables」冲突）。
 *
 * 两条关键约束（改之前先读）：
 *   1. 源码容器必须常驻 DOM：调用方只切 CSS（display / 宽度比例），禁止用 v-if
 *      销毁 CodeMirror 的挂载点，否则切回源码一片空白；
 *   2. 「用户意图」与「实际展示」必须分开：窄面板下 split 会被临时降级，
 *      但偏好要原样持久化，拖宽后自动恢复——旧实现把降级结果写回设置，
 *      用户把面板拖宽也回不到左右对照。
 */
import { computed, nextTick, onScopeDispose, ref, watch } from 'vue'
import { EditorView } from '@codemirror/view'
import { useSettingsStore, type MarkdownViewMode } from '../store/settings'
import { toast } from '../utils/toast'

/** 分栏下限：低于它时每边不足 240px 正文（文件树内嵌编辑器尤其明显） */
const SPLIT_MIN_WIDTH = 500
/** 拖拽边界：25% / 75%，再窄两侧都没法读 */
const MIN_RATIO = 0.25
const MAX_RATIO = 0.75

export interface MarkdownViewOptions {
  /** 当前文件是否是 Markdown */
  isMarkdown: () => boolean
  /** 编辑器容器宽度（由调用方的 ResizeObserver 维护） */
  containerWidth: () => number
  /** 编辑器主体（拖拽时量宽度） */
  body: () => HTMLElement | null
  /** CM6 实例（滚动联动用；未挂载返回 null） */
  view: () => EditorView | null
}

function clampMdRatio(value: number): number {
  const ratio = Number.isFinite(value) ? value : 0.5
  return Math.min(MAX_RATIO, Math.max(MIN_RATIO, ratio))
}

export function useMarkdownView(options: MarkdownViewOptions) {
  const settings = useSettingsStore()

  /** 用户意图（持久化到设置）；实际展示见 mdView */
  const mdViewIntent = ref<MarkdownViewMode>(settings.markdownView || 'split')
  /** 用户主动点了「对照」但面板太窄：临时改用仅预览并提示，拖宽后自动恢复 */
  const narrowSplitFallback = ref(false)
  const mdSplitRatio = ref(clampMdRatio(settings.markdownSplitRatio))
  const mdRatioPercent = computed(() => `${Math.round(mdSplitRatio.value * 100)}%`)
  /** 编辑器可视区顶行：驱动预览跟随滚动，也用于重渲染后还原预览位置 */
  const mdScrollLine = ref(0)

  const isMarkdown = computed(() => options.isMarkdown())
  const canSplit = computed(() => options.containerWidth() >= SPLIT_MIN_WIDTH)
  const mdView = computed<MarkdownViewMode>(() => {
    if (mdViewIntent.value !== 'split') return mdViewIntent.value
    if (canSplit.value) return 'split'
    // 窄面板：用户没主动要对照时保持源码；主动要了才临时给仅预览
    return narrowSplitFallback.value ? 'preview' : 'source'
  })
  const showSplit = computed(() => isMarkdown.value && mdView.value === 'split')
  const showPreviewOnly = computed(() => isMarkdown.value && mdView.value === 'preview')
  /** 分栏必须同时满足「面板够宽」，否则窄容器会渲染出没有分栏样式的预览 */
  const showPreview = computed(() => isMarkdown.value && (showSplit.value || showPreviewOnly.value))
  const mdBodyStyle = computed(() => (showSplit.value ? `--cc-mdv-ratio: ${mdRatioPercent.value}` : ''))

  /** 拖宽后恢复用户想要的对照；再次变窄则回到源码（全程不改设置） */
  watch(canSplit, wide => {
    if (wide) narrowSplitFallback.value = false
  })

  const mdViewTitle = computed(() => {
    if (mdViewIntent.value === 'source') return 'Markdown 预览：当前只看源码，点击进入左右对照'
    if (mdViewIntent.value === 'split') {
      if (canSplit.value) return 'Markdown 预览：左右对照中，点击进入仅预览'
      return narrowSplitFallback.value
        ? 'Markdown 预览：面板较窄，已用仅预览代替对照；拖宽后自动恢复'
        : 'Markdown 预览：面板较窄，预览已收起；点击进入仅预览'
    }
    return 'Markdown 预览：仅预览中，点击回到源码'
  })
  /** 窄面板下的 split 会被降级，按钮文案必须跟着实际展示走，不能亮着「对照」却没有预览 */
  const mdViewLabel = computed(() => (mdView.value === 'split' ? '对照' : '预览'))

  function setMarkdownView(next: MarkdownViewMode) {
    mdViewIntent.value = next
    // 只记用户意图：降级是环境结果，不能写回设置
    settings.setMarkdownView(next)
    narrowSplitFallback.value = next === 'split' && !canSplit.value
    if (narrowSplitFallback.value) {
      toast.info('面板较窄，已临时切换到仅预览', { description: '把右侧工作区拖宽后自动恢复左右对照' })
    }
    // 「仅预览」时源码容器是 display:none，CM6 必须重新测量，否则切回来高度会算错
    void nextTick(() => {
      const view = options.view()
      view?.requestMeasure()
      if (mdView.value === 'source') view?.focus()
      else onSourceScroll()
    })
  }

  /** 按「当前实际展示」循环：源码 → 对照 → 仅预览 → 源码 */
  function cycleMarkdownView() {
    if (!isMarkdown.value) return
    const current = mdView.value
    setMarkdownView(current === 'source' ? 'split' : current === 'split' ? 'preview' : 'source')
  }

  function toggleMarkdownOnly() {
    setMarkdownView(mdView.value === 'preview' ? 'split' : 'preview')
  }

  function resetMdRatio() {
    mdSplitRatio.value = 0.5
    settings.setMarkdownSplitRatio(0.5)
  }

  /* ---------------- 对照分隔条拖拽 ---------------- */

  let dragMove: ((ev: PointerEvent) => void) | null = null
  let dragUp: ((ev: PointerEvent) => void) | null = null

  /**
   * 结束拖拽并摘掉全部监听。
   *
   * <p>必须可重复调用：pointerup / pointercancel / 组件卸载 / 下一次 pointerdown 都会走它。
   * 旧实现把监听闭包在 pointerdown 里，拖拽中关闭标签会永久残留 window 监听。</p>
   */
  function endMdResize() {
    if (dragMove) window.removeEventListener('pointermove', dragMove)
    if (dragUp) {
      window.removeEventListener('pointerup', dragUp)
      window.removeEventListener('pointercancel', dragUp)
    }
    dragMove = null
    dragUp = null
    document.body.classList.remove('cc-split-drag-h')
  }

  function onMdResizeStart(event: PointerEvent) {
    if (event.button !== 0) return
    const body = options.body()
    if (!body) return
    event.preventDefault()
    // 先清掉上一次可能残留的监听（双 pointerdown / 上次 pointerup 丢在窗口外）
    endMdResize()
    /*
      捕获指针：拖到窗口外也能收到 pointerup，否则会一直停在拖拽态
      （光标全局变成 col-resize，动一下就改宽度）。
    */
    const handle = event.currentTarget as HTMLElement | null
    try {
      handle?.setPointerCapture?.(event.pointerId)
    } catch {
      // 旧环境不支持捕获：下面的 window 监听仍能覆盖常规场景
    }
    const rect = body.getBoundingClientRect()
    document.body.classList.add('cc-split-drag-h')
    dragMove = ev => {
      if (!rect.width) return
      // 分隔条位置 = 源码宽度，预览占比取补数
      mdSplitRatio.value = clampMdRatio(1 - (ev.clientX - rect.left) / rect.width)
    }
    dragUp = () => {
      endMdResize()
      settings.setMarkdownSplitRatio(mdSplitRatio.value)
      // 宽度变了会重新折行，滚动位置对应的行可能变了：拖完补一次同步
      onSourceScroll()
    }
    window.addEventListener('pointermove', dragMove)
    window.addEventListener('pointerup', dragUp)
    window.addEventListener('pointercancel', dragUp)
  }

  /* ---------------- 源码 ↔ 预览 滚动联动 ---------------- */

  /** 预览驱动源码滚动后的静默期：期间不把源码滚动再反推回预览，避免两边互相拽 */
  let previewDrivenUntil = 0
  let scrollRaf = 0

  function onSourceScroll() {
    if (!showPreview.value) return
    if (performance.now() < previewDrivenUntil) return
    cancelAnimationFrame(scrollRaf)
    scrollRaf = requestAnimationFrame(() => {
      const view = options.view()
      if (!view || !showPreview.value) return
      // lineBlockAtHeight 取「滚动容器顶部对应的文档行」；用 viewport.from 会明显滞后
      const block = view.lineBlockAtHeight(view.scrollDOM.scrollTop)
      mdScrollLine.value = view.state.doc.lineAt(block.from).number
    })
  }

  /** 预览滚到新行 → 源码跟过去（不抢焦点：用户还在看预览） */
  function onPreviewScrollLine(line: number) {
    const view = options.view()
    if (!view || !line) return
    previewDrivenUntil = performance.now() + 180
    const target = view.state.doc.line(Math.min(line, view.state.doc.lines))
    view.dispatch({ effects: EditorView.scrollIntoView(target.from, { y: 'start' }) })
  }

  /* 卸载时：摘拖拽监听 + 停掉待执行的滚动回调（否则定时器醒来还会碰已销毁的 view） */
  onScopeDispose(() => {
    endMdResize()
    cancelAnimationFrame(scrollRaf)
  })

  return {
    mdView,
    mdSplitRatio,
    mdScrollLine,
    canSplit,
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
  }
}
