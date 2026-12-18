<!--
  S4 · LLM 模型配置（引导期）
  ----------------------------------------------------------------------------
  正常路径 = 用管理员会话调**现有**端点（不新增引导期专用接口）：
    首次保存 POST /api/llm-providers（服务端强制 isDefault=0，不设 isDefault —— W-9）
    再次保存 PUT  /api/llm-providers/{id}（记住返回的 id，绝不新建第二条）
  主按钮语义（N-4 / D6）：
    · 从未保存过                → 「保存并继续」→ POST
    · 已保存且**无改动**        → 「继续」    → 不发请求，直接前进
    · 已保存但**有改动**        → 「保存并继续」→ PUT（apiKey 留空 = 沿用旧 Key，服务端已支持）
  **保存成功后不自动前进**（D6）：停留本步，由用户再点主按钮前进。
  401 被接管时：记住这次保存动作并转成阻塞态，登录成功后自动重放（P-02：不得走成功分支）。
-->
<template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>配置模型</h2>
      <p class="ob-lead">填一个可用的模型服务，完成后内置 AI 助手就能开始工作。</p>
    </header>

    <form class="ob-form" novalidate @submit.prevent="saveIfNeeded">
      <label class="cc-field">
        <span class="cc-field__label">平台模板<em>*</em></span>
        <select v-model="form.code" class="ob-input">
          <option v-for="t in TEMPLATES" :key="t.code" :value="t.code">{{ t.label }}</option>
        </select>
      </label>

      <label class="cc-field">
        <span class="cc-field__label">显示名称<em>*</em></span>
        <input v-model="form.name" class="ob-input" type="text" placeholder="例如：我的 DeepSeek" />
      </label>

      <label class="cc-field">
        <span class="cc-field__label">API 地址<em>*</em></span>
        <input v-model="form.baseUrl" class="ob-input" type="text" :placeholder="'https://api.example.com/v1'" />
        <span class="cc-field__hint">OpenAI 兼容端点根路径；Ollama 本地填 http://localhost:11434/v1</span>
      </label>

      <label class="cc-field">
        <span class="cc-field__label">API Key</span>
        <input v-model="form.apiKey" class="ob-input" :type="showKey ? 'text' : 'password'"
               :placeholder="saved ? '已保存，如需修改请重新输入' : '填写平台 API Key（本地 Ollama 可留空）'" />
      </label>

      <label class="cc-field">
        <span class="cc-field__label">默认模型<em v-if="!hasModel">*</em></span>
        <input v-model="form.defaultModel" class="ob-input" type="text" placeholder="例如：deepseek-chat" />
      </label>

      <p v-if="error" class="ob-alert ob-alert--danger" role="alert">{{ error }}</p>
      <p v-else-if="saved" class="ob-alert ob-alert--ok">已配置 —— 需要修改可继续编辑，然后点「保存并继续」</p>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watchEffect } from 'vue'
import { createProvider, updateProvider } from '@/api/llm-provider'
import { OnboardingBlockedError } from '@/utils/http-client'
import { refreshOnboardingStatus } from '@/utils/onboarding'
import { mergeReadiness } from '../../composables/useOnboardingGuide'
import { useOnboardingSession } from '../../composables/useOnboardingSession'

const emit = defineEmits<{ (e: 'state', value: { saved: boolean; dirty: boolean }): void }>()

const session = useOnboardingSession()

const TEMPLATES = [
  { code: 'deepseek', label: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1' },
  { code: 'volcengine', label: '火山方舟', baseUrl: 'https://ark.cn-beijing.volces.com/api/v3' },
  { code: 'qwen', label: '通义千问', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1' },
  { code: 'anthropic', label: 'Anthropic', baseUrl: 'https://api.anthropic.com/v1' },
  { code: 'ollama', label: 'Ollama（本地）', baseUrl: 'http://localhost:11434/v1' },
  { code: 'custom', label: '自定义', baseUrl: '' }
]

const form = reactive({
  code: 'deepseek',
  name: '',
  baseUrl: 'https://api.deepseek.com/v1',
  apiKey: '',
  defaultModel: ''
})

const providerId = ref<number | null>(null)
const saved = ref(false)
const saving = ref(false)
const error = ref('')
const showKey = ref(false)
const baseline = ref('')

/** 上一次模板选择，用于切换模板时自动带出 baseUrl（用户改过就不覆盖） */
let lastCode = form.code

const payload = () => ({
  code: form.code.trim(),
  name: form.name.trim() || form.code.trim(),
  baseUrl: form.baseUrl.trim(),
  // 空串 = 不修改（首次保存时需要真实 key，Ollama 可留空）
  apiKey: form.apiKey.trim() || undefined,
  defaultModel: form.defaultModel.trim() || undefined,
  enabled: 1
})

const dirty = computed(() => JSON.stringify(payload()) !== baseline.value)
const hasModel = computed(() => !!form.defaultModel.trim())

watchEffect(() => {
  if (form.code !== lastCode) {
    const tpl = TEMPLATES.find(t => t.code === form.code)
    if (tpl && tpl.baseUrl) form.baseUrl = tpl.baseUrl
    lastCode = form.code
  }
  emit('state', { saved: saved.value, dirty: dirty.value })
})

/**
 * 保存（按需）。
 * @returns `saved` 已保存；`nochange` 已保存且无改动（可直接前进）；`failed` 保存失败；`blocked` 被 401 接管（已在阻塞态）
 */
async function saveIfNeeded(): Promise<'saved' | 'nochange' | 'failed' | 'blocked'> {
  if (saved.value && !dirty.value) return 'nochange'
  if (saving.value) return 'failed'
  error.value = ''
  if (!form.code.trim() || !form.baseUrl.trim()) {
    error.value = '请填写平台模板与 API 地址'
    return 'failed'
  }
  if (!saved.value && !form.apiKey.trim() && form.code !== 'ollama') {
    error.value = '请填写 API Key（本地 Ollama 可留空）'
    return 'failed'
  }
  saving.value = true
  try {
    if (providerId.value) {
      await updateProvider(providerId.value, payload())
    } else {
      const res = await createProvider(payload())
      const id = res.data?.id
      if (!id) throw new Error('保存成功但未返回 Provider ID，请到「模型配置」页确认')
      providerId.value = id
    }
    saved.value = true
    baseline.value = JSON.stringify(payload())
    // F2-7：保存成功**只合并 readiness**（steps 不动，S4 仍留在快照里）
    mergeReadiness(await refreshOnboardingStatus())
    return 'saved'
  } catch (err) {
    if (err instanceof OnboardingBlockedError) {
      // 被 401 接管：记住这次保存，登录成功后自动重放；**不得走成功分支**
      session.markBlocked(() => saveIfNeeded().then(() => undefined))
      return 'blocked'
    }
    error.value = err instanceof Error ? err.message : '保存失败，请重试'
    return 'failed'
  } finally {
    saving.value = false
  }
}

defineExpose({ saveIfNeeded })
</script>
