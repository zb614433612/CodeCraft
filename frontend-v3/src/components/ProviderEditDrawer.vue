<!--
  Provider 编辑抽屉（v2）
  ----------------------------------------------------------------------------
  用途：新增 / 编辑 LLM Provider，并就地查看账户余额与套餐额度。
  与后端对应：
    GET    /api/llm-providers        列表（管理员；apiKey 与 extraConfig 密钥返回 **** 掩码）
    POST   /api/llm-providers        创建（后端强制 isDefault=0，code 唯一）
    PUT    /api/llm-providers/{id}   更新（apiKey 为空或为 **** 时不修改；extraConfig 空串=清空、含 ****=保持）
    DELETE /api/llm-providers/{id}   删除
    GET    /api/llm-providers/{code}/balance  余额 / 套餐额度（登录用户即可，非管理员接口）
  数据接缝：
    v-model:open   -> 抽屉开关
    provider       -> 编辑对象（null 表示新增）
    balance        -> 余额查询结果（父组件持有）
    emit('save')          -> POST / PUT
    emit('query-balance') -> GET /{code}/balance
  交互（2026-12-10 改版）：模型列表改为标签式录入 —— 输入名字回车即变标签，
    粘贴多行/逗号分隔自动拆分，不再要求用户手写 JSON；提交时统一序列化成 JSON 数组字符串。
