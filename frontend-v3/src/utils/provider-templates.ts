/**
 * Provider 模板清单——**前端唯一来源**（BUG-14 二次修订 · 反馈 3）
 * ----------------------------------------------------------------------------
 * 谁在用：① `components/ProviderEditDrawer.vue` 的「请求模板」下拉；
 *         ② `components/onboarding/OnboardingModelStep.vue`（引导页 A2）的模板按钮组。
 * 两者共用本文件，避免「清单写两份、改一处漏一处」。
 *
 * 数据来源：**后端** `GET /api/llm-providers/templates`（`ProviderRegistry` 是唯一真相源，
 * 新增适配器只需改后端一处）；后端不可达 / 返回空时回落到本文件的**离线兜底清单**
 * （与 `ProviderEditDrawer` 原兜底一字不差）。
 *
 * 注意：`/templates` **不下发 baseUrl**（后端只有平台能力档案，没有各家默认地址），
 * 所以模板切换**只自动带出**「展示名 / 默认模型」（与「新增 Provider」一致：baseUrl 手填 + placeholder）。
 */
import { getTemplateCapabilities, type RemoteCapability } from '@/api/provider-capability'
import { primeCapabilities } from './provider-capability'

/** 一个模板选项 */
export interface ProviderTemplateOption {
  /** 后端 `requestTemplate` 值（同时可作为新 Provider 的 `code`） */
  value: string
  /** 展示名，如「火山方舟（volcengine）」；兜底清单为中文名 + 括注 */
  label: string
  /** 模板级默认模型（后端下发；兜底清单没有 → 空） */
  defaultModel?: string
  /** 计费 / 使用提示（后端 pricingHint） */
  pricingHint?: string
  /** 平台是否具备联网搜索的短文案（后端 `search.label`） */
  searchLabel?: string
  /** 联网搜索说明（后端 `search.hint`） */
  searchHint?: string
  /** 图片识别说明（后端 `vision.hint`） */
  visionHint?: string
}

/**
 * 离线兜底清单（后端不可达 / 旧后端 / 接口异常时才用）。
 * 只是「降级清单」——少一个新模板不影响正确性，升级后端后自然就能看到。
 * <p>与后端 {@code ProviderRegistry} 现有 11 个模板（deepseek / volcengine / mimo / minimax /
 * bailian / gpt / openai / anthropic / ollama / mistral / custom）**逐条对齐**；
 * 旧模板名 {@code qwen} 已移除（BUG-15：兜底清单不得出现后端没有的旧别名）。</p>
 */
export const TEMPLATE_OPTIONS_FALLBACK: ProviderTemplateOption[] = [
  { value: 'deepseek', label: 'DeepSeek（deepseek）' },
  { value: 'volcengine', label: '火山方舟（volcengine）' },
  { value: 'bailian', label: '阿里百炼（bailian）' },
  { value: 'gpt', label: 'GPT（gpt）' },
  { value: 'openai', label: 'OpenAI 兼容（openai）' },
  { value: 'anthropic', label: 'Anthropic（anthropic）' },
  { value: 'minimax', label: 'MiniMax（minimax）' },
  { value: 'mimo', label: 'MiMo（mimo）' },
  { value: 'mistral', label: 'Mistral（mistral）' },
  { value: 'ollama', label: 'Ollama（ollama）' },
  { value: 'custom', label: '自定义（custom）' }
]

/** 后端下发的模板清单（空 = 还没拉到 / 拉失败 → 回落兜底） */
let remoteOptions: ProviderTemplateOption[] = []
let loaded = false
/** 正在飞行中的请求（并发去重：同时调多次只发一个请求） */
let inflight: Promise<ProviderTemplateOption[]> | null = null

/** 当前可用的模板清单（**同步读**；后端数据优先，否则兜底清单） */
export function getProviderTemplateOptions(): ProviderTemplateOption[] {
  return remoteOptions.length ? remoteOptions : TEMPLATE_OPTIONS_FALLBACK
}

/** 是否已成功从后端拉到过（幂等判断用） */
export function providerTemplateOptionsLoaded(): boolean {
  return loaded
}

/**
 * 拉取模板清单（**幂等 + 并发去重 + 失败不锁死**）。
 *
 * <p>BUG-15：引导页的 A1/A1s/A2 三个 slide 一直在 DOM 里，若在「未登录」时发请求会 401 →
 * 只能拿到兜底清单；因此调用方（A2）改为**进入 A2 时**再调（此时已登录），
 * 且失败时**不置 `loaded`** → 下次进入/登录后会再试一次。</p>
 *
 * <p>顺手把结果喂给能力缓存（`primeCapabilities`）：模板级档案不含凭证判定，写入后不会影响实例级结论。</p>
 */
export async function loadProviderTemplateOptions(): Promise<ProviderTemplateOption[]> {
  if (loaded) return remoteOptions
  if (inflight) return inflight
  inflight = (async () => {
    try {
      const list: RemoteCapability[] = await getTemplateCapabilities()
      if (Array.isArray(list) && list.length) {
        primeCapabilities(list)
        remoteOptions = [...list]
          .sort((a, b) => (a.order ?? 0) - (b.order ?? 0))
          .map(item => ({
            value: item.template,
            label: item.label ? `${item.label}（${item.template}）` : item.template,
            defaultModel: item.defaultModel ?? undefined,
            pricingHint: item.pricingHint,
            searchLabel: item.search?.label,
            searchHint: item.search?.hint,
            visionHint: item.vision?.hint
          }))
        loaded = true
        return remoteOptions
      }
    } catch {
      // 未登录(401) / 后端不可达：保留兜底清单，**不置 loaded**，下次调用再试
    }
    return getProviderTemplateOptions()
  })().finally(() => {
    inflight = null
  })
  return inflight
}
