import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { searchProjectFiles } from '../api/project'
import { baseNameOf } from '../utils/file-path'

/**
 * 文件树的「文件搜索」（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p><b>为什么不用「本地过滤已加载的行」</b>：树是按目录懒加载的（点开一层拉一层），
 * 已加载的行里只有已展开目录的内容，用户搜一个没展开过的深层文件永远搜不到 ——
 * 搜索框会变成「有时灵有时不灵」。所以直接走后端全量扫描（跳过 .git / node_modules / target）。</p>
 *
 * <p><b>三个必须原样保留的机制</b>：</p>
 * <ol>
 *   <li><b>防抖 250ms</b>：输入每变一次都重新计时，避免逐字符打请求；</li>
 *   <li><b>请求序号</b>：快速输入时旧响应可能后到，靠序号丢弃过期结果（否则会出现
 *       「输入 abc 却显示 ab 的结果」）；</li>
 *   <li><b>卸载清定时器</b>：面板关闭后冒出一个迟到的 toast / 状态更新是常见脏 bug。</li>
 * </ol>
 */
export interface UseFileSearchOptions {
  /** 当前浏览根目录的 getter（同 useFileClipboard：避免撞上组件内 const 的暂时性死区） */
  root: () => string
}

export function useFileSearch(options: UseFileSearchOptions) {
  /** 搜索关键字：trim 后非空即切到「结果视图」 */
  const keyword = ref('')
  const searchLoading = ref(false)
  const searchError = ref('')
  const searchResults = ref<string[]>([])
  /** 请求序号：快速输入时旧响应可能后到，用它丢弃过期结果 */
  let searchSeq = 0
  /** 防抖定时器（输入每变一次都重新计时） */
  let searchTimer = 0

  const searching = computed(() => keyword.value.trim().length > 0)

  /** 命中的文件名（结果行的主文本） */
  function hitName(path: string): string {
    return baseNameOf(path)
  }

  /** 命中文件所在目录（结果行的次要文本；根目录下的文件返回空串） */
  function hitDir(path: string): string {
    const normalized = path.replace(/\\/g, '/')
    const idx = normalized.lastIndexOf('/')
    return idx > 0 ? normalized.slice(0, idx) : ''
  }

  async function runSearch(kw: string) {
    if (!options.root()) {
      searchResults.value = []
      searchError.value = '还没有选择目录'
      return
    }
    const seq = ++searchSeq
    searchLoading.value = true
    searchError.value = ''
    try {
      const res = await searchProjectFiles(options.root(), kw, 100)
      if (seq !== searchSeq) return
      searchResults.value = (res?.data || []).filter((p): p is string => typeof p === 'string' && !!p)
    } catch (err) {
      if (seq !== searchSeq) return
      searchResults.value = []
      searchError.value = err instanceof Error ? err.message : '搜索失败'
    } finally {
      if (seq === searchSeq) searchLoading.value = false
    }
  }

  /** 清空搜索并回到文件树视图（不主动聚焦，供切目录等被动场景使用） */
  function resetSearch() {
    if (searchTimer) window.clearTimeout(searchTimer)
    keyword.value = ''
    searchResults.value = []
    searchError.value = ''
    searchLoading.value = false
    searchSeq++
  }

  watch(keyword, () => {
    const kw = keyword.value.trim()
    if (searchTimer) window.clearTimeout(searchTimer)
    if (!kw) {
      searchResults.value = []
      searchError.value = ''
      searchLoading.value = false
      searchSeq++
      return
    }
    searchTimer = window.setTimeout(() => void runSearch(kw), 250)
  })

  onBeforeUnmount(() => {
    if (searchTimer) window.clearTimeout(searchTimer)
    searchSeq++
  })

  return {
    keyword,
    searchLoading,
    searchError,
    searchResults,
    searching,
    hitName,
    hitDir,
    runSearch,
    resetSearch
  }
}
