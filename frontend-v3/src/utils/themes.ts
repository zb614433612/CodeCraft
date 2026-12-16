/**
 * 主题与皮肤清单（全站唯一数据源）
 * ----------------------------------------------------------------------------
 * 两个维度，互不干扰：
 *   1) 明暗基底（`<html data-theme>`，只有 light / dark 两个值）——
 *      tokens.css 的 `html[data-theme="dark"]` 覆盖块、app.css 里几十处「只针对深色」的
 *      特例样式、编辑器语法高亮、终端配色、Electron 原生窗口按钮，全部只认这个值；
 *   2) 皮肤（`<html data-skin>`，值为下面的 SkinId 或不存在）——
 *      每套皮肤只是 tokens.css 里一段 CSS 变量覆盖，不改任何结构性判断。
 *
 * 皮肤自带明暗基底（base）：极光 / 星空是深色底，旧书页 / 秋季是浅色底。
 * 选中皮肤时 data-theme 写它自己的基底，因此上面那些「只认明暗」的逻辑自动跟着走，
 * 不需要给每套皮肤重写一遍特例样式；反之如果皮肤想跟随系统明暗，就要给每套皮肤
 * 做亮暗两版，成本翻倍 —— 所以「跟随系统」只对浅色 / 深色两个基础主题生效。
 *
 * 新增一套皮肤只需两处：本文件 SKIN_OPTIONS 加一项 + tokens.css 加一段
 * `html[data-skin="<id>"] { ... }`，其余代码不用动。
 */

/** 明暗基底：决定 data-theme 属性值，所有既有深色特例都按它命中 */
export type ThemeBase = 'light' | 'dark'

/** 基础主题（不含皮肤）：浅色 / 深色 / 跟随系统 */
export type BasicTheme = 'light' | 'dark' | 'auto'

/** 皮肤 id：与 tokens.css 的 `html[data-skin="..."]` 一一对应 */
export type SkinId =
  | 'paper'
  | 'autumn'
  | 'orange'
  | 'red'
  | 'mist'
  | 'ocean'
  | 'sakura'
  | 'matcha'
  | 'cream'
  | 'sand'
  | 'aurora'
  | 'starry'
  | 'midnight'
  | 'forest'
  | 'cyber'
  | 'terminal'
  | 'gold'
  | 'twilight'
  | 'contrast'

/** 主题取值：三个基础主题 + 若干皮肤 */
export type ThemeMode = BasicTheme | SkinId

/** 皮肤分组（外观设置页按组展示） */
export type SkinGroupKey = 'light' | 'dark' | 'special'

/** 皮肤元数据 */
export interface SkinOption {
  id: SkinId
  label: string
  /** 明暗基底：写到 data-theme */
  base: ThemeBase
  /** 分组：浅色系 / 深色系 / 特别款 */
  group: SkinGroupKey
  /** 外观页色卡四色（真实取自 tokens.css 同名皮肤块的底 / 卡片 / 主色 / 主文字） */
  swatch: { bg: string; card: string; accent: string; text: string }
  /** 一句话描述（按钮悬停提示） */
  desc: string
}

/** 基础主题选项（外观设置页第一组） */
export const BASIC_THEME_OPTIONS: Array<{ value: BasicTheme; label: string }> = [
  { value: 'light', label: '浅色' },
  { value: 'dark', label: '深色' },
  { value: 'auto', label: '跟随系统' }
]

