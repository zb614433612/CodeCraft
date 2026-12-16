/**
 * 字体清单（全站唯一数据源）
 * ----------------------------------------------------------------------------
 * 两个分组，外观设置页分开展示：
 *   1) system     —— 系统自带字体（默认 / 楷体 / 仿宋 / 宋体 / 隶书 / 幼圆），
 *                    只写跨平台字体栈（Windows 与 macOS 的字体名不同），不占安装包体积；
 *                    本机缺该字体时浏览器会自动回退到后面的族。
 *   2) opensource —— 开源内置字体（霞鹜文楷 / 小赖字体 / 马善政毛笔楷书 / 刘建毛草 /
 *                    志莽行书 / 龙藏体 / 站酷快乐体），OFL 等协议免费可商用，
 *                    字体文件已随应用打包（assets/fonts/*.woff2），@font-face 在 tokens.css。
 *
 * 生效方式：AppShell / LoginView 把字体 id 写到 `<html data-font="...">`，
 * tokens.css 按该属性覆盖 `--font`（界面）与 `--font-chat`（聊天正文）两个变量。
 * 等宽（`--mono`）固定不变 —— 代码区与终端必须保持等宽，不跟随界面字体切换。
 *
 * 新增字体：本文件 FONT_OPTIONS 加一项 + tokens.css 加 `html[data-font="<id>"]` 覆盖块；
 * 开源字体还要加一段 @font-face 并把字体文件放到 assets/fonts/。
 */

/** 字体分组：system=系统自带 / opensource=开源内置（随应用打包） */
export type FontGroupKey = 'system' | 'opensource'

export interface FontOption {
  id: string
  label: string
  group: FontGroupKey
  /** CSS 字体栈（末尾均带系统回退，缺字不至于掉回默认黑体） */
  stack: string
  /** 一句话说明（外观页展示） */
  desc: string
}

export const FONT_OPTIONS: FontOption[] = [
  // ---------- 系统自带字体 ----------
  {
    id: 'system',
    label: '默认',
    group: 'system',
    stack: '-apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif',
    desc: '系统默认黑体'
  },
  {
    id: 'kai',
    label: '楷体',
    group: 'system',
    stack: '"KaiTi", "楷体", "STKaiti", "Kaiti SC", "BiauKai", serif',
    desc: '端正清秀，Win / macOS 自带'
  },
  {
    id: 'fangsong',
    label: '仿宋',
    group: 'system',
    stack: '"FangSong", "仿宋", "STFangsong", "FangSong_GB2312", "Songti SC", serif',
    desc: '公文风，笔画均匀'
  },
  {
    id: 'song',
    label: '宋体',
    group: 'system',
    stack: '"SimSun", "宋体", "Songti SC", "STSong", "Noto Serif CJK SC", serif',
    desc: '印刷体经典'
  },
  {
    id: 'lishu',
    label: '隶书',
    group: 'system',
    stack: '"LiSu", "隶书", "Libian SC", "Baoli SC", "STLiti", serif',
    desc: '古朴隶书（macOS 走隶变 / 报隶）'
  },
  {
    id: 'youyuan',
    label: '幼圆',
    group: 'system',
    stack: '"YouYuan", "幼圆", "Yuanti SC", "圆体-简", "STYuanti", sans-serif',
    desc: '圆润可爱（macOS 走圆体-简）'
  },

  // ---------- 开源内置字体 ----------
  {
    id: 'wenkai',
    label: '霞鹜文楷',
    group: 'opensource',
    stack: '"LXGW WenKai", "KaiTi", "楷体", "Kaiti SC", "Songti SC", serif',
    desc: '开源楷体，长文阅读最舒服'
  },
  {
    id: 'xiaolai',
    label: '小赖字体',
    group: 'opensource',
    stack: '"Xiaolai", "YouYuan", "幼圆", "Yuanti SC", sans-serif',
    desc: '圆润可爱的手写体'
  },
  {
    id: 'mashanzheng',
    label: '马善政毛笔楷书',
    group: 'opensource',
    stack: '"Ma Shan Zheng", "KaiTi", "楷体", "Kaiti SC", serif',
    desc: '毛笔楷书，书法感'
  },
  {
    id: 'liujianmaocao',
    label: '刘建毛草',
    group: 'opensource',
    stack: '"Liu Jian Mao Cao", "KaiTi", "楷体", "Kaiti SC", serif',
    desc: '毛体狂草，最奔放'
  },
  {
    id: 'zhimangxing',
    label: '志莽行书',
    group: 'opensource',
    stack: '"Zhi Mang Xing", "KaiTi", "楷体", "Kaiti SC", serif',
    desc: '行书，潇洒流畅'
  },
  {
    id: 'longcang',
    label: '龙藏体',
    group: 'opensource',
    stack: '"Long Cang", "KaiTi", "楷体", "Kaiti SC", serif',
    desc: '豪放手写行草'
  },
  {
    id: 'zcoolkuaile',
    label: '站酷快乐体',
    group: 'opensource',
    stack: '"ZCOOL KuaiLe", "YouYuan", "幼圆", "Yuanti SC", sans-serif',
    desc: '活泼俏皮的可愛圆'
  }
]

/** 外观页分组（顺序即展示顺序） */
export const FONT_GROUPS: Array<{ key: FontGroupKey; title: string; hint: string; options: FontOption[] }> = [
  {
    key: 'system',
    title: '系统自带字体',
    hint: '来自操作系统（Win / macOS 字体名不同，缺字自动回退），不占安装包体积',
    options: FONT_OPTIONS.filter(o => o.group === 'system')
  },
  {
    key: 'opensource',
    title: '开源内置字体',
    hint: '已随应用打包，OFL 等协议免费可商用',
    options: FONT_OPTIONS.filter(o => o.group === 'opensource')
  }
]

/** 默认字体 id */
export const DEFAULT_FONT_ID = 'system'

/** 是否为合法字体 id */
export function isFontId(value: unknown): boolean {
  return typeof value === 'string' && FONT_OPTIONS.some(o => o.id === value)
}

/** 归一化字体 id：本地存储可能残留旧值 / 脏值，统一兜底到默认字体 */
export function normalizeFontId(value: unknown): string {
  return isFontId(value) ? (value as string) : DEFAULT_FONT_ID
}

/** 取字体选项（未知值返回默认项） */
export function fontOption(value: unknown): FontOption {
  const id = normalizeFontId(value)
  return FONT_OPTIONS.find(o => o.id === id) ?? FONT_OPTIONS[0]
}

/** 字体中文标签 */
export function fontLabel(value: unknown): string {
  return fontOption(value).label
}
