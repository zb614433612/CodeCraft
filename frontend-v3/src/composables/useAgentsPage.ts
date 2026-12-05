import {
  createAgentConfig,
  updateAgentConfig,
  updateAgentRuntime,
  deleteAgentConfig,
  setDefaultAgentConfig,
  type AgentConfig
} from '../api/agent-config'
import type { AgentItem } from '../components/AgentCard.vue'
import { confirm, confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'
import { useAgentList } from './useAgentList'
import { useProviderList } from './useProviderList'

/**
 * 智能体管理页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第六批）。
 *
 * <p>列表来自 useAgentList 的模块级单例（聊天页 / 定时任务页 / 技能页共享）；
 * 本文件只管本页的保存 / 删除 / 设为默认。</p>
 *
 * <p><b>「点击卡片切到该 Agent 的会话」仍留在 App.vue</b>：它要清会话列表、跳聊天页、
 * 重新拉会话 —— 属于应用级导航，不是页面内部状态。</p>
 *
 * <p><b>行为不变</b>：providerCode 的补写（后端 update 只处理 providerId）、
 * characterProfile 必须传字符串（否则清不掉）、内置智能体不可删除，全部与拆前一致。</p>
 */
export function useAgentsPage() {
  const { agentList, load } = useAgentList()
  const { agentProviderOptions } = useProviderList()

  async function save(payload: Record<string, unknown>) {
    const id = payload.id as number | undefined
    const tools = (payload.tools as string[]) || []
    const providerCode = String(payload.providerCode ?? '').trim()
    // 反查选中 Provider 的 id：后端运行时按 providerId/providerCode 二者择一选型，能传就都传
    const provider = agentProviderOptions.value.find(p => p.code === providerCode)
    const body: AgentConfig = {
      name: String(payload.name ?? '').trim(),
      description: String(payload.description ?? ''),
      // 头像：图片 URL 或 emoji；空串表示清空（后端 create 会给 🤖 兜底，update 会写成空）
      avatar: String(payload.avatar ?? '').trim(),
      modelName: String(payload.model ?? ''),
      executionMode: String(payload.executionMode ?? 'auto'),
      systemPrompt: String(payload.systemPrompt ?? ''),
      thinkingMode: String(payload.thinkingMode ?? 'non-thinking'),
      temperature: Number(payload.temperature ?? 0.3),
      workDir: String(payload.workDir ?? ''),
      // 后端用 objectMapper.readValue(toolNames, List.class) 解析，必须是 JSON 数组字符串；
      // 空数组传空串 = 使用全部工具（与卡片「全部工具」展示语义一致）
      toolNames: tools.length ? JSON.stringify(tools) : '',
      providerCode,
      providerId: provider?.id,
      characterProfile: String(payload.characterProfile ?? '{}')
    }
    if (!body.name) {
      toast.warning('请填写智能体名称')
      return
    }
    try {
      if (id) {
        await updateAgentConfig(id, body)
        // 补写 providerCode：后端 update 只处理 providerId，不处理 providerCode；
        // 空串表示「跟随默认 Provider」，需显式写入以清掉旧值
        await updateAgentRuntime(id, { providerCode })
        toast.success('智能体已更新')
      } else {
        await createAgentConfig(body)
        toast.success('智能体已创建')
      }
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function remove(id: number | string) {
    const target = agentList.value.find(a => a.id === id)
    if (target?.isBuiltin) {
      toast.warning('内置智能体不可删除')
      return
    }
    if (!(await confirmDelete('智能体', target?.name))) return
    try {
      await deleteAgentConfig(Number(id))
      toast.success('智能体已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /**
   * 卡片「更多」菜单 → 设为默认。
   *
   * <p>后端只有「设为默认」这一个独立接口，没有复制、没有启用/停用开关，
   * 因此卡片菜单只有「设为默认 / 删除」两项。</p>
   */
  async function setDefault(agent: AgentItem) {
    if (agent.isDefault) {
      toast.info(`「${agent.name}」已是默认智能体`)
      return
    }
    const yes = await confirm({
      title: '设为默认智能体',
      content: `确定将「${agent.name}」设为默认？新建会话将默认使用该智能体。`,
      okText: '设为默认'
    })
    if (!yes) return
    try {
      await setDefaultAgentConfig(Number(agent.id))
      toast.success('已设为默认智能体')
      await load()
    } catch (err) {
      toast.error('设置失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  return { save, remove, setDefault }
}
