/**
 * 豆包 素材声明 —— 单一真源（**480/360 档 + 点击动作池**，REQ-20261218-001 第 8 轮 / BUG-12 / BUG-13）
 * ----------------------------------------------------------------------------
 * 素材：`02-设计图/素材/doubao/*.webp`（CrossPet 立绘 → 480×480 透明画布，内容铺满画布）
 * 授权：**CC BY-NC-SA 4.0**（署名 · 非商业 · 相同方式共享）—— 不适用仓库根 MIT（见 THIRD-PARTY-ASSETS.md）
 * 画布：480×480（natural ≥360）；文件数：6（st1 + st3 + tap1..4，**st2 = tap[0] 的别名，不计文件**）
 * bboxBase：Chromium 解码后 alpha 包围盒实测（md 档 = 160 渲染下的 CSS px = 包围盒 × 160/画布）；
 *   `fill` = alpha 包围盒高 / 画布高（04 §4.5 要求 ≥0.95，check:pet ⑨ 卡这条）。
 */
import st1 from '../media/doubao/st1.webp?url'
import st3 from '../media/doubao/st3.webp?url'
import tap1 from '../media/doubao/tap1.webp?url'
import tap2 from '../media/doubao/tap2.webp?url'
import tap3 from '../media/doubao/tap3.webp?url'
import tap4 from '../media/doubao/tap4.webp?url'
import type { PetAvatarMeta } from '../types'

const NATURAL = { w: 480, h: 480 }
const CREDIT = 'cc-by-nc-sa-4.0' as const

export const doubao: PetAvatarMeta = {
  id: 'doubao',
  name: '豆包',
  tagline: '奶黄双丸子头 + 豆沙粉丝带，热乎乎的邻家少女',
  primaryColor: '#F6D36B',
  order: 4,
  uid: 'db',
  states: {
    // 待机：呼吸 2.4s 循环（E-01）
    st1: { form: 'image', src: st1, loop: true, durationMs: 2400, bboxBase: { w: 127.7, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
    // 拖动：摇摆 1.2s 循环（E-05）
    st3: { form: 'image', src: st3, loop: true, durationMs: 1200, bboxBase: { w: 130.3, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
    // 点击动作池（E-04a~g）：anim = CSS 动效类（见 assets/pet-avatar.css），durationMs = 03 §6.1 E 表
    tap: [
      { key: 'tap1', anim: 'av-tap-jump', src: tap1, durationMs: 1200, label: 'happy', bboxBase: { w: 121, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap2', anim: 'av-tap-puff', src: tap2, durationMs: 1000, label: 'puffed', bboxBase: { w: 125, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap3', anim: 'av-tap-angry', src: tap3, durationMs: 1000, label: 'annoyed', bboxBase: { w: 122.7, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
      { key: 'tap4', anim: 'av-tap-pat', src: tap4, durationMs: 1000, label: 'pat', bboxBase: { w: 124.7, h: 160 }, natural: NATURAL, fill: 1, credit: CREDIT },
    ]
  },
  credit: {
    text: '豆包 ← CrossPet（@ZipZipPipe 角色设定，github.com/lokicorvus/crosspet）· CC BY-NC-SA 4.0',
    url: 'https://github.com/lokicorvus/crosspet'
  }
}