-->
<template>
  <aside class="cc-drawer" :class="{ 'is-open': open }" style="--drawer-w: 560px">
    <DrawerResizer storage-key="provider-edit" />
    <div class="cc-drawer__head">
      <div style="font-size: var(--fs-md); font-weight: 700">{{ isNew ? '新增 Provider' : '编辑 Provider' }}</div>
      <span class="cc-tag">{{ isNew ? 'new' : form.code }}</span>
      <button class="cc-icon-btn" style="margin-left: auto" title="关闭" @click="close">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div class="cc-drawer__body">
      <div class="cc-form">
        <div class="cc-field-row">
          <div class="cc-field">
            <label class="cc-field__label">编码<em>*</em></label>
            <input
              ref="codeInput"
              v-model="form.code"
              class="cc-input"
              :disabled="!isNew"
              placeholder="如 volcengine"
            />
            <div class="cc-field__hint">唯一标识，创建后不可修改</div>
          </div>
          <div class="cc-field">
            <label class="cc-field__label">名称<em>*</em></label>
            <input ref="nameInput" v-model="form.name" class="cc-input" placeholder="如 火山方舟" />
          </div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">Base URL<em>*</em></label>
          <input
            ref="baseUrlInput"
            v-model="form.baseUrl"
            class="cc-input"
            placeholder="https://ark.cn-beijing.volces.com/api/v3"
          />
          <div class="cc-field__hint">
            OpenAI 兼容端点根路径；Ollama 本地填 http://localhost:11434/v1
          </div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">API Key</label>
          <input
            v-model="form.apiKey"
            class="cc-input"
            type="password"
            :placeholder="isNew ? '填写平台 API Key（本地 Ollama 可留空）' : '留空表示不修改（**** 表示已配置）'"
          />
          <div class="cc-field__hint">
            列表接口以 **** 掩码返回；编辑时留空或保持 **** 均视为不修改
          </div>
        </div>

        <div class="cc-field-row">
          <div class="cc-field">
            <label class="cc-field__label">默认模型</label>
            <input v-model="form.defaultModel" class="cc-input" placeholder="如 doubao-seed-1-6-250615" />
          </div>
          <div class="cc-field">
            <label class="cc-field__label">排序号</label>
            <input v-model.number="form.sortOrder" class="cc-input" placeholder="0" />
          </div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">模型列表</label>

          <!-- 已选模型：点 × 移除 -->
          <div v-if="parsedModels.length" class="cc-chips cc-model-list">
            <span v-for="m in parsedModels" :key="m" class="cc-chip is-on cc-model-chip">
              <span class="cc-model-chip__name">{{ m }}</span>
              <button
                type="button"
                class="cc-model-chip__x"
                :title="`移除 ${m}`"
                @click="removeModel(m)"
              >×</button>
            </span>
          </div>
          <div v-else class="cc-chips">
            <span class="cc-prov-cap">还没有模型 —— 在下面输入名字按回车，或用「获取模型列表」自动拉取</span>
          </div>

          <!--
            输入区（2026-12-10 改交互）：不再要求手写 JSON。
            回车 / 逗号 / 分号都能添加；粘贴多行或逗号分隔的清单会自动拆成多个标签；
            输入框为空时按退格删掉最后一个，和常见标签输入框手感一致。
          -->
          <div class="cc-model-input">
            <input
              v-model="modelInput"
              class="cc-input"
              placeholder="输入模型名，回车添加（支持一次粘贴多个）"
              @keydown="onModelKeydown"
              @paste="onModelPaste"
            />
            <button
              type="button"
              class="cc-btn cc-btn--sm"
              :disabled="!modelInput.trim()"
              @click="commitModelInput"
            >添加</button>
          </div>

          <!--
            在线拉取：用表单当前值就能拉，不必先保存。
            拉回来的清单只是「候选」，点击才写进模型列表 ——
            form.modelList 始终是唯一数据源，手填与点选不会变成两套状态。
          -->
          <div class="cc-chips">
            <button
              type="button"
              class="cc-chip is-action"
              :disabled="fetchingModels"
              @click="onFetchModels"
            >{{ fetchingModels ? '拉取中…' : '获取模型列表' }}</button>
            <span v-if="fetchError" class="cc-prov-cap is-warn">{{ fetchError }}</span>
            <span v-else-if="fetchHint" class="cc-prov-cap">{{ fetchHint }}</span>
          </div>
          <div v-if="remoteModels.length" class="cc-chips">
            <span
              v-for="m in remoteModels"
              :key="m"
              class="cc-chip is-pick"
              :class="{ 'is-on': selectedModels.includes(m) }"
              :title="selectedModels.includes(m) ? '点击从模型列表移除' : '点击加入模型列表'"
              @click="toggleModel(m)"
            >{{ m }}</span>
          </div>
          <div class="cc-chips">
            <span v-if="modelError" class="cc-prov-cap is-warn">{{ modelError }}</span>
            <span v-else class="cc-prov-cap">共 {{ parsedModels.length }} 个模型；模型选择器据此渲染</span>
          </div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">请求模板</label>
          <select v-model="form.requestTemplate" class="cc-select">
            <option v-for="opt in templateOptions" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
          </select>
          <div class="cc-field__hint">
            决定请求体构造与平台专属能力（思考模式 / 图片 / 联网搜索 / 余额查询）
          </div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">扩展配置（JSON）</label>
          <div class="cc-prov-extra">
            <div class="cc-prov-extra__presets">
              <button
                v-for="preset in EXTRA_PRESETS"
                :key="preset.key"
                class="cc-chip"
                @click="applyPreset(preset.key)"
              >
                {{ preset.label }}
              </button>
            </div>
            <textarea
              v-model="form.extraConfig"
              class="cc-textarea"
              rows="4"
              placeholder='{"accessKey":"...","secretKey":"...","searchApiKey":"...","region":"cn-beijing"}'
            />
          </div>
          <div class="cc-field__hint">
            密钥类字段以 **** 掩码返回；留空提交表示清空，含 **** 表示保持原值
          </div>
          <div class="cc-field__hint">
            火山方舟专属可配项：imageDetail（low / high / xhigh，缺省 high，方舟不接受 auto）、
            reasoningEffortModels（档位白名单，缺省仅 deepseek-v4 系列）、
            reasoningEffortEnabled（true = 对所有模型下发档位）、
            reasoningEffortHigh / reasoningEffortMax（档位文案，缺省 high / max）
          </div>
          <div v-if="extraError" class="cc-field__hint" style="color: var(--danger)">{{ extraError }}</div>
        </div>

        <div class="cc-field">
          <label class="cc-field__label">能力预览</label>
          <div class="cc-prov-caps">
            <span class="cc-prov-cap is-on">对话</span>
            <span
              class="cc-prov-cap"
              :class="previewCaps.vision === 'on' ? 'is-on' : previewCaps.vision === 'warn' ? 'is-warn' : ''"
              :title="previewVisionHint"
            >
              {{ previewCaps.vision === 'warn' ? '图片识别看模型' : '图片识别' }}
            </span>
            <span class="cc-prov-cap" :class="previewSearchClass" :title="previewSearchTitle">
              {{ previewSearchLabel }}
            </span>
            <span
              class="cc-prov-cap"
              :class="previewCaps.balance === 'on' ? 'is-on' : previewCaps.balance === 'warn' ? 'is-warn' : ''"
            >
              {{ previewCaps.balance === 'warn' ? '余额查询缺凭证' : '余额查询' }}
            </span>
          </div>
          <div class="cc-field__hint">
            按「请求模板 + 默认模型 + 扩展配置 + Base URL」推导，与列表徽章同口径；图片识别以默认模型的多模态能力为准，
            联网搜索看是否具备平台官方搜索接口（DeepSeek 要求 Base URL 是 api.deepseek.com，走中转则只剩通用抓取）
          </div>
        </div>

        <div class="cc-switch-row">
          <div class="cc-switch-row__text">
            <div class="cc-switch-row__title">启用该 Provider</div>
            <div class="cc-switch-row__desc">
              只读：后端列表接口只返回已启用项，停用后该项会从列表消失且无法在本页恢复
            </div>
          </div>
          <span
            class="cc-switch is-readonly"
            :class="{ 'is-on': form.enabled === 1 }"
            title="只读：停用后该项会从列表消失且无法恢复（后端列表接口只返回启用项）"
          />
        </div>

        <!-- 余额 / 套餐额度（仅编辑态） -->
        <div v-if="!isNew" class="cc-field">
          <label class="cc-field__label">账户余额 / 套餐额度</label>
          <div class="cc-prov-balance" :class="{ 'cc-prov-balance--error': !!balanceError }">
            <div class="cc-prov-balance__head">
              {{ balance?.balanceType === 'quota' ? '套餐额度' : '账户余额' }}
              <span>GET /api/llm-providers/{{ form.code }}/balance</span>
            </div>

            <div v-if="balanceLoading" class="cc-prov-balance__empty">查询中…</div>
            <div v-else-if="balanceError" class="cc-prov-balance__empty">{{ balanceError }}</div>
            <template v-else-if="balance && balance.balanceInfos.length">
              <div class="cc-prov-balance__grid">
                <div v-for="(info, index) in balance.balanceInfos" :key="index" class="cc-prov-balance__item">
                  <template v-if="balance.balanceType === 'quota'">
                    <span class="cc-prov-balance__label">{{ info.planName || '套餐额度' }}</span>
                    <span class="cc-prov-balance__value is-strong">{{ info.remainingPercent ?? 0 }}%</span>
                    <div class="cc-prov-quota">
                      <div
                        class="cc-prov-quota__fill"
                        :class="{ 'is-low': (info.remainingPercent ?? 0) < 20 }"
                        :style="{ width: clampPercent(info.remainingPercent) }"
                      />
                    </div>
                    <span class="cc-prov-balance__label">
                      剩余 {{ info.remainingCount ?? '-' }} / {{ info.totalCount ?? '-' }} 次
                    </span>
                  </template>
                  <template v-else>
                    <span class="cc-prov-balance__label">可用余额（{{ info.currency || 'CNY' }}）</span>
                    <span class="cc-prov-balance__value is-strong">{{ info.totalBalance ?? '-' }}</span>
                    <span class="cc-prov-balance__label">
                      赠金 {{ info.grantedBalance ?? '0' }} · 充值 {{ info.toppedUpBalance ?? '0' }}
                    </span>
                    <span v-if="info.cashBalance" class="cc-prov-balance__label">
                      现金余额 {{ info.cashBalance }} · 欠费 {{ info.arrearsBalance ?? '0' }}
                    </span>
                    <span v-if="info.accountId" class="cc-prov-balance__label">账号 {{ info.accountId }}</span>
                  </template>
                </div>
              </div>
            </template>
            <div v-else class="cc-prov-balance__empty">
              点下方「查询余额」拉取实时数据（DeepSeek / 火山引擎 / MiniMax / MiMo 支持）
            </div>
          </div>
        </div>
      </div>
    </div>

    <div class="cc-drawer__foot">
      <button v-if="!isNew" class="cc-btn" :disabled="balanceLoading" @click="$emit('query-balance', form.code)">
        <svg class="cc-i cc-i--sm"><use href="#i-db" /></svg>查询余额
      </button>
      <button class="cc-btn" @click="close">取消</button>
      <button class="cc-btn cc-btn--primary" @click="submit">保存</button>
    </div>
  </aside>
