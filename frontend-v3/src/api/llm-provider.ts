import { request } from '@/utils/http-client'

/** Provider 配置 */
export interface ProviderConfig {
  id?: number
  code: string
  name: string
  baseUrl: string
  apiKey?: string
  defaultModel?: string
  modelList?: string        // JSON 数组字符串
  parsedModelList?: string[] // 前端解析后的模型数组
  /** 扩展配置（JSON 字符串）：火山引擎 accessKey/secretKey/searchApiKey 等平台增强凭证 */
  extraConfig?: string
  requestTemplate?: string
  isDefault?: number
  enabled?: number
  sortOrder?: number
}

/**
 * 获取所有启用的 Provider 列表
 */
export async function listProviders() {
  const res = await request<any[]>('/llm-providers', { method: 'GET' })
  if (res.code === 200 && res.data) {
    res.data = res.data.map((p: any) => ({
      ...p,
      parsedModelList: parseModelList(p.modelList)
    }))
  }
  return res
}

/**
 * 获取单个 Provider 详情
 */
export async function getProvider(id: number) {
  return request<ProviderConfig>(`/llm-providers/${id}`, { method: 'GET' })
}

/**
 * 创建 Provider
 */
export async function createProvider(data: Partial<ProviderConfig>) {
  return request<ProviderConfig>('/llm-providers', {
    method: 'POST',
    body: JSON.stringify(data)
  })
}

/**
 * 更新 Provider
 */
export async function updateProvider(id: number, data: Partial<ProviderConfig>) {
  return request<void>(`/llm-providers/${id}`, {
    method: 'PUT',
    body: JSON.stringify(data)
  })
}

/**
 * 删除 Provider
 */
export async function deleteProvider(id: number) {
  return request<void>(`/llm-providers/${id}`, { method: 'DELETE' })
}

/** Provider 单币种余额明细 */
export interface ProviderBalanceInfo {
  currency: string
  totalBalance: string
  grantedBalance: string
  toppedUpBalance: string
  /** 现金余额（火山引擎 / MiMo） */
  cashBalance?: string
  /** 信控额度（火山引擎）或剩余透支额度（MiMo） */
  creditLimit?: string
  /** 冻结金额（火山引擎 / MiMo） */
  freezeAmount?: string
  /** 欠费金额（火山引擎） */
  arrearsBalance?: string
  /** 账号 ID（火山引擎） */
  accountId?: string
  /** 剩余额度百分比（quota 类型：MiniMax Token Plan） */
  remainingPercent?: number
  /** 剩余次数（quota 类型） */
  remainingCount?: number
  /** 总额次数（quota 类型） */
  totalCount?: number
  /** 额度重置时间 epoch ms（quota 类型） */
  resetAt?: number
  /** 套餐名称（quota 类型） */
  planName?: string
}

/** Provider 账户余额 / 套餐额度（balance=金额，quota=额度百分比） */
export interface ProviderBalance {
  providerCode: string
  balanceType?: 'balance' | 'quota'
  isAvailable: boolean
  balanceInfos: ProviderBalanceInfo[]
  updatedAt?: number
}

/**
 * 查询 Provider 账户余额 / 额度（DeepSeek / 火山引擎 / MiniMax / MiMo 支持）
 */
export async function getProviderBalance(code: string) {
  return request<ProviderBalance>(`/llm-providers/${code}/balance`, { method: 'GET' })
}

/* ==================== 在线拉取模型列表（2026-12-10） ==================== */

/**
 * 试拉模型列表用的配置。
 *
 * <p>允许携带<b>尚未保存</b>的 baseUrl / apiKey —— 编辑抽屉里最常见的场景就是
 * 「刚填完地址、还没点保存」，此时库里查不到这条记录，或还是上一次的旧地址。</p>
 */
export interface ModelListProbePayload {
  /** Provider 编码（可选）：用于识别平台；apiKey 传掩码时也靠它回落库里的真实值 */
  code?: string
  /** 请求模板（可选）：为空时后端按 code / baseUrl 兜底识别 */
  requestTemplate?: string
  /** Base URL（必填） */
  baseUrl: string
  /** API Key（可选）：传空或 **** 表示「用库里已保存的」 */
  apiKey?: string
}

/**
 * 按给定配置试拉模型列表（支持未保存的配置）。
 *
 * <p>失败时后端返回 400 + 可直接展示的中文原因（如「认证失败」「该地址没有模型列表接口」），
 * 调用方读 {@code message} 展示即可，不要自己再编一套文案 —— 两套说法迟早会互相矛盾。</p>
 */
export async function probeModelList(payload: ModelListProbePayload) {
  return request<string[]>(
    '/llm-providers/models/probe',
    { method: 'POST', body: JSON.stringify(payload) },
    /* 超时要放宽到 30 秒：后端 OpenAI 风格可能要依次试 /models 与 /v1/models 两条路径，
       默认 15 秒会在慢平台上先触发前端超时，把后端算好的具体原因（认证失败等）盖掉。 */
    30_000
  )
}

/**
 * 拉取已保存 Provider 的模型列表（列表页「刷新模型列表」用）。
 */
export async function fetchProviderModels(code: string) {
  return request<string[]>(`/llm-providers/${encodeURIComponent(code)}/models`, { method: 'GET' })
}

/** 解析 JSON 模型列表为 string[] */
export function parseModelList(modelList?: string): string[] {
  if (!modelList) return []
  try {
    return JSON.parse(modelList) as string[]
  } catch {
    return []
  }
}
