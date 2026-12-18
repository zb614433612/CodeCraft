import { computed, ref } from 'vue'
import {
  clearAcpSessions,
  getAcpServerConfig,
  listAcpSessions,
  listAcpTools,
  updateAcpServerConfig,
  type AcpServerConfigUpdateRequest,
  type AcpServerConfigVO,
  type AcpSessionRecordVO,
  type AcpToolVO
} from '../api/acp'
import { confirm } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * ACP 管理页（PG-1 区块 A，方向 A）的数据与操作。
 *
 * <p>状态全部是**本页私有**（没有跨页消费方），所以按约定下沉到页面 composable，
 * 不做模块级单例。</p>
 */
export function useAcpPage() {
  const config = ref<AcpServerConfigVO | null>(null)
  const tools = ref<AcpToolVO[]>([])
  const sessions = ref<AcpSessionRecordVO[]>([])
  const loading = ref(false)
  const saving = ref(false)
  const error = ref('')
  /** 行内一次性提示（如「已关闭：外部客户端将无法再接入」） */
  const inlineNotice = ref('')

  /** 草稿（表单态与已保存态分离：取消开关时草稿要回滚） */
  const draft = ref<{
    whitelistMode: 'READONLY_SET' | 'SPECIFIED' | 'ALL'
    toolWhitelist: string[]
    allowedDirs: string[]
    permissionMode: 'manual' | 'readonly'
  }>({ whitelistMode: 'READONLY_SET', toolWhitelist: [], allowedDirs: [], permissionMode: 'manual' })

  const enabled = computed(() => Boolean(config.value?.enabled))
  const activeCount = computed(() => Number(config.value?.activeSessionCount || 0))
  const maxActive = computed(() => Number(config.value?.maxActiveSessions || 3))
  const readOnly = computed(() => draft.value.permissionMode === 'readonly')

  function syncDraft() {
    const c = config.value
    if (!c) return
    draft.value = {
      whitelistMode: (c.whitelistMode || 'READONLY_SET') as 'READONLY_SET' | 'SPECIFIED' | 'ALL',
      toolWhitelist: Array.isArray(c.toolWhitelist) ? [...c.toolWhitelist] : [],
      allowedDirs: Array.isArray(c.allowedDirs) ? [...c.allowedDirs] : [],
      permissionMode: (c.permissionMode || 'manual') as 'manual' | 'readonly'
    }
  }

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const [cfg, toolList, rows] = await Promise.all([
        getAcpServerConfig(),
        listAcpTools(),
        listAcpSessions(50)
      ])
      config.value = cfg.data || null
      tools.value = toolList.data || []
      sessions.value = rows.data || []
      syncDraft()
    } catch (err) {
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  /** 保存（patch 覆盖草稿）；二次确认标记由调用方决定 */
  async function save(patch: AcpServerConfigUpdateRequest, successText = '已保存') {
    saving.value = true
    try {
      const body: AcpServerConfigUpdateRequest = {
        whitelistMode: draft.value.whitelistMode,
        toolWhitelist: draft.value.toolWhitelist,
        allowedDirs: draft.value.allowedDirs,
        permissionMode: draft.value.permissionMode,
        ...patch
      }
      const resp = await updateAcpServerConfig(body)
      config.value = resp.data || config.value
      syncDraft()
      toast.success(successText)
      return true
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
      await load()   // 失败后回读真实配置，避免界面残留「看起来已生效」的状态（EX-02）
      return false
    } finally {
      saving.value = false
    }
  }

  /**
   * 总开关（EX-01 / EX-03 / EX-04）：
   * - 打开 → 当场弹确认（4 条要素），带 riskAcknowledged
   * - 关闭：activeSessionCount === 0 → 直接生效 + 行内一次性提示；> 0 → 先弹确认（带数值）
   */
  async function toggleEnabled(next: boolean) {
    inlineNotice.value = ''
    if (next) {
      const ok = await confirm({
        title: '对外提供 ACP 接入',
        content:
          '开启后，外部程序（编辑器等）可以驱动 CodeCraft 的工具。范围由工具白名单与目录范围决定；' +
          '你可以随时关闭；默认只读，动手前仍需你确认。',
        okText: '开启',
        type: 'warning'
      })
      if (!ok) return false
      return save({ enabled: true, riskAcknowledged: true }, '已开启')
    }
    if (activeCount.value > 0) {
      const ok = await confirm({
        title: '关闭对外提供',
        content:
          `外部客户端的新接入会被拒绝；正在进行的 ${activeCount.value} 个会话会被中断。`,
        okText: '关闭并中断',
        type: 'warning'
      })
      if (!ok) return false
    }
    const ok = await save({ enabled: false }, '已关闭')
    if (ok) inlineNotice.value = '已关闭：外部客户端将无法再接入'
    return ok
  }

  /** 切白名单三态（ALL 需要危险级二次确认：EX-02） */
  async function changeWhitelistMode(mode: 'READONLY_SET' | 'SPECIFIED' | 'ALL') {
    if (mode === draft.value.whitelistMode) return
    const prev = draft.value.whitelistMode
    if (mode === 'ALL') {
      const ok = await confirm({
        title: '全部开放工具',
        content: '把暴露范围切到「全部开放」后，外部客户端可以调用全部已注册工具（含高风险工具）。确定继续吗？',
        okText: '仍然全部开放',
        type: 'danger'
      })
      if (!ok) {
        draft.value.whitelistMode = prev   // 取消后回落到原选项（界面不残留「全部开放」）
        return
      }
      const saved = await save({ whitelistMode: 'ALL', riskAcknowledged: true })
      if (!saved) draft.value.whitelistMode = prev
      return
    }
    draft.value.whitelistMode = mode
    if (mode === 'SPECIFIED' && draft.value.toolWhitelist.length === 0) {
      return   // 等用户勾选后再保存（空集合后端会 400）
    }
    const saved = await save({ whitelistMode: mode, toolWhitelist: draft.value.toolWhitelist })
    if (!saved) draft.value.whitelistMode = prev
  }

  /** 保存「指定工具」勾选结果 */
  async function saveToolWhitelist() {
    return save({ whitelistMode: 'SPECIFIED', toolWhitelist: draft.value.toolWhitelist })
  }

  /** 权限档位（只有 manual / readonly 两档，不出现 auto） */
  async function changePermissionMode(mode: 'manual' | 'readonly') {
    if (mode === draft.value.permissionMode) return
    draft.value.permissionMode = mode
    const saved = await save({ permissionMode: mode })
    if (!saved) await load()
  }

  /** 清空会话记录（EX-08：二次确认含「不可恢复 + 不影响正在进行的会话」） */
  async function removeAllSessions() {
    if (sessions.value.length === 0) return
    const ok = await confirm({
      title: '清空 ACP 会话记录',
      content: '记录清空后不可恢复；不影响正在进行的会话。',
      okText: '清空',
      type: 'warning'
    })
    if (!ok) return
    try {
      await clearAcpSessions()
      toast.success('记录已清空')
      await load()
    } catch (err) {
      toast.error('清空失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  return {
    config, tools, sessions, loading, saving, error, inlineNotice, draft,
    enabled, activeCount, maxActive, readOnly,
    load, save, toggleEnabled, changeWhitelistMode, saveToolWhitelist,
    changePermissionMode, removeAllSessions
  }
}
