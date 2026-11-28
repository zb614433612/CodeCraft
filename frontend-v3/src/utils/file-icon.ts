/**
 * 文件类型徽章：把扩展名映射成「彩色小方块 + 缩写」。
 *
 * <p>为什么不用 @iconify-json/vscode-icons 这类图标集：
 * 那个包是**全量图标 JSON**（约 3MB 未压缩），import 后无法被 tree-shaking
 * 裁掉不用的图标，打包体积代价和使用价值不成比例。
 * 而手写几十个品牌图标的 SVG path 不现实（画不准反而更难看）。</p>
 *
 * <p>徽章方案的优势：零体积、离线可用、深浅色主题下对比度固定，
 * 而且比通用文档图标更能一眼分辨类型（这是文件树「看不清」的主因）。</p>
 */

import { ICON_BY_EXT, ICON_BY_NAME } from './file-icons'

export interface FileBadge {
  /** 徽章文字，1~3 个字符（没有图形图标时的兜底） */
  label: string
  /** 主色：用作文字色与边框色，也是淡底的基色 */
  color: string
  /**
   * Iconify 图标名（如 `file-type-java`）。
   *
   * <p>有值时组件优先渲染图形图标，没有才回退到文字徽章——
   * 图形图标覆盖不到的类型（极少见）不至于变成一个空白格。</p>
   */
  icon?: string
}

/**
 * 按扩展名映射。颜色取各语言大致品牌色，但统一压暗一档——
 * 品牌原色（如 JS 的 #F7DF1E）做背景配白字几乎看不清。
 */
const BY_EXT: Record<string, FileBadge> = {
  // ---- 脚本 / 代码 ----
  js: { label: 'JS', color: '#B8952A' },
  mjs: { label: 'JS', color: '#B8952A' },
  cjs: { label: 'JS', color: '#B8952A' },
  jsx: { label: 'JSX', color: '#B8952A' },
  ts: { label: 'TS', color: '#3178C6' },
  mts: { label: 'TS', color: '#3178C6' },
  tsx: { label: 'TSX', color: '#3178C6' },
  vue: { label: 'VUE', color: '#2F9E6E' },
  py: { label: 'PY', color: '#3776AB' },
  java: { label: 'JAVA', color: '#B07219' },
  go: { label: 'GO', color: '#0E8AA8' },
  rs: { label: 'RS', color: '#B07A63' },
  php: { label: 'PHP', color: '#6C6FA8' },
  rb: { label: 'RB', color: '#A02B2B' },
  c: { label: 'C', color: '#00599C' },
  h: { label: 'H', color: '#00599C' },
  cpp: { label: 'C++', color: '#00599C' },
  cs: { label: 'C#', color: '#3D8B40' },
  kt: { label: 'KT', color: '#7F52B3' },
  swift: { label: 'SW', color: '#C0521F' },
  // ---- 标记 / 样式 ----
  html: { label: 'HTML', color: '#C9451F' },
  htm: { label: 'HTML', color: '#C9451F' },
  css: { label: 'CSS', color: '#563D7C' },
  scss: { label: 'SCSS', color: '#B3306B' },
  less: { label: 'LESS', color: '#3F5F96' },
  // ---- 数据 / 配置 ----
  json: { label: 'JSON', color: '#6B7280' },
  jsonc: { label: 'JSON', color: '#6B7280' },
  yml: { label: 'YML', color: '#A52A2A' },
  yaml: { label: 'YML', color: '#A52A2A' },
  toml: { label: 'TOML', color: '#8A6D3B' },
  ini: { label: 'INI', color: '#8A6D3B' },
  env: { label: 'ENV', color: '#8A6D3B' },
  sql: { label: 'SQL', color: '#B5710A' },
  xml: { label: 'XML', color: '#B85C1E' },
  lock: { label: 'LOCK', color: '#9CA3AF' },
  // ---- 文档 ----
  md: { label: 'MD', color: '#3B6FB6' },
  markdown: { label: 'MD', color: '#3B6FB6' },
  txt: { label: 'TXT', color: '#8E8EA3' },
  pdf: { label: 'PDF', color: '#B03A2E' },
  doc: { label: 'DOC', color: '#2B579A' },
  docx: { label: 'DOC', color: '#2B579A' },
  xls: { label: 'XLS', color: '#217346' },
  xlsx: { label: 'XLS', color: '#217346' },
  // ---- 脚本 ----
  sh: { label: 'SH', color: '#3E8E41' },
  bash: { label: 'SH', color: '#3E8E41' },
  zsh: { label: 'SH', color: '#3E8E41' },
  bat: { label: 'BAT', color: '#3E8E41' },
  cmd: { label: 'BAT', color: '#3E8E41' },
  ps1: { label: 'PS1', color: '#2C6FB5' },
  // ---- 资源 ----
  png: { label: 'IMG', color: '#8B5CF6' },
  jpg: { label: 'IMG', color: '#8B5CF6' },
  jpeg: { label: 'IMG', color: '#8B5CF6' },
  gif: { label: 'IMG', color: '#8B5CF6' },
  webp: { label: 'IMG', color: '#8B5CF6' },
  ico: { label: 'ICO', color: '#8B5CF6' },
  svg: { label: 'SVG', color: '#A1571F' },
  // ---- 归档 ----
  zip: { label: 'ZIP', color: '#B4B4C4' },
  tar: { label: 'TAR', color: '#B4B4C4' },
  gz: { label: 'GZ', color: '#B4B4C4' },
  jar: { label: 'JAR', color: '#B4B4C4' }
}

