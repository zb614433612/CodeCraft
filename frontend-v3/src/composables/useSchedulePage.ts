import { ref } from 'vue'
import {
  getTaskList,
  createTask,
  updateTask,
  deleteTask,
  enableTask,
  disableTask,
  runTaskNow,
  type ScheduleTaskItem as ApiScheduleTask
} from '../api/schedule-task'
import type { ScheduleTaskItem } from '../components/ScheduleTaskRow.vue'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { normalizeTimeText } from '../utils/time-text'
import { toast } from '../utils/toast'

/**
 * 定时任务页的数据与操作（从 App.vue 拆出，2026-12-05，T4 页面容器化示范）。
 *
 * <p><b>为什么拆</b>：App.vue 的 pageView switch 里每个页面都手写「data + load + 事件」，
 * 18 个页面全挤在一个文件。这里把定时任务页整块下沉：页面组件自己持有数据与操作，
 * App.vue 的 case 只剩「传 Agent 列表 + 接管跳会话」两行。</p>
 *
 * <p><b>为什么 viewConversation 不搬</b>：它要切全局会话（onSelectConversation），
 * 属于应用级导航而不是页面内部状态，仍由 App.vue 处理、组件 emit 上报。</p>
 *
 * <p><b>行为不变</b>：保存后的 enable/disable 补偿（防调度器 30s 内误跑）、
 * 立即执行的 loading toast 与防重入、删除二次确认，全部与拆前一致。</p>
 */
export interface UseSchedulePageOptions {
  /** Agent 列表 getter：把 agentConfigId 补成 agentName（来自 Agent 页的全局状态，只读） */
  agents: () => Array<{ id: number | string; name: string }>
}

