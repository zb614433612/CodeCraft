/**
 * GPT 素材声明 —— 单一真源（**S-9 真动画 · video 形态**，REQ-20261219-001 第 9 轮）
 * ----------------------------------------------------------------------------
 * 素材：`media/gpt/{idle,walk,drag,tap01..tap10}.webm` —— **13 段**（VP9 + alpha / 24fps / 无音轨）
 * 来源：`linyucion/dsh-pet-ai-sisters` · `pet/chatgpt-animation`（Q 版 chibi 形象）
 * 授权：**MIT**（Copyright (c) 2026 linyucion）—— 须原样附 LICENSE 全文（含
 *       「AI Co-Creator & Ecosystem Attribution Notice」段）；见 THIRD-PARTY-ASSETS.md
 * 画布：480×480（不升档）；**不产出 poster**（卡片/降级/reduced-motion 用 `<video>` 首帧）
 * 命中基准 bboxBase：**`idle` 段第 1 帧的 alpha 包围盒实测**（alpha>8，× 160/画布 → md 档 CSS px）
 *   = 366×444 px → **122.0 × 148.0**（S-10：02 换了 idle 段后**重测回填**；上一版 129.0×158.7 作废）
 */
import idle from '../media/gpt/idle.webm?url'
import walk from '../media/gpt/walk.webm?url'
import drag from '../media/gpt/drag.webm?url'
import tap01 from '../media/gpt/tap01.webm?url'
import tap02 from '../media/gpt/tap02.webm?url'
import tap03 from '../media/gpt/tap03.webm?url'
import tap04 from '../media/gpt/tap04.webm?url'
import tap05 from '../media/gpt/tap05.webm?url'
import tap06 from '../media/gpt/tap06.webm?url'
import tap07 from '../media/gpt/tap07.webm?url'
import tap08 from '../media/gpt/tap08.webm?url'
import tap09 from '../media/gpt/tap09.webm?url'
import tap10 from '../media/gpt/tap10.webm?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 480, h: 480 }
const CREDIT = 'mit' as const
/** 命中基准（**只有 idle 段参与命中换算**；其余段沿用同一值便于阅读） */
const BBOX = { w: 122.0, h: 148.0 }

export const gpt: PetAvatarMeta = {
  id: 'gpt',
  name: 'GPT',
  tagline: 'Q 版 · 白发双角 + 紫裙',
  primaryColor: '#7FBF9F',
  order: 2,
  uid: 'gpt',
  states: {
    // 待机：2.00s 循环（眨眼内嵌在段内；53 帧里 3 帧闭眼）
    idle: { form: 'video', src: idle, loop: true, durationMs: 2000, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 走动：步行周期 0.71s 循环（位移仍由主进程 setPosition 60px/s；方向 scaleX(-1) 翻帧动画）
    walk: { form: 'video', src: walk, loop: true, durationMs: 710, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 拖动：1.00s 循环
    drag: { form: 'video', src: drag, loop: true, durationMs: 1000, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 点击动作池（10 段，一次性 1.21s，播完回 idle）：tap01..tap05 = 五部位主段，tap06..tap10 = 各部位次段
    tap: [
      { key: 'tap01', src: tap01, durationMs: 1210, label: 'head-main 开心跃动', natural: NATURAL, credit: CREDIT },
      { key: 'tap02', src: tap02, durationMs: 1210, label: 'face-main 元气挥手', natural: NATURAL, credit: CREDIT },
      { key: 'tap03', src: tap03, durationMs: 1210, label: 'body-main 敲敲玻璃', natural: NATURAL, credit: CREDIT },
      { key: 'tap04', src: tap04, durationMs: 1210, label: 'hand-main 个人秀', natural: NATURAL, credit: CREDIT },
      { key: 'tap05', src: tap05, durationMs: 1210, label: 'foot-main 委屈叹气', natural: NATURAL, credit: CREDIT },
      { key: 'tap06', src: tap06, durationMs: 1210, label: 'head-alt 钻文件夹', natural: NATURAL, credit: CREDIT },
      { key: 'tap07', src: tap07, durationMs: 1210, label: 'face-alt 悠闲摸鱼', natural: NATURAL, credit: CREDIT },
      { key: 'tap08', src: tap08, durationMs: 1210, label: 'body-alt 抱云朵', natural: NATURAL, credit: CREDIT },
      { key: 'tap09', src: tap09, durationMs: 1210, label: 'hand-alt 认真写代码', natural: NATURAL, credit: CREDIT },
      { key: 'tap10', src: tap10, durationMs: 1210, label: 'foot-alt 坐姿晃脚', natural: NATURAL, credit: CREDIT }
    ]
  },
  // 五部位命中区（02-UI §5.2 逐值，分母 = idle 首帧 bboxBase；hand 是左右两颗 Rect[]）
  // actions 的引用名随 S-9 改成 tapNN（manifest.avatars[].parts 的 main / alt）
  parts: {
    head: { hit: { x: 0.02, y: 0.00, w: 0.96, h: 0.50 }, actions: ['tap01', 'tap06'], lines: ['L:head:0', 'L:head:1', 'L:head:2'] },
    face: { hit: { x: 0.32, y: 0.20, w: 0.36, h: 0.24 }, actions: ['tap02', 'tap07'], lines: ['L:face:0', 'L:face:1', 'L:face:2'] },
    body: { hit: { x: 0.14, y: 0.46, w: 0.72, h: 0.36 }, actions: ['tap03', 'tap08'], lines: ['L:body:0', 'L:body:1', 'L:body:2'] },
    hand: {
      hit: [
        { x: 0.00, y: 0.42, w: 0.30, h: 0.38 },
        { x: 0.70, y: 0.42, w: 0.30, h: 0.38 }
      ],
      actions: ['tap04', 'tap09'],
      lines: ['L:hand:0', 'L:hand:1', 'L:hand:2']
    },
    foot: { hit: { x: 0.02, y: 0.80, w: 0.96, h: 0.20 }, actions: ['tap05', 'tap10'], lines: ['L:foot:0', 'L:foot:1', 'L:foot:2'] }
  },
  talkActions: ['tap01', 'tap03', 'tap05'],
  credit: {
    text: 'GPT ← linyucion/dsh-pet-ai-sisters（MIT）· 依 MIT 许可随包附 LICENSE 全文（含 AI Co-Creator & Ecosystem Attribution Notice）',
    url: 'https://github.com/linyucion/dsh-pet-ai-sisters'
  }
}