/**
 * 特殊文件名（没有扩展名或扩展名不说明问题）。
 * 这些文件用扩展名判断会全部落到「未知」而显示成通用文档图标。
 */
const BY_NAME: Record<string, FileBadge> = {
  dockerfile: { label: 'DOCK', color: '#2496ED' },
  makefile: { label: 'MAKE', color: '#8A6D3B' },
  '.gitignore': { label: 'GIT', color: '#C9451F' },
  '.gitattributes': { label: 'GIT', color: '#C9451F' },
  '.gitmodules': { label: 'GIT', color: '#C9451F' },
  '.env': { label: 'ENV', color: '#8A6D3B' },
  '.editorconfig': { label: 'EC', color: '#8A6D3B' },
  '.npmrc': { label: 'NPM', color: '#B03A2E' },
  '.prettierrc': { label: 'PR', color: '#8A6D3B' },
  '.eslintrc': { label: 'ESL', color: '#7F52B3' },
  license: { label: 'LIC', color: '#8A6D3B' },
  readme: { label: 'MD', color: '#3B6FB6' }
}

/**
 * 取文件对应的徽章；返回 null 表示「未知类型」，调用方回退到通用文件图标。
 *
 * <p>注意：只看文件名本身，不接收路径——文件树的行对象里 name 就是叶子名。</p>
 */
export function fileBadgeOf(name: string): FileBadge | null {
  if (!name) return null
  const lower = name.toLowerCase()

  // 1) 精确文件名优先（Dockerfile / .gitignore 这类没有有意义的扩展名）
  const byName = BY_NAME[lower]
  if (byName) return attachIcon(byName, ICON_BY_NAME[lower])

  // 1.5) .env 系列：.env.local / .env.production / .env.development.local
  // 它们的「扩展名」其实是环境名而不是文件类型，按扩展名查会全部落空，
  // 表现就是这些最该被认出来的配置文件反而只显示一个通用文档图标。
  if (lower.startsWith('.env.')) return attachIcon(BY_NAME['.env'], ICON_BY_EXT.env)

  // 2) 取最后一个点之后作为扩展名。
  //    `index.test.ts` 这种多重扩展名要取最后一段（ts），不是第一段（test）。
  const dot = lower.lastIndexOf('.')
  if (dot <= 0 || dot === lower.length - 1) return null
  const ext = lower.slice(dot + 1)
  const badge = BY_EXT[ext]
  if (!badge) return null
  return attachIcon(badge, ICON_BY_EXT[ext])
}

/** 给文字徽章挂上图形图标名（有则挂，没有就原样返回） */
function attachIcon(badge: FileBadge, icon?: string): FileBadge {
  return icon ? { ...badge, icon } : badge
}

/** #RRGGBB → rgba(r,g,b,a) */
function tint(hex: string, alpha: number): string {
  const h = hex.replace('#', '')
  const r = parseInt(h.slice(0, 2), 16)
  const g = parseInt(h.slice(2, 4), 16)
  const b = parseInt(h.slice(4, 6), 16)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}

/**
 * 给模板直接用的徽章样式。
 *
 * <p><b>为什么不在 CSS 里写死</b>：颜色是每个文件类型不同的，只能内联。</p>
 *
 * <p><b>为什么是「淡底 + 同色文字 + 细边框」而不是「实色底 + 白字」</b>：
 * 实色块是一块高饱和度的色纸，贴在浅色 UI 里像贴纸，和周围的淡紫/灰白色阶完全不在一个体系里；
 * 而且 18×16 的方块里放 6.5px 白字，字小到只能看出「有个方块」，看不出是什么字母。
 * 换成同色系淡底 + 深色文字后：饱和度降下来不抢眼，文字对比度反而更高，
 * 深色主题下也不会变成一排刺眼的亮块。</p>
 */
export function fileBadgeStyle(badge: FileBadge): Record<string, string> {
  return {
    backgroundColor: tint(badge.color, 0.14),
    color: badge.color,
    borderColor: tint(badge.color, 0.38)
  }
}
