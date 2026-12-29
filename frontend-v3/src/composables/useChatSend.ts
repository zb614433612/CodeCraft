import type { Ref } from 'vue'
import { streamChat, cancelTask } from '../api/chat'
import type { ChatMessageModel, MessageFileAsset } from '../components/ChatMessage.vue'
import type { Attachment } from '../components/ChatComposer.vue'

/** 聊天附件（组合器基础字段 + 上传通道产物） */
export type ChatAttachment = Attachment & {
  /** /deepseek/upload 返回的附件 ID（历史数据兑底：新上传已统一走 fileAssetId） */
  attachmentId?: string
  /** /files 上传后的资产 ID（图片走 vision 内容块，文档走 chat_attachment 读取） */
  fileAssetId?: number
  /** 资产原始字节数（气泡内展示文档大小用；Attachment.size 是已格式化字符串） */
  fileSize?: number
  /** 资产 MIME（文档图标/分类用；不带的话新发气泡与历史回显的图标不一致） */
  fileMime?: string
  uploading?: boolean
}
import type { ApprovalPayload } from '../views/ChatView.vue'
import type { StreamChatEvent } from '../utils/sse-client'
import { toast } from '../utils/toast'
import { refreshCapabilities } from '../utils/provider-capability'

/**
 * 聊天页「发送 / 停止」编排（从 App.vue 拆出，2026-12-05，T4 容器化收尾）。
 *
 * <p><b>与 useChatStream 的分工</b>：useChatStream 只消费「已经建立的事件流」
 * （把事件写进 assistant 对象）；本文件负责发送前后的全部编排 ——
 * 附件快照、用户/助手占位消息、AbortController 注册、请求参数拼装、收尾清理
 * （未完成工具置 failed、失效审批卡片清除、用量/快照/余额/会话列表刷新）。</p>
 *
 * <p><b>为什么用 deps 注入</b>：这些状态（messagesMap、attachments、streamAborts、
 * 聊天运行时等）仍由 App.vue 持有，聊天页的其它逻辑（历史加载、审批回执、重新生成）
 * 也在用。显式注入让「本文件写入了哪些状态」一目了然。</p>
 *
 * <p><b>行为不变</b>：同一会话禁止并发两轮、附件上传中禁止发送、turnId 关联代码快照、
 * 后台完成提示（主动停止不提示）、停止只影响当前会话，全部与拆前一致。</p>
 */
export interface ChatSendDeps {
  activeConversationId: Ref<string>
  currentAgentId: Ref<number>
  attachments: Ref<ChatAttachment[]>
  streamingMap: Ref<Record<string, boolean>>
  streamAborts: Map<string, AbortController>
  chatError: Ref<string>
  chatModel: Ref<string>
  chatThinkingMode: Ref<string>
  chatExecutionMode: Ref<string>
  chatProjectRoot: Ref<string>
  chatProviderOverride: Ref<string>
  /** 当前 Agent 头像（computed） */
  agentAvatar: Ref<string>
  approvalMap: Ref<Record<string, ApprovalPayload | null>>
  loadAgents: () => Promise<void>
  convMessages: (key: string) => ChatMessageModel[]
  clearSessionTasks: (key: string) => void
  setApproval: (key: string, payload: ApprovalPayload | null) => void
  setStreaming: (key: string, value: boolean) => void
  refreshAgentActivity: () => void
  chatAgentName: () => string
  keyToSessionId: (key: string) => number | null
  consumeChatStream: (
    stream: AsyncGenerator<StreamChatEvent, void, unknown>,
    convKey: string,
    assistant: ChatMessageModel
  ) => Promise<string>
  refreshContextTokens: (key: string) => void
  refreshRealContextTokens: (key: string) => Promise<void> | void
  refreshUsageAfterTurn: (key: string) => void
  matchSnapshotsForMessages: (sessionId?: number | null, key?: string) => Promise<void> | void
  loadChatBalance: (force?: boolean) => Promise<void> | void
  loadConversations: (force?: boolean) => Promise<void> | void
  conversationTitleOf: (key: string) => string
}