export function useSchedulePage(options: UseSchedulePageOptions) {
  const { agents } = options

  const tasks = ref<Array<ScheduleTaskItem & { enabled?: 0 | 1 }>>([])
  const loading = ref(false)
  const error = ref('')
  /** 正在「立即执行」的任务 id（0 表示空闲），用于行内按钮 loading 与防重入 */
  const runBusyId = ref(0)

  /** 后端 ScheduleTask → 行组件 ScheduleTaskItem */
  function toRow(task: ApiScheduleTask): ScheduleTaskItem & { enabled?: 0 | 1 } {
    return {
      id: task.id,
      name: task.name,
      agentConfigId: task.agentConfigId ?? null,
      agentName: agents().find(a => Number(a.id) === Number(task.agentConfigId))?.name,
      cronExpression: task.cronExpression || '',
      executeTime: normalizeTimeText(task.executeTime) ?? '',
      instruction: task.instruction,
      maxExecuteCount: task.maxExecuteCount ?? 0,
      executeCount: task.executeCount ?? 0,
      status: task.status,
      enabled: task.status === 'ENABLED' ? 1 : 0,
      lastExecuteTime: normalizeTimeText(task.lastExecuteTime) ?? '',
      lastConversationId: task.lastConversationId ?? undefined,
      reuseConversation: Boolean(task.reuseConversation),
      // 2026-12-18 修复：这两个字段以前没映射，列表标签永远显示「工作区可写」、
      // 编辑抽屉也永远回填成 workspace（保存 full 后一刷新就打回原形，看着像保存无效）。
      permissionLevel: ((task.permissionLevel as 'read' | 'workspace' | 'full') || 'workspace'),
      maxIterations: Number(task.maxIterations ?? 100) || 100
    }
  }

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const res = await getTaskList()
      tasks.value = (res.data ?? []).map(toRow)
    } catch (err) {
      error.value = readErrorMessage(err, '加载定时任务失败')
    } finally {
      loading.value = false
    }
  }

  /**
   * 保存定时任务。
   *
   * <p>agent_type 是 NOT NULL 列且后端 update 全量覆盖，因此每次都必须显式提交；
   * cron 任务提交 cronExpression + executeTime=null，一次性任务反之（executeTime 传 null
   * 而非空串，否则 LocalDateTime + @JsonFormat 反序列化会直接 400）。</p>
   */
  async function save(payload: Record<string, unknown>) {
    const name = String(payload.name ?? '').trim()
    const instruction = String(payload.instruction ?? '').trim()
    if (!name || !instruction) return

    const cronExpression = (payload.cronExpression as string | null) ?? null
    const executeTime = (payload.executeTime as string | null) ?? null
    const maxExecuteCount = Number(payload.maxExecuteCount ?? 0)
    const reuseConversation = Boolean(payload.reuseConversation)
    // 权限档位与轮次预算（2026-12-08）：定时任务无人值守，执行边界需在创建时就定好
    const permissionLevel = (payload.permissionLevel as 'read' | 'workspace' | 'full') || 'workspace'
    const maxIterations = Number(payload.maxIterations ?? 100) || 100
    const status = String(payload.status ?? 'ENABLED')
    const agentConfigId = (payload.agentConfigId as number | null) ?? null
    const editingId = payload.id ? Number(payload.id) : 0

    try {
      if (editingId) {
        await updateTask({
          id: editingId,
          name,
          agentType: 'code_assistant',
          agentConfigId: agentConfigId ?? undefined,
          instruction,
          cronExpression: cronExpression ?? undefined,
          executeTime: executeTime ?? undefined,
          maxExecuteCount,
          reuseConversation,
          permissionLevel,
          maxIterations,
          status
        })
        // update 会把 execute_time 写成 NULL（cron 模式），必须让后端重算一次，
        // 否则调度器 30s 内会把这个任务当成「到期」立刻跑一次
        if (status === 'ENABLED' && cronExpression) await enableTask(editingId)
        toast.success('已保存定时任务')
      } else {
        const res = await createTask({
          name,
          agentType: 'code_assistant',
          agentConfigId: agentConfigId ?? undefined,
          instruction,
          cronExpression: cronExpression ?? undefined,
          executeTime: executeTime ?? undefined,
          maxExecuteCount,
          reuseConversation,
          permissionLevel,
          maxIterations
        })
        const newId = Number(res.data?.id ?? 0)
        if (newId && status === 'ENABLED' && cronExpression) await enableTask(newId)
        if (newId && status === 'DISABLED') await disableTask(newId)
        toast.success('已创建定时任务')
      }
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '保存定时任务失败'))
    }
  }

  async function remove(id: number | string) {
    const target = tasks.value.find(t => String(t.id) === String(id))
    if (!(await confirmDelete('定时任务', target?.name))) return
    try {
      await deleteTask(Number(id))
      toast.success('已删除定时任务')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '删除定时任务失败'))
    }
  }

  async function toggleStatus(payload: { task: ScheduleTaskItem; enabled: boolean }) {
    const id = Number(payload.task.id)
    try {
      if (payload.enabled) await enableTask(id)
      else await disableTask(id)
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, payload.enabled ? '启用定时任务失败' : '禁用定时任务失败'))
    }
  }

  /**
   * 立即执行一次（POST /api/schedule-task/run/{id}）。
   *
   * <p>后端建好会话后异步跑任务指令，因此这里只等「触发成功」，不等 AI 跑完。
   * 触发成功后刷新列表拿最新执行次数/上次执行时间，并提示可以跳到新会话看过程。</p>
   */
  async function run(task: ScheduleTaskItem) {
    const id = Number(task.id)
    if (!id || runBusyId.value) return
    runBusyId.value = id
    const toastId = toast.loading('正在触发执行…', { description: task.name })
    try {
      const res = await runTaskNow(id)
      const convId = Number(res.data ?? 0)
      toast.update(toastId, {
        type: 'success',
        message: `已触发「${task.name}」`,
        description: convId ? `执行过程在会话 #${convId} 中展开，可从侧栏或「查看会话」进入` : '任务已开始执行'
      })
      await load()
    } catch (err) {
      toast.update(toastId, {
        type: 'error',
        message: '立即执行失败',
        description: readErrorMessage(err, '请稍后重试')
      })
    } finally {
      runBusyId.value = 0
    }
  }

  return { tasks, loading, error, runBusyId, load, save, remove, toggleStatus, run }
}
