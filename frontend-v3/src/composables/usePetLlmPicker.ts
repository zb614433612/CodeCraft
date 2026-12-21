/**
 * 桌宠对话的「模型来源 / 模型」选择（`/pet` 页「跟我说话」区块）
 * ----------------------------------------------------------------------------
 * 背景：桌宠对话此前固定走「第一个可用 Provider + 它的默认模型」，
 *   用户接入多个 Provider 且第一个不可用/欠费时，桌宠就彻底说不了话。
 *
 * 约定：
 *  · Provider 清单来自 `api/llm-provider.ts` 的 `listProviders()`（只读，已启用的那些）；
 *  · 选择结果写在桌宠本机设置的 `petLlmProvider` / `petLlmModel`（空串 = 自动）；
 *  · 读失败（未登录 / 网络）不阻断对话：只提示一句，选择器保持「自动」。
 */
import { computed, ref } from 'vue'
import { listProviders } from '../api/llm-provider'
import type { ProviderConfig } from '../api/llm-provider'
import type { PetSettings } from '../utils/pet'

export interface PetLlmPickerOptions {
  /** 当前桌宠设置（响应式 getter） */
  settings: () => PetSettings
  /** 写设置（失败时上层已弹 toast，这里只保证 Promise 不挂） */
  patch: (p: Partial<PetSettings>) => Promise<void>
}

export function usePetLlmPicker (opts: PetLlmPickerOptions) {
  const providers = ref<ProviderConfig[]>([])
  const loading = ref(false)
  const loadFailed = ref(false)

  /** 当前选中的 Provider 编码（'' = 自动：第一个可用 Provider） */
  const provider = computed(() => opts.settings().petLlmProvider || '')
  /** 当前选中的模型（'' = 该 Provider 的默认模型） */
  const model = computed(() => opts.settings().petLlmModel || '')

  /** Provider 下拉选项：已启用的 Provider；已选但不在列表里的（被停用/删除）也保留一项，避免下拉“跳回自动” */
  const providerOptions = computed<Array<{ code: string; name: string }>>(() => {
    const list = providers.value.map(p => ({ code: p.code, name: p.name || p.code }))
    const cur = provider.value
    if (cur && !list.some(o => o.code === cur)) {
      list.unshift({ code: cur, name: `${cur}（未启用）` })
    }
    return list
  })

  /** 当前 Provider 的模型清单：默认模型优先，其余来自模型列表，去重 */
  const models = computed<string[]>(() => {
    const meta = providers.value.find(p => p.code === provider.value)
    if (!meta) return []
    const out: string[] = []
    if (meta.defaultModel) out.push(meta.defaultModel)
    for (const m of meta.parsedModelList || []) {
      if (m && !out.includes(m)) out.push(m)
    }
    // 已选但不在清单里的模型也保留一项（例如模型列表还没刷新）
    if (model.value && !out.includes(model.value)) out.unshift(model.value)
    return out
  })

  async function load (): Promise<void> {
    if (loading.value) return
    loading.value = true
    try {
      const res = await listProviders()
      if (res && res.code === 200 && Array.isArray(res.data)) {
        providers.value = res.data
        loadFailed.value = false
      } else {
        loadFailed.value = true
      }
    } catch {
      loadFailed.value = true
    } finally {
      loading.value = false
    }
  }

  /** 换 Provider → 同时清空模型（模型名跨 Provider 不通用，残留会直接报错） */
  async function onProviderChange (e: Event): Promise<void> {
    const code = (e.target as HTMLSelectElement).value
    if (code === provider.value) return
    await opts.patch({ petLlmProvider: code, petLlmModel: '' })
  }

  async function onModelChange (e: Event): Promise<void> {
    const m = (e.target as HTMLSelectElement).value
    if (m === model.value) return
    await opts.patch({ petLlmModel: m })
  }

  return {
    providers, loading, loadFailed, provider, model, providerOptions, models,
    load, onProviderChange, onModelChange
  }
}
