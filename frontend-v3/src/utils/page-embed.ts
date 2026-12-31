/**
 * 页面嵌入（AI 生成的页面：render_page 工具产物）
 * ----------------------------------------------------------------------------
 * 链路：markdown 渲染输出占位 `.cc-page-embed[data-cc-page]` →
 *       ChatMessage 在消息内容稳定后调用 {@link mountPageEmbed} →
 *       按资产编号取页面内容 → 拼骨架（主题变量 + 运行时脚本）→ 沙箱 iframe(srcdoc)。
 *
 * 安全边界（不可松）：
 *   · iframe 只给 allow-scripts / allow-forms / allow-modals / allow-popups；
 *     **不给 allow-same-origin**（给了沙箱就形同虚设）——不透明源，摸不到宿主 DOM。
 *   · 父级收消息按 `event.source === iframe.contentWindow` 校验来源，不能看 origin
 *     （沙箱 iframe 的 origin 恒为 "null"）。
 *   · 页面发来的 action 只认白名单（copy / fillInput / openUrl / send），
 *     统一在 ChatView 里处理（含 send 的用户确认）。
 *
 * 性能边界：
 *   · 不在 v-html 渲染字符串里直接放 iframe —— 流式期间每 80ms 重建一次，页面会变成幻灯片。
 *   · 仅在「消息内容稳定（非流式）」后挂载一次；内容再变（重新生成）会整体重建。
 */
import { getFileAssetText } from '../api/file-asset'

/** 正文引用协议头（与后端 RenderPageTool 对齐） */
export const PAGE_SCHEME = 'cc-page:'

/** iframe 高度上下限（px） */
export const PAGE_MIN_HEIGHT = 80
export const PAGE_MAX_HEIGHT = 420

/** 页面就绪超时（ms）：超时只提示「可能未响应」，不拆掉 iframe（可能只是慢） */
const READY_TIMEOUT = 2000

/** 页面骨架必带的 CSS 变量名（与工具描述里告诉 AI 的清单一致） */
const THEME_VARS: Array<[string, string]> = [
  ['--cc-bg', '--card'],
  ['--cc-text', '--text-1'],
  ['--cc-text-2', '--text-2'],
  ['--cc-border', '--border'],
  ['--cc-accent', '--accent'],
  ['--cc-radius', '--r-md']
]

/** 兜底取值（主题变量取不到时） */
const THEME_FALLBACK: Record<string, string> = {
  '--cc-bg': '#ffffff',
  '--cc-text': '#1a1a1a',
  '--cc-text-2': '#555555',
  '--cc-border': '#dddddd',
  '--cc-accent': '#7c5cfc',
  '--cc-radius': '10px'
}

/** 读宿主当前主题变量（转成 --cc-* 传给页面；主题切换时再推一次） */
export function readPageThemeVars(): Record<string, string> {
  const out: Record<string, string> = {}
  let cs: CSSStyleDeclaration | null = null
  try {
    cs = getComputedStyle(document.documentElement)
  } catch {
    cs = null
  }
  for (const [alias, hostVar] of THEME_VARS) {
    const raw = cs ? cs.getPropertyValue(hostVar).trim() : ''
    out[alias] = raw || THEME_FALLBACK[alias] || ''
  }
  return out
}

/** 页面骨架的基础样式（重置 + 主题变量） */
function baseCss(vars: Record<string, string>): string {
  const varCss = Object.entries(vars)
    .map(([k, v]) => `${k}:${v}`)
    .join(';')
  return (
    `:root{${varCss}}` +
    `*,*::before,*::after{box-sizing:border-box}` +
    `html,body{margin:0;padding:0}` +
    `body{font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;` +
    `font-size:13px;line-height:1.6;background:var(--cc-bg);color:var(--cc-text);word-break:break-word}` +
    `a{color:var(--cc-accent)}`
  )
}

/**
 * 注入页面的运行时脚本（AI 不用写任何通信代码）。
 *
 * 职责：高度上报 / 接收主题 / 捕获错误 / 就绪信号 / 暴露宿主能力（window.cc.*）。
 * 注意：脚本里不要出现 「</script」 字面量（会截断 script 标签）。
 */