</template>

<script setup lang="ts">
import DrawerResizer from './DrawerResizer.vue'
import { computed, reactive, ref, watch } from 'vue'
import { getTemplateCapabilities } from '../api/provider-capability'
import { capabilityHintOf, deriveCapabilities, primeCapabilities, searchHint, searchLabel, visionHint } from '../utils/provider-capability'
import type { ProviderItem } from './ProviderRow.vue'
/* 在线拉取模型列表（2026-12-10）：支持用「表单里尚未保存」的配置试拉 */
import { probeModelList } from '../api/llm-provider'

/** 单币种余额明细（与后端 ProviderBalanceVO.BalanceInfo 对应） */
export interface ProviderBalanceInfoModel {
  currency?: string
  totalBalance?: string
  grantedBalance?: string
  toppedUpBalance?: string
  /** 火山引擎扩展字段 */
  cashBalance?: string
  creditLimit?: string
  freezeAmount?: string
  arrearsBalance?: string
  accountId?: string
  /** quota 类型（MiniMax Token Plan）字段 */
  remainingPercent?: number
  remainingCount?: number
  totalCount?: number
  resetAt?: number
  planName?: string
}

/** 余额 / 套餐额度（对应后端 ProviderBalanceVO） */
export interface ProviderBalanceModel {
  providerCode: string
  balanceType?: 'balance' | 'quota'
  isAvailable: boolean
  balanceInfos: ProviderBalanceInfoModel[]
  updatedAt?: number
}

