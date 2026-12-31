import type { Ref } from 'vue'
import type { ChatMessageModel, ProcessItem, ToolCallItem } from '../components/ChatMessage.vue'
import type { TaskItem } from '../utils/task-list'
import type { StreamChatEvent } from '../utils/sse-client'
import type { AskUserEventData } from '../utils/chat-mapper'
import type { ApprovalPayload } from '../views/ChatView.vue'
import { renderMarkdown, renderMarkdownLight } from '../utils/markdown'
import { clipToolDetail, splitToolWrapper } from '../utils/tool-render'
import { abbreviate, parseTaskManagerOutput, toApprovalPayload } from '../utils/chat-mapper'
import { parseSkillHitFromToolOutput, parseSkillHitsFromSummaries } from '../utils/skill-hit'
import { mayForkSubAgent } from '../utils/agent-event'
import { notifyUnauthorized } from '../utils/http-client'
import { toast } from '../utils/toast'

/**
 * 聊天 SSE 消费循环（从 App.vue 拆出，2026-12-05，T3）。
 *
 * <p><b>这块为什么最后拆</b>：它不是「一块独立状态」，而是聊天页心脏 ——
 * 思考链、正文、工具调用、审批卡片、任务清单、技能命中、子Agent、浏览器、
 * 委托心跳、压缩状态、上下文用量，全部在这一个循环里分流。搬它必须先把
 * 它依赖的数据源拆干净（useChatUsage / useSubAgentTracking 已先行完成）。</p>
 *
 * <p><b>拆分边界</b>：本文件只搬「消费一个已建立的事件流并更新消息对象」的循环
 * （约 370 行）；发送编排（附件准备、请求参数、AbortController、会话列表刷新）
 * 仍留在 App.vue —— 那部分与 UI 强耦合，且不属于「流消费」。</p>
 *
 * <p><b>行为不变</b>：事件分支顺序、节流间隔（正文 80ms / 思考 300ms）、
 * 收尾渲染阈值（2 万字）、错误文案与通知出口与拆前逐字一致。</p>
 */
export interface ChatStreamDeps {
  activeConversationId: Ref<string>
  chatError: Ref<string>
  pendingUuidMap: Map<string, string>
  migrateConversationKey: (from: string, to: string) => void
  loadConversations: (force?: boolean) => Promise<void> | void
  setSessionTasks: (list: TaskItem[], key: string) => void
  appendSkillHits: (assistant: ChatMessageModel, names: string[]) => void
  loadSubAgents: (key: string) => Promise<void> | void
  refreshBrowserOnToolCall: (names: string[]) => void
  setApproval: (key: string, payload: ApprovalPayload | null) => void
  chatAgentName: () => string
  conversationTitleOf: (key: string) => string
  noteDelegateProgress: (
    key: string,
    data: { callId?: string; targetSessionId?: number; targetAgent?: string; status?: string; elapsedSec?: number }
  ) => void
  setCompactionState: (
    key: string,
    state: { running: boolean; elapsedSec: number; phase?: string; message?: string; batch?: number; totalBatches?: number }
  ) => void
  startCompactionPoll: (key: string) => void
  refreshRealContextTokens: (key: string) => Promise<void> | void
  /**
   * 记录一次流式增量，用于统计实时输出速率（token/s）。
   *
   * <p>思考与正文都要记：推理模型的 token 大头常在思考里，只统正文会把速率算得残缺。
   * 工具结果回灌到 thinking 通道的那些包装文本不记 —— 那不是模型生成的。</p>
   */
  noteStreamDelta: (key: string, text: string) => void
}

