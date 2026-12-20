/**
 * 桌宠形象素材清单 —— 契约（**S-9 真动画 · video 形态**，REQ-20261219-001 第 9 轮）
 * ----------------------------------------------------------------------------
 * 这里是 `PetAvatar.vue` / `PetAvatarMedia.vue` / `scripts/check-pet-assets.cjs` / 06 断言
 * **共用同一份定义**：改字段只改这里，不要另起一份（05 §17.1 = 04 §4.7.1 逐字）。
 *
 * 状态模型（S-9，13 段/套）：
 *   · `idle` 待机（循环 1.5~3.0s，**眨眼内嵌在段内**）
 *   · `walk` 走动（步行周期 0.5~0.8s，位移仍由主进程 setPosition）
 *   · `drag` 拖动（循环 0.8~1.2s）
 *   · `tap01..tap10` **点击动作池**（每部位 ≥2 段候选；一次性 0.8~1.5s，播完回 idle）
 *
 * 形态优先级：`video`（主）> `frames`（备，本期不启用）> `image`（兜底静帧）。
 * **不产出 poster 文件**：卡片 / 降级 / `prefers-reduced-motion` 一律用 `<video>` 首帧。
 *
 * ★ 视图态名 `st1` / `st3` **沿用 v1**（`usePetWindow.ts` 的 `animState` 用它们，红线 17 要求该文件零删除）；
 *   数据层键已是 `idle` / `drag` —— 映射只在 `resolveState()` 一处做。
 */

export type PetAvatarId = 'dafeiyu' | 'gpt' | 'claude' | 'doubao' | 'gemini'
/**
 * 五部位（命中优先级 hand > foot > face > head > body，落空兜底 body）。
 * 判定在**渲染进程**做（分母固定取 `idle` 首帧的 bboxBase），主进程的 hitRects 一字不改。
 */
export type Part = 'head' | 'face' | 'body' | 'hand' | 'foot'
/** 归一化矩形（0~1，分母 = `idle` 首帧的 bboxBase） */
export interface Rect { x: number; y: number; w: number; h: number }
/** 部位元数据：命中区 + 动作候选（引用本套 tap[] 的 key）+ 台词池 */
export interface PetPartMeta {
  /** ★ hand 两颗（左/右）→ Rect[]；其余为单矩形 */
  hit: Rect | Rect[]
  /** ≥2，引用本套 states.tap[] 的 key（S-9 起是 `tap01`..`tap10`） */
  actions: string[]
  /** ≥3；'L:<part>:<idx>' = 引用 part-lines.ts 的全局台词池 */
  lines: string[]
}
/** 视图态名（沿用 v1）：待机 / 拖动 —— 数据层对应的键是 `idle` / `drag` */
export type PetAnimState = 'st1' | 'st3'
/** S-9 段名（与 media 文件名同）：idle / walk / drag / tap01..tap10 */
/**
 * S-9 段名（与 media 文件名同）：idle / walk / drag / tap01..tap10
 * ★ S-10（动着节奏）：另加一个**纯视图态名** `idle-still` = 「ST1-s 静止」（停 idle 第 1 帧，不播）；
 *   它**不是素材文件名**，只在 `frameState` → `resolveState` 之间传递（`resolveState` 会映射到 `idle` 素材）。
 */
export type PetSegName = 'idle' | 'walk' | 'drag' | 'idle-still' | 'walk-flip' | `tap${string}`
/** 形态：video（主）/ frames（备）/ image（兜底） */
export type PetAvatarForm = 'video' | 'frames' | 'image'
/** 仅 frames 形态（本期不启用；check:pet ⑨-b′ 只对 video 断言） */
export interface PetFrames { n: number; files: string[]; fps: number; loop: boolean }
export type PetCredit = 'self' | 'generated' | 'cc-by-nc-sa-4.0' | 'mit'

export interface PetStateAsset {
  form: PetAvatarForm
  /** video：webm 的 `?url` 产物；image：单帧图（兜底）；均离线内置、零外链 */
  src: string
  /** 仅 frames 形态 */
  frames?: PetFrames
  /** 循环方式：idle/walk/drag = true；tap = false */
  loop: boolean
  /**
   * 该段**真实时长**（ms）：video = duration*1000；frames = n/fps*1000。
   * 只驱动 JS 定时（tap 播完回 idle）—— S-9 起**不再有 CSS 关键帧**。
   */
  durationMs: number
  /**
   * 该段第一帧的本体 alpha 包围盒（**md 档 160 渲染下的 CSS px**）。
   * ★ **只有 `idle` 段是命中基准**（`bboxBase × k × fitScale ± 4`）；其余段不参与命中换算。
   * ★ S-9 实测（06 用 libvpx-vp9 解首帧 + alpha>8）：大肥鱼 124.9×156.4 / gpt 129.0×158.7 /
   *   claude 116.3×159.7 / doubao 94.7×158.3 / gemini 113.3×156.7（旧 v1/v2 的 15 个值作废）。
   */
  bboxBase: { w: number; h: number }
  /** 素材原始像素（4 套 480×480 / 大肥鱼 360×360；**不升档**） */
  natural?: { w: number; h: number }
  credit: PetCredit
}

/** 点击动作池的一项（= 一段 `tapNN.webm`） */
export interface PetTapAsset {
  /** `tap01` … `tap10`（= 文件名，唯一） */
  key: string
  src: string
  /** 该段时长（ms）—— S-9 实测 1210ms（29 帧 @24fps） */
  durationMs: number
  /** 素材名（仅注释/调试用） */
  label?: string
  natural?: { w: number; h: number }
  credit: PetCredit
}

export interface PetAvatarMeta {
  id: PetAvatarId
  /** 大肥鱼 / GPT / Claude / 豆包 / Gemini */
  name: string
  /** 定位文案（卡片上显示两行） */
  tagline: string
  /** 卡片预览底的 tint（非官方配色） */
  primaryColor: string
  /** 1..5：固定展示顺序，也是「换一个形象」的循环顺序 */
  order: number
  states: {
    /** 待机（循环，眨眼内嵌）—— **命中分母取它首帧的 bboxBase** */
    idle: PetStateAsset
    /** 走动（步行循环；位移由主进程 setPosition 负责，方向用 scaleX(-1) 翻帧动画） */
    walk: PetStateAsset
    /** 拖动（循环） */
    drag: PetStateAsset
    /** 点击动作池：每套 ≥10 段；池内 `src` 不得重复 */
    tap: PetTapAsset[]
  }
  /** 五部位元数据（5 套 × 5 部位 = 25 条） */
  parts: Record<Part, PetPartMeta>
  /** 说话动作候选（2~3 个 tap key，对话回复 / 主动短句用） */
  talkActions: string[]
  /** SVG <defs> id 前缀（避免同页多实例冲突；video 形态用不到，保留字段） */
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
  frames?: PetFrames
  /** 一次性段（tap）：播完回 idle */
  once?: boolean
  /** S-10：ST1-s 静止态 —— `PetAvatar` 会把它当成「不播」（paused），停 idle 第 1 帧 */
  still?: boolean
  /** ★ BUG2-09：该段要水平镜像（`scaleX(-1)`）—— 走动方向与素材原生朝向相反时为 true */
  flip?: boolean
  credit: PetCredit
}