/** 保存载荷（emit('save') → POST / PUT /api/llm-providers） */
export interface ProviderSavePayload {
  id?: number
  code: string
  name: string
  baseUrl: string
  /** 留空 = 不修改（后端对空值与 **** 均跳过） */
  apiKey?: string
  defaultModel?: string
  modelList?: string
  extraConfig?: string
  requestTemplate?: string
  enabled: number
  sortOrder?: number
}

const props = withDefaults(
  defineProps<{
    open: boolean
    /** 编辑对象；null 表示新增 */
    provider?: ProviderItem | null
    balance?: ProviderBalanceModel | null
    balanceLoading?: boolean
    /** 查询失败信息（父组件透传） */
    balanceError?: string
  }>(),
  {
    provider: null,
    balance: null,
    balanceLoading: false,
    balanceError: ''
  }
)

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  (e: 'save', payload: ProviderSavePayload): void
  (e: 'query-balance', code: string): void
}>()

/** 模板下拉选项（value = 后端 requestTemplate，label = 中文展示名） */
interface TemplateOption {
  value: string
  label: string
}

/**
 * 请求模板下拉选项的<b>离线兜底</b>。
 *
 * <p>正常情况下从 {@code GET /llm-providers/templates} 拉取（见 {@link loadTemplateOptions}），
 * 后端 {@code ProviderRegistry} 是唯一真相源，新增适配器只需改后端一处。
 * 这份兜底仅在后端不可达（离线 / 旧后端 / 接口异常）时生效，
 * 保证用户至少还能选到既有模板，不至于因网络问题完全没法配 Provider。</p>
 *
 * <p>⚠️ 兜底内容不再需要与后端逐条对齐 —— 它只是「降级清单」，
 * 少了一个新模板不影响正确性（用户升级后端后自然就能看到）。</p>
 */
