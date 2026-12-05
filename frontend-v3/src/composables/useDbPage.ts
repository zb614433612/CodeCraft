import { reactive, ref } from 'vue'
import {
  listDbConnections,
  createDbConnection,
  updateDbConnection,
  deleteDbConnection,
  testDbConnection,
  testSavedDbConnection,
  executeDbConnectionSql,
  listDbSchema,
  listDbTableColumns,
  type DbConnectionVO,
  type DbConnectionConfig,
  type DbSchemaGroup,
  type DbTableColumns
} from '../api/db-connection'
import type { DbConnectionItem, DbTestState } from '../components/DbConnectionRow.vue'
import type { SqlExecuteResult } from '../components/DbExecuteDrawer.vue'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { normalizeTimeText } from '../utils/time-text'
import { toast } from '../utils/toast'

/**
 * 数据库连接页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第三批）。
 *
 * <p><b>行为不变</b>：密码只写不读（留空=保留原密文）、启停与保存都以当前行为基底全量提交
 * （后端 update 覆盖所有列）、测试连接的就地反馈（不弹 toast）、结构抽屉每次打开重拉
 * （旧骨架比没有更误导），全部与拆前一致。</p>
 */
export function useDbPage() {
  const connections = ref<DbConnectionItem[]>([])
  const loading = ref(false)
  const error = ref('')

  /**
   * 结构浏览（库 / 表 / 字段）状态。
   *
   * <p>与列表状态分开放：结构是「打开抽屉才拉」的按需数据，不参与列表闸门，
   * 也不会在切页时被当成缓存复用。</p>
   */
  const schemaGroups = ref<DbSchemaGroup[]>([])
  const schemaLoading = ref(false)
  const schemaError = ref('')
  const schemaColumns = ref<DbTableColumns | null>(null)
  const schemaColumnsLoading = ref(false)
  const schemaColumnsError = ref('')

  /** 「测试连接」的就地反馈：行内按连接 id 索引，编辑抽屉单条 */
  const rowTestStates = reactive<Record<string, DbTestState>>({})
  const editTestState = ref<DbTestState | null>(null)

  /** 执行 SQL 的结果 / 错误 / 进行中标记 */
  const executeResult = ref<SqlExecuteResult | null>(null)
  const executeError = ref('')
  const executingRequest = ref(false)

  /**
   * 后端 DbConnectionVO → 列表行。
   *
   * <p>字段基本同名，只需把时间压成本地可读格式（LocalDateTime 默认序列化为 ISO-8601），
   * 并保留 userId（null=系统级共享，行组件据此显示「系统级 / 我的」）。</p>
   */
  function toRow(vo: DbConnectionVO): DbConnectionItem {
    return {
      id: vo.id,
      name: vo.name,
      dbType: vo.dbType,
      host: vo.host,
      port: vo.port ?? null,
      databaseName: vo.databaseName,
      username: vo.username,
      hasPassword: vo.hasPassword,
      extraParams: vo.extraParams,
      enabled: Number(vo.enabled) === 1 ? 1 : 0,
      userId: vo.userId ?? null,
      createdAt: normalizeTimeText(vo.createdAt),
      updatedAt: normalizeTimeText(vo.updatedAt)
    }
  }

  /**
   * 由列表行还原完整提交体（改单个字段也要传全量）。
   *
   * <p>后端 update 是**全量 UPDATE**（name/db_type/host/port/database_name/username/
   * password_encrypted/extra_params/enabled 一律覆盖），只传 { enabled } 会把其余列写空。
   * 因此「启用开关」「编辑保存」都必须以当前行数据为基底。
   * passwordPlain 故意不带：留空 = 后端保留原密文。</p>
   */
  function payloadOf(row: DbConnectionItem, patch: Partial<DbConnectionConfig> = {}): DbConnectionConfig {
    const type = (row.dbType || 'mysql').toLowerCase() as DbConnectionConfig['dbType']
    const isH2 = type === 'h2'
    return {
      name: row.name,
      dbType: type,
      // h2 为 file 模式：无主机端口，后端 validate 也只在非 h2 时校验 host
      host: isH2 ? undefined : row.host || undefined,
      port: isH2 ? undefined : row.port ?? undefined,
      databaseName: row.databaseName,
      username: row.username || undefined,
      extraParams: row.extraParams || undefined,
      enabled: Number(row.enabled) === 1 ? 1 : 0,
      ...patch
    }
  }

  /** 抽屉表单 → 提交体（payload 来自 DbConnectionEditDrawer.buildPayload） */
  function bodyOf(payload: Record<string, unknown>): DbConnectionConfig {
    const body: DbConnectionConfig = {
      name: String(payload.name ?? '').trim(),
      dbType: String(payload.dbType ?? 'mysql').toLowerCase() as DbConnectionConfig['dbType'],
      host: (payload.host as string | null | undefined) ?? undefined,
      port: (payload.port as number | null | undefined) ?? undefined,
      databaseName: String(payload.databaseName ?? '').trim(),
      username: (payload.username as string | null | undefined) ?? undefined,
      extraParams: (payload.extraParams as string | null | undefined) ?? undefined,
      enabled: Number(payload.enabled) === 0 ? 0 : 1
    }
    // 密码只写不读：只有填了新密码才提交（留空 = 后端保留原密文）
    const pwd = String(payload.passwordPlain ?? '')
    if (pwd) body.passwordPlain = pwd
    return body
  }

  /** 拉取可见连接列表（系统级 + 本人；出参已脱敏，密码只有 hasPassword 布尔） */
  async function load() {
    loading.value = true
    error.value = ''
    try {
      const list = (await listDbConnections()).data || []
      connections.value = list.map(toRow)
    } catch (err) {
      connections.value = []
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  async function refresh() {
    await load()
  }

  /**
   * 新建 / 编辑连接。
   *
   * <p>payload 带 id → PUT，否则 POST。后端 validate 在创建时要求密码必填
   * （用户名空或 sa 的 h2 场景除外），失败原因（如「主机地址不能为空」）直接 toast 出来；
   * 抽屉是乐观关闭的，数据可重新填写。</p>
   */
  async function save(payload: Record<string, unknown>) {
    const id = payload.id as number | undefined
    const body = bodyOf(payload)
    try {
      if (id != null) {
        await updateDbConnection(Number(id), body)
        toast.success('连接已更新')
      } else {
        await createDbConnection(body)
        toast.success('连接已创建')
      }
      editTestState.value = null
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function remove(id: number | string) {
    const target = connections.value.find(c => String(c.id) === String(id))
    if (!(await confirmDelete('数据库连接', target?.name))) return
    try {
      await deleteDbConnection(Number(id))
      toast.success('连接已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 启用 / 停用：后端 update 全量覆盖，故以当前行为基底只改 enabled */
  async function toggle(db: DbConnectionItem) {
    const next = Number(db.enabled) === 1 ? 0 : 1
    try {
      await updateDbConnection(Number(db.id), payloadOf(db, { enabled: next }))
      toast.success(next === 1 ? '已启用' : '已停用')
      await load()
    } catch (err) {
      toast.error('操作失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 行内「测试连接」：已保存连接只传 id，密码由服务端解密 */
  async function test(db: DbConnectionItem) {
    const key = String(db.id)
    rowTestStates[key] = { status: 'testing', text: '正在测试连接…' }
    const startedAt = Date.now()
    try {
      const res = await testSavedDbConnection(Number(db.id))
      rowTestStates[key] = {
        status: 'ok',
        text: `${res.message || '连接成功'} · ${Date.now() - startedAt} ms`
      }
    } catch (err) {
      rowTestStates[key] = { status: 'fail', text: readErrorMessage(err, '连接失败') }
    }
  }

  /**
   * 编辑抽屉内「测试连接」。
   *
   * <p>后端 test 的规则：入参带 id 且 passwordPlain 为空时，直接用**库里已存配置**
   * （会忽略表单里改动的其他字段）；只有带明文密码才用表单值。因此：
   * 新建 → POST /test（完整配置）；编辑且填了新密码 → POST /test；
   * 编辑且未填密码 → POST /{id}/test（测的是已保存配置）。</p>
   */
  async function testForm(payload: Record<string, unknown>) {
    editTestState.value = { status: 'testing', text: '正在测试连接…' }
    const startedAt = Date.now()
    const id = payload.id as number | undefined
    const body = bodyOf(payload)
    try {
      const res =
        id != null && !body.passwordPlain
          ? await testSavedDbConnection(Number(id))
          : await testDbConnection(body)
      editTestState.value = {
        status: 'ok',
        text: `${res.message || '连接成功'} · ${Date.now() - startedAt} ms`
      }
    } catch (err) {
      editTestState.value = { status: 'fail', text: readErrorMessage(err, '连接失败') }
    }
  }

  /** 执行 SQL（管理页宽松模式：多条语句按顺序执行，查询结果按 maxRows 截断） */
  async function execute(payload: { id: number | string; sql: string; maxRows: number }) {
    executingRequest.value = true
    executeError.value = ''
    executeResult.value = null
    try {
      const res = await executeDbConnectionSql(Number(payload.id), payload.sql, payload.maxRows)
      executeResult.value = res.data || null
    } catch (err) {
      executeError.value = readErrorMessage(err, '执行失败')
    } finally {
      executingRequest.value = false
    }
  }

  /**
   * 打开结构抽屉：拉「库 → 表」骨架。
   *
   * <p>每次打开都重新拉，不做缓存：用户随时可能在别处改过表结构，旧骨架比没有更误导。
   * 同时清空字段，避免上一个连接选中的表字段残留在新抽屉里。</p>
   */
  async function loadSchema(db: DbConnectionItem) {
    schemaGroups.value = []
    schemaError.value = ''
    schemaColumns.value = null
    schemaColumnsError.value = ''
    schemaLoading.value = true
    try {
      const res = await listDbSchema(Number(db.id))
      schemaGroups.value = res.data || []
    } catch (err) {
      schemaGroups.value = []
      schemaError.value = readErrorMessage(err, '请确认连接可用后重试')
    } finally {
      schemaLoading.value = false
    }
  }

  /** 选中某张表：按需拉字段（catalog / schema 由抽屉原样回传） */
  async function loadColumns(payload: {
    id: number | string
    catalog?: string | null
    schema?: string | null
    table: string
  }) {
    schemaColumns.value = null
    schemaColumnsError.value = ''
    schemaColumnsLoading.value = true
    try {
      const res = await listDbTableColumns(Number(payload.id), payload.catalog, payload.schema, payload.table)
      schemaColumns.value = res.data || null
    } catch (err) {
      schemaColumnsError.value = readErrorMessage(err, '请稍后重试')
    } finally {
      schemaColumnsLoading.value = false
    }
  }

  return {
    connections,
    loading,
    error,
    schemaGroups,
    schemaLoading,
    schemaError,
    schemaColumns,
    schemaColumnsLoading,
    schemaColumnsError,
    rowTestStates,
    editTestState,
    executeResult,
    executeError,
    executingRequest,
    load,
    refresh,
    save,
    remove,
    toggle,
    test,
    testForm,
    execute,
    loadSchema,
    loadColumns
  }
}
