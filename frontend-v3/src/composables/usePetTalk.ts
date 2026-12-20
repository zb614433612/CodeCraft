/**
 * 桌宠对话 UI 态（第二版）+ 本地意图规则
 * ----------------------------------------------------------------------------
 * ★ 上下文真值在主进程（pet-talk）：本文件只做 UI 与"说人话 → 意图"的本地规则，
 *   不自己存对话历史（A 宠物窗与 B /pet 页必须看到同一条）。
 * ★ 意图规则纯文本、不调 LLM（04 D2-14）：要即时应答，且不能为了识别"值守"先花一次 token。
 * ★ 降级一律用预设句（外观无差别、不弹窗不报错，EX2-54）。
 */
import { ref } from 'vue'
import { getPetApi } from '../utils/pet'
import { PROACTIVE_LINES } from '../utils/pet-avatars'
import type { PetTalkSnapshot } from '../utils/pet'

export type TalkIntent = 'watchStart' | 'watchStop' | 'report' | 'chat'

/** A 类：值守 / 离开意图；B 类：授权对象（01 §4.4.1 的 A×B 双要素） */
const A_WORDS = ['值守', '离开一下', '我出去一下', '离开一会儿', '帮我盯', '盯着', '替我盯']
const B_WORDS = ['授权', '确认授权', '需要授权', '帮我确认', '帮我批', '批一下']
const STOP_RE = /不用盯了|结束值守|别盯了/
const REPORT_RE = /汇报|说说情况|批了几次|批了多少/

/** 本地意图识别：A、B 两类各命中 ≥1 且长度 ≥8 才算值守意图（负例见 01 §4.4.1 表） */
export function intentOf (text: string): TalkIntent {
  const t = String(text || '').trim()
  if (STOP_RE.test(t)) return 'watchStop'
  if (REPORT_RE.test(t)) return 'report'
  if (t.length < 8) return 'chat'
  const hitA = A_WORDS.some(k => t.includes(k))
  const hitB = B_WORDS.some(k => t.includes(k))
  return hitA && hitB ? 'watchStart' : 'chat'
}

let presetBag: number[] = []
let presetLast = -1
/** 预设句洗牌（降级用；相邻不重复） */
export function nextPreset (): string {
  if (!presetBag.length) {
    presetBag = PROACTIVE_LINES.map((_, i) => i)
    for (let i = presetBag.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      const t = presetBag[i]
      presetBag[i] = presetBag[j]
      presetBag[j] = t
    }
    if (presetBag.length > 1 && presetBag[0] === presetLast) {
      presetBag.push(presetBag.shift() as number)
    }
  }
  const pick = presetBag.shift() as number
  presetLast = pick
  return PROACTIVE_LINES[pick] || '嗯，我在。'
}

export function usePetTalk () {
  const thinking = ref(false)
  const cooldownMs = ref(0)
  const inputOpen = ref(false)
  const snapshot = ref<PetTalkSnapshot>({
    messages: [], inFlight: false, cooldownRemainingMs: 0, todayProactive: 0, hourProactive: 0
  })

  let cooldownTimer: number | null = null

  function tickCooldown () {
    if (cooldownTimer !== null) return
    cooldownTimer = window.setInterval(() => {
      if (cooldownMs.value <= 0) {
        if (cooldownTimer !== null) {
          window.clearInterval(cooldownTimer)
          cooldownTimer = null
        }
        return
      }
      cooldownMs.value = Math.max(0, cooldownMs.value - 200)
    }, 200)
  }

  async function refreshSnapshot () {
    const api = getPetApi()
    if (!api) return
    try {
      snapshot.value = await api.chatSnapshot()
    } catch {
      /* 主进程不回就保持旧值（不抛） */
    }
  }

  /** 发一句话；返回 { ok, reply, degraded }。降级时由调用方用 nextPreset() 出气泡 */
  async function send (text: string, scene: 'chat' | 'proactive' = 'chat') {
    const api = getPetApi()
    const t = String(text || '').trim()
    if (!api || !t) return { ok: false, reply: '', degraded: true as const, error: 'NO_API' }
    thinking.value = true
    try {
      const r = await api.chatSend({ text: t, scene })
      if (!r.ok) {
        if (r.cooldownRemainingMs && r.cooldownRemainingMs > 0) {
          cooldownMs.value = r.cooldownRemainingMs
          tickCooldown()
        }
        return { ok: false, reply: '', degraded: true as const, error: r.error || 'UPSTREAM' }
      }
      if (r.degraded) return { ok: true, reply: '', degraded: true as const, reason: r.reason }
      void refreshSnapshot()
      return { ok: true, reply: r.reply || '', degraded: false as const }
    } finally {
      thinking.value = false
    }
  }

  async function clear () {
    const api = getPetApi()
    if (api) await api.chatClear()
    await refreshSnapshot()
  }

  return { thinking, cooldownMs, inputOpen, snapshot, send, clear, intentOf, refreshSnapshot, nextPreset }
}