const TEMPLATE_OPTIONS_FALLBACK: TemplateOption[] = [
  { value: 'deepseek', label: 'DeepSeek（deepseek）' },
  { value: 'volcengine', label: '火山方舟（volcengine）' },
  { value: 'bailian', label: '阿里百炼（bailian）' },
  { value: 'qwen', label: '通义千问（qwen，旧模板名）' },
  { value: 'gpt', label: 'GPT（gpt）' },
  { value: 'openai', label: 'OpenAI 兼容（openai）' },
  { value: 'anthropic', label: 'Anthropic（anthropic）' },
  { value: 'minimax', label: 'MiniMax（minimax）' },
  { value: 'mimo', label: 'MiMo（mimo）' },
  { value: 'ollama', label: 'Ollama（ollama）' },
  { value: 'custom', label: '自定义（custom）' }
]

/** 后端下发的模板选项（空数组时自动回落到兜底清单） */
const templateOptionsRemote = ref<TemplateOption[]>([])
/** 是否已成功拉取过（避免每次打开抽屉都重复请求） */
const templateOptionsLoaded = ref(false)

/**
 * 模板下拉实际数据：<b>后端优先，离线兜底</b>。
 *
 * <p>标签里保留模板值（如「火山方舟（volcengine）」），因为用户改 baseUrl 时
 * 需要知道这个 Provider 到底走哪套协议；平台特性（图片 / 搜索 / 余额）
 * 已在下方的「能力预览」区展示，不必挤进下拉。</p>
 */
const templateOptions = computed<TemplateOption[]>(() =>
  templateOptionsRemote.value.length ? templateOptionsRemote.value : TEMPLATE_OPTIONS_FALLBACK
)

/**
 * 拉取模板清单（幂等：成功后不再重复请求）。
 *
 * <p>失败静默：模板下拉回落兜底清单，不影响保存流程。</p>
 */
/**
 * 拉取模板清单（幂等：成功后不再重复请求）。
 *
 * <p>失败静默：模板下拉回落兜底清单，不影响保存流程。</p>
 *
 * <p>顺手把结果喂给能力缓存：本抽屉可能先于 {@code App.vue} 的 Provider 列表加载被打开
 * （例如从概览页直接进来），此时若只依赖 App 的预热，预览区的 hint 会退化为本地兜底文案。
 * 模板级档案不含凭证判定，写入后不会影响实例级的结论。</p>
 */
async function loadTemplateOptions() {
  if (templateOptionsLoaded.value) return
  try {
    const list = await getTemplateCapabilities()
    if (Array.isArray(list) && list.length) {
      primeCapabilities(list)
      templateOptionsRemote.value = list.map(item => ({
        value: item.template,
        label: item.label ? `${item.label}（${item.template}）` : item.template
      }))
      templateOptionsLoaded.value = true
    }
  } catch {
    // 后端不可达：保留兜底清单，下次打开抽屉时重试
  }
}

/** 抽屉打开时拉一次模板清单（新建场景需要它才能选到最新模板） */
watch(
  () => props.open,
  open => {
    if (open) void loadTemplateOptions()
  },
  { immediate: true }
)

/** 扩展配置快捷模板（火山方舟 / 阿里百炼 / MiniMax） */
const EXTRA_PRESETS: Array<{ key: string; label: string }> = [
  { key: 'volcengine', label: '火山引擎 AK/SK + 搜索 Key' },
  { key: 'qwen', label: '阿里百炼 余额 + 联网' },
  { key: 'minimax', label: 'MiniMax 套餐 Key' },
  { key: 'clear', label: '清空' }
]

const codeInput = ref<HTMLInputElement | null>(null)
const nameInput = ref<HTMLInputElement | null>(null)
const baseUrlInput = ref<HTMLInputElement | null>(null)

const form = reactive({
  code: '',
  name: '',
  baseUrl: '',
  apiKey: '',
  defaultModel: '',
  modelList: '[]',
  extraConfig: '{}',
  requestTemplate: 'openai',
  enabled: 1,
  sortOrder: 0
})

