<!--
  A2 · LLM 模型配置（`data-step="a2"`）
  ----------------------------------------------------------------------------
  · 复用**现有**端点（不新增引导专用接口）：首次 `POST /api/llm-providers`（服务端强制 isDefault=0）、
    再次 `PUT /api/llm-providers/{id}`（记住 providerId）；`apiKey` 留空 = 沿用旧 Key
  · **模板清单来自项目唯一来源**（BUG-14 二次修订 · 反馈 3）：`utils/provider-templates.ts`
    → `GET /api/llm-providers/templates`（与「新增 Provider」抽屉共用同一份数据与兜底清单），
    不再硬编码 6 个模板；选模板自动带出「展示名 / 默认模型」（后端不下发 baseUrl → 手填）
  · **保存成功不自动前进（D6）**：停在本步，主按钮文案由引导页改成「继续」，再点才前进
  · 保存成功**不重算快照**（只 `refreshOnboardingStatus()` 合并 readiness）→ 同会话内 A2 仍留在快照里（AC5②）
  · 401 被接管（`OnboardingBlockedError`）→ `session.markBlocked(() => save())`，登录后**自动重放一次**
  · **校验闸门（BUG-08）**：空表单 → `isValid()=false` → 主按钮 disabled，不能进 O3；Enter 也走同一闸门
--><template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>配置模型</h2>
      <p class="ob-lead">本机还没有可用的模型配置，先配一个再开始。</p>
    </header>

    <form class="ob-panel ob-anim" style="--i: 1" novalidate @submit.prevent="onSubmit">
      <div class="ob-panel__head">
        <div class="ob-panel__t">
          <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-plug" /></svg></span>
          <div>
            <h3>模型服务商</h3>
            <small>本机可用模板 <b>{{ templates.length }}</b> 个 · 密钥只留在本机数据库</small>
          </div>
        </div>
      </div>

      <div class="ob-model-split">
        <div class="ob-fgrid">
          <div class="ob-field ob-seq ob-fgrid__full" style="--d: 0.15s">
            <span class="ob-field__label">平台模板<em>*</em></span>
            <div class="ob-basic ob-tpls" role="group" aria-label="平台模板">
              <button
                v-for="tpl in templates"
                :key="tpl.value"
                class="ob-basic__btn"
                :class="{ 'is-on': form.code === tpl.value }"
                type="button"
                :disabled="saving"
                @click="pickTemplate(tpl)"
              >
                {{ tpl.label }}
              </button>
            </div>
          </div>

          <div class="ob-field ob-seq" style="--d: 0.25s">
            <span class="ob-field__label">显示名称<em>*</em></span>
            <input v-model="form.name" class="ob-input" type="text" placeholder="例如：我的 DeepSeek" :disabled="saving" />
          </div>

          <div class="ob-field ob-seq" style="--d: 0.35s">
            <span class="ob-field__label">默认模型<em>*</em></span>
            <input
              v-model="form.defaultModel"
              class="ob-input"
              type="text"
              placeholder="选模板后自动带出，也可手改"
              :disabled="saving"
            />
          </div>

          <div class="ob-field ob-seq ob-fgrid__full" style="--d: 0.45s">
            <span class="ob-field__label">API 地址<em>*</em></span>
            <input
              v-model="form.baseUrl"
              class="ob-input"
              type="text"
              placeholder="https://api.example.com/v1（照服务商文档填写）"
              :disabled="saving"
            />
            <span class="ob-field__hint">
              OpenAI 兼容端点根路径；后端不下发各平台默认地址，请照服务商文档填写；Ollama 本地填 http://localhost:11434/v1
            </span>
          </div>

          <div class="ob-field ob-seq ob-fgrid__full" style="--d: 0.55s">
            <span class="ob-field__label">
              API Key<em v-if="keyRequired">*</em>
            </span>
            <div class="ob-passwrap">
              <input
                v-model="form.apiKey"
                class="ob-input"
                :type="showKey ? 'text' : 'password'"
                :placeholder="saved ? '已保存，如需修改请重新输入' : keyRequired ? '服务商控制台创建的 API Key' : '本地 Ollama 可留空'"
                :disabled="saving"
              />
              <button class="ob-passbtn" type="button" :title="showKey ? '隐藏' : '显示'" @click="showKey = !showKey">
                <svg class="ob-icon"><use :href="showKey ? '#i-eye-off' : '#i-eye'" /></svg>
              </button>
            </div>
            <span class="ob-field__hint">保存后不再回显；留空表示沿用已保存的 Key</span>
          </div>
        </div>

        <aside class="ob-note ob-seq" style="--d: 0.3s">
          <h4 class="ob-note__t">{{ currentTpl?.label || '模板说明' }}</h4>
          <p class="ob-note__p">{{ currentTpl?.pricingHint || '选好模板后填写 API 地址与密钥；保存后可在「模型配置」页查看能力与用量。' }}</p>
          <ul class="ob-note__list">
            <li v-if="currentTpl?.defaultModel">默认模型示例：<b>{{ currentTpl.defaultModel }}</b></li>
            <li v-if="currentTpl?.searchLabel">联网搜索：<b>{{ currentTpl.searchLabel }}</b></li>
            <li v-if="currentTpl?.visionHint">图片识别：{{ currentTpl.visionHint }}</li>
            <li>共 <b>{{ templates.length }}</b> 个模板（与「模型配置 → 新增 Provider」同一清单）</li>
          </ul>
        </aside>
      </div>

      <p v-if="error" class="ob-alert ob-alert--danger ob-seq" style="--d: 0.6s" role="alert">{{ error }}</p>
      <p v-else-if="saved" class="ob-alert ob-alert--ok ob-seq" style="--d: 0.6s">
        已配置 —— 需要修改可继续编辑，然后点「保存并继续」；点「继续」进入下一步
      </p>

      <!-- 隐式提交按钮（Enter）：多输入框表单必须有 submit 按钮才会提交 -->
      <button class="ob-visually-hidden" type="submit" tabindex="-1" aria-hidden="true">保存并继续</button>
    </form>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { createProvider, updateProvider } from '@/api/llm-provider'
