<!--
  /pet 区块 ⑤「跟我说话」（只读记录）
  ----------------------------------------------------------------------------
  · 2026-12-21（用户要求：管理页不需要对话功能，只看记录）：
    去掉输入框 / 发送 / 清空 / 试说一句 / 值守意图 —— 对话只在桌宠上进行；
    这里只留两个开关 + 模型来源/模型选择（设置项，5.2.3 加的）+ 最近 20 条对话记录（只读）。
  · 记录真值在主进程 pet-talk（chatSnapshot，≤20 条），本组件只读不推导。
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref, computed } from 'vue'
import { getPetApi, isPetSupported } from '../../utils/pet'
import type { PetSettings, PetTalkSnapshot } from '../../utils/pet'
import { usePetLlmPicker } from '../../composables/usePetLlmPicker'

const props = defineProps<{ settings: PetSettings; patch: (p: Partial<PetSettings>) => Promise<void> }>()

const supported = isPetSupported()
const snap = ref<PetTalkSnapshot>({ messages: [], inFlight: false, cooldownRemainingMs: 0, todayProactive: 0, hourProactive: 0 })
let off: (() => void) | null = null
let timer: number | null = null

/** 最近 20 条记录（同一份 chatSnapshot，只读） */
const messages = computed(() => snap.value.messages.slice(-20))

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

onMounted(() => {
  void refresh()
  void loadLlm()                             // 读 Provider 清单（失败不阻断）
  const api = getPetApi()
  if (api) off = api.onTalk(() => { void refresh() })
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
        <div class="cc-look-card__desc">对话在桌宠上进行；这里只看记录（最近 20 条）</div>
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
            {{ supported ? '还没有对话记录' : '仅桌面端可用' }}
          </div>
        </div>
      </div>
    </div>
  </section>
</template>