const isNew = computed(() => !props.provider)
const modelError = ref('')
const extraError = ref('')
/** 模型输入框的当前内容（未提交成标签的半成品） */
const modelInput = ref('')

watch(
  () => [props.open, props.provider] as const,
  () => {
    if (!props.open) return
    const p = props.provider
    form.code = p?.code || ''
    form.name = p?.name || ''
    form.baseUrl = p?.baseUrl || ''
    form.apiKey = ''
    form.defaultModel = p?.defaultModel || ''
    form.modelList = p?.modelList || '[]'
    form.extraConfig = p?.extraConfig || '{}'
    form.requestTemplate = p?.requestTemplate || p?.code || 'openai'
    form.enabled = p?.enabled === 0 ? 0 : 1
    form.sortOrder = p?.sortOrder ?? 0
    modelError.value = ''
    extraError.value = ''
    // 切了编辑对象就不能留着上一个 Provider 输了一半的模型名
    modelInput.value = ''
  },
  { immediate: true }
)

/* ==================== 模型列表：标签式录入（2026-12-10 改交互） ==================== */

/**
 * 把任意文本拆成模型名数组。
 *
 * <p>分隔符覆盖换行、半角/全角逗号、分号，并顺手剥掉首尾的引号与方括号——
 * 用户从文档里复制 {@code ["a","b"]} 或 {@code a, b} 都能直接用。
 * 这是「不再要求手写 JSON」的关键：输入层接受一切常见写法，输出层统一产出规范 JSON。</p>
 */
