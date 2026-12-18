/**
 * ACP 审批卡按钮集合判定 —— **默认闭锁（D-02 / 第 2 轮补齐）**。
 *
 * <p>为什么要有这一层：方向 A 的权限请求（外部客户端接入）**不允许出现**任何会话级 / 任务级放行
 * （「始终允许」「本会话全部同意」都会让工具执行管道跳过后续检查，等于拆掉「越界必确认」）。
 * 如果「要不要渲染第三个按钮」交给调用方传参决定，某处漏传 / 传错就会把洞重新打开。</p>
 *
 * <p>所以判定写成**单向**规则，且**默认是「不渲染」**：</p>
 * <ul>
 *   <li>{@code ack === undefined/null} → 既有内部审批卡形态（三个按钮，行为不变）；</li>
 *   <li>只有 {@code kind === 'permission'} <b>且</b> {@code taskScoped === true} <b>且</b>
 *       {@code source === 'subagent'}（既有的 fork 子 Agent 委托）才追加「本次任务内始终允许」；</li>
 *   <li>**其它一切情况**（含方向 A 的 external、{@code file} / {@code terminal}、字段缺失、
 *       类型不对）→ 只渲染 `允许一次` / `拒绝`。</li>
 * </ul>
 *
 * <p>注意：本函数**不接受**任何「放开」开关 —— 想要多一个按钮只能改这里的白名单条件，
 * 不可能靠前端某个参数临时打开。</p>
 */

export type ApprovalKind = 'permission' | 'file' | 'terminal'

export interface ExternalAckContext {
  kind?: ApprovalKind | string
  /** 是否「本次任务内」范围（只有既有 fork 子 Agent 委托才允许为 true） */
  taskScoped?: boolean
  /** 来源：'subagent' 才是既有的内部子 Agent 委托；方向 A 走 'acp-external' */
  source?: string
}

export interface ApprovalButton {
  /** 语义 key（提交回答时用） */
  key: 'approve' | 'approve_all' | 'reject'
  /** 按钮文案 */
  label: string
  danger?: boolean
}

const ALLOW_ONCE: ApprovalButton = { key: 'approve', label: '允许一次' }
const REJECT: ApprovalButton = { key: 'reject', label: '拒绝', danger: true }
/** 只在既有的 fork 子 Agent 委托里出现（任务内有效，按 callId 失效） */
const ALWAYS_IN_TASK: ApprovalButton = { key: 'approve_all', label: '本次任务内始终允许' }

/**
 * 计算审批卡应渲染的按钮集合（默认闭锁：返回里默认不含任何「始终允许」类按钮）。
 */
export function resolveApprovalButtons(ack?: ExternalAckContext | null): ApprovalButton[] {
  if (!ack) {
    // 既有内部审批卡：保持原样（同意 / 本会话全部同意 / 拒绝）
    return [
      { key: 'approve', label: '同意' },
      { key: 'approve_all', label: '本会话全部同意' },
      { key: 'reject', label: '拒绝', danger: true }
    ]
  }
  const allowAlways = ack.kind === 'permission' && ack.taskScoped === true && ack.source === 'subagent'
  return allowAlways ? [ALLOW_ONCE, ALWAYS_IN_TASK, REJECT] : [ALLOW_ONCE, REJECT]
}

/** 审批卡是否有「始终允许」类按钮（单测/验收断言用） */
export function hasAlwaysAllowButton(ack?: ExternalAckContext | null): boolean {
  return resolveApprovalButtons(ack).some((b) => b.key === 'approve_all')
}
