import { computed, ref } from 'vue'
import { readProjectFile, writeProjectFile } from '../api/project'
import { confirm } from '../utils/confirm'
import { toast } from '../utils/toast'

/**
 * 文件树的「编辑器」（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p><b>只管单个文件的打开 / 编辑 / 保存 / 关闭</b>，不管：
 * · 「未保存小点」的聚合（`dirtyNormSet` 是「编辑器脏态 ∪ 工作区标签脏态」的并集，
 *   跨模块，留在组件）；
 * · 高亮当前文件（依赖 workspace store，留在组件）；
 * · 多标签模式（`externalOpen` 时文件交回父级开标签，留在组件）。</p>
 *
 * <p><b>两个必须原样保留的设计</b>：</p>
 * <ol>
 *   <li><b>脏判定用内容比较而不是布尔标记</b>：旧版用一个布尔 ref，切文件后容易漏重置，
 *       表现为「打开另一个文件却仍显示未保存」；</li>
 *   <li><b>切文件前先给未保存修改一次机会</b>：只有用户明确点「放弃修改」才继续，
 *       直接覆盖会让改动无声消失。</li>
 * </ol>
 */
export function useFileEditor() {
  /** 当前打开的文件路径（空串 = 编辑器未打开） */
  const activeFile = ref('')
  const fileContent = ref('')
  /** 读取到的原始内容：与 fileContent 不一致即「未保存」（旧版用一个布尔 ref，切文件后容易漏重置） */
  const fileOriginal = ref('')
  const fileLoading = ref(false)
  const fileError = ref('')
  const saving = ref(false)
  /** 未保存判定：内容比较，编辑器内部也用它点亮「未保存」徽章 */
  const dirty = computed(() => fileContent.value !== fileOriginal.value)

  async function openFile(path: string) {
    if (activeFile.value === path && !fileError.value) return
    // 切到另一个文件前先给未保存的修改一次机会
    if (activeFile.value && activeFile.value !== path && dirty.value) {
      if (!(await tryCloseEditor())) return
    }
    activeFile.value = path
    fileLoading.value = true
    fileError.value = ''
    fileContent.value = ''
    fileOriginal.value = ''
    try {
      const res = await readProjectFile(path)
      // 后端读取失败时返回 Spring 默认错误页或空串，统一按「读不到」处理
      const content = typeof res.data === 'string' ? res.data : ''
      if (!content && res.code !== 200) {
        fileError.value = res.message || '文件内容为空或不可读取'
        return
      }
      fileContent.value = content
      fileOriginal.value = content
    } catch (err) {
      fileError.value = err instanceof Error ? err.message : '读取文件失败'
    } finally {
      fileLoading.value = false
    }
  }

  /** 无条件关闭编辑区（不做脏检查，调用方自行决定是否已确认过） */
  function closeEditor() {
    activeFile.value = ''
    fileContent.value = ''
    fileOriginal.value = ''
    fileError.value = ''
  }

  /**
   * 关闭编辑区（带未保存确认）。
   * @returns true 表示可以继续（已关闭或本来就没打开），false 表示用户取消
   */
  async function tryCloseEditor(): Promise<boolean> {
    if (!activeFile.value) return true
    if (dirty.value) {
      const ok = await confirm({
        title: '放弃未保存的修改？',
        content: `${activeFile.value} 有未保存的修改，继续操作会丢失这些改动。`,
        okText: '放弃修改',
        type: 'danger'
      })
      if (!ok) return false
    }
    closeEditor()
    return true
  }

  async function save() {
    if (!activeFile.value || saving.value) return
    saving.value = true
    try {
      await writeProjectFile(activeFile.value, fileContent.value)
      // 目录没变，但文件大小/内容变了，无需重拉树；把基线推到当前内容即清掉「未保存」
      fileOriginal.value = fileContent.value
      toast.success('已保存', { description: activeFile.value })
    } catch (err) {
      toast.error('保存失败', { description: err instanceof Error ? err.message : '请稍后重试' })
    } finally {
      saving.value = false
    }
  }

  return {
    activeFile,
    fileContent,
    fileOriginal,
    fileLoading,
    fileError,
    saving,
    dirty,
    openFile,
    closeEditor,
    tryCloseEditor,
    save
  }
}
