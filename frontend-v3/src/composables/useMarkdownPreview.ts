/**
 * Markdown 预览的渲染与联动逻辑
 * ----------------------------------------------------------------------------
 * 组件只负责「摆 DOM + 绑事件」，下面这些容易写错、又和视图无关的事情集中在这里：
 *   1) 渲染节流：编辑器每敲一个键都会推一次内容，逐键渲染会把主线程占满；
 *   2) 本地图片：解析相对路径 → 带鉴权拉 blob → 填回 src，并做并发与缓存；
 *   3) 滚动锚点：收集「源码行号 → 元素位置」，供双向滚动同步使用。
 *
 * 之所以抽成 composable 而不是塞进组件：这三块各自都有状态与生命周期
 * （定时器、blob 地址、锚点数组），和模板放一起会让组件变成第二个「什么都能干」的大文件。
 */
import { onScopeDispose, ref, watch } from 'vue'
import { getProjectFileBlobUrl } from '../api/project'
import {
  absolutizePath,
  isAbsoluteFsPath,
  joinFsPath,
  parentDirOf,
  resolveDotSegments
} from '../utils/file-path'
import { renderMarkdownDocument } from '../utils/markdown-document'

export interface MarkdownPreviewOptions {
  /** 当前编辑器内容（含未保存修改） */
  content: () => string
  /** 当前文件路径（可能是相对路径） */
  path: () => string
  /** 当前 Agent 工作目录（解析相对路径的兜底基准） */
  root: () => string
  /** 是否允许渲染：超大文档由组件层关闭，避免一次性把主线程占满 */
  enabled?: () => boolean
}

interface LineAnchor {
  line: number
  top: number
}

/** 渲染防抖：比 FIM 的 350ms 短一档，改完立刻能看到结果 */
const RENDER_DELAY = 220
/** 图片并发：太多会把后端 raw 接口和浏览器连接池一起打满 */
const IMAGE_CONCURRENCY = 4
/** 程序滚动后的静默期：期间忽略同容器的 scroll 事件，避免两边互相拽 */
const SCROLL_LOCK_MS = 160

