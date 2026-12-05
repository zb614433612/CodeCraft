import { ref } from 'vue'
import { listSkills, createSkill, updateSkill, deleteSkillApi, type SkillData } from '../api/skill'
import type { SkillItem } from '../components/SkillRow.vue'
import { ensureIdentity } from '../utils/session'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 技能管理页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第二批）。
 *
 * <p><b>拆分边界</b>：列表 / 加载 / 保存 / 删除下沉到本文件；
 * 「导入 / 导出」仍留在 App.vue —— 它们依赖全局 DirectoryPicker 弹窗与 prompt，
 * 且弹窗挂在根模板上（避免页面切换丢失已填的 slug），不属于页面内部状态。</p>
 *
 * <p><b>行为不变</b>：userId 必填校验、JSON 数组字段的序列化（toolNames / triggerWords）、
 * 保存时的 Agent Skills 标准字段清空语义、删除前二次确认，全部与拆前一致。</p>
 */
export interface UseSkillsPageOptions {
  /** 当前用户 id（身份异步预热，可能先为 null） */
  userId: () => number | null
  /** Agent 列表 getter（作用域名显示与作用域筛选） */
  agents: () => Array<{ id: number | string; name: string }>
  /** 按需加载 Agent 列表（全局状态由 App.vue 持有，页面只负责触发） */
  loadAgents: () => void
}

export function useSkillsPage(options: UseSkillsPageOptions) {
  const { userId, agents, loadAgents } = options

  /** 列表行 = SkillItem（展示字段）+ 抽屉编辑所需的隐藏字段 */
  type SkillRow = SkillItem & { instructions?: string; tools?: string[] }

  const skills = ref<SkillRow[]>([])
  const loading = ref(false)
  const error = ref('')

  /** 安全解析 JSON 数组字符串（后端 tool_names / trigger_words 均按 JSON 数组存储） */
  function parseJsonArray(raw?: string | null): string[] {
    if (!raw) return []
    try {
      const parsed = JSON.parse(raw)
      return Array.isArray(parsed) ? parsed.map(String).filter(Boolean) : []
    } catch {
      // 兜底：早期数据可能是逗号分隔
      return String(raw).split(/[,，]/).map(s => s.trim()).filter(Boolean)
    }
  }

  /** 技能图标：后端不存图标字段，按名称关键词挑一个语义接近的 symbol */
  function guessSkillIcon(name: string): string {
    const n = (name || '').toLowerCase()
    if (/样式|设计|配色|token|css|ui/.test(n)) return 'i-brush'
    if (/打包|构建|部署|jre|dmg|release/.test(n)) return 'i-term'
    if (/数据库|sql|索引|慢查询/.test(n)) return 'i-db'
    if (/测试|排查|bug|修复|异常/.test(n)) return 'i-bug'
    if (/文档|规范|说明/.test(n)) return 'i-book'
    return 'i-skill'
  }

  /** 后端 Skill → 列表行：解析 JSON 字符串字段 + 反查作用域 Agent 名 */
  function toRow(data: SkillData): SkillRow {
    const agentConfigId = data.agentConfigId ?? null
    return {
      id: data.id ?? 0,
      name: data.name,
      description: data.description,
      confidence: data.confidence ?? 0.5,
      usageCount: data.usageCount ?? 0,
      updatedAt: data.updatedAt,
      agentConfigId,
      agentName: agentConfigId ? agents().find(a => Number(a.id) === agentConfigId)?.name : undefined,
      triggerWords: data.triggerWords,
      icon: guessSkillIcon(data.name),
      instructions: data.instructions,
      tools: parseJsonArray(data.toolNames),
      // Agent Skills 标准字段：必须一路带到编辑抽屉，否则回填为空 → 一保存就把原值清空
      license: data.license,
      compatibility: data.compatibility,
      metadata: data.metadata
    }
  }

  /**
   * 拉取技能列表。
   *
   * <p>`userId` 是后端必填参数（GET /api/skills?userId=），按 user_id 隔离技能；
   * 不传会直接返回 400（Spring 缺参），传错则只能看到别人的/空的列表。</p>
   */
  async function load() {
    // 身份是异步预热的，首屏直达本页时可能还没就绪；这里补一次 await
    // （内部有并发去重与失败冷却），否则会误报「未获取到身份」且不再重试。
    if (!userId()) await ensureIdentity()
    const uid = userId()
    if (!uid) {
      error.value = '未获取到当前用户身份，无法加载技能列表'
      return
    }
    loading.value = true
    error.value = ''
    try {
      const list = (await listSkills(uid)).data || []
      // 作用域显示名依赖 Agent 列表，还没拉过就顺带补一次（失败不影响技能展示）
      loadAgents()
      skills.value = list.map(toRow)
    } catch (err) {
      skills.value = []
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  /**
   * 保存技能：payload 带 id → 编辑（PUT /skills/{id}），否则新建（POST /skills）。
   *
   * <p><b>字段映射陷阱</b>：抽屉给的是 tools: string[] 与 triggerWords: string[]，
   * 而后端 tool_names / trigger_words 都按 <b>JSON 数组字符串</b> 存储。
   * 若传逗号串会导致解析失败并静默回落到「全部工具」，等于工具授权失效。</p>
   *
   * <p><b>作用域</b>：agentConfigId 传 0 表示全局（后端约定）。</p>
   */
  async function save(payload: Record<string, unknown>) {
    const id = payload.id as number | undefined
    const uid = userId()
    if (!uid) {
      toast.warning('未获取到当前用户身份，无法保存技能')
      return
    }
    const tools = (payload.tools as string[]) || []
    const triggerWords = (payload.triggerWords as string[]) || []
    const body: Partial<SkillData> = {
      name: String(payload.name ?? '').trim(),
      description: String(payload.description ?? ''),
      instructions: String(payload.instructions ?? ''),
      toolNames: JSON.stringify(tools),
      triggerWords: JSON.stringify(triggerWords),
      userId: uid,
      // 0 = 全局（后端 > 0 才绑定到具体 Agent）
      agentConfigId: (payload.agentConfigId as number | null | undefined) ?? 0,
      // agent_type 为 NOT NULL 列，管理页固定写默认助手类型（后端也有同值兜底）
      agentType: 'code_assistant',
      // Agent Skills 标准元信息：空串 = 清空该字段。
      // 后端补丁语义里 null 才表示「保持不变」，所以这里必须显式给值。
      license: String(payload.license ?? '').trim(),
      compatibility: String(payload.compatibility ?? '').trim(),
      metadata: String(payload.metadata ?? '').trim()
    }
    if (!body.name) {
      toast.warning('请填写技能名称')
      return
    }
    try {
      if (id) {
        await updateSkill(Number(id), body)
        toast.success('技能已更新')
      } else {
        await createSkill(body)
        toast.success('技能已创建')
      }
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 删除技能（后端校验归属，必须带当前 userId） */
  async function remove(id: number | string) {
    const target = skills.value.find(s => s.id === id)
    if (!(await confirmDelete('技能', target?.name))) return
    const uid = userId()
    if (!uid) {
      toast.warning('未获取到当前用户身份，无法删除技能')
      return
    }
    try {
      await deleteSkillApi(Number(id), uid)
      toast.success('技能已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  return { skills, loading, error, load, save, remove }
}