/** 全部皮肤（顺序即外观页展示顺序，分组见下方 SKIN_GROUPS） */
export const SKIN_OPTIONS: SkinOption[] = [
  // ---------- 浅色系 ----------
  {
    id: 'paper',
    label: '旧书页',
    base: 'light',
    group: 'light',
    swatch: { bg: '#F4EFE3', card: '#FBF8F0', accent: '#A0522D', text: '#3A3226' },
    desc: '泛黄纸张 + 赭石棕，像在旧书上写注'
  },
  {
    id: 'autumn',
    label: '秋季',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FBF5EC', card: '#FFFBF5', accent: '#C2410C', text: '#3B2A1E' },
    desc: '暖金底色 + 南瓜橙红，十月的午后'
  },
  {
    id: 'orange',
    label: '活力橙',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FFF8F0', card: '#FFFFFF', accent: '#E85A0C', text: '#2B1D12' },
    desc: '明亮有冲劲，适合白天'
  },
  {
    id: 'red',
    label: '热情红',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FFF5F4', card: '#FFFFFF', accent: '#D9302F', text: '#2C1918' },
    desc: '大气醒目，警示感强'
  },
  {
    id: 'mist',
    label: '晨雾灰',
    base: 'light',
    group: 'light',
    swatch: { bg: '#F2F4F7', card: '#FFFFFF', accent: '#4A6D8C', text: '#1F2937' },
    desc: '低饱和灰蓝，极简不抢眼'
  },
  {
    id: 'ocean',
    label: '海盐蓝',
    base: 'light',
    group: 'light',
    swatch: { bg: '#F3F8FC', card: '#FFFFFF', accent: '#1678C8', text: '#142A3C' },
    desc: '清爽海蓝，长时间看不累'
  },
  {
    id: 'sakura',
    label: '樱花粉',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FFF6F8', card: '#FFFFFF', accent: '#D9578A', text: '#33202A' },
    desc: '温柔粉白，少女心满满'
  },
  {
    id: 'matcha',
    label: '抹茶拿铁',
    base: 'light',
    group: 'light',
    swatch: { bg: '#F7F9F0', card: '#FCFDF7', accent: '#5E8434', text: '#26301C' },
    desc: '奶绿配色，眼睛的下午茶'
  },
  {
    id: 'cream',
    label: '奶油杏',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FFF9F2', card: '#FFFFFF', accent: '#C87540', text: '#33251A' },
    desc: '比旧书页更干净的暖白'
  },
  {
    id: 'sand',
    label: '敦煌沙',
    base: 'light',
    group: 'light',
    swatch: { bg: '#FAF3E6', card: '#FFFBF2', accent: '#B65E33', text: '#372C1C' },
    desc: '沙棕 + 赤陶，带点异域味'
  },

  // ---------- 深色系 ----------
  {
    id: 'aurora',
    label: '极光',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0B1220', card: '#111C2E', accent: '#35E0BE', text: '#E3F0F5' },
    desc: '冷调夜幕上的青绿流光'
  },
  {
    id: 'starry',
    label: '星空',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#090B1A', card: '#111429', accent: '#7C8CFF', text: '#E6E7F7' },
    desc: '午夜深蓝 + 星蓝点缀，静谧'
  },
  {
    id: 'midnight',
    label: '雨夜蓝',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0E1626', card: '#142035', accent: '#4C9AFF', text: '#E2EAF3' },
    desc: '深靛蓝底，比默认深色更蓝'
  },
  {
    id: 'forest',
    label: '森林苔原',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0F1812', card: '#16231B', accent: '#4CB37E', text: '#E1EEE4' },
    desc: '暗绿护眼，像深夜的林子'
  },
  {
    id: 'cyber',
    label: '赛博霓虹',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0A0A14', card: '#13132A', accent: '#FF2D95', text: '#E9E7FF' },
    desc: '黑底 + 品红霓虹，很未来'
  },
  {
    id: 'terminal',
    label: '复古终端',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0A0F0A', card: '#11190F', accent: '#33FF66', text: '#D6F5D0' },
    desc: '黑底荧光绿，老显示器那味'
  },
  {
    id: 'gold',
    label: '墨黑金',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#0D0D0F', card: '#17171A', accent: '#C8A96A', text: '#EDE9E0' },
    desc: '黑金配色，克制的高级感'
  },
  {
    id: 'twilight',
    label: '暮光紫',
    base: 'dark',
    group: 'dark',
    swatch: { bg: '#14101F', card: '#1E1830', accent: '#A78BFA', text: '#EBE7F8' },
    desc: '暗紫暮色，和默认主色一脉相承'
  },

  // ---------- 特别款 ----------
  {
    id: 'contrast',
    label: '高对比',
    base: 'light',
    group: 'special',
    swatch: { bg: '#FFFFFF', card: '#FFFFFF', accent: '#0B3EE8', text: '#000000' },
    desc: '纯白纯黑 + 黑描边、去阴影，给视力吃力的人'
  }
]

/** 皮肤分组（外观设置页按组渲染） */
export const SKIN_GROUPS: Array<{ key: SkinGroupKey; title: string; skins: SkinOption[] }> = [
  { key: 'light', title: '浅色系皮肤', skins: SKIN_OPTIONS.filter(s => s.group === 'light') },
  { key: 'dark', title: '深色系皮肤', skins: SKIN_OPTIONS.filter(s => s.group === 'dark') },
  { key: 'special', title: '特别款', skins: SKIN_OPTIONS.filter(s => s.group === 'special') }
]

/** 是否为皮肤 id */
export function isSkinId(value: unknown): value is SkinId {
  return typeof value === 'string' && SKIN_OPTIONS.some(s => s.id === value)
}

/**
 * 把任意输入归一化成合法主题值。
 *
 * <p>持久化在 localStorage 里的 theme 可能来自旧版本或被手改（脏值），
 * 统一兜底到「跟随系统」，避免页面拿到不认识的取值后没有主题。</p>
 */
export function normalizeTheme(value: unknown): ThemeMode {
  if (value === 'light' || value === 'dark' || value === 'auto') return value
  if (isSkinId(value)) return value
  return 'auto'
}

/** 取皮肤元数据（基础主题返回 null） */
export function skinOf(theme: unknown): SkinOption | null {
  if (!isSkinId(theme)) return null
  return SKIN_OPTIONS.find(s => s.id === theme) ?? null
}

/**
 * 解析最终明暗基底（写入 `<html data-theme>`，也用于编辑器 / 终端 / Electron 判定）。
 *   - light / dark 直接返回；
 *   - auto 按系统偏好；
 *   - 皮肤取它自带的 base。
 */
export function resolveBase(theme: unknown, systemDark: boolean): ThemeBase {
  const id = normalizeTheme(theme)
  if (id === 'light' || id === 'dark') return id
  if (id === 'auto') return systemDark ? 'dark' : 'light'
  return skinOf(id)?.base ?? 'light'
}

/** 解析皮肤 id（基础主题返回 null，用于决定要不要写 data-skin） */
export function resolveSkin(theme: unknown): SkinId | null {
  const id = normalizeTheme(theme)
  return isSkinId(id) ? id : null
}

/** 主题中文标签（基础主题或皮肤） */
export function themeLabel(theme: unknown): string {
  const id = normalizeTheme(theme)
  if (id === 'light' || id === 'dark' || id === 'auto') {
    return BASIC_THEME_OPTIONS.find(opt => opt.value === id)?.label ?? '跟随系统'
  }
  return skinOf(id)?.label ?? '跟随系统'
}