export function useMarkdownPreview(options: MarkdownPreviewOptions) {
  const html = ref('')
  const hasFrontmatter = ref(false)

  /**
   * 滚动锚点必须在首次渲染前就存在：`scheduleRender` 由 immediate watch **同步**调用，
   * 如果把声明放在后面会直接触发 TDZ（Cannot access 'anchors' before initialization），
   * 表现为打开 Markdown 就报错、预览全白。
   */
  let anchors: LineAnchor[] = []
  let lockUntil = 0

  let renderTimer: number | undefined
  let firstRender = true

  function renderNow() {
    if (options.enabled && !options.enabled()) {
      html.value = ''
      hasFrontmatter.value = false
      anchors = []
      return
    }
    const result = renderMarkdownDocument(options.content() || '')
    html.value = result.html
    hasFrontmatter.value = result.hasFrontmatter
  }

  function scheduleRender() {
    // 首次同步渲染：打开文件时不能先白屏 220ms
    if (firstRender) {
      firstRender = false
      renderNow()
      return
    }
    window.clearTimeout(renderTimer)
    renderTimer = window.setTimeout(renderNow, RENDER_DELAY)
  }

  watch(() => options.content(), () => scheduleRender(), { immediate: true })

  // 组件卸载时清掉待执行的渲染：否则定时器醒来还会跑一次没人要的渲染
  onScopeDispose(() => {
    window.clearTimeout(renderTimer)
  })

  /* ============================ 本地图片 ============================ */

  /** 绝对路径 → blob 地址：同一张图在多次重渲染间复用，不重复请求 */
  const blobCache = new Map<string, string>()
  let disposed = false

  /** 当前文件的绝对路径（相对路径按工作目录拼） */
  function currentFileAbsPath(): string {
    const path = options.path() || ''
    if (!path) return ''
    if (isAbsoluteFsPath(path)) return path
    return absolutizePath(path, options.root() || '')
  }

  /*
    路径里的 `.` / `..` 统一走 utils/file-path 的 resolveDotSegments：
    预览链接的工作区边界校验也用同一份实现，不能在这里留第二套消解规则。
  */

  /**
   * 把 Markdown 里的资源地址解析成绝对路径。
   *
   * <p><b>相对图片是相对「当前 md 文件所在目录」，不是工作目录</b> —— 这是最容易做错的一处。
   * `/` 开头的地址按工作目录处理（项目内约定），远程地址与内联数据不参与解析。</p>
   */
  function resolveAssetPath(src: string): string {
    const clean = (src || '').split(/[?#]/)[0].trim()
    if (!clean) return ''
    if (/^(?:data|blob):/i.test(clean)) return ''
    if (/^(?:[a-z][a-z0-9+.-]*:)?\/\//i.test(clean)) return ''
    if (isAbsoluteFsPath(clean)) return resolveDotSegments(clean)
    if (clean.startsWith('/')) return resolveDotSegments(joinFsPath(options.root() || '', clean))
    const file = currentFileAbsPath()
    if (!file) return ''
    return resolveDotSegments(joinFsPath(parentDirOf(file), clean))
  }

  /**
   * 把预览里的本地图片换成可显示的 blob 地址。
   *
   * <p>为什么必须异步：`<img src>` 带不了鉴权头，只能 fetch 原始字节再转 objectURL。
   * 加载失败的图保留虚线占位并带上 title，不破版、也不静默消失。</p>
   */
  async function hydrateImages(container: HTMLElement): Promise<void> {
    const images = Array.from(container.querySelectorAll<HTMLImageElement>('img[data-md-src]')).filter(
      img => !img.getAttribute('src') && !img.classList.contains('is-broken')
    )
    if (!images.length) return

    let cursor = 0
    const worker = async () => {
      while (cursor < images.length && !disposed) {
        const img = images[cursor++]
        const raw = img.dataset.mdSrc || ''
        const abs = resolveAssetPath(raw)
        if (!abs) {
          img.classList.remove('is-pending')
          img.classList.add('is-broken')
          continue
        }
        let url = blobCache.get(abs)
        if (!url) {
          try {
            url = await getProjectFileBlobUrl(abs)
          } catch {
            img.classList.remove('is-pending')
            img.classList.add('is-broken')
            img.title = `图片无法加载：${raw}`
            continue
          }
          // 请求期间组件被卸载：立刻释放，别把一个没人引用的 blob 地址留在内存里
          if (disposed) {
            URL.revokeObjectURL(url)
            return
          }
          blobCache.set(abs, url)
        }
        if (disposed) return
        img.src = url
        img.classList.remove('is-pending')
      }
    }
    await Promise.all(Array.from({ length: Math.min(IMAGE_CONCURRENCY, images.length) }, worker))
  }

  /** 卸载时释放全部 blob 地址：不释放会一直占内存，图片多的文档尤其明显 */
  function releaseBlobs(): void {
    disposed = true
    blobCache.forEach(url => URL.revokeObjectURL(url))
    blobCache.clear()
  }

  /* ============================ 滚动同步 ============================ */

  function lockScroll(): void {
    lockUntil = performance.now() + SCROLL_LOCK_MS
  }

  function isLocked(): boolean {
    return performance.now() < lockUntil
  }

  /**
   * 收集「行号 → 元素相对滚动容器的位置」。
   *
   * <p>位置用 getBoundingClientRect 差值算，而不是 offsetTop：块元素的 offsetParent
   * 可能是文档里的任意定位祖先，offsetTop 加起来并不等于相对滚动容器的偏移。</p>
   */
  function collectAnchors(container: HTMLElement, scroller: HTMLElement): void {
    const base = scroller.getBoundingClientRect().top - scroller.scrollTop
    const list: LineAnchor[] = []
    container.querySelectorAll<HTMLElement>('[data-line]').forEach(el => {
      const line = Number(el.dataset.line)
      if (!line) return
      list.push({ line, top: el.getBoundingClientRect().top - base })
    })
    list.sort((a, b) => a.top - b.top)
    anchors = list
  }

  /** 当前滚动位置对应的源码行（二分找最后一个不超过视口顶部的锚点） */
  function topLineOf(scroller: HTMLElement): number {
    if (!anchors.length) return 0
    const y = scroller.scrollTop + 1
    let lo = 0
    let hi = anchors.length - 1
    let line = anchors[0].line
    while (lo <= hi) {
      const mid = (lo + hi) >> 1
      if (anchors[mid].top <= y) {
        line = anchors[mid].line
        lo = mid + 1
      } else {
        hi = mid - 1
      }
    }
    return line
  }

  /** 滚到指定源码行对应的块 */
  function scrollToLine(scroller: HTMLElement, line: number): void {
    if (!line || !anchors.length) return
    if (line < anchors[0].line) {
      scroller.scrollTop = 0
      return
    }
    let target = anchors[0]
    for (const anchor of anchors) {
      if (anchor.line > line) break
      target = anchor
    }
    scroller.scrollTop = target.top
  }

  return {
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
  }
}