import { OnboardingBlockedError } from '@/utils/http-client'
import { refreshOnboardingStatus } from '@/utils/onboarding'
import {
  getProviderTemplateOptions,
  loadProviderTemplateOptions,
  type ProviderTemplateOption
} from '@/utils/provider-templates'
import { getOnboardingBridge, requireOnboardingBridge } from '../../composables/useOnboardingGuide'
import { useOnboardingSession } from '../../composables/useOnboardingSession'
import { useProviderList } from '../../composables/useProviderList'

const session = useOnboardingSession()

/** 模板清单：**与「新增 Provider」抽屉同一份数据**（后端 /llm-providers/templates 优先，失败回落兜底） */
const templates = ref<ProviderTemplateOption[]>(getProviderTemplateOptions())
const firstTpl: ProviderTemplateOption = templates.value[0] ?? { value: 'custom', label: '自定义（custom）' }

const form = reactive({
  code: firstTpl.value,
  name: firstTpl.label,
  baseUrl: '',
  apiKey: '',
  defaultModel: firstTpl.defaultModel ?? ''
})

const providerId = ref<number | null>(null)
const saved = ref(false)
const saving = ref(false)
const error = ref('')
const showKey = ref(false)
const baseline = ref('')

const currentTpl = computed<ProviderTemplateOption | undefined>(() =>
  templates.value.find(t => t.value === form.code)
)
/** 本地免费模板（Ollama）免 API Key */
const keyRequired = computed(() => !form.code.includes('ollama'))

const payload = () => ({
  code: form.code.trim(),
  name: form.name.trim() || form.code.trim(),
  baseUrl: form.baseUrl.trim(),
  apiKey: form.apiKey.trim() || undefined,
  defaultModel: form.defaultModel.trim() || undefined,
  // BUG-16：**必须带 `modelList`** —— 聊天页的模型选择器（App.vue `availableModels`）只读
  // `provider.modelList`（`parseModelList`）；缺这个字段时 provider 能落库、配置页也能看到，
  // 但 `parsedModelList=[]` → 聊天页选择器没模型 → 回落到种子 Agent 的 `deepseek-v4-flash`。
  modelList: JSON.stringify(form.defaultModel.trim() ? [form.defaultModel.trim()] : []),
  requestTemplate: form.code.trim(),
  enabled: 1
})

