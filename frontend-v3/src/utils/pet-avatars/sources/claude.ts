/**
 * Claude 素材声明 —— 单一真源（**S-9 真动画 · video 形态**，REQ-20261219-001 第 9 轮）
 * ----------------------------------------------------------------------------
 * 素材：`media/claude/{idle,walk,drag,tap01..tap10}.webm` —— **13 段**（VP9 + alpha / 24fps / 无音轨）
 * 来源：`linyucion/dsh-pet-ai-sisters` · `pet/claude-animation`（Q 版 chibi 形象）
 * 授权：**MIT**（Copyright (c) 2026 linyucion）—— 须原样附 LICENSE 全文（含
 *       「AI Co-Creator & Ecosystem Attribution Notice」段）；见 THIRD-PARTY-ASSETS.md
 * 画布：480×480（不升档）；**不产出 poster**（卡片/降级/reduced-motion 用 `<video>` 首帧）
 * 命中基准 bboxBase：`idle` 段第 1 帧实测（alpha>8，× 160/画布）= 340×473 px → **113.3 × 157.7**
 *   （S-10：02 换了 idle 段后**重测回填**；上一版 116.3×159.7 作废）
 */
import idle from '../media/claude/idle.webm?url'
import walk from '../media/claude/walk.webm?url'
import drag from '../media/claude/drag.webm?url'
import tap01 from '../media/claude/tap01.webm?url'
import tap02 from '../media/claude/tap02.webm?url'
import tap03 from '../media/claude/tap03.webm?url'
import tap04 from '../media/claude/tap04.webm?url'
import tap05 from '../media/claude/tap05.webm?url'
import tap06 from '../media/claude/tap06.webm?url'
import tap07 from '../media/claude/tap07.webm?url'
import tap08 from '../media/claude/tap08.webm?url'
import tap09 from '../media/claude/tap09.webm?url'
import tap10 from '../media/claude/tap10.webm?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 480, h: 480 }
const CREDIT = 'mit' as const
/** 命中基准（只有 idle 段参与命中换算） */
const BBOX = { w: 113.3, h: 157.7 }

export const claude: PetAvatarMeta = {
  id: 'claude',
  name: 'Claude',
  tagline: 'Q 版 · 橙发荷叶边围裙',
  primaryColor: '#E9A178',
  order: 3,
  uid: 'cld',
  states: {
    // 待机：**2.00s**/48 帧（S-10：02 换段后 2.08s/50 帧 → 2.00s/48 帧；blink 内嵌）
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
  // 五部位命中区（02-UI §5.2 逐值；Claude 手宽 0.32，起点 0.00 / 0.68）
  parts: {
    head: { hit: { x: 0.02, y: 0.00, w: 0.96, h: 0.50 }, actions: ['tap01', 'tap06'], lines: ['L:head:0', 'L:head:1', 'L:head:2'] },
    face: { hit: { x: 0.32, y: 0.20, w: 0.36, h: 0.24 }, actions: ['tap02', 'tap07'], lines: ['L:face:0', 'L:face:1', 'L:face:2'] },
    body: { hit: { x: 0.14, y: 0.46, w: 0.72, h: 0.36 }, actions: ['tap03', 'tap08'], lines: ['L:body:0', 'L:body:1', 'L:body:2'] },
    hand: {
      hit: [
        { x: 0.00, y: 0.42, w: 0.32, h: 0.38 },
        { x: 0.68, y: 0.42, w: 0.32, h: 0.38 }
      ],
      actions: ['tap04', 'tap09'],
      lines: ['L:hand:0', 'L:hand:1', 'L:hand:2']
    },
    foot: { hit: { x: 0.02, y: 0.80, w: 0.96, h: 0.20 }, actions: ['tap05', 'tap10'], lines: ['L:foot:0', 'L:foot:1', 'L:foot:2'] }
  },
  talkActions: ['tap01', 'tap03', 'tap05'],
  credit: {
    text: 'Claude ← linyucion/dsh-pet-ai-sisters（MIT）· 依 MIT 许可随包附 LICENSE 全文（含 AI Co-Creator & Ecosystem Attribution Notice）',
    url: 'https://github.com/linyucion/dsh-pet-ai-sisters'
  }
}
