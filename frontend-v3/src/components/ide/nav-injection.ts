import type { ComputedRef, InjectionKey } from 'vue'
import type { ConversationGroup } from '../../menu.config'
import type { AgentPickerItem } from '../ChatAgentPicker.vue'
import type { AgentActivitySummary } from '../../utils/agent-activity'

/**
 * 应用导航数据注入（代码视角侧栏用）
 * ----------------------------------------------------------------------------
 * 会话列表 / 智能体列表本来只在 AppShell 的 props 里，而代码视角的四区骨架渲染在
 * ChatView 内部（router-view 的内容），拿不到 AppShell 的 props。
 *
 * 为什么用 provide/inject 而不是给 ChatView 加十几个 props：
 *   1) 这些数据只服务「侧边面板」这一个区域，与聊天主流程无关，
 *      塞进 ChatView 的 props 会让它的接口从「聊天数据」变成「聊天 + 应用导航」；
 *   2) AppShell 是 slot 的渲染者，天然在 ChatView 的父级链上，provide 一下就能拿到；
 *   3) 以后管理页若也要用同一份导航数据，不用再逐层透传。
 *
 * 约定：所有取值为 ComputedRef，使用方在 setup 里再 computed 包一层再进模板
 * （嵌套在普通对象里的 ref 不会被模板自动解包）。
 */
export interface AppNavContext {
  /** 会话分组（今天 / 昨天 / 更早） */
  groups: ComputedRef<ConversationGroup[]>
  /** 当前会话 id */
  activeConvId: ComputedRef<string>
  /** 智能体列表 */
  agents: ComputedRef<AgentPickerItem[]>
  /** 当前智能体 id */
  currentAgentId: ComputedRef<number | string>
  /** 智能体活动摘要（agent_invoke）：key=String(agentId) → 摘要 */
  agentActivity: ComputedRef<Record<string, AgentActivitySummary>>
  userName: ComputedRef<string>
  userAvatar: ComputedRef<string>
  isAdmin: ComputedRef<boolean>
  /** 切换会话（父级负责在非聊天页时跳回聊天页） */
  selectConv: (id: string) => void
  /** 会话更多操作（重命名 / 导出 / 删除）：代码视角暂不提供入口，保留接口 */
  renameConv: (id: string) => void
  exportConv: (id: string) => void
  deleteConv: (id: string) => void
  /** 新建会话 */
  newChat: () => void
  /** 切换智能体 */
  switchAgent: (id: number | string) => void
}

export const APP_NAV_KEY: InjectionKey<AppNavContext> = Symbol('codecraft:appNav')
