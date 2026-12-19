/**
 * 桌宠形象素材清单 —— 契约（**480/360 档 + 点击动作池**，REQ-20261218-001 第 8 轮 / BUG-12 / BUG-13）
 * ----------------------------------------------------------------------------
 * 这里是 `PetAvatar.vue` / `PetAvatarMedia.vue` / `scripts/check-pet-assets.cjs` / 06 断言
 * **共用同一份定义**：改字段只改这里，不要另起一份。
 *
 * 状态模型（12 产品变更 §3.4）：
 *   · `st1` 待机（呼吸 2.4s 循环，E-01）
 *   · `st3` 拖动（摇摆 1.2s 循环，E-05）
 *   · `tap[]` **点击动作池**（每种动作一张不同表情 + 一套可区分动效，E-04a~g）：
 *       **大肥鱼 5 张（jump/wave/shy/angry/tickle）/ 其余 4 套各 4 张（jump/puff/angry/pat）**
 *   · `st2` 只是 `tap[0]` 的**兼容别名**（保留 1 轮，**不计文件数/预算**）→ 用 `resolveState(av, 'st2')`
 *
 * 形态可切换（D13）：每张可以是 `image` / `svg` / `video` / `sprite` 之一；
 *   **本期定稿 = `image`（静态位图单帧 webp）+ CSS 动效**。
 *   GIF / APNG 一律不在枚举内（浏览器无法 pause、循环与时长不可控）。
 */

export type PetAvatarId = 'dafeiyu' | 'gpt' | 'claude' | 'doubao' | 'gemini'
/** 可播状态：待机 / 拖动（点击动作池另见 `tap[]`） */
export type PetAnimState = 'st1' | 'st3'
/** 兼容别名：`st2` ≡ `tap[0]`（1 轮后移除） */
export type PetAnimStateLegacy = 'st2'
export type PetAvatarForm = 'image' | 'svg' | 'video' | 'sprite'
export type PetCredit = 'self' | 'generated' | 'cc-by-nc-sa-4.0'

export interface PetStateAsset {
  form: PetAvatarForm
  /** svg：内联片段；image/video/sprite：Vite 的 `?url` 产物（离线内置、零外链） */
  src: string
  /** 循环方式：st1/st3 = true */
  loop: boolean
  /**
   * 该态时长（ms）——只驱动 JS 定时（tap 播完回 ST1）。
   * `image` / `svg` 的**可视时长以 assets/pet-avatar.css 的 @keyframes 为准**（不得两处各写一份）。
   */
  durationMs: number
  /**
   * 该态本体包围盒（**md 档 160 渲染下的 CSS px**；alpha 包围盒实测值，见 05 §2.1 / 06 回填）。
   * 命中矩形的唯一对外真值：`bboxBase × k × fitScale ± 4`。
   */
  bboxBase: { w: number; h: number }
  /** 仅 image / video / sprite：素材原始像素（本期 4 套 480×480 / 大肥鱼 360×360，`≥360`） */
  natural?: { w: number; h: number }
  /** alpha 包围盒高 / 画布高（实测）——04 §4.5 要求 ≥0.95，`check:pet` ⑨ 卡这条 */
  fill?: number
  /** 仅 sprite：帧数 + 帧序 */
  frames?: { count: number; cols: number; rows: number }
  /** 卡片专用低载素材（可选覆盖，默认复用 src） */
  card?: { form: PetAvatarForm; src: string }
  credit: PetCredit
}

/** 点击动作池的一项（= 一张表情 + 一套 CSS 动效类） */
export interface PetTapAsset {
  /** 'tap1' | 'tap2' …（= 文件名，唯一） */
  key: string
  /**
   * CSS 动效类名（定义在 assets/pet-avatar.css，与 @keyframes 同名）：
   * `av-tap-jump` / `av-tap-wave` / `av-tap-shy` / `av-tap-angry` / `av-tap-tickle` / `av-tap-puff` / `av-tap-pat`
   * —— 逐 tap 可区分（E-04a~g），仍只占 **1 个动画通道**。
   */
  anim: string
  src: string
  /** 该动作时长（ms）= 03 §6.1 的 E-04a~g（jump 1200 / wave 1100 / shy 900 / angry 1000 / tickle 1100 / puff 1000 / pat 1000） */
  durationMs: number
  /** 表情标签（素材名，仅注释/调试用） */
  label?: string
  bboxBase: { w: number; h: number }
  natural?: { w: number; h: number }
  fill?: number
  credit: PetCredit
}

export interface PetAvatarMeta {
  id: PetAvatarId
  /** 大肥鱼 / GPT / Claude / 豆包 / Gemini */
  name: string
  /** 定位文案（逐字取自 01 §5.1，卡片上显示两行） */
  tagline: string
  /** 卡片预览底的 tint（02 §5.1 的非官方配色） */
  primaryColor: string
  /** 1..5：固定展示顺序，也是「换一个形象」的循环顺序 */
  order: number
  states: {
    st1: PetStateAsset
    st3: PetStateAsset
    /** 点击动作池：大肥鱼 ≥5 / 其余 4 套 ≥4；池内 `src` 不得重复 */
    tap: PetTapAsset[]
  }
  /** SVG <defs> id 前缀（避免同页多实例冲突；image 形态用不到，保留字段） */
  uid: string
  /** 形象级署名（非空；`/pet` 页脚那行由它渲染 —— 页面里不得写死形象名/作者/许可） */
  credit: { text: string; url?: string }
}

/** 形态无关的解析结果：页面 / 宠物窗都只拿这个，不直接碰 form */
export interface ResolvedAsset {
  form: PetAvatarForm
  src: string
  loop: boolean
  durationMs: number
  bboxBase: { w: number; h: number }
  natural?: { w: number; h: number }
  fill?: number
  frames?: { count: number; cols: number; rows: number }
  /** 仅从 tap 解析时有值：要挂的 CSS 动效类（如 'av-tap-jump'）；st1/st3 时为 undefined（用 `is-st1` / `is-st3`） */
  anim?: string
  credit: PetCredit
}
