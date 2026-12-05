import { ref } from 'vue'
import {
  pageLessons,
  listLessonClusters,
  updateLesson,
  feedbackLesson,
  deleteLesson,
  mergeLessonGroup,
  type LessonData,
  type LessonCluster
} from '../api/lesson'
import type { LessonItem } from '../components/LessonRow.vue'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/** 重复经验组（后端 /lessons/clusters 返回下划线风格键，这里做前端归一） */
export interface LessonClusterItem {
  projectKey?: string
  toolName?: string
  errorCategory?: string
  errorCode?: string
  /** 组内记录条数 */
  count?: number
  /** 归并时保留的样本 ID */
  sampleId?: number | string
}

/**
 * 踩坑经验页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第二批）。
 *
 * <p><b>行为不变</b>：管理页不传 projectKey（后端语义为「查询全部项目」，
 * 避免 LLM 记录经验时用的目录名与页面默认值不一致导致查不到）、
 * 归并前四项必填校验、反馈按后端「有效累计转正 / 连续失败隐藏」语义，全部与拆前一致。</p>
 */
export function useLessonsPage() {
  /**
   * 单页拉取上限（后端 size 上限 100）。
   * 管理页暂无分页 UI，先一次拉 100 条；total 是后端筛选条件下的全量条数，
   * 超出时列表页会在统计行标注「已载入 N 条」，不会假装全部已加载。
   */
  const LESSON_PAGE_SIZE = 100

  const lessons = ref<LessonItem[]>([])
  const clusters = ref<LessonClusterItem[]>([])
  const total = ref(0)
  const loading = ref(false)
  const error = ref('')

  /** 后端 Lesson → 列表行（只挑展示层需要的字段，避免把 errorSignature / envParams 带进来） */
  function toItem(data: LessonData): LessonItem {
    return {
      id: data.id ?? 0,
      projectKey: data.projectKey,
      toolName: data.toolName,
      errorCategory: data.errorCategory,
      errorCode: data.errorCode,
      symptom: data.symptom,
      rootCause: data.rootCause,
      solution: data.solution,
      paramsJson: data.paramsJson,
      applicableCond: data.applicableCond,
      keywords: data.keywords,
      status: data.status,
      source: data.source,
      type: data.type,
      goal: data.goal,
      hitCount: data.hitCount,
      successCount: data.successCount,
      failCount: data.failCount,
      createdAt: data.createdAt,
      updatedAt: data.updatedAt
    }
  }

  /** 后端重复组（下划线键）→ 前端驼峰 */
  function toCluster(raw: LessonCluster): LessonClusterItem {
    return {
      projectKey: raw.project_key,
      toolName: raw.tool_name,
      errorCategory: raw.error_category,
      errorCode: raw.error_code,
      count: raw.cnt,
      sampleId: raw.sample_id
    }
  }

  /**
   * 拉取经验库：列表 + 重复组并行。
   *
   * <p>管理页面**不传 projectKey**：后端语义为「查询全部项目」，避免 LLM 记录经验时用的
   * 项目根目录名与页面默认值不一致，导致明明有数据却查不到。</p>
   */
  async function load() {
    loading.value = true
    error.value = ''
    try {
      const [pageRes, clusterRes] = await Promise.all([
        pageLessons({ page: 1, size: LESSON_PAGE_SIZE }),
        listLessonClusters(undefined, 50)
      ])
      const page = pageRes.data
      lessons.value = (page?.items || []).map(toItem)
      total.value = Number(page?.total) || 0
      clusters.value = (clusterRes.data || []).map(toCluster)
    } catch (err) {
      lessons.value = []
      clusters.value = []
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  /** 补全/编辑：只提交非空字段（后端 completeLesson 语义：null 表示不修改） */
  async function save(payload: Record<string, unknown>) {
    const id = Number(payload.id ?? 0)
    if (!id) {
      toast.warning('缺少经验 ID，无法保存')
      return
    }
    try {
      await updateLesson(id, {
        rootCause: payload.rootCause as string | undefined,
        solution: payload.solution as string | undefined,
        paramsJson: payload.paramsJson as string | undefined,
        applicableCond: payload.applicableCond as string | undefined,
        keywords: payload.keywords as string | undefined
      })
      toast.success('经验已更新')
      await load()
    } catch (err) {
      toast.error('保存失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 反馈验证结果：后端按「有效累计 ≥2 次转正 / 连续失败 ≥5 次隐藏」自动调整状态 */
  async function feedback(payload: { lesson: LessonItem; effective: boolean }) {
    const id = Number(payload.lesson.id)
    if (!id) return
    try {
      await feedbackLesson(id, payload.effective)
      toast.success(payload.effective ? '已记录为「有效」' : '已记录为「无效」')
      await load()
    } catch (err) {
      toast.error('反馈失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function remove(id: number | string) {
    const target = lessons.value.find(l => l.id === id)
    const label = target?.symptom ? target.symptom.slice(0, 24) : undefined
    if (!(await confirmDelete('踩坑经验', label))) return
    try {
      await deleteLesson(Number(id))
      toast.success('经验已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 归并重复组：后端要求 projectKey / toolName / errorCategory / errorCode 全部非空 */
  async function merge(group: LessonClusterItem) {
    const projectKey = group.projectKey || ''
    const toolName = group.toolName || ''
    const errorCategory = group.errorCategory || ''
    const errorCode = group.errorCode || ''
    if (!projectKey || !toolName || !errorCategory || !errorCode) {
      toast.warning('该分组缺少项目 / 工具 / 类别 / 错误码，无法归并')
      return
    }
    try {
      const message = (await mergeLessonGroup({ projectKey, toolName, errorCategory, errorCode })).data
      toast.success('归并完成', { description: message })
      await load()
    } catch (err) {
      toast.error('归并失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function refresh() {
    await load()
  }

  return { lessons, clusters, total, loading, error, load, save, feedback, remove, merge, refresh }
}