const dirty = computed(() => JSON.stringify(payload()) !== baseline.value)

/** 闸门（BUG-08）：必填齐 + 需 Key 的模板要有 Key（或已保存过） */
const formReady = computed(
  () =>
    !!form.code.trim() &&
    !!form.baseUrl.trim() &&
    !!form.defaultModel.trim() &&
    (!keyRequired.value || !!form.apiKey.trim() || saved.value)
)
const canAdvance = computed(() => formReady.value && !saving.value)

/** 选模板：自动带出展示名与默认模型（baseUrl 后端不下发 → 保留用户已填内容） */
function pickTemplate(tpl: ProviderTemplateOption): void {
  if (form.code === tpl.value) return
  form.code = tpl.value
  form.name = tpl.label
  form.defaultModel = tpl.defaultModel ?? ''
}

/** 保存（失败→就地报错并停留；被 401 接管→登记重放；成功→停留 D6） */
async function save(): Promise<'saved' | 'failed' | 'blocked'> {
  if (saving.value) return 'failed'
  error.value = ''
  if (!form.code.trim() || !form.baseUrl.trim()) {
    error.value = '请选择平台模板并填写 API 地址'
    return 'failed'
  }
  if (!saved.value && keyRequired.value && !form.apiKey.trim()) {
    error.value = '请填写 API Key（本地 Ollama 可留空）'
    return 'failed'
  }
  if (!form.defaultModel.trim()) {
    error.value = '请填写默认模型'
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
    // F2-7：保存成功**只合并 readiness**（不重算快照、不动落点）
    await refreshOnboardingStatus()
    // BUG-14：modelReady 刚变 true → 刷新「跳过引导」按钮的就绪态（不重算快照）
    getOnboardingBridge()?.notifyValidity()
    // BUG-16：把新 Provider 立刻同步到共享的 Provider 列表（useProviderList 单例），
    // 否则聊天页的 `availableModels` 仍是旧快照（空）→ 选择器选不到模型
    void useProviderList().load()
    const label = document.getElementById('nextLabel')
    if (label) label.textContent = '继续'
    return 'saved'
  } catch (err) {
    if (err instanceof OnboardingBlockedError) {
      session.markBlocked(() => save().then(() => undefined))
      return 'blocked'
    }
    error.value = err instanceof Error ? err.message : '保存失败，请重试'
    return 'failed'
  } finally {
    saving.value = false
  }
}

function onSubmit(): void {
  if (saved.value && !dirty.value) return
  if (!canAdvance.value) return
  void save()
}

watch(canAdvance, () => getOnboardingBridge()?.notifyValidity())

/**
 * 拉全量模板清单（BUG-15）。
 *
 * <p>**不在挂载时拉**：A1/A1s/A2 三个 slide 一直在 DOM 里，页面加载（未登录）时就请求会 401
 * → 只能拿兜底清单、且上一版把结果当成定稿（首访 12 个 / 刷新后 11 个）。
 * 现在改为**进入 A2 时**（`onEnter`，此时已登录）再拉；`loadProviderTemplateOptions()` 自身幂等 +
 * 并发去重，失败不锁死（下次进入/登录后再试）。</p>
 */
async function syncTemplates(): Promise<void> {
  const list = await loadProviderTemplateOptions()
  if (!list.length) return
  templates.value = list
  if (!list.some(t => t.value === form.code)) pickTemplate(list[0])
}

onMounted(() => {
  // 桥已 ok（父组件 setup 期就绪）；拿不到会抛错，不静默放行（BUG-08）
  requireOnboardingBridge().registerStep('A2', {
    isValid: () => canAdvance.value,
    onNext: () => {
      if (saved.value && !dirty.value) return true // 无改动 → 允许前进到 O3
      void save() // 保存并停留（D6）
      return false
    },
    // 每次进入 A2 都试一次（已拿到 remote 结果时 loadProviderTemplateOptions 直接返回缓存，不发请求）
    onEnter: () => {
      void syncTemplates()
    }
  })
})

onBeforeUnmount(() => {
  getOnboardingBridge()?.unregisterStep('A2')
})
</script>
