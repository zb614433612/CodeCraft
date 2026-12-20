/**
 * 五部位台词池 + 主动短句池（第二版）
 * ----------------------------------------------------------------------------
 * 为什么单独一个数据文件（铁律 3：一份真值）：
 *   5 套形象的部位台词本来是同一批文案，写进 5 个 sources/*.ts 就是 75 份拷贝；
 *   改一句要改 5 处。所以 sources 里只写引用键 `L:<part>:<idx>`，解析在 index.ts 的 resolveLines()。
 *   主动短句同理（LLM 降级时从这里洗牌取 1 句，EX2-54：样式不变、无错误态）。
 *
 * 台词共 15 句（5 部位 × 3），取自 03-UE §7.2-B 定稿（§12 会逐句比对）。
 */
import type { Part } from './types'

export const PART_LINES: Record<Part, string[]> = {
  head: [
    '别摸头，发型会乱的！',
    '嗯…被摸头有点安心。',
    '头顶这颗小揪揪最敏感啦。'
  ],
  face: [
    '诶？脸上有东西吗？',
    '捏脸会变形的啦！',
    '不要一直看我脸嘛…'
  ],
  body: [
    '戳肚子会痒的！',
    '我可是很结实的。',
    '嗯？要抱一下吗？'
  ],
  hand: [
    '拉手要牵紧一点哦。',
    '手在忙的话先别打扰我～',
    '击掌！今天也要加油。'
  ],
  foot: [
    '踩到鞋子啦！',
    '走路的时候别踢我呀。',
    '脚下很稳，摔不倒的。'
  ]
}

/** 主动短句（LLM 降级/关闭时的兜底；≥12 句，洗牌相邻不重复） */
export const PROACTIVE_LINES: string[] = [
  '休息一下吗？喝口水吧～',
  '这边一直很安静，要不要站起来动动？',
  '今天剩下的活，先挑最容易的那件怎么样？',
  '我在这儿守着呢，你放心敲代码。',
  '窗外的光不错，可以看看远处放松一下眼睛。',
  '有点久了哦，肩膀放松一下。',
  '要不要把那件拖了很久的小事收个尾？',
  '别熬太久，早点休息我才能多陪你几天。',
  '刚才那句挺难的，你已经做得很好了。',
  '记得保存一下手里的东西。',
  '如果卡住了，试着把它讲给别人听一遍。',
  '喝点热的吧，手会暖一点。',
  '我先在这儿打个盹，你有事就点我。'
]

/** 说话时的动作候选（对话回复 / 主动短句用；sources 的 talkActions 可覆盖） */
export const SPEAK_ACTIONS: string[] = ['tap1', 'tap3', 'tap4']

/** 解析 sources 里的引用键；不是 'L:' 开头的就原样返回（允许单套自定义文案） */
export function lineOf (ref: string, part: Part): string {
  if (!ref || ref.slice(0, 2) !== 'L:') return ref
  const [, key, idxRaw] = ref.split(':')
  const pool = PART_LINES[(key as Part)] || PART_LINES[part] || []
  const idx = Number(idxRaw)
  if (!pool.length) return ref
  return pool[Number.isFinite(idx) ? Math.abs(idx) % pool.length : 0]
}