const RUNTIME_SCRIPT = `(function(){
  var W = window;
  function send(type, data) {
    try {
      var msg = data || {};
      msg.__cc = 'page';
      msg.type = type;
      W.parent.postMessage(msg, '*');
    } catch (e) {}
  }
  var lastH = -1, raf = 0;
  function reportHeight() {
    raf = 0;
    var h = Math.max(
      document.documentElement.scrollHeight,
      document.body ? document.body.scrollHeight : 0
    );
    if (h === lastH) return;
    lastH = h;
    send('height', { h: h });
  }
  function scheduleHeight() {
    if (raf) return;
    raf = requestAnimationFrame(reportHeight);
  }
  if (typeof ResizeObserver === 'function') {
    var ro = new ResizeObserver(scheduleHeight);
    ro.observe(document.documentElement);
    if (document.body) ro.observe(document.body);
  }
  W.addEventListener('load', scheduleHeight);
  W.addEventListener('error', function (e) {
    send('error', { message: String((e && e.message) || 'script error') });
  });
  W.addEventListener('unhandledrejection', function (e) {
    send('error', { message: 'unhandledrejection: ' + String((e && e.reason) || '') });
  });
  W.addEventListener('message', function (ev) {
    var d = ev.data;
    if (!d || d.__cc !== 'host' || d.type !== 'theme') return;
    var vars = d.vars || {};
    for (var k in vars) {
      if (Object.prototype.hasOwnProperty.call(vars, k)) {
        try { document.documentElement.style.setProperty(k, vars[k]); } catch (e) {}
      }
    }
  });
  W.cc = {
    copy: function (t) { send('action', { name: 'copy', payload: String(t == null ? '' : t) }); },
    fillInput: function (t) { send('action', { name: 'fillInput', payload: String(t == null ? '' : t) }); },
    openUrl: function (u) { send('action', { name: 'openUrl', payload: String(u == null ? '' : u) }); },
    send: function (t) { send('action', { name: 'send', payload: String(t == null ? '' : t) }); }
  };
  send('ready');
  scheduleHeight();
})();`

/** 判断 AI 给的是否完整 HTML 文档 */
function isFullDocument(html: string): boolean {
  return /^\s*(<!doctype\s+html|<html[\s>])/i.test(html)
}

/**
 * 拼出 iframe 的 srcdoc：AI 片段 → 包骨架；完整文档 → 就地注入样式与运行时脚本。
 */
export function buildPageSrcdoc(html: string): string {
  const vars = readPageThemeVars()
  const theme = document.documentElement.dataset.theme || 'light'
  const styleTag = `<style data-cc-page-base>${baseCss(vars)}</style>`
  const scriptTag = `<script data-cc-page-runtime>${RUNTIME_SCRIPT}<\/script>`

  if (isFullDocument(html)) {
    let doc = html
    if (/<\/head>/i.test(doc)) doc = doc.replace(/<\/head>/i, `${styleTag}</head>`)
    else doc = styleTag + doc
    if (/<\/body>/i.test(doc)) doc = doc.replace(/<\/body>/i, `${scriptTag}</body>`)
    else doc = doc + scriptTag
    return doc
  }
  return (
    `<!doctype html><html lang="zh-CN" data-theme="${theme}"><head><meta charset="utf-8">` +
    `<meta name="viewport" content="width=device-width, initial-scale=1">${styleTag}</head>` +
    `<body>${html}${scriptTag}</body></html>`
  )
}

/* ============================ 挂载 ============================ */

export interface PageEmbedOptions {
  /** 页面编号（= 文件资产 id） */
  pageId: number
  /** 标题（占位节点 data-cc-page-title 带来） */
  title?: string
}

/**
 * 把页面挂到一个占位节点里（占位节点由 markdown 渲染产出）。
 *
 * @returns 释放函数（卸载时调用：移除消息监听、关闭弹层、清空节点）
 */
