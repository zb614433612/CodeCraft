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
import { nextPreset, usePetTalk } from '../../composables/usePetTalk'

const props = defineProps<{ settings: PetSettings; patch: (p: Partial<PetSettings>) => Promise<void> }>()

const supported = isPetSupported()
const talk = usePetTalk()
const snap = ref<PetTalkSnapshot>({ messages: [], inFlight: false, cooldownRemainingMs: 0, todayProactive: 0, hourProactive: 0 })
const text = ref('')
const busy = ref(false)
let off: (() => void) | null = null
let timer: number | null = null

const messages = computed(() => snap.value.messages.slice(-20))
const full = computed(() => text.value.length >= PET_TEXT_MAX)
const canSend = computed(() => supported && !busy.value && text.value.trim().length > 0)
/** 每小时配额满（阈值取主进程 snapshot().proactiveMaxPerHour，渲染层不另算配额）→ 按钮禁用 + 提示 */
const hourFull = computed(() => snap.value.hourProactive >= (snap.value.proactiveMaxPerHour ?? 6))

async function refresh () {
  const api = getPetApi()
  if (!api) return
  try { snap.value = await api.chatSnapshot() } catch { /* 保持旧值 */ }
}

async function send () {
  if (!canSend.value) return
  const t = text.value.trim()
  text.value = ''
  busy.value = true
  try {
    const r = await talk.send(t, 'chat')
    // ④ /pet 对话发送成功 → 交互活跃（PS-3 ④；与入口 A 同一判据，只放用户入口，不放 chatSend 出口）
    if (r && r.ok === true) void getPetApi()?.reportActivity({ type: 'interaction' })
    if (!r.ok || r.degraded) {
      // 降级：用预设句（外观无差别，不报错不弹窗）
      snap.value = {
        ...snap.value,
        messages: [
          ...snap.value.messages,
          { role: 'user' as const, text: t, at: Date.now() },
          { role: 'pet' as const, text: nextPreset(), at: Date.now() }
        ].slice(-20)
      }
    }
    await refresh()
  } finally {
    busy.value = false
  }
}

async function clearAll () {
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