function splitModels(text: string): string[] {
  return text
    .split(/[\n\r,，;；]+/)
    .map(s => s.trim().replace(/^[\["'\s]+/, '').replace(/[\]"'\s]+$/, '').trim())
    .filter(Boolean)
}

/** 去重（保序） */
function dedupe(list: string[]): string[] {
  return Array.from(new Set(list))
}

/**
 * 读当前模型清单。
 *
 * <p>优先按 JSON 数组解析（新数据都是这个形态）；解析不了就按分隔符兜底拆分——
 * 老数据里手写的 {@code gpt-4o, gpt-4o-mini} 甚至少了半边括号的 JSON 都能救回来，
 * 不至于在界面上显示成空白、然后被一次保存清空。</p>
 */
const parsedModels = computed<string[]>(() => {
  const raw = (form.modelList || '').trim()
  if (!raw) return []
  try {
    const parsed = JSON.parse(raw)
    if (Array.isArray(parsed)) {
      return dedupe(parsed.map(m => String(m).trim()).filter(Boolean))
    }
  } catch {
    /* 落到下面的分隔符兜底 */
  }
  return dedupe(splitModels(raw))
})

/** 写回唯一数据源：永远产出合法 JSON 数组 */
function writeModels(list: string[]) {
  form.modelList = JSON.stringify(dedupe(list))
  modelError.value = ''
}

/** 把输入框里的内容转成标签（回车 / 逗号 / 按钮 / 保存前都会走这里） */
function commitModelInput() {
  const incoming = splitModels(modelInput.value)
  modelInput.value = ''
  if (!incoming.length) return
  writeModels([...parsedModels.value, ...incoming])
}

function onModelKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter') {
    e.preventDefault()
    commitModelInput()
    return
  }
  // 逗号 / 分号当「添加」用：连续输入时不会攒成一个长串
  if (e.key === ',' || e.key === '，' || e.key === ';') {
    e.preventDefault()
    commitModelInput()
    return
  }
  // 空输入框按退格：删掉最后一个（标签输入的标准手感）
  if (e.key === 'Backspace' && !modelInput.value && parsedModels.value.length) {
    removeModel(parsedModels.value[parsedModels.value.length - 1])
  }
}

/** 粘贴：一次粘多个时接管；单个模型名保持默认行为（还能接着改字） */
function onModelPaste(e: ClipboardEvent) {
  const text = e.clipboardData?.getData('text') ?? ''
  if (!text) return
  const incoming = splitModels(text)
  if (incoming.length > 1 || /[\n\r]/.test(text)) {
    e.preventDefault()
    modelInput.value = ''
    writeModels([...parsedModels.value, ...incoming])
  }
}

function removeModel(model: string) {
  writeModels(parsedModels.value.filter(m => m !== model))
}

/* ==================== 在线拉取模型列表（2026-12-10） ==================== */

/**
 * 拉回来的候选模型。
 *
 * <p>刻意与 {@code form.modelList} 解耦：它只表示「这次接口返回了什么」，
 * 是否采用由用户点选决定。若直接写回 textarea，用户手改的内容会被一次误点冲掉。</p>
 */
const remoteModels = ref<string[]>([])

/** 拉取中（按钮禁用，防连点反复打平台接口） */
const fetchingModels = ref(false)
/** 失败原因 / 成功提示（两者互斥展示在按钮右侧） */
const fetchError = ref('')
const fetchHint = ref('')

/** 当前已在 modelList 里的模型（决定候选标签的勾选态） */
const selectedModels = computed<string[]>(() => parsedModels.value)

/**
 * 每次打开 / 切换编辑对象时清空上一次的拉取结果。
 *
 * <p>⚠️ 必须单独一个 watch，不能并进上面那个「回填表单」的 watch：
 * 那个 watch 带 {@code immediate: true}，会在本文件第 486 行之前就执行，
 * 而 {@code remoteModels} 等 ref 定义在它下面 —— 在里面引用会直接触发 TDZ 报错。
 * 症状是抽屉一打开就白屏，但编译/类型检查都通过，很难一眼看出。</p>
 */
watch(
  () => [props.open, props.provider] as const,
  () => {
    remoteModels.value = []
    fetchError.value = ''
    fetchHint.value = ''
    fetchingModels.value = false
  }
)

/**
 * 点击候选模型：加入 / 移出模型列表。
 *
 * <p>写入统一走 {@link writeModels}（永远产出合法 JSON 数组），
 * 因此这里不需要再校验「原值是不是合法 JSON」——旧实现那道防御是为了防覆盖，
 * 现在非法历史数据在读取时就被兜底拆成标签了，不存在「解析为空再覆盖」的路径。</p>
 */
function toggleModel(model: string) {
  if (parsedModels.value.includes(model)) {
    removeModel(model)
  } else {
    writeModels([...parsedModels.value, model])
  }
}

/**
 * 用表单当前值试拉模型列表（不必先保存）。
 *
 * <p>失败文案直接用后端返回的 {@code message}：它对 401 / 404 / 超时已经分了类，
 * 前端再包一层只会让「API Key 无效」变成含糊的「拉取失败」。</p>
 */
async function onFetchModels() {
  if (!form.baseUrl.trim()) {
    fetchError.value = '请先填写 Base URL'
    fetchHint.value = ''
    baseUrlInput.value?.focus()
    return
  }
  fetchingModels.value = true
  fetchError.value = ''
  fetchHint.value = ''
  remoteModels.value = []
  try {
    const res = await probeModelList({
      code: form.code.trim() || undefined,
      requestTemplate: form.requestTemplate,
      baseUrl: form.baseUrl.trim(),
      // 编辑态下 form.apiKey 已被清空（详情只回掩码），传 undefined 让后端回落库里的真实 key
      apiKey: form.apiKey.trim() || undefined
    })
    if (res.code !== 200 || !res.data) {
      fetchError.value = res.message || '拉取失败'
      return
    }
    remoteModels.value = res.data
    fetchHint.value = `拉到 ${res.data.length} 个模型，点击下方标签加入列表`
  } catch (e) {
    fetchError.value = e instanceof Error ? e.message : '拉取失败'
  } finally {
    fetchingModels.value = false
  }
}

/**
 * 能力预览：与列表徽章同口径。
 * baseUrl 也参与推导 —— DeepSeek 官方搜索接口要求主机是 api.deepseek.com，
 * 换成中转域名后「联网搜索」会从 on 掉到 warn。
 */
const previewCaps = computed(() =>
  deriveCapabilities(
    form.requestTemplate,
    form.code,
    form.extraConfig,
    form.defaultModel,
    form.baseUrl
  )
)

/** 图片识别徽章悬浮说明（表格里填了默认模型时给出模型级结论） */
/**
 * 图片识别徽章悬浮说明（表格里填了默认模型时给出模型级结论）。
 *
 * <p>后端文案优先：它能准确说出「平台已声明该模型为纯文本」这类前端猜不出的原因。
 * 新建场景下 code 可能还没填，因此再按模板兜底一次。</p>
 */
const previewVisionHint = computed(() =>
  capabilityHintOf(form.code, 'vision')
  ?? capabilityHintOf(form.requestTemplate, 'vision')
  ?? visionHint(previewCaps.value.vision, form.defaultModel)
)

/** 联网搜索徽章：on 实心 / warn 描边（官方接口被中转挡住）/ off 置灰 */
const previewSearchClass = computed(() =>
  previewCaps.value.search === 'on' ? 'is-on' : previewCaps.value.search === 'warn' ? 'is-warn' : ''
)
const previewSearchLabel = computed(() => searchLabel(previewCaps.value.search))
const previewSearchTitle = computed(() =>
  capabilityHintOf(form.code, 'search')
  ?? capabilityHintOf(form.requestTemplate, 'search')
  ?? searchHint(previewCaps.value.search, {
    template: form.requestTemplate,
    code: form.code,
    baseUrl: form.baseUrl
  })
)

function clampPercent(value?: number): string {
  const num = Number(value ?? 0)
  return `${Math.max(0, Math.min(100, num))}%`
}

/**
 * 切换启用状态。
 * 当前模板里的开关是只读的（后端 list 只返回启用项，停用即从列表消失且无法恢复），
 * 保留此函数，等后端补上「查全部」能力后给开关加回 @click 即可。
 */
function toggleEnabled() {
  form.enabled = form.enabled === 1 ? 0 : 1
}

function applyPreset(key: string) {
  if (key === 'volcengine') {
    form.extraConfig = JSON.stringify(
      {
        accessKey: '',
        secretKey: '',
        searchApiKey: '',
        region: 'cn-beijing',
        // 多模态图片解析粒度：low / high / xhigh（方舟不接受 auto，留空即 high）
        imageDetail: 'high',
        // reasoning_effort 档位白名单（模型前缀）；留空 = 仅 deepseek-v4 系列下发
        reasoningEffortModels: ['deepseek-v4']
      },
      null,
      2
    )
  } else if (key === 'qwen') {
    form.extraConfig = JSON.stringify({ accessKey: '', secretKey: '', enableSearch: true }, null, 2)
  } else if (key === 'minimax') {
    form.extraConfig = JSON.stringify({ codingPlanKey: '' }, null, 2)
  } else {
    form.extraConfig = '{}'
  }
  extraError.value = ''
}

function close() {
  emit('update:open', false)
}

function submit() {
  modelError.value = ''
  extraError.value = ''

  if (!form.code.trim()) {
    codeInput.value?.focus()
    return
  }
  if (!form.name.trim()) {
    nameInput.value?.focus()
    return
  }
  if (!form.baseUrl.trim()) {
    baseUrlInput.value?.focus()
    return
  }

  // 输入框里打了名字但没回车就点保存 —— 先把这段收下，否则用户白填
  if (modelInput.value.trim()) commitModelInput()

  let models: string[] = []
  models = parsedModels.value

  const extra = form.extraConfig.trim() || '{}'
  try {
    JSON.parse(extra)
  } catch {
    extraError.value = '扩展配置必须是合法 JSON'
    return
  }

  emit('save', {
    id: props.provider?.id,
    code: form.code.trim(),
    name: form.name.trim(),
    baseUrl: form.baseUrl.trim(),
    // 空串表示「不修改」：后端对空值与 **** 都会跳过 apiKey 更新
    apiKey: form.apiKey.trim() || undefined,
    defaultModel: form.defaultModel.trim(),
    modelList: JSON.stringify(models),
    extraConfig: extra,
    requestTemplate: form.requestTemplate,
    enabled: form.enabled,
    sortOrder: Number(form.sortOrder) || 0
  })
}
</script>