export function useChatSend(deps: ChatSendDeps) {
  const DRAFT_PREFIX = 'draft-'

  /** 发送消息：乐观渲染用户气泡 + 创建 assistant 占位 → SSE 增量填充 */
  async function onSend(text: string) {
    const content = text.trim()
    if (!content) return
    // 当前 Agent 决定会话归属（agentConfigId）与工作目录：未加载完成就发消息，
    // 会话会建成「无归属」，随后按 Agent 过滤的侧栏就看不到它
    if (!deps.currentAgentId.value) await deps.loadAgents()
    if (deps.attachments.value.some(a => a.uploading)) {
      toast.warning('附件仍在上传，请稍候再发送')
      return
    }

    /**
     * 目标会话 key。
     * 没有当前会话（刚点「新建会话」/ 首次进入）时开一个草稿 key：
     * 后端在首个 SSE 事件返回真实 id 后，由 consumeChatStream 迁到 `String(id)`。
     */
    let key = deps.activeConversationId.value
    if (!key) {
      key = `${DRAFT_PREFIX}${Date.now()}`
      deps.activeConversationId.value = key
    }
    // 同一会话不允许并发两轮；不同会话之间互不影响 —— 这正是多会话并行流要的效果
    if (deps.streamingMap.value[key]) return

    const fileAssetIds = deps.attachments.value.filter(a => a.fileAssetId).map(a => a.fileAssetId!)
    const attachmentIds = deps.attachments.value.filter(a => a.attachmentId).map(a => a.attachmentId!)

    /**
     * 一轮一个 turnId（后端据此关联代码快照）。
     * 同时挂在本地 user / assistant 两条消息上：历史消息要等刷新后由 chat-mapper 从
     * turn_id 还原，而「刚发完这一轮就点重新生成」只有本地对象上有值。
     */
    const turnId = `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`

    /*
      本轮附件挂到用户消息上（气泡内展示图片缩略图 / 文档 chip）。

      必须在 attachments.value = [] **之前**取快照，否则附件区清空后就没处可取了。
      · 图片：uploadChatImage 已写入 fileAssetId，previewUrl 是本地 objectURL，可直接展示；
      · 文档：uploadChatAttachment 走文件资产通道，同样有 fileAssetId，
        带 fileSize / fileMime 后与历史回显（loadMessageFileRefs）的呈现完全一致；
      · 旧数据兼容：早期走 /deepseek/upload 的附件只有 attachmentId、没有 file_asset id，
        id 记 0，仍展示文件名（点击时提示「旧版临时通道，已无法下载」）。
    */
    const sentFileAssets: MessageFileAsset[] = deps.attachments.value
      .map<MessageFileAsset | null>(a => {
        if (a.fileAssetId) {
          return {
            id: a.fileAssetId,
            filename: a.name,
            displayName: a.name,
            mimeType: a.fileMime || (a.isImage ? 'image/*' : undefined),
            size: a.fileSize,
            kind: a.isImage ? 'image' : 'doc',
            previewUrl: a.previewUrl
          }
        }
        if (a.attachmentId) {
          return { id: 0, filename: a.name, displayName: a.name, kind: 'doc' }
        }
        return null
      })
      .filter((asset): asset is MessageFileAsset => asset !== null)

    const list = deps.convMessages(key)
    list.push({
      id: `u-${Date.now()}`,
      role: 'user',
      content,
      turnId,
      fileAssets: sentFileAssets.length ? sentFileAssets : undefined
    })
    deps.attachments.value = []
    // 新一轮任务从空白开始：清掉本会话上一轮的清单（其余会话的清单不受影响）
    deps.clearSessionTasks(key)
    deps.setApproval(key, null)
    deps.chatError.value = ''
    deps.setStreaming(key, true)
    // 新一轮开始：立刻拉一次全局活动快照，让「谁在协作」不必等下一个轮询周期
    deps.refreshAgentActivity()

    list.push({
      id: `a-${Date.now()}`,
      role: 'assistant',
      content: '',
      agentName: deps.chatAgentName(),
      // 头像落到消息上：切 Agent 后这条历史回复仍显示当时那个 Agent 的头像
      agentAvatar: deps.agentAvatar.value,
      model: deps.chatModel.value,
      streaming: true,
      process: [],
      tools: [],
      turnId
    })
    // 必须拿响应式代理再改，直接改原始对象不会触发视图更新
    const assistant = list[list.length - 1]

    const abort = new AbortController()
    deps.streamAborts.set(key, abort)
    const sessionId = deps.keyToSessionId(key) ?? undefined
    // 用户点「停止」也走 abort：收尾时靠这个标记区分「完成」与「被停止」
    let finalKey = key

    try {
      finalKey = await deps.consumeChatStream(
        streamChat(
          content,
          sessionId,
          {
            executionMode: deps.chatExecutionMode.value,
            projectRoot: deps.chatProjectRoot.value || undefined,
            model: deps.chatModel.value || undefined,
            thinkingMode: deps.chatThinkingMode.value || undefined,
            agentConfigId: deps.currentAgentId.value || undefined,
            /*
              Provider 只在「用户本次手动切换过」时显式下发。

              后端 LLMClientManager 的选型优先级是 ChatRequest.providerCode >
              agentConfig.providerId > agentConfig.providerCode > 默认 Provider。
              Agent 自己绑定的值后端本来就会读到，前端再传一遍没有收益；而 chatProviderCode
              在 Agent 未绑定时会回退成「默认 Provider 的 code」，若照抄它下发，
              就会把「跟随 Agent 绑定 / 跟随默认」这一语义固化成某个具体 Provider，
              反而盖掉后端按 providerId 的选型。
            */
            providerCode: deps.chatProviderOverride.value || undefined,
            turnId,
            fileAssetIds: fileAssetIds.length ? fileAssetIds : undefined,
            attachmentIds: attachmentIds.length ? attachmentIds : undefined
          },
          abort
        ),
        key,
        assistant
      )
    } finally {
      assistant.streaming = false
      deps.setStreaming(finalKey, false)
      deps.streamAborts.delete(finalKey)
      deps.streamAborts.delete(key)
      /*
        ★ 兜底清理「永远 running」的工具卡片（2026-11-16 修复）。

        tool_call_start 会给每个工具 push 一条 state='running' 的占位条目，
        正常路径靠 `----工具调用:----` 结果段落把 state 改成 'done'。
        但工具有三种「结果段落永远不来」的情形：
          · 工具执行抛异常（后端把异常转成 tool 消息，但前端解析拿不到该段落）；
          · manual 模式下用户拒绝授权；
          · 任务被停止 / 取消 / 连接断开 / LLM 报错中断。
        此时条目永久停在「执行中」，转圈动画一直转。

        流已结束（finally 必定执行），此刻仍未 done 的工具一定不会再有结果了，
        统一改成 'unknown' 并写明原因，让卡片停止转圈并明确「未返回结果」。
        ★ 不能用 'failed'（2026-12-07 修）：工具可能已经正常执行完，只是结果没送达
        （中止 / 断连 / 拒绝授权），把「没结果」渲染成失败会让用户排查一个不存在的错误。
      */
      const unsettled = (assistant.tools ?? []).filter(t => t.state === 'running')
      if (unsettled.length) {
        for (const t of unsettled) {
          t.state = 'unknown'
          if (!t.summary) t.summary = '未返回结果（任务在本步骤结束：可能被中止、授权未通过或连接断开）'
        }
      }
      // 本轮正文 / 思考 / 工具返回都已落定，重算上下文估算（流式期间刻意不逐帧算）
      deps.refreshContextTokens(finalKey)
      // 再拉一次后端真实口径：覆盖完成 / 用户中止 / 报错中止三种收尾
      void deps.refreshRealContextTokens(finalKey)
      /*
        ★ 兜底清理失效的待回执卡片（2026-11-16 修复）。

        ask_user 事件会 setApproval 出一张卡片，正常路径靠用户提交回执
        （submitChatAnswer 里 setApproval(key, null)）或下一轮发消息时清除。
        但任务可能在这之前就结束：LLM 报错（task_error）、生成失败（error）、
        网络断开、用户点「停止生成」。此时那张卡片会永久挂在聊天页 ——
        它的 uuid 已经失效，用户点「同意 / 拒绝」都不会有反应。

        判据：流已结束（finally 必定执行），且该会话仍有 approval 卡片，
        说明这张卡片在本轮内没等到有效回执。
        用 setApproval 而非直接改 map：它同步维护 pendingMap（侧栏黄叹号）与 uuid。
      */
      if (deps.approvalMap.value[finalKey]) {
        deps.setApproval(finalKey, null)
      }
      /*
        真实用量：本轮成本 / 缓存命中 / token。
        立即拉一次保证「不卡」，再延时补一次兜住「usage 落库晚于最后一个 SSE 事件」的时序差
        （后端在 Flux 的 doFinally 里写库，见 refreshUsageAfterTurn 的说明）。
      */
      deps.refreshUsageAfterTurn(finalKey)
      // 本轮可能产生了代码快照：拉一次快照列表，把「回滚本轮改动」按钮点亮
      const convId = deps.keyToSessionId(finalKey)
      if (convId) {
        void deps.matchSnapshotsForMessages(convId, finalKey)
        /*
          快照落库可能晚于最后一个 SSE 事件（后端在会话收尾阶段才写文件快照）。
          这里补一次延时重试，兜住这个时序差；matchSnapshotsForMessages 内部对已点亮的
          消息会跳过（msg.snapshotId 已存在不再覆盖），重复调用无副作用。
        */
        window.setTimeout(() => {
          const again = deps.keyToSessionId(finalKey)
          if (again) void deps.matchSnapshotsForMessages(again, finalKey)
        }, 1500)
      }
      /*
        每轮结束都重查一次余额：这一轮调用已经消耗了额度，不刷新的话输入区右下角永远
        停在上一次的数字。必须 force：Provider code 没变，非强制会被
        loadChatBalance 里的「同一 Provider 已查过」挡掉。
      */
      void deps.loadChatBalance(true)
      // 视觉能力可能在本轮被「自动探测」更新（发图被上游拒收 → 记为不支持），刷新能力缓存让徽章跟上
      void refreshCapabilities()
      // 每轮对话结束后都刷新侧栏：后端按 updated_at 排序，刷新后最新活跃的会话重新置顶
      // force=true：本轮写入改变了 updated_at，必须拿到最新排序，不能复用飞行中的旧请求
      if (convId) await deps.loadConversations(true)
      // 后台完成：用户已经切到别的会话，补一句提示（主动停止的不提示）
      if (deps.activeConversationId.value !== finalKey && !abort.signal.aborted) {
        toast.success('后台会话已完成', { description: deps.conversationTitleOf(finalKey) })
      }
    }
  }

  /**
   * 停止生成：只中断「当前会话」的前端流，并取消它在后端的任务。
   *
   * <p>其他会话的后台流不受影响 —— 这是 C 档与旧单例实现的关键差别：
   * 以前点停止会把唯一那条流掐掉，现在停的只是你正在看的这一条。</p>
   */
  async function onStop() {
    const key = deps.activeConversationId.value
    const abort = key ? deps.streamAborts.get(key) : null
    if (abort) {
      abort.abort()
      deps.streamAborts.delete(key)
    }
    if (key) deps.setStreaming(key, false)
    const id = deps.keyToSessionId(key)
    if (id) {
      const ok = await cancelTask(id)
      if (!ok) toast.warning('后端任务可能未取消，请稍后刷新确认')
    }
    toast.info('已停止生成')
  }

  /**
   * 中断所有在飞的 SSE（根组件卸载 / HMR 重建时调用）。
   *
   * <p><b>为什么必须逐个 abort 而不是只 clear</b>：表清空后中断开关的引用就丢了，
   * 连接会一直挂着 —— 后端继续生成并计费，前端新实例又看不到这个会话在跑，
   * 用户连「停止」都点不到（僵尸流）。abort 会让后端走取消落库路径，比悬挂干净。</p>
   *
   * <p>与 onStop 的区别：onStop 只停「当前正在看的会话」，本函数停全部（卸载时没有
   * 「当前」的概念，后台流也得断）。</p>
   */
  function abortAll() {
    for (const [, abort] of deps.streamAborts) {
      try {
        abort.abort()
      } catch {
        // 已中止过的 controller 再 abort 是幂等的，这里兜住极少见的异常
      }
    }
    deps.streamAborts.clear()
  }

  return { onSend, onStop, abortAll }
}
