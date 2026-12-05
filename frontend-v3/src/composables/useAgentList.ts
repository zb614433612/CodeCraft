import { computed, ref } from 'vue'
import { listAgentConfigs, type AgentConfig } from '../api/agent-config'
import type { AgentItem } from '../components/AgentCard.vue'
import { parseToolNames } from '../utils/tool-catalog'
import { hasCharacterProfile } from '../utils/character-profile'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 智能体列表的**跨页共享数据源**（2026-12-05，T4 容器化第六批）。
 *
 * <p><b>为什么用单例</b>：agentList 不是智能体页私有的 —— 聊天页的「当前 Agent」、
 * 定时任务页的作用域下拉、技能页的作用域都依赖它。跟着页面下沉会断掉这些数据源。</p>
 *
 * <p><b>为什么副作用不在本文件</b>：加载完成后需要「回落当前 Agent + 同步聊天运行时」
 * （chatModel / thinkingMode / executionMode / providerOverride），这些都是 App.vue
 * 的聊天状态。本文件只负责拉数据，副作用由 App.vue 通过 watch(agentList) 统一处理。</p>
 */
export type AgentRow = AgentItem & {
  systemPrompt?: string
  thinkingMode?: string
  temperature?: number
  tools?: string[]
  /** 角色性格 JSON 字符串（原样保留，抽屉内解析） */
  characterProfile?: string
}

const agentList = ref<AgentRow[]>([])
const agentLoading = ref(false)
const agentError = ref('')

/** 后端实体 → 卡片行模型 */
export function toAgentRow(cfg: AgentConfig): AgentRow {
  // tool_names 是 JSON 数组字符串（历史数据可能是逗号串）；空值 = 全部工具
  const names = parseToolNames(cfg.toolNames)
  return {
    id: cfg.id as number,
    name: cfg.name,
    description: cfg.description,
    avatar: cfg.avatar,
    model: cfg.modelName || '',
    providerCode: cfg.providerCode || '',
    executionMode: cfg.executionMode,
    toolsCount: names.length,
    workDir: cfg.workDir,
    isDefault: cfg.isDefault === 1,
    isBuiltin: cfg.isBuiltin === 1,
    hasCharacter: hasCharacterProfile(cfg.characterProfile),
    systemPrompt: cfg.systemPrompt,
    thinkingMode: cfg.thinkingMode,
    temperature: cfg.temperature,
    tools: names,
    characterProfile: cfg.characterProfile
  }
}

export function useAgentList() {
  /** 拉取 Agent 列表（首屏 / 增删改后复用）；纯数据加载，不含聊天运行时副作用 */
  async function load() {
    agentLoading.value = true
    agentError.value = ''
    try {
      const res = await listAgentConfigs()
      agentList.value = (res.data || []).map(toAgentRow)
    } catch (err) {
      agentList.value = []
      agentError.value = readErrorMessage(err, '请检查后端是否已启动')
      toast.error('加载智能体失败', { description: agentError.value })
    } finally {
      agentLoading.value = false
    }
  }

  /** 作用域下拉选项：由 Agent 列表派生（定时任务页 / 技能页共用） */
  const agentOptions = computed(() => agentList.value.map(a => ({ id: Number(a.id), name: a.name })))

  return { agentList, agentLoading, agentError, load, agentOptions }
}
