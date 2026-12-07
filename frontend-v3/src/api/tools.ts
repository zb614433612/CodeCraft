import { request } from '@/utils/http-client'

/** 工具信息 */
export interface ToolInfo {
  name: string
  description: string
  risk: 'low' | 'medium' | 'high'
  /** 工具来源：builtin=内置 / mcp=MCP 动态注册（MCP 工具名无统一前缀，靠它识别） */
  source?: 'builtin' | 'mcp'
}

/** 工具分类 */
export interface ToolCategory {
  code: string
  label: string
  tools: ToolInfo[]
}

/** 工具注册表响应 */
export interface ToolRegistryData {
  categories: ToolCategory[]
  /** 业务错误前缀（与后端 ToolExecutor.BUSINESS_ERROR_PREFIXES 同源，供历史消息推断成败） */
  errorPrefixes?: string[]
}

/**
 * 获取工具注册表（按分类分组，含描述）
 */
export async function listToolRegistry() {
  return request<ToolRegistryData>('/tools/registry')
}
