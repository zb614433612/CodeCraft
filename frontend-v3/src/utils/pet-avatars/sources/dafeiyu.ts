/**
 * 大肥鱼 素材声明 —— 单一真源（**S-9 真动画 · video 形态**，REQ-20261219-001 第 9 轮）
 * ----------------------------------------------------------------------------
 * 素材：`media/dafeiyu/{idle,walk,drag,tap01..tap10}.webm` —— **13 段**（VP9 + alpha / 24fps / 无音轨）
 * 来源：`PC2005-cloud/dsh-pet` · `assets/webm/`（大肥鱼形象**不变**，仍是鲸鱼娘）
 * 授权：**CC BY-NC-SA 4.0**（署名 · 非商业 · 相同方式共享）—— 不适用仓库根 MIT；
 *       商业化前必须替换素材（见 THIRD-PARTY-ASSETS.md）
 * 画布：**360×360**（4 套是 480×480；**不升档**）；**不产出 poster**（用 `<video>` 首帧）
 * 命中基准 bboxBase：`idle` 段第 1 帧实测（alpha>8，× 160/360）= 281×352 px → **124.9 × 156.4**
 */
import idle from '../media/dafeiyu/idle.webm?url'
import walk from '../media/dafeiyu/walk.webm?url'
import drag from '../media/dafeiyu/drag.webm?url'
import tap01 from '../media/dafeiyu/tap01.webm?url'
import tap02 from '../media/dafeiyu/tap02.webm?url'
import tap03 from '../media/dafeiyu/tap03.webm?url'
import tap04 from '../media/dafeiyu/tap04.webm?url'
import tap05 from '../media/dafeiyu/tap05.webm?url'
import tap06 from '../media/dafeiyu/tap06.webm?url'
import tap07 from '../media/dafeiyu/tap07.webm?url'
import tap08 from '../media/dafeiyu/tap08.webm?url'
import tap09 from '../media/dafeiyu/tap09.webm?url'
import tap10 from '../media/dafeiyu/tap10.webm?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 360, h: 360 }
const CREDIT = 'cc-by-nc-sa-4.0' as const
/** 命中基准（只有 idle 段参与命中换算） */
const BBOX = { w: 124.9, h: 156.4 }

export const dafeiyu: PetAvatarMeta = {
  id: 'dafeiyu',
  name: '大肥鱼',
  tagline: '鲸鱼娘 · 靛蓝渐变长发 + 鲸鳍耳，软萌的大块头',
  primaryColor: '#4C6EA8',
  order: 1,
  uid: 'dfy',
  states: {
    // 待机：1.71s 循环（41 帧；眨眼内嵌：5 帧闭眼）
    idle: { form: 'video', src: idle, loop: true, durationMs: 1710, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 走动：步行周期 0.71s（侧身小跑）
    walk: { form: 'video', src: walk, loop: true, durationMs: 710, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 拖动：1.00s 循环
    drag: { form: 'video', src: drag, loop: true, durationMs: 1000, bboxBase: BBOX, natural: NATURAL, credit: CREDIT },
    // 点击动作池（10 段，一次性 1.21s）：tap01..tap05 = 五部位主段，tap06..tap10 = 各部位次段
    tap: [
      { key: 'tap01', src: tap01, durationMs: 1210, label: 'head-main 开心跃动', natural: NATURAL, credit: CREDIT },
      { key: 'tap02', src: tap02, durationMs: 1210, label: 'face-main 元气挥手', natural: NATURAL, credit: CREDIT },
      { key: 'tap03', src: tap03, durationMs: 1210, label: 'body-main 害羞惊讶', natural: NATURAL, credit: CREDIT },
      { key: 'tap04', src: tap04, durationMs: 1210, label: 'hand-main 傲娇生气', natural: NATURAL, credit: CREDIT },
      { key: 'tap05', src: tap05, durationMs: 1210, label: 'foot-main 挠痒咯咯笑', natural: NATURAL, credit: CREDIT },
      { key: 'tap06', src: tap06, durationMs: 1210, label: 'head-alt 原地敲击桌面', natural: NATURAL, credit: CREDIT },
      { key: 'tap07', src: tap07, durationMs: 1210, label: 'face-alt 跳跃抓碎头顶物', natural: NATURAL, credit: CREDIT },
      { key: 'tap08', src: tap08, durationMs: 1210, label: 'body-alt 三球抛接', natural: NATURAL, credit: CREDIT },
      { key: 'tap09', src: tap09, durationMs: 1210, label: 'hand-alt 优雅女仆舞', natural: NATURAL, credit: CREDIT },
      { key: 'tap10', src: tap10, durationMs: 1210, label: 'foot-alt 蹲下玩玩具汽车', natural: NATURAL, credit: CREDIT }
    ]
  },
  // 五部位命中区（02-UI §5.2 逐值；大肥鱼是「头占比大」口径，hand 为左右两颗 Rect[]）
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
    text: '大肥鱼 ← dsh-pet（@上善无形 / @ZipZipPipe，github.com/PC2005-cloud/dsh-pet）· CC BY-NC-SA 4.0',
    url: 'https://github.com/PC2005-cloud/dsh-pet'
  }
}