export function mountPageEmbed(host: HTMLElement, options: PageEmbedOptions): () => void {
  const pageId = options.pageId
  const title = (options.title || '').trim()

  let disposed = false
  let iframe: HTMLIFrameElement | null = null
  let htmlText = ''
  let readyTimer: ReturnType<typeof setTimeout> | null = null
  let ready = false
  let modalEl: HTMLElement | null = null
  let unlistenModal: (() => void) | null = null

  host.classList.add('cc-page-embed')
  host.innerHTML = ''

  const frame = document.createElement('div')
  frame.className = 'cc-page'

  const bar = document.createElement('div')
  bar.className = 'cc-page__bar'

  const titleEl = document.createElement('span')
  titleEl.className = 'cc-page__title'
  titleEl.textContent = title ? `📄 ${title}` : `📄 页面 #${pageId}`

  const ops = document.createElement('div')
  ops.className = 'cc-page__ops'

  const mkBtn = (label: string, titleText: string, onClick: () => void): HTMLButtonElement => {
    const btn = document.createElement('button')
    btn.type = 'button'
    btn.className = 'cc-page__op'
    btn.textContent = label
    btn.title = titleText
    btn.addEventListener('click', onClick)
    return btn
  }

  const sourceBtn = mkBtn('查看源码', '查看这个页面的 HTML 源码', () => openSourceModal())
  const reloadBtn = mkBtn('重载', '重新加载页面', () => reload())
  const zoomBtn = mkBtn('放大', '放大查看', () => openZoomModal())
  ops.append(sourceBtn, reloadBtn, zoomBtn)
  bar.append(titleEl, ops)

  const stage = document.createElement('div')
  stage.className = 'cc-page__stage'

  frame.append(bar, stage)
  host.appendChild(frame)

  /** 设置舞台内容（loading / error） */
  function setStageState(state: 'loading' | 'error' | 'notfound' | 'empty', message: string): void {
    if (readyTimer) {
      clearTimeout(readyTimer)
      readyTimer = null
    }
    if (iframe) {
      iframe.remove()
      iframe = null
    }
    stage.innerHTML = ''
    const box = document.createElement('div')
    box.className = 'cc-page__state'
    box.textContent = message
    stage.appendChild(box)
    if (state === 'error' || state === 'notfound' || state === 'empty') {
      const retry = document.createElement('button')
      retry.type = 'button'
      retry.className = 'cc-page__retry'
      retry.textContent = '重试'
      retry.addEventListener('click', () => reload())
      stage.appendChild(retry)
    }
  }

  /** 消息处理：只认来自当前 iframe 窗口的消息（不透明源 origin 恒为 "null"，不能看 origin） */
  function onMessage(ev: MessageEvent): void {
    if (disposed || !iframe || ev.source !== iframe.contentWindow) return
    const data = ev.data as { __cc?: string; type?: string; h?: number; message?: string; name?: string; payload?: unknown } | null
    if (!data || typeof data !== 'object' || data.__cc !== 'page') return
    switch (data.type) {
      case 'ready':
        ready = true
        if (readyTimer) {
          clearTimeout(readyTimer)
          readyTimer = null
        }
        bar.classList.remove('is-stale')
        // 文档已就绪，推一次主题（挂载时内联的那份可能被页面自己的样式覆盖）
        pushTheme()
        break
      case 'height': {
        const h = Number(data.h)
        if (Number.isFinite(h) && h > 0) {
          const clamped = Math.max(PAGE_MIN_HEIGHT, Math.min(PAGE_MAX_HEIGHT, h))
          if (iframe) iframe.style.height = `${clamped}px`
          frame.style.setProperty('--cc-page-h', `${clamped}px`)
          frame.classList.toggle('is-overflow', h > PAGE_MAX_HEIGHT)
        }
        break
      }
      case 'error': {
        // 页面脚本报错：不拆 iframe（内容可能已经渲染出来了），只在标题栏标红提示
        const msg = String(data.message || '未知错误').slice(0, 200)
        bar.classList.add('is-error')
        titleEl.title = `页面脚本报错：${msg}`
        break
      }
      case 'action':
        dispatchAction(String(data.name || ''), data.payload)
        break
    }
  }

  /** 页面发来的动作 → 冒泡到聊天页统一处理（copy / fillInput / openUrl / send） */
  function dispatchAction(name: string, payload: unknown): void {
    window.dispatchEvent(new CustomEvent('cc-page-action', { detail: { name, payload, pageId } }))
  }

  /** 推一次主题（首次在 srcdoc 里已经内联，这里管后续切换） */
  function pushTheme(): void {
    if (!iframe || !iframe.contentWindow) return
    try {
      iframe.contentWindow.postMessage(
        { __cc: 'host', type: 'theme', vars: readPageThemeVars() },
        '*'
      )
    } catch {
      /* 跨源投递失败忽略 */
    }
  }

  /** 渲染页面内容 */
  function renderPage(html: string): void {
    htmlText = html
    stage.innerHTML = ''
    ready = false

    const iframeEl = document.createElement('iframe')
    iframeEl.className = 'cc-page__frame'
    // 只给脚本/表单/弹层/新窗口；**不给 allow-same-origin**（给了等于没沙箱）
    iframeEl.setAttribute('sandbox', 'allow-scripts allow-forms allow-modals allow-popups')
    iframeEl.setAttribute('referrerpolicy', 'no-referrer')
    iframeEl.style.height = '160px'
    iframeEl.srcdoc = buildPageSrcdoc(html)
    iframe = iframeEl
    stage.appendChild(iframeEl)

    if (readyTimer) clearTimeout(readyTimer)
    readyTimer = setTimeout(() => {
      readyTimer = null
      if (!ready && !disposed) {
        bar.classList.add('is-stale')
        titleEl.title = '页面可能未响应，可点「重载」重试'
      }
    }, READY_TIMEOUT)
  }

  /** 取内容 + 渲染（失败给可重试的错误态） */
  async function load(): Promise<void> {
    setStageState('loading', '正在加载页面…')
    try {
      const text = await getFileAssetText(pageId)
      if (disposed) return
      if (!text || !text.trim()) {
        setStageState('empty', '页面内容为空')
        return
      }
      renderPage(text)
    } catch (e) {
      if (disposed) return
      const message = e instanceof Error ? e.message : String(e)
      setStageState('notfound', `页面未找到或加载失败：${message}`)
    }
  }

  function reload(): void {
    if (disposed) return
    if (htmlText) renderPage(htmlText)
    else void load()
  }

  /** 通用弹层（查看源码 / 放大共用） */
  function openModal(titleText: string, build: (body: HTMLElement) => void): void {
    closeModal()
    const mask = document.createElement('div')
    mask.className = 'cc-page-modal'

    const panel = document.createElement('div')
    panel.className = 'cc-page-modal__panel'

    const head = document.createElement('div')
    head.className = 'cc-page-modal__bar'
    const label = document.createElement('span')
    label.className = 'cc-page-modal__title'
    label.textContent = titleText
    const close = document.createElement('button')
    close.type = 'button'
    close.className = 'cc-page-modal__close'
    close.title = '关闭'
    close.textContent = '✕'
    close.addEventListener('click', () => closeModal())
    head.append(label, close)

    const body = document.createElement('div')
    body.className = 'cc-page-modal__body'
    build(body)

    panel.append(head, body)
    mask.appendChild(panel)
    document.body.appendChild(mask)
    modalEl = mask

    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') closeModal()
    }
    const onMaskClick = (e: MouseEvent) => {
      if (e.target === mask) closeModal()
    }
    mask.addEventListener('click', onMaskClick)
    window.addEventListener('keydown', onKey)
    unlistenModal = () => {
      window.removeEventListener('keydown', onKey)
      mask.removeEventListener('click', onMaskClick)
    }
  }

  function closeModal(): void {
    if (unlistenModal) {
      unlistenModal()
      unlistenModal = null
    }
    if (modalEl) {
      modalEl.remove()
      modalEl = null
    }
  }

  function openSourceModal(): void {
    const text = htmlText
    openModal(title ? `页面源码 · ${title}` : `页面源码 · #${pageId}`, body => {
      const pre = document.createElement('pre')
      pre.className = 'cc-page-modal__code'
      pre.textContent = text || '（尚未加载内容）'
      body.appendChild(pre)
    })
  }

  function openZoomModal(): void {
    if (!htmlText) {
      // 内容还没加载成功（未找到 / 未响应）：先重试，不弹空白框
      reload()
      return
    }
    openModal(title ? `放大查看 · ${title}` : `放大查看 · #${pageId}`, body => {
      const zoomHost = document.createElement('div')
      zoomHost.className = 'cc-page-modal__zoom'
      const zoomFrame = document.createElement('iframe')
      zoomFrame.className = 'cc-page__frame is-zoom'
      zoomFrame.setAttribute('sandbox', 'allow-scripts allow-forms allow-modals allow-popups')
      zoomFrame.setAttribute('referrerpolicy', 'no-referrer')
      zoomFrame.srcdoc = buildPageSrcdoc(htmlText)
      zoomHost.appendChild(zoomFrame)
      body.appendChild(zoomHost)
    })
  }

  window.addEventListener('message', onMessage)
  void load()

  return () => {
    disposed = true
    if (readyTimer) {
      clearTimeout(readyTimer)
      readyTimer = null
    }
    window.removeEventListener('message', onMessage)
    closeModal()
    if (iframe) {
      iframe.remove()
      iframe = null
    }
    host.innerHTML = ''
    host.classList.remove('cc-page-embed')
  }
}

