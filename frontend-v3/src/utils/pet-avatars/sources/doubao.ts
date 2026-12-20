/**
 * 豆包 素材声明 —— 单一真源（**S-9 真动画 · video 形态**，REQ-20261219-001 第 9 轮）
 * ----------------------------------------------------------------------------
 * 素材：`media/doubao/{idle,walk,drag,tap01..tap10}.webm` —— **13 段**（VP9 + alpha / 24fps / 无音轨）
 * 来源：`linyucion/dsh-pet-ai-sisters` · `pet/doubao-animation`（Q 版 chibi 形象）
 * 授权：**MIT**（Copyright (c) 2026 linyucion）—— 须原样附 LICENSE 全文（含
 *       「AI Co-Creator & Ecosystem Attribution Notice」段）；见 THIRD-PARTY-ASSETS.md
 * 画布：480×480（不升档）；**不产出 poster**（卡片/降级/reduced-motion 用 `<video>` 首帧）
 * 命中基准 bboxBase：`idle` 段第 1 帧实测（alpha>8，× 160/画布）= 288×477 px → **96.0 × 159.0**
 *   （S-10：02 重切窗后**重测回填**；上一版 94.7×158.3 作废；豆包本体最窄）
 */
import idle from '../media/doubao/idle.webm?url'
import walk from '../media/doubao/walk.webm?url'
import drag from '../media/doubao/drag.webm?url'
import tap01 from '../media/doubao/tap01.webm?url'
import tap02 from '../media/doubao/tap02.webm?url'
import tap03 from '../media/doubao/tap03.webm?url'
import tap04 from '../media/doubao/tap04.webm?url'
import tap05 from '../media/doubao/tap05.webm?url'
import tap06 from '../media/doubao/tap06.webm?url'
import tap07 from '../media/doubao/tap07.webm?url'
import tap08 from '../media/doubao/tap08.webm?url'
import tap09 from '../media/doubao/tap09.webm?url'
import tap10 from '../media/doubao/tap10.webm?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 480, h: 480 }
const CREDIT = 'mit' as const
/** 命中基准（只有 idle 段参与命中换算） */
const BBOX = { w: 96.0, h: 159.0 }

export const doubao: PetAvatarMeta = {
  id: 'doubao',
  name: '豆包',
  tagline: 'Q 版 · 棕发 + 红围巾',
  primaryColor: '#F6D36B',
  order: 4,
  uid: 'db',
  states: {
    // 待机：2.00s 循环（眨眼内嵌：本段内含 2 次闭眼）
    idle: { form: 'video', src: idle, loop: true, durationMs: 2000, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    walk: { form: 'video', src: walk, loop: true, durationMs: 710, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    drag: { form: 'video', src: drag, loop: true, durationMs: 1000, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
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
  // 五部位命中区（02-UI §5.2 逐值；豆包与大肥鱼同一套「头占比大」口径）
  parts: {
    head: { hit: { x: 0.02, y: 0.00, w: 0.96, h: 0.52 }, actions: ['tap01', 'tap06'], lines: ['L:head:0', 'L:head:1', 'L:head:2'] },
    face: { hit: { x: 0.32, y: 0.22, w: 0.36, h: 0.24 }, actions: ['tap02', 'tap07'], lines: ['L:face:0', 'L:face:1', 'L:face:2'] },
    body: { hit: { x: 0.14, y: 0.48, w: 0.72, h: 0.34 }, actions: ['tap03', 'tap08'], lines: ['L:body:0', 'L:body:1', 'L:body:2'] },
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
    text: '豆包 ← linyucion/dsh-pet-ai-sisters（MIT）· 依 MIT 许可随包附 LICENSE 全文（含 AI Co-Creator & Ecosystem Attribution Notice）',
    url: 'https://github.com/linyucion/dsh-pet-ai-sisters'
  }
}
