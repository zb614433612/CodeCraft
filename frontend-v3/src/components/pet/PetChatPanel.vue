<!--
  /pet 区块 ⑤「跟我说话」（第二版）
  · 两个开关写 pet:setSettings（petLlmEnabled / petProactiveEnabled）
  · 对话框 ≤20 条（上下文真值在主进程 pet-talk；这里只读 chatSnapshot）
  · 「在桌宠上说话」→ 主进程 pet:openMain('/pet') 之外的入口 A（这里只提示用桌面窗）
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref, computed } from 'vue'
import { getPetApi, isPetSupported, PET_TEXT_MAX } from '../../utils/pet'
import type { PetSettings, PetTalkSnapshot } from '../../utils/pet'
import { nextPreset, intentOf, usePetTalk } from '../../composables/usePetTalk'
import { usePetWatch } from '../../composables/usePetWatch'
import { usePetLlmPicker } from '../../composables/usePetLlmPicker'
import { buildReportLines, failLine, failCodeOf, shouldExplain } from '../../utils/pet-report'

const props = defineProps<{ settings: PetSettings; patch: (p: Partial<PetSettings>) => Promise<void> }>()

const supported = isPetSupported()
const talk = usePetTalk()
// 值守意图需要 watch 的 report/stop；⚠ usePetWatch() **非单例**（每次调用新建一份 watch ref）
// → **不得用 w.watch.value 判 active**（BL5-1），只用于 w.report()/w.stop() 两个调用
const w = usePetWatch()
const snap = ref<PetTalkSnapshot>({ messages: [], inFlight: false, cooldownRemainingMs: 0, todayProactive: 0, hourProactive: 0 })
const text = ref('')
const busy = ref(false)
let off: (() => void) | null = null
let timer: number | null = null

/** 未进主进程上下文的本地行（失败提示 / 值守意图的汇报）—— 与 snap.messages 合并渲染（PC-9：refresh() 之后仍可见） */
const pendingRows = ref<Array<{ role: 'user' | 'pet'; text: string; at: number }>>([])
const messages = computed(() => [...snap.value.messages, ...pendingRows.value].slice(-20))
const full = computed(() => text.value.length >= PET_TEXT_MAX)
const canSend = computed(() => supported && !busy.value && text.value.trim().length > 0)
/** 每小时配额满（阈值取主进程 snapshot().proactiveMaxPerHour，渲染层不另算配额）→ 按钮禁用 + 提示 */
const hourFull = computed(() => snap.value.hourProactive >= (snap.value.proactiveMaxPerHour ?? 6))

/** 桌宠对话的模型来源 / 模型选择（写在 settings.petLlmProvider / petLlmModel） */
const {
  provider: llmProvider, model: llmModel,
  providerOptions: llmProviderOptions, models: llmModels,
  loading: llmLoading, loadFailed: llmLoadFailed,
  load: loadLlm, onProviderChange, onModelChange
} = usePetLlmPicker({ settings: () => props.settings, patch: props.patch })

async function refresh () {
  const api = getPetApi()
  if (!api) return
  try { snap.value = await api.chatSnapshot() } catch { /* 保持旧值 */ }
}

/** 值守类意图（watchStop / report）—— REQ-20261220-003（PC-14）。
 *  ⚠ `usePetWatch()` **不是单例**（每次调用新建一份 watch ref、初值 null），`onWatchState` 订阅也不推初始快照
 *    → **绝不能用 `w.watch.value` 判 active**；active 一律用一次只读 `w.report()` 的 `watch.active`（BL5-1 方案 A）。
 */