export function useChatStream(deps: ChatStreamDeps) {
  /**
   * 消费一条 SSE 流，把事件增量写进 assistant 消息对象。
   *
   * @param stream     已建立的聊天事件流
   * @param convKey    会话 key（草稿为 draft-xxx；首个事件带回真实 id 时会整体迁移）
   * @param assistant  本轮助手消息占位对象（原位填充）
   * @return 最终会话 key（迁移后的真实 id 或原 key）
   */
  async function consumeChatStream(
    stream: AsyncGenerator<StreamChatEvent, void, unknown>,
    convKey: string,
    assistant: ChatMessageModel
  ): Promise<string> {
    /**
     * 会话 key 可能在本轮中途变化：新会话的首个 SSE 事件会带回真实 id，
     * 届时把草稿 key 下的一切整体迁移过去（migrateConversationKey），后续写入都用新 key。
     * 返回值即最终 key —— 调用方（onSend / checkChatActiveTask）据此做收尾。
     */
    let key = convKey
    const tools: ToolCallItem[] = assistant.tools ?? []
    const processList: ProcessItem[] = assistant.process ?? []
    assistant.tools = tools
    assistant.process = processList

    /**
     * 续写基线：重连 / 续接场景下 process 里已经有历史思考，
     * 这里接着往后追加，而不是从空串重新开始（否则会把之前的推理过程覆盖掉）。
     */
    const existingThinking = processList.find(p => p.tag === '思考')
    let thinking = existingThinking?.text || ''
    let lastType: 'thinking' | 'content' | null = null

    /** 思考折叠标题：只统计思考字数（工具调用数量由 ChatMessage 自己汇总展示） */
    const refreshLabel = () => {
      assistant.processLabel = thinking ? `思考 ${thinking.length} 字` : undefined
    }

    /**
     * 流式渲染节流器（正文与思考各一个，互不阻塞）
     * ----------------------------------------------------------------------------
     * SSE 的 content / thinking 事件可能逐字下发（一条长回答上千次），
     * 每次都跑 markdown 会明显掉帧：
     *   - 流式期间用「轻量版」渲染（跳过 highlight.js），最多每 80ms 一次；
     *   - 收尾时用完整版渲染一次，补齐代码高亮 / diff 红绿着色。
     */
    function makeThrottle(render: () => void, interval = 80) {
      let lastAt = 0
      let timer: ReturnType<typeof setTimeout> | null = null
      const run = () => {
        timer = null
        lastAt = Date.now()
        render()
      }
      return {
        schedule() {
          const elapsed = Date.now() - lastAt
          if (elapsed >= interval) {
            if (timer) {
              clearTimeout(timer)
              timer = null
            }
            run()
            return
          }
          if (timer) return
          timer = setTimeout(run, interval - elapsed)
        },
        cancel() {
          if (timer) {
            clearTimeout(timer)
            timer = null
          }
        }
      }
    }

    /** 思考条目（没有就补一个，返回可写的引用） */
    const thinkingItem = (): ProcessItem => {
      const found = processList.find(p => p.tag === '思考')
      if (found) return found
      const item: ProcessItem = { tag: '思考', text: thinking, html: '' }
      processList.unshift(item)
      return item
    }

    const contentRender = makeThrottle(() => {
      assistant.contentHtml = renderMarkdownLight(assistant.content, { pages: true })
    })
    /**
     * 流式期间思考超过这个字数就不再逐帧渲染。
     *
     * <p>折叠态根本看不到思考区，每 80ms 把几万字重跑一遍 markdown 只会把主线程占满
     * （表现是「AI 一思考打字就卡、滚动掉帧」）。清空 html 是关键：ChatMessage 的
     * processHtml 优先用 html，留着旧的会显示成过期内容；清空后展开时按 text 懒渲染。</p>
     */
    const STREAM_PROCESS_RENDER_LIMIT = 30000
    /*
      思考区的更新节拍：300ms（正文仍 80ms）。

      正文是不断追加的短文本，用户能感知「打字」；而思考区一旦展开，每更新一次 html
      都会让浏览器销毁并重建整棵子树（几万字符 → 上千节点），80ms 一次 = 每秒 12 次
      全量重建，页面必然无响应。text 与折叠标题也一起放进节流器。
    */
    const processRender = makeThrottle(() => {
      const item = thinkingItem()
      item.text = thinking
      refreshLabel()
      if (thinking.length > STREAM_PROCESS_RENDER_LIMIT) {
        item.html = ''
        return
      }
      item.html = renderMarkdownLight(thinking)
    }, 300)

    /**
     * 收尾：正文与思考都用完整版渲染一次（补齐代码高亮 / diff 着色）。
     *
     * <p>超长内容例外：完整版要跑 highlight.js，几万行代码块是秒级同步开销，
     * 而这份 HTML 在折叠态根本不会被展示。阈值从 12 万字降到 2 万字：实测 12 万字
     * 的完整渲染仍会让收尾那一下明显卡顿。</p>
     */
    const FLUSH_RENDER_LIMIT = 20000
    const flushAllRender = () => {
      contentRender.cancel()
      processRender.cancel()
      assistant.contentHtml = assistant.content
        ? assistant.content.length > FLUSH_RENDER_LIMIT
          ? renderMarkdownLight(assistant.content, { pages: true })
          : renderMarkdown(assistant.content, { pages: true })
        : ''
      const item = processList.find(p => p.tag === '思考')
      if (!item) return
      // 超长思考连收尾渲染也跳过：折叠态用不到这份 HTML，展开时由 ChatMessage 按需渲染
      item.html = item.text.length > FLUSH_RENDER_LIMIT ? '' : renderMarkdown(item.text)
    }

    try {
      for await (const event of stream) {
        // 首个事件就带真实会话 id（新会话由此建立）：草稿 key 整体迁移到真实 id
        if (event.sessionId) {
          const target = String(event.sessionId)
          if (key !== target) {
            deps.migrateConversationKey(key, target)
            key = target
            /*
             * 立刻刷新侧栏列表。
             * 新会话的 id 只有这里才知道，若等到本轮结束再刷（onSend 的 finally），
             * 流式期间它根本不在侧栏里 —— 用户切走之后就没有入口点回来了，
             * 而「切走 → 后台继续 → 点侧栏切回」正是多会话并行的主路径。
             * loadConversations 内部有并发去重，重复调用安全。
             */
            // force=true：新会话刚落库，必须确保侧栏拿到这条新记录（飞行中的旧请求不含它）
            void deps.loadConversations(true)
          }
        }

        if (event.type === 'thinking') {
          const data = String(event.data || '')
          if (!data) continue
          const markerIdx = data.indexOf('----工具调用:----')
          if (markerIdx !== -1) {
            const lineEnd = data.indexOf('\n', markerIdx)
            const toolContent = lineEnd !== -1 ? data.slice(lineEnd + 1).trim() : ''
            if (toolContent) {
              /*
                剥离包装里的 `> **工具名**` 标题行再取 detail。
                结构化 tool_result 的 content 是干净正文，而这里的包装正文多一行名字；
                带着名字比「内容指纹」前缀永远对不上 → 同一次调用被建成两张卡片
                （用户看到的就是「一个工具显示两次调用」）。
              */
              const wrapper = splitToolWrapper(toolContent)
              const name = wrapper.name || '工具'
              const detail = clipToolDetail(wrapper.body, 4000)
              /*
                结构化 tool_result 已先处理过这条（后端先发 tool_result 再发文本包装）：
                同一份 content 不再重复建卡，也不要覆盖状态（结果可能是 failed / cancelled）。
                旧后端没有 tool_result，settled 永远为空，走下面的原逻辑。
              */
              // 比较时 trim：结构化事件的 content 与包装正文只差首尾空白，不 trim 会误判成两条
              const normalized = detail.trim()
              const settled = tools.find(t => {
                if (t.name !== name || t.state === 'running' || !t.detail) return false
                // 候选卡可能来自旧路径（detail 带 `> **工具名**` 标题行），剥掉再比才能对上
                const body = splitToolWrapper(t.detail).body.trim()
                return body === normalized || body.slice(0, 200) === normalized.slice(0, 200)
              })
              if (!settled) {
                const summaryLine =
                  toolContent
                    .split('\n')
                    .map(line => line.trim())
                    .find(line => line && !line.startsWith('>')) || ''
                const pending = tools.find(t => t.state === 'running' && t.name === name)
                if (pending) {
                  pending.summary = abbreviate(summaryLine, 80)
                  // 展示截断保头去尾（与后端统一截断同语义）；尾部特殊块（[TOOL_RESULT] / ---TASK_JSON---）单独保留
                  pending.detail = detail
                  pending.state = 'done'
                } else {
                  tools.push({
                    key: `${name}#${tools.length}`,
                    name,
                    summary: abbreviate(summaryLine, 80),
                    detail,
                    state: 'done'
                  })
                }
              }
              // 工具输出不再写入 process：思考区与工具调用区彻底分离
              // task_manager 输出尾部附带结构化任务清单（按会话隔离写入）
              const taskItems = parseTaskManagerOutput(toolContent)
              if (taskItems) deps.setSessionTasks(taskItems, key)
              /*
                技能命中（兜底通道）：summaries 通道缺失时，从技能加载结果反解。
                `skill(action=load)` 的固定输出形如「【技能详情】xxx (ID:12)」。

                ★ 只对 skill 工具解析：以前这里无条件扫描**所有**工具输出，
                而 file_explorer 读 skill-hit.ts / App.vue / 文档时，输出里全是我们自己写的
                示例文本「【技能详情】xxx (ID:n)」，于是被当成一次真实命中，
                界面上冒出「🎯 命中技能：xxx」——这就是「技能名显示 XXX」的真因。
                解析函数内部另有「行首锚定 + 名字白名单」两道闸门。
              */
              const maybeSkillTool = name === 'skill' || name === '工具'
              const skillHit = maybeSkillTool ? parseSkillHitFromToolOutput(toolContent) : null
              if (skillHit) {
                deps.appendSkillHits(assistant, [skillHit])
              }
            }
            // 工具事件低频（每次工具调用一条），这里刷一次折叠标题没有性能压力
            refreshLabel()
          } else {
            thinking += data
            // 纯思考增量才计入输出速率（走上面工具包装分支的 data 是工具结果回灌，不是模型生成的）
            deps.noteStreamDelta(key, data)
            /*
              存全文（不截断）：折叠态只显示标题，展开即看完整推理过程。

              text / html / 折叠标题**都**交给 processRender 节流写入（300ms）：
              原先 text 与 refreshLabel 是每个 SSE chunk 都写，一条几万字的思考会产生
              上万次响应式更新；展开态每次都要重建整棵思考区 DOM —— 页面直接无响应。
            */
            processRender.schedule()
            lastType = 'thinking'
          }
          continue
        }

        if (event.type === 'content') {
          const data = String(event.data || '')
          if (!data) continue
          if (lastType === 'thinking' && assistant.content) assistant.content += '\n'
          assistant.content += data
          deps.noteStreamDelta(key, data)
          lastType = 'content'
          // 流式正文节流渲染 markdown（轻量版），收尾时再完整渲染一次
          contentRender.schedule()
          continue
        }

        /*
         * 工具参数生成进度（tool_call_progress，2026-12-18 新增）：
         *
         * 模型把大段内容（写大文件的正文等）当工具参数吐出来的那段时间，后端原本一个事件都不发，
         * 界面上「上一个工具完成」之后就是一整段沉默。现在按节流发瞬时进度事件：
         * 先按 callId（没有则 index）立一张「准备中」占位卡并刷新已生成字数；
         * 正式的工具调用开始事件到达时原地升级成常规卡片（不新增第二张）。
         */
        if (event.type === 'tool_call_progress') {
          const p = event.data
          const progressKey = p.callId ? p.callId : `prep:${p.index ?? 0}`
          let progressEntry = tools.find(t => t.key === progressKey || (!!p.callId && t.callId === p.callId))
          if (!progressEntry) {
            tools.push({
              key: progressKey,
              callId: p.callId || undefined,
              name: p.name || '工具',
              action: p.action || undefined,
              summary: '',
              state: 'running',
              preparing: true,
              progressChars: p.chars || 0,
              target: p.target || undefined
            })
            // push 进去的是原始对象：取回响应式代理再后续修改，否则视图不更新
            progressEntry = tools.find(t => t.key === progressKey)
          }
          if (progressEntry) {
            if (p.name) progressEntry.name = p.name
            if (p.action) progressEntry.action = p.action
            if (p.target) progressEntry.target = p.target
            progressEntry.progressChars = p.chars || progressEntry.progressChars || 0
          }
          refreshLabel()
          continue
        }

        /*
         * 媒体生成进度（media_progress）：图像/视频生成执行期间的阶段文案（如「任务已提交」
         * 「视频生成中 · 已等待 12 秒」）。按 callId 落到对应工具条目上，正文区的加载卡片
         * 据此实时刷新；生成完成后 tool_result 到达，卡片原地换成真实资源。
         */
        if (event.type === 'media_progress') {
          const p = event.data
          let entry = p.callId
            ? tools.find(t => t.key === p.callId || t.callId === p.callId)
            : undefined
          if (!entry && p.name) entry = tools.find(t => t.state === 'running' && t.name === p.name)
          if (!entry) {
            const fallbackKey = p.callId || `${p.name || 'media'}#${tools.length}`
            tools.push({
              key: fallbackKey,
              callId: p.callId || undefined,
              name: p.name || '媒体生成',
              summary: '',
              state: 'running'
            })
            entry = tools.find(t => t.key === fallbackKey)
          }
          if (entry) {
            entry.mediaProgress = { stage: p.stage, message: p.message, at: Date.now() }
          }
          refreshLabel()
          continue
        }

        if (event.type === 'tool_call_start') {
          const payload = event.data as {
            tools?: string[]
            summaries?: Array<string | null>
            calls?: Array<{ callId: string; name: string; action?: string; summary?: string }>
          }
          const calls = payload.calls ?? []
          const names: string[] = []
          if (calls.length) {
            /*
              calls[] 是权威数据：按 callId 归并（同名工具连续调用不会错配），
              并带上 action（前端据此选渲染策略——结果文本里通常没有动作名）。
              进度心跳先立的「准备中」占位卡也在这里原地升级，不另建新卡。
            */
            for (const call of calls) {
              names.push(call.name)
              const entryKey = call.callId || `${call.name}#${tools.length}`
              let existing = tools.find(t => t.key === entryKey || (!!call.callId && t.callId === call.callId))
              if (!existing) {
                // Provider 没给 callId 时按工具名认领正在准备中的占位卡
                existing = tools.find(t => t.preparing && t.name === call.name)
              }
              if (existing) {
                existing.key = entryKey
                existing.callId = call.callId || existing.callId
                existing.name = call.name || existing.name
                existing.action = call.action || existing.action
                if (call.summary) existing.summary = call.summary
                existing.preparing = false
                existing.progressChars = undefined
                continue
              }
              tools.push({
                key: entryKey,
                callId: call.callId || undefined,
                name: call.name,
                action: call.action || undefined,
                summary: call.summary || '',
                state: 'running'
              })
            }
            // 仍未升级的占位卡（编号/名称对不上）：收掉，避免永久挂在「准备中」
            for (let i = tools.length - 1; i >= 0; i -= 1) {
              if (tools[i].preparing) tools.splice(i, 1)
            }
          } else {
            // 旧后端兼容：只有 tools / summaries（按 index 取，仍可能错位，仅作降级）
            const legacyNames = payload.tools ?? []
            const summaries = payload.summaries ?? []
            legacyNames.forEach((name, index) => {
              names.push(name)
              tools.push({
                key: `${name}#${tools.length}`,
                name,
                summary: summaries[index] || '',
                state: 'running'
              })
            })
          }
          const summaries = (payload.summaries ?? []).filter((s): s is string => !!s)
          /*
            技能命中（主通道）：后端在 `skill(action=load)` 时生成「🎯 命中技能：xxx」摘要，
            随 tool_call_start.summaries 一起下发 —— 到这里才代表 LLM 真的选中并执行了该技能。
            （技能目录是全量注入的，「匹配到」不等于「用过」，所以只认这条信号。）
          */
          const skillHits = parseSkillHitsFromSummaries(summaries)
          if (skillHits.length) {
            deps.appendSkillHits(assistant, skillHits)
          }
          /*
           * 出现 agent 工具调用 → 可能正在 fork 子Agent，立刻拉一次子Agent列表。
           * tool_call_start 只给工具名、不给参数（无法区分 fork / collect / inspect），
           * 宁可多拉一次只读请求也不要漏掉创建；若拉到 running 记录，
           * loadSubAgents 内部会自动开启 3s 轮询跟踪状态流转。
           */
          if (mayForkSubAgent(names)) void deps.loadSubAgents(key)
          /*
           * 出现 browser 调用 → 立刻刷新浏览器窗口状态。
           * 不等轮询：模型刚 open 完一个新窗口，用户应该马上在头部看到「AI 浏览器 · 1」，
           * 而不是等最多 4 秒才发现 AI 在操作网页。
           */
          deps.refreshBrowserOnToolCall(names)
          refreshLabel()
          continue
        }

        /*
          结构化工具结果（2026-12-07）：成败 / 动作 / meta 都由后端给，前端不再从文本猜。
          它与后面到达的 thinking 文本包装同源（content 相同），文本分支会跳过已处理的条目。
        */
        if (event.type === 'tool_result') {
          const result = event.data
          const detail = clipToolDetail(result.content || '', 4000)
          let entry = result.callId
            ? tools.find(t => t.key === result.callId || t.callId === result.callId)
            : undefined
          if (!entry) entry = tools.find(t => t.state === 'running' && t.name === result.name)
          if (!entry) {
            /*
              兜底认领：文本包装可能先于结构化结果到达（或 callId 缺失），
              此时已按 thinking 分支建过卡。按「工具名 + 内容指纹」认领，
              避免同一份结果再建一张，表现为同一条工具调用显示两次。
            */
            const fingerprint = detail.trim().slice(0, 200)
            if (fingerprint) {
              // 从后往前找最近一条：同名同内容可能在历史里出现过多次，认领最早的会覆盖旧卡片
              for (let i = tools.length - 1; i >= 0; i -= 1) {
                const candidate = tools[i]
                // 候选卡可能来自文本包装（detail 带 `> **工具名**` 标题行），剥掉再比才能对上
                if (candidate.name === result.name && !!candidate.detail &&
                  splitToolWrapper(candidate.detail).body.trim().slice(0, 200) === fingerprint) {
                  entry = candidate
                  break
                }
              }
            }
          }
          if (!entry) {
            entry = {
              key: result.callId || `${result.name}#${tools.length}`,
              name: result.name,
              summary: '',
              state: 'running'
            }
            tools.push(entry)
          }
          entry.callId = result.callId || entry.callId
          entry.action = result.action || entry.action
          // 结果已到：若还挂着「准备中」占位态，一并收掉
          entry.preparing = false
          entry.progressChars = undefined
          // 后端展示元数据（target / method …）必须落到条目上，否则卡片拿不到路径/URL
          if (result.meta) entry.meta = result.meta
          if (result.summary) entry.summary = result.summary
          if (!entry.summary && detail) {
            const line =
              detail
                .split('\n')
                .map(s => s.trim())
                .find(s => s && !s.startsWith('>')) || ''
            entry.summary = abbreviate(line, 80)
          }
          entry.detail = detail
          // unknown 必须单独一档（2026-12-08 审查修复）：落到 'done' 会把「不认识的状态」当成成功
          entry.state =
            result.status === 'error' ? 'failed'
              : result.status === 'cancelled' ? 'cancelled'
                : result.status === 'unknown' ? 'unknown'
                  : 'done'

          /*
            任务清单用「未截断原文」解析（2026-12-07 修复）。

            detail 是展示用截断副本（保头去尾，仅保留尾部 [TOOL_RESULT] / ---TASK_JSON--- 特殊块）；任务 JSON 属尾部特殊块，但为防容量上限截掉，解析一律用原文（文本通道与历史回放同口径）。
           */
          const taskItems = parseTaskManagerOutput(result.content || '')
          if (taskItems) deps.setSessionTasks(taskItems, key)
          if (result.name === 'skill') {
            const skillHit = parseSkillHitFromToolOutput(detail)
            if (skillHit) deps.appendSkillHits(assistant, [skillHit])
          }
          refreshLabel()
          continue
        }

        if (event.type === 'ask_user') {
          deps.pendingUuidMap.set(key, event.data.uuid)
          deps.setApproval(key, toApprovalPayload(event.data as AskUserEventData, deps.chatAgentName()))
          // 后台会话在等确认：当前正看别的会话时给一次提示，否则任务会静静卡在那里
          if (deps.activeConversationId.value !== key) {
            toast.warning('有会话在等待你的确认', { description: deps.conversationTitleOf(key) })
          }
          continue
        }

        /*
         * 2026-12-21：这条 ask_user 被别处答复了（典型：桌宠「授权值守」自动批准）。
         * 用户没点页面上的按钮，卡片不会自己消失 → 一直挂到整轮结束。
         * 后端在答复落定时广播 ask_user_answered（带 uuid），这里对着 uuid 把卡片收掉。
         * uuid 对不上（旧卡片已经被下一轮新卡顶替）就不动，避免误收新卡。
         */
        if (event.type === 'ask_user_answered') {
          if (deps.pendingUuidMap.get(key) === event.data.uuid) {
            deps.pendingUuidMap.delete(key)
            deps.setApproval(key, null)
          }
          continue
        }

        if (event.type === 'task_error') {
          const err = event.data as { title?: string; message: string }
          assistant.streaming = false
          if (deps.activeConversationId.value === key) {
            deps.chatError.value = err.title ? `${err.title}：${err.message}` : err.message
          }
          toast.error(err.title || '任务执行中断', {
            description: abbreviate(
              deps.activeConversationId.value === key ? err.message : `「${deps.conversationTitleOf(key)}」：${err.message}`,
              200
            )
          })
          continue
        }

        if (event.type === 'error') {
          const message = String(event.data || '生成失败')
          if (deps.activeConversationId.value === key) deps.chatError.value = message
          toast.error('生成失败', { description: abbreviate(message, 200) })
          continue
        }

        /*
         * 委托调用进度心跳（delegate_progress）：A 委托另一个智能体执行任务期间，
         * 后端每约 5s 推一次。原先这里被整体忽略（后端真实在发，前端白丢）。
         * 子Agent面板据此显示「委托中 · 已等待 Ns · 前往会话」。
         */
        if (event.type === 'delegate_progress') {
          deps.noteDelegateProgress(key, event.data)
          continue
        }

        /*
         * 上下文压缩状态（2026-11-26）：守卫压缩期间每 15s 一条 running。
         * 按会话只存最新一条 → 状态条是「顶掉」而不是累加；done 后立刻转轮询，
         * 因为请求结束后后端还会触发异步预压缩，那段没有 SSE 事件。
         */
        if (event.type === 'compaction_status') {
          const status = event.data
          deps.setCompactionState(key, {
            running: status.status === 'running',
            elapsedSec: status.elapsedSec || 0,
            message: status.message || '',
            // 分批进度（2026-12-05）：后端心跳带上「第 i/N 批」，前端直接展示
            batch: status.batch || 0,
            totalBatches: status.totalBatches || 0
          })
          if (status.status !== 'running') {
            deps.startCompactionPoll(key)
            // 守卫压缩已完成：先刷新一次；异步预压缩若仍在跑，轮询结束会再刷新一次
            void deps.refreshRealContextTokens(key)
          }
          continue
        }

        // complete / resume / agent_event：agent_event 后端从不下发（见 utils/agent-event.ts 注释），忽略
      }
    } catch (err: any) {
      const message = err?.message || '发送失败'
      if (message !== '__USER_ABORT__') {
        /*
          token 失效：这里**再主动通知一次**未授权出口，而不是只「跳过提示」。

          SSE 层确实会在 401 时调用 notifyUnauthorized，但错误可能来自别的分支
          （后端把 401 包成 200 + 业务码、中间层改写状态码、或流在中途被掐断只剩
          一句「登录已过期」）。只要文案命中，就说明这一轮已经拿不到有效身份，
          统一清 token + 跳登录页，绝不能停在聊天页继续让用户点。

          跳过 toast 的原因：ToastHost 挂在根组件，不随路由切换消失，
          这里弹「发送失败」只会在登录页上留一块红字。
        */
        if (message.includes('HTTP 401') || message.includes('登录已过期')) {
          notifyUnauthorized('登录已过期，请重新登录')
          // consumeChatStream 约定返回会话 key（调用方用它收尾），这里提前退出也要带上
          return key
        }
        if (deps.activeConversationId.value === key) deps.chatError.value = message
        if (!assistant.content) assistant.content = message
        toast.error('发送失败', { description: abbreviate(message, 200) })
      }
    } finally {
      assistant.streaming = false
      /*
        准备中的占位卡（参数没生成完任务就结束 / 被中止）：收掉转圈并标成未返回，
        否则卡片会永久停在「准备中」。
      */
      for (const t of tools) {
        if (!t.preparing) continue
        t.preparing = false
        if (t.state === 'running') {
          t.state = 'unknown'
          if (!t.summary) t.summary = '参数未生成完（任务已结束）'
        }
      }
      /*
        完成时间（2026-12-08）：这条回复「跑完」的时刻。
        只在首次收尾时写 —— 续流场景下 finally 可能进两次，每次都写会让时间越刷越晚。
      */
      if (!assistant.finishedAt) assistant.finishedAt = Date.now()
      // 收尾：正文与思考都用完整版 markdown 渲染一次，补齐代码高亮 / diff 着色 / 表格等
      flushAllRender()
      refreshLabel()
      /*
       * 子Agent收尾刷新：主Agent任务结束不代表子Agent都结束（后端还会 collectPendingAgents 等 300s），
       * 这里补拉一次让最新的 running/completed 落到位；若仍有 running，loadSubAgents 内部会继续轮询。
       */
      void deps.loadSubAgents(key)
      /*
       * 异步预压缩感知：后端在流 doOnComplete 之后才提交压缩任务，
       * 这里开始轮询该会话的压缩状态；running 期间 ChatComposer 会锁定输入。
       */
      deps.startCompactionPoll(key)
    }
    return key
  }

  return { consumeChatStream }
}
