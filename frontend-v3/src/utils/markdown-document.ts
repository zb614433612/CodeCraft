/**
 * Markdown 文档渲染（编辑器预览）
 * ----------------------------------------------------------------------------
 * 与 `utils/markdown.ts` 的分工：
 *   · 那边的实例服务**聊天正文**：LLM 输出千奇百怪（单换行也要换行、本地路径变芯片），
 *     渲染结果直接进消息流，安全与容错优先；
 *   · 这里的实例服务**磁盘上的 .md 文件**：按 CommonMark 语义排版（单换行不换行），
 *     图片要真正显示、链接要能被预览组件接管、每个块要带源码行号供滚动同步。
 *
 * 两边共用的部分（代码高亮、提示容器、表格、外链安全）全部从 markdown.ts 导入，
 * 不复制第二套规则 —— 否则调一处颜色要改两个地方，迟早漂移。
 *
 * 安全：`html: false`。文档里的原始 HTML 一律转义，预览不是 XSS 入口。
 */
import MarkdownIt from 'markdown-it'
import {
  applyContainers,
  applyExternalLinks,
  applyFence,
  escapeAttr,
  escapeHtml
} from './markdown'

/** 文档渲染选项：`breaks: false` 是与聊天的关键差异（标准 Markdown 文档语义） */
const DOC_OPTIONS = {
  html: false,
  linkify: true,
  typographer: false,
  breaks: false
} as const

export interface DocumentRenderResult {
  html: string
  /** 文档开头是否有被折叠的 frontmatter（YAML 元信息） */
  hasFrontmatter: boolean
  /** frontmatter 占用的行数：滚动锚点已加回原文行号，这里只用于展示提示 */
  lineOffset: number
}

/**
 * 剥离文档开头的 frontmatter。
 *
 * <p>不加这一步，`---` 会被解析成两条分隔线 + 一段正文，SKILL.md / 组件文档开头的
 * 元信息会把预览顶部弄得又乱又长。</p>
 *
 * <p><b>用等量空行占位而不是切片丢弃</b>：块级 `data-line` 必须与原文行号一致，
 * 否则「预览滚到哪、源码对应哪一行」会整体错位；而在渲染后回填行号
 * 会误伤代码块里恰好包含 `data-line="12"` 这种文本的文档。</p>
 */
function stripFrontmatter(text: string): { body: string; offset: number } {
  // CodeMirror 会把 CRLF 规范成 LF，这里用同一口径，行号才对得上
  const normalized = text.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  if (!normalized.startsWith('---')) return { body: normalized, offset: 0 }
  const lines = normalized.split('\n')
  if (lines[0].trim() !== '---') return { body: normalized, offset: 0 }
  // 只在前 60 行内找闭合标记：避免把正文里的分隔线误当成 frontmatter 结束
  const max = Math.min(lines.length, 60)
  for (let i = 1; i < max; i++) {
    if (lines[i].trim() === '---') {
      return { body: '\n'.repeat(i + 1) + lines.slice(i + 1).join('\n'), offset: i + 1 }
    }
  }
  return { body: normalized, offset: 0 }
}