async function runWatchIntent (it: 'watchStop' | 'report', userText: string): Promise<void> {
  const at = Date.now()
  const push = (role: 'user' | 'pet', text: string) => { pendingRows.value = [...pendingRows.value, { role, text, at }] }
  push('user', userText)
  try {
    let rep = await w.report() as unknown as {
      ok?: boolean
      watch?: { active?: boolean; autoApprovedCount?: number }
      records?: Array<Record<string, unknown>>
    } | undefined
    const active = !!(rep && rep.watch && rep.watch.active)
    if (!active) { push('pet', '现在没在值守'); return }
    if (it === 'watchStop') { await w.stop(); rep = await w.report() as unknown as typeof rep }
    const recs = (rep && Array.isArray(rep.records) ? rep.records : []) as Array<Record<string, unknown>>
    const n = rep && rep.watch && typeof rep.watch.autoApprovedCount === 'number'
      ? rep.watch.autoApprovedCount
      : recs.filter(x => x.result === 'approved').length
    push('pet', buildReportLines(recs, n).join('\n'))   // 同一个 buildReportLines（PC-15 同源），一条 pet 消息
  } catch (e) {
    // 不让 IPC 异常变成 unhandled rejection（撞 AC-9「无控制台报错」）
    console.warn('[pet-chat] watch intent failed', e)
    push('pet', '没能处理，请到桌宠页看看')
  }
}

async function send () {
  if (!canSend.value) return
  const t = text.value.trim()
  text.value = ''
  busy.value = true
  try {
    const it = intentOf(t)
    if (it === 'watchStop' || it === 'report') { await runWatchIntent(it, t); return }   // 不调 LLM
    const r = await talk.send(t, 'chat')
    // ④ /pet 对话发送成功 → 交互活跃（PS-3 ④；与入口 A 同一判据，只放用户入口，不放 chatSend 出口）
    if (r && r.ok === true) void getPetApi()?.reportActivity({ type: 'interaction' })
    if (!r.ok || r.degraded) {
      // 降级：预设句照旧 + 条件性可读原因（REQ-20261220-003 PC-6~PC-8）
      //   ★ 进 pendingRows（**不写主进程上下文**），`await refresh()` 之后仍然可见
      const at = Date.now()
      const code = failCodeOf(r)
      const rows: Array<{ role: 'user' | 'pet'; text: string; at: number }> = [
        { role: 'user', text: t, at },
        { role: 'pet', text: nextPreset(), at }
      ]
      if (shouldExplain(code)) rows.push({ role: 'pet', text: failLine(code), at })
      pendingRows.value = [...pendingRows.value, ...rows]
    } else {
      pendingRows.value = []          // 成功发送 → 清掉上一轮的失败/汇报本地行
    }
    await refresh()
  } finally {
    busy.value = false
  }
}

async function clearAll () {
  pendingRows.value = []
  await talk.clear()
  await refresh()
}

/** 试说一句：走一次主动短句（消耗 1 次配额；配额满时禁用） */
async function tryProactive () {
  const api = getPetApi()
  if (!api) return
  const gate = await api.proactiveGate()
  if (!gate.allow) { await refresh(); return }
  busy.value = true
  try {
    const r = await talk.send(nextPreset(), 'proactive')
    if (!r.ok || r.degraded) void r
    await refresh()
  } finally {
    busy.value = false
  }
}

function onTalkPushed () { void refresh() }

onMounted(() => {
  void refresh()
  void loadLlm()                             // 读 Provider 清单（失败不阻断对话）
  w.bind()                                  // 订阅值守广播（仅用于展示；**active 判定不用它** —— BL5-1）
  const api = getPetApi()
  if (api) off = api.onTalk(onTalkPushed)
  timer = window.setInterval(() => { void refresh() }, 4000)
})
onUnmounted(() => {
  if (off) off()
  if (timer !== null) window.clearInterval(timer)
})
void props
</script>

