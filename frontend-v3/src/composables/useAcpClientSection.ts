import { computed, ref } from 'vue'
import {
  connectAcpAgent,
  createAcpAgent,
  deleteAcpAgent,
  disableAcpAgent,
  disconnectAcpAgent,
  enableAcpAgent,
  listAcpAgents,
  reconnectAcpAgent,
  testAcpAgent,
  updateAcpAgent,
  type AcpAgentSaveRequest,
  type AcpAgentVO,
  type AcpConnectionState
} from '../api/acp'
import { confirm, confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * ACP 管理页 · 区块 B（方向 B：外部 ACP Agent）的数据与操作（2026-12-17 二期 T18）。
 * 状态均为本页私有（无跨页消费方）→ 页面 composable。
 */
export function useAcpClientSection() {
  const agents = ref<AcpAgentVO[]>([])
  const loading = ref(false)
  const error = ref('')
  const keyword = ref('')
  /** null = 全部 */
  const stateFilter = ref<AcpConnectionState | ''>('')
  const testingId = ref<number | null>(null)
  const drawerVisible = ref(false)
  const editingId = ref<number | null>(null)

  const filtered = computed(() => {
    const kw = keyword.value.trim().toLowerCase()
    return agents.value.filter((a) => {
      const okState = !stateFilter.value || a.state === stateFilter.value
      const okKw = !kw || a.name.toLowerCase().includes(kw) || (a.commandSummary || '').toLowerCase().includes(kw)
      return okState && okKw
    })
  })

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const resp = await listAcpAgents()
      agents.value = resp.data || []
    } catch (err) {
      agents.value = []
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  function openCreate() {
    editingId.value = null
    drawerVisible.value = true
  }

  function openEdit(id: number) {
    editingId.value = id
    drawerVisible.value = true
  }

  function closeDrawer() {
    drawerVisible.value = false
  }

  async function submit(payload: AcpAgentSaveRequest, id: number | null) {
    try {
      if (id == null) {
        await createAcpAgent(payload)
        toast.success('已创建（默认停用）')
      } else {
        await updateAcpAgent(id, payload)
        toast.success('已保存（改启动配置后需重新连接才生效）')
      }
      drawerVisible.value = false
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请检查填写内容') })
    }
  }

  async function toggleEnabled(id: number, next: boolean) {
    try {
      if (next) await enableAcpAgent(id)
      else await disableAcpAgent(id)
      await load()
    } catch (err) {
      toast.error('操作失败', { description: readErrorMessage(err, '请稍后重试') })
      await load()
    }
  }

  async function connect(id: number) {
    try {
      await connectAcpAgent(id)
      await load()
    } catch (err) {
      toast.error('连接失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function disconnect(id: number) {
    try {
      await disconnectAcpAgent(id)
      await load()
    } catch (err) {
      toast.error('断开失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function reconnect(id: number) {
    try {
      await reconnectAcpAgent(id)
      await load()
    } catch (err) {
      toast.error('重新连接失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 试连接：只给行内一次性提示，**不改状态徽标** */
  async function test(id: number) {
    testingId.value = id
    try {
      const resp = await testAcpAgent(id)
      const r = resp.data
      if (r?.ok) {
        toast.success(`连接成功（${r.elapsedMs} ms）`)
      } else {
        toast.error('连接失败', { description: r?.message || '请稍后重试' })
      }
    } catch (err) {
      toast.error('测试连接失败', { description: readErrorMessage(err, '请稍后重试') })
    } finally {
      testingId.value = null
      // 试连接不改状态，但重建列表可刷新「正在测试连接」类展示
      const target = agents.value.find((a) => a.id === id)
      if (target && (target.state === 'CONNECTED' || target.state === 'CONNECTING')) {
        toast.warning('已连接时不能测试连接（不会打断已有连接）')
      }
    }
  }

  async function remove(id: number) {
    const target = agents.value.find((a) => a.id === id)
    const busy = Boolean(target?.busy)
    if (busy) {
      const ok = await confirm({
        title: '删除外部 ACP Agent',
        content: '正在执行的任务会被取消，且不可恢复。确定删除吗？',
        okText: '删除',
        type: 'danger'
      })
      if (!ok) return
      try {
        await deleteAcpAgent(id, true)
        toast.success('已删除')
        await load()
      } catch (err) {
        toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
      }
      return
    }
    if (!(await confirmDelete('外部 ACP Agent', target?.name))) return
    try {
      await deleteAcpAgent(id, false)
      toast.success('已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  return {
    agents, loading, error, keyword, stateFilter, testingId, drawerVisible, editingId,
    filtered, load, openCreate, openEdit, closeDrawer, submit,
    toggleEnabled, connect, disconnect, reconnect, test, remove
  }
}
