/**
 * 大肥鱼 素材声明 —— 单一真源（**480/360 档 + 点击动作池**，REQ-20261218-001 第 8 轮 / BUG-12 / BUG-13）
 * ----------------------------------------------------------------------------
 * 素材：`02-设计图/素材/dafeiyu/*.webp`（dsh-pet webm 抽帧 → 360×360 透明画布，内容铺满画布）
 * 授权：**CC BY-NC-SA 4.0**（署名 · 非商业 · 相同方式共享）—— 不适用仓库根 MIT（见 THIRD-PARTY-ASSETS.md）
 * 画布：360×360（natural ≥360）；文件数：7（st1 + st3 + tap1..5，**st2 = tap[0] 的别名，不计文件**）
 * bboxBase：Chromium 解码后 alpha 包围盒实测（md 档 = 160 渲染下的 CSS px = 包围盒 × 160/画布）；
 *   `fill` = alpha 包围盒高 / 画布高（04 §4.5 要求 ≥0.95，check:pet ⑨ 卡这条）。
 */
import st1 from '../media/dafeiyu/st1.webp?url'
import st3 from '../media/dafeiyu/st3.webp?url'
import tap1 from '../media/dafeiyu/tap1.webp?url'
import tap2 from '../media/dafeiyu/tap2.webp?url'
import tap3 from '../media/dafeiyu/tap3.webp?url'
import tap4 from '../media/dafeiyu/tap4.webp?url'
import tap5 from '../media/dafeiyu/tap5.webp?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 360, h: 360 }
const CREDIT = 'cc-by-nc-sa-4.0' as const

export const dafeiyu: PetAvatarMeta = {
  id: 'dafeiyu',
  name: '大肥鱼',
  tagline: '鲸鱼娘 · 靛蓝渐变长发 + 鲸鳍耳，软萌的大块头',
  primaryColor: '#4C6EA8',
  order: 1,
  uid: 'dfy',
  states: {
    // 待机：呼吸 2.4s 循环（E-01）
    st1: { form: 'image', src: st1, loop: true, durationMs: 2400, bboxBase: { w: 127.6, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
    // 拖动：摇摆 1.2s 循环（E-05）
    st3: { form: 'image', src: st3, loop: true, durationMs: 1200, bboxBase: { w: 143.6, h: 159.6 }, natural: NATURAL, fill: 0.997, credit: CREDIT },
    // 点击动作池（E-04a~g）：anim = CSS 动效类（见 assets/pet-avatar.css），durationMs = 03 §6.1 E 表
    tap: [
      { key: 'tap1', anim: 'av-tap-jump', src: tap1, durationMs: 1200, label: 'happy-leap', bboxBase: { w: 130.2, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap2', anim: 'av-tap-wave', src: tap2, durationMs: 1100, label: 'wave', bboxBase: { w: 121.8, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap3', anim: 'av-tap-shy', src: tap3, durationMs: 900, label: 'shy', bboxBase: { w: 130.2, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap4', anim: 'av-tap-angry', src: tap4, durationMs: 1000, label: 'angry', bboxBase: { w: 128, h: 159.6 }, natural: NATURAL, fill: 0.997, credit: CREDIT },
      { key: 'tap5', anim: 'av-tap-tickle', src: tap5, durationMs: 1100, label: 'tickle', bboxBase: { w: 147.1, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
    ]
  },
  credit: {
    text: '大肥鱼 ← dsh-pet（@上善无形 / @ZipZipPipe，github.com/PC2005-cloud/dsh-pet）· CC BY-NC-SA 4.0',
    url: 'https://github.com/PC2005-cloud/dsh-pet'
  }
}