/* ============================ 主题变化转发 ============================ */

/**
 * 监听宿主主题切换（html[data-theme] 变化）→ 通知所有页面 iframe。
 *
 * <p>页面 iframe 在挂载时已经内联了一份主题变量，这里只负责「切换后同步」。</p>
 */
export function watchThemeForPages(): () => void {
  let observer: MutationObserver | null = null
  try {
    observer = new MutationObserver(() => {
      const vars = readPageThemeVars()
      const frames = document.querySelectorAll<HTMLIFrameElement>('iframe.cc-page__frame')
      frames.forEach(f => {
        try {
          f.contentWindow?.postMessage({ __cc: 'host', type: 'theme', vars }, '*')
        } catch {
          /* 忽略 */
        }
      })
    })
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme', 'data-skin'] })
  } catch {
    observer = null
  }
  return () => observer?.disconnect()
}

/* ============================ 页面编号解析 ============================ */

const PAGE_ID_RE = /cc-page:(\d+)/g

/** 从一段文本里抽出所有页面编号（正文引用 / 工具输出文本都可能带） */
export function extractPageIds(text?: string | null): number[] {
  if (!text) return []
  const out: number[] = []
  PAGE_ID_RE.lastIndex = 0
  let m: RegExpExecArray | null
  while ((m = PAGE_ID_RE.exec(text)) !== null) {
    const id = Number(m[1])
    if (Number.isFinite(id) && id > 0 && !out.includes(id)) out.push(id)
  }
  return out
}