<template>
  <section class="cc-look-card cc-pet-look">
    <header class="cc-look-card__head">
      <div>
        <div class="cc-look-card__title">跟我说话</div>
        <div class="cc-look-card__desc">用你自己配的模型；花销计入 token 用量统计</div>
      </div>
      <span class="cc-look-card__hint">今日已主动说 {{ snap.todayProactive }} 句</span>
    </header>

    <div class="cc-pet-chat__cols">
      <div class="cc-pet-chat__col-l">
        <div class="cc-pet-chat__switch">
          <input
            id="pet-llm-enabled"
            type="checkbox"
            :checked="settings.petLlmEnabled"
            :disabled="!supported"
            @change="(e) => patch({ petLlmEnabled: (e.target as HTMLInputElement).checked })"
          >
          <label class="cc-pet-chat__switch-label" for="pet-llm-enabled">跟我说话（用我配的模型）</label>
        </div>
        <div class="cc-pet-chat__switch">
          <input
            id="pet-proactive-enabled"
            type="checkbox"
            :checked="settings.petProactiveEnabled"
            :disabled="!supported"
            @change="(e) => patch({ petProactiveEnabled: (e.target as HTMLInputElement).checked })"
          >
          <label class="cc-pet-chat__switch-label" for="pet-proactive-enabled">主动说短句</label>
        </div>
        <div class="cc-pet-chat__note">关闭「跟我说话」后不会打开输入框；主动短句仍可用预设句库</div>

        <!-- 模型来源 / 模型：多 Provider 时可选别的（默认自动 = 第一个可用 Provider） -->
        <div class="cc-pet-chat__llm">
          <div class="cc-pet-chat__llm-row">
            <span class="cc-pet-chat__llm-label">模型来源</span>
            <select
              class="cc-select cc-pet-chat__select"
              :value="llmProvider"
              :disabled="!supported || llmLoading"
              aria-label="桌宠对话的模型来源"
              @change="onProviderChange"
            >
              <option value="">自动（第一个可用）</option>
              <option v-for="o in llmProviderOptions" :key="o.code" :value="o.code">{{ o.name }}</option>
            </select>
          </div>
          <div v-if="llmProvider" class="cc-pet-chat__llm-row">
            <span class="cc-pet-chat__llm-label">模型</span>
            <select
              class="cc-select cc-pet-chat__select"
              :value="llmModel"
              :disabled="!supported || !llmModels.length"
              aria-label="桌宠对话的模型"
              @change="onModelChange"
            >
              <option value="">默认（该来源的默认模型）</option>
              <option v-for="m in llmModels" :key="m" :value="m">{{ m }}</option>
            </select>
          </div>
          <div v-if="llmLoadFailed" class="cc-pet-chat__note">模型清单没读到（未登录或网络问题），当前仍按默认来源说话</div>
        </div>
        <div class="cc-pet-chat__btns">
          <button class="cc-btn" :disabled="!supported || busy || hourFull" @click="tryProactive">试说一句</button>
          <span v-if="hourFull" class="cc-pet-chat__note">这一小时说够啦</span>
        </div>
        <div class="cc-pet-chat__count">今日已主动说 {{ snap.todayProactive }} 句 / 每小时最多 6 句</div>
      </div>

      <div class="cc-pet-chat__col-r">
        <div class="cc-pet-chat__box">
          <template v-if="messages.length">
            <div
              v-for="(m, i) in messages"
              :key="i"
              class="cc-pet-chat__msg"
              :class="m.role === 'pet' ? 'cc-pet-chat__msg--pet' : 'cc-pet-chat__msg--user'"
            >{{ m.text }}</div>
          </template>
          <div v-else class="cc-pet-chat__empty">
            {{ supported ? '还没说过话，先来一句？' : '仅桌面端可用' }}
          </div>
        </div>
        <div class="cc-pet-chat__input-row">
          <input
            v-model="text"
            class="cc-pet-chat__input"
            type="text"
            placeholder="说点什么…"
            :maxlength="PET_TEXT_MAX"
            :disabled="!supported"
            @keydown.enter.prevent="send"
          >
          <button class="cc-btn" :disabled="!canSend" @click="send">{{ busy ? '…' : '发送' }}</button>
          <button class="cc-btn" :disabled="!supported" @click="clearAll">清空</button>
        </div>
      </div>
    </div>
  </section>
</template>
