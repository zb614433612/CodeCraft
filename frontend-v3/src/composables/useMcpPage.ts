import { ref } from 'vue'
import {
  listMcpServers,
  connectMcpServer,
  disconnectMcpServer,
  refreshMcpServer,
  createMcpServer,
  updateMcpServer,
  deleteMcpServer,
  type McpServerVO,
  type McpServerConfig
} from '../api/mcp'
import type { McpServerItem } from '../components/McpRow.vue'
import { confirm, confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * MCP 服务器页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第二批）。
 *
 * <p><b>行为不变</b>：连接/断开/刷新的二次确认与提示文案、保存时的全量提交语义、
 * 启停时的「以当前行为基底补全配置」（后端强制校验必填字段），全部与拆前一致。</p>
 */
export function useMcpPage() {
  /** 列表行 = McpServerItem（展示）+ 请求头是否已配置（列表接口不回显明文） */
  type McpRow = McpServerItem & { headersConfigured?: boolean }

  const servers = ref<McpRow[]>([])
  const loading = ref(false)
  const error = ref('')

  /** 后端 McpServerVO → 列表行（状态 CONNECTED / DISABLED / FAILED 由后端按实时连接计算） */
  function toRow(vo: McpServerVO): McpRow {
    return {
      id: vo.id,
      name: vo.name,
      type: vo.type,
      url: vo.url,
      command: vo.command,
      toolPrefix: vo.toolPrefix,
      permissionLevel: vo.permissionLevel,
      enabled: (vo.enabled === 1 ? 1 : 0) as 0 | 1,
      autoRegister: (vo.autoRegister === 1 ? 1 : 0) as 0 | 1,
      status: vo.status,
      toolCount: vo.toolCount,
      registeredToolCount: vo.registeredToolCount,
      errorMessage: vo.errorMessage,
      headersConfigured: vo.hasHeaders
    }
  }

  /**
   * 由列表行还原完整提交体（改单个字段也要传全量）。
   *
   * <p>后端 validate() 强制校验 name / type / url|command，只传 { enabled } 会被 400 拒绝，
   * 所以这里以当前行数据为基底。`headers` 故意不带上：留空表示保持原值（动态 SQL
   * 不会覆盖 null 列），避免「改个名字把鉴权头清空」的静默数据丢失。</p>
   */
  function configOf(server: McpServerItem, patch: Partial<McpServerConfig> = {}): McpServerConfig {
    return {
      name: server.name,
      type: server.type,
      url: server.url,
      command: server.command,
      toolPrefix: server.toolPrefix,
      permissionLevel: server.permissionLevel || 'SAFE',
      enabled: server.enabled ?? 0,
      autoRegister: server.autoRegister ?? 0,
      ...patch
    }
  }

  /** 拉取 MCP 服务器列表（配置 + 实时连接状态） */
  async function load() {
    loading.value = true
    error.value = ''
    try {
      const list = (await listMcpServers()).data || []
      servers.value = list.map(toRow)
    } catch (err) {
      servers.value = []
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  async function reload() {
    await load()
  }

  /** 连接：后端会连接并注册工具，返回的 VO 里带最新工具数 */
  async function connect(server: McpServerItem) {
    try {
      const vo = (await connectMcpServer(Number(server.id))).data
      toast.success('连接成功', { description: `已注册 ${vo.registeredToolCount ?? 0} 个工具` })
    } catch (err) {
      toast.error('连接失败', { description: readErrorMessage(err, '请检查地址与请求头配置') })
    } finally {
      await load()
    }
  }

  /** 断开：已注册的工具会被注销，先二次确认 */
  async function disconnect(server: McpServerItem) {
    const ok = await confirm({
      title: '断开 MCP 服务器',
      content: `确定断开「${server.name}」吗？已注册的工具会从工具表注销，AI 将无法再调用它们。`,
      okText: '断开',
      type: 'warning'
    })
    if (!ok) return
    try {
      await disconnectMcpServer(Number(server.id))
      toast.success('已断开')
    } catch (err) {
      toast.error('断开失败', { description: readErrorMessage(err, '请稍后重试') })
    } finally {
      await load()
    }
  }

  /** 刷新工具列表（内部断开重连并按当前配置重新注册） */
  async function refresh(server: McpServerItem) {
    try {
      const vo = (await refreshMcpServer(Number(server.id))).data
      toast.success('工具列表已刷新', { description: `当前 ${vo.toolCount ?? 0} 个工具` })
    } catch (err) {
      toast.error('刷新失败', { description: readErrorMessage(err, '请稍后重试') })
    } finally {
      await load()
    }
  }

  /**
   * 保存 MCP 服务器：payload 带 id → 编辑（PUT），否则新增（POST）。
   *
   * <p>headers 留空 = 不修改（列表接口只回显 hasHeaders，拿不到明文）；
   * 需要清空请求头时填 {} 即可（非 null 才会覆盖该列）。</p>
   */
  async function save(payload: Record<string, unknown>) {
    const id = payload.id as number | undefined
    const body: McpServerConfig = {
      name: String(payload.name ?? '').trim(),
      type: payload.type as 'http' | 'stdio',
      url: payload.url as string | undefined,
      command: payload.command as string | undefined,
      headers: payload.headers as string | undefined,
      toolPrefix: payload.toolPrefix as string | undefined,
      permissionLevel: String(payload.permissionLevel ?? 'SAFE'),
      enabled: Number(payload.enabled ?? 0),
      autoRegister: Number(payload.autoRegister ?? 0)
    }
    if (!body.name) {
      toast.warning('请填写服务器名称')
      return
    }
    try {
      if (id) {
        await updateMcpServer(Number(id), body)
        toast.success('MCP 服务器已更新')
      } else {
        await createMcpServer(body)
        toast.success('MCP 服务器已创建', { description: '启用且自动注册时会立即尝试连接' })
      }
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function remove(id: number | string) {
    const target = servers.value.find(s => s.id === id)
    if (!(await confirmDelete('MCP 服务器', target?.name))) return
    try {
      await deleteMcpServer(Number(id))
      toast.success('MCP 服务器已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 启用/停用：后端在「启用 + 自动注册」时自动重连，否则断开 */
  async function toggleEnabled(payload: { server: McpServerItem; enabled: 0 | 1 }) {
    const target = servers.value.find(s => s.id === payload.server.id)
    if (!target) return
    try {
      await updateMcpServer(Number(target.id), configOf(target, { enabled: payload.enabled }))
      toast.success(payload.enabled ? '已启用' : '已停用')
      await load()
    } catch (err) {
      toast.error('切换失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  return { servers, loading, error, load, reload, connect, disconnect, refresh, save, remove, toggleEnabled }
}