/** 标题 id：保留中文（GitHub 同口径），标点转空格，重复加序号 */
function slugifyHeading(raw: string, used: Set<string>): string {
  const base =
    raw
      .toLowerCase()
      .replace(/[`*_~[\](){}<>#]/g, '')
      .replace(/[^\p{L}\p{N}\s-]/gu, '')
      .trim()
      .replace(/\s+/g, '-') || 'section'
  let id = base
  let seq = 1
  while (used.has(id)) id = `${base}-${seq++}`
  used.add(id)
  return `md-${id}`
}

/** 取 inline token 的纯文本（去掉强调 / 行内代码等标记，只用于生成锚点 id） */
function inlineText(token: unknown): string {
  const content = (token as { content?: string } | null)?.content || ''
  return content.replace(/[`*_~[\]()<>#]/g, '')
}

/** 标题锚点：页内 `#xxx` 跳转靠它 */
function applyDocAnchors(md: MarkdownIt): void {
  md.core.ruler.push('cc_doc_anchor', (state: { tokens: any[] }) => {
    const used = new Set<string>()
    for (let i = 0; i < state.tokens.length; i++) {
      const token = state.tokens[i]
      if (token.type !== 'heading_open') continue
      token.attrSet('id', slugifyHeading(inlineText(state.tokens[i + 1]), used))
    }
  })
}

/** 需要行号锚点的顶层块（嵌套块不打标：否则列表里每个段落都会成为一个锚点） */
const ANCHOR_TYPES = new Set([
  'heading_open',
  'paragraph_open',
  'blockquote_open',
  'bullet_list_open',
  'ordered_list_open',
  'table_open',
  'fence',
  'code_block',
  'hr'
])

/**
 * 给顶层块写 `data-line`（1 基）。
 *
 * <p>这是滚动同步的唯一依据：预览侧收集「行号 → 元素位置」，编辑器滚动时二分查找
 * 最近的锚点即可。没有它就只能按滚动比例估算，长短段落混排时会明显对不上。</p>
 */
function applyDocBlocks(md: MarkdownIt): void {
  md.core.ruler.push('cc_doc_line', (state: { tokens: any[] }) => {
    for (const token of state.tokens) {
      if (token.level !== 0 || !token.map) continue
      if (!ANCHOR_TYPES.has(token.type)) continue
      token.attrSet('data-line', String(token.map[0] + 1))
    }
  })
}

function lineOf(token: any): string {
  const line = token.attrGet ? token.attrGet('data-line') : null
  return line ? ` data-line="${escapeAttr(line)}"` : ''
}

/** 远程 / 内联图片：保持默认行为，直接交给浏览器 */
function isRemoteImage(src: string): boolean {
  return /^(?:[a-z][a-z0-9+.-]*:)?\/\//i.test(src) || /^(?:data|blob):/i.test(src)
}

/**
 * 图片：本地路径先不写 `src`。
 *
 * <p>Markdown 里的 `![](images/a.png)` 是相对**文件所在目录**的，浏览器会按页面地址
 * 拼出一个必然 404 的请求。这里把原始路径放进 `data-md-src`，由预览组件解析成绝对路径、
 * 走带鉴权的原始字节接口换成 blob 地址后再填回 `src`。</p>
 */
function applyDocImages(md: MarkdownIt): void {
  md.renderer.rules.image = (tokens, idx) => {
    const token = tokens[idx]
    const src = (token.attrGet('src') || '').trim()
    const alt = token.attrGet('alt') || ''
    const title = token.attrGet('title') || ''
    const titleAttr = title ? ` title="${escapeAttr(title)}"` : ''
    if (!src) return `<span class="cc-mdpv__img-alt">${escapeHtml(alt)}</span>`
    if (isRemoteImage(src)) {
      return `<img class="cc-mdpv__img" src="${escapeAttr(src)}" alt="${escapeAttr(alt)}"${titleAttr} loading="lazy">`
    }
    return (
      `<img class="cc-mdpv__img is-pending" data-md-src="${escapeAttr(src)}" ` +
      `alt="${escapeAttr(alt)}"${titleAttr} loading="lazy">`
    )
  }
}

/**
 * 锚点解码。
 *
 * <p>markdown-it 会把链接的 href 做 URL 编码（`#标题` → `#%E6%A0%87...`），
 * 而标题的 id 是原文形态。不还原的话，中文锚点点下去永远找不到目标。</p>
 */
function decodeAnchor(value: string): string {
  try {
    return decodeURIComponent(value)
  } catch {
    return value
  }
}

/**
 * 链接：分三类处理。
 *   1) 页内锚点 `#xxx`：保留 href，点击由预览组件拦截并滚动；
 *   2) http(s) / mailto / tel：沿用外链规则（新窗口，Electron 交给系统浏览器）；
 *   3) 本地相对路径：**不输出 href** —— 在 Electron 里点一下会把整个应用导航走，
 *      改为 `data-md-href`，由组件解析成绝对路径后打开标签。
 */
function applyDocLinks(md: MarkdownIt): void {
  const defaultOpen = md.renderer.rules.link_open
  md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
    const token = tokens[idx]
    const href = (token.attrGet('href') || '').trim()
    token.attrJoin('class', 'cc-mdpv__a')
    if (href.startsWith('#')) {
      token.attrSet('data-md-anchor', decodeAnchor(href.slice(1)))
      return defaultOpen
        ? defaultOpen(tokens, idx, options, env, self)
        : self.renderToken(tokens, idx, options)
    }
    if (/^(?:https?:|mailto:|tel:)/i.test(href)) {
      return defaultOpen
        ? defaultOpen(tokens, idx, options, env, self)
        : self.renderToken(tokens, idx, options)
    }
    return `<a class="cc-mdpv__a cc-mdpv__a--local" data-md-href="${escapeAttr(href)}" title="点击打开：${escapeAttr(href)}">`
  }
}

const docMd = new MarkdownIt(DOC_OPTIONS)
applyContainers(docMd)
applyExternalLinks(docMd)
applyFence(docMd, true)
applyDocAnchors(docMd)
applyDocBlocks(docMd)
applyDocImages(docMd)
applyDocLinks(docMd)

// 表格与缩进代码块的默认渲染器不输出 token 属性，这里补一次（覆盖 applyContainers 的固定模板）
docMd.renderer.rules.table_open = (tokens, idx) =>
  `<table class="cc-md-table"${lineOf(tokens[idx])}>\n`
docMd.renderer.rules.code_block = (tokens, idx) =>
  `<pre class="cc-code__pre cc-mdpv__pre"${lineOf(tokens[idx])}><code>${escapeHtml(tokens[idx].content)}</code></pre>`

/**
 * 渲染 Markdown 文档。
 *
 * @returns HTML 与 frontmatter 信息。渲染异常时回退为转义后的纯文本，绝不吞内容。
 */
export function renderMarkdownDocument(content: string): DocumentRenderResult {
  const { body, offset } = stripFrontmatter(content || '')
  try {
    // frontmatter 已用等量空行占位，data-line 天然就是原文行号，无需事后回填
    return { html: docMd.render(body), hasFrontmatter: offset > 0, lineOffset: offset }
  } catch {
    return {
      html: `<p>${escapeHtml(content || '')}</p>`,
      hasFrontmatter: false,
      lineOffset: 0
    }
  }
}
