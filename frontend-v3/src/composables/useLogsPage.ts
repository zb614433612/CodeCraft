import { ref } from 'vue'
import { getLogDates, tailLogs, searchLogs, exportLogFile } from '../api/logs'
import type { LogLineItem } from '../components/LogRow.vue'
import type { LogSearchQuery } from '../views/LogListView.vue'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 运行日志页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第四批）。
 *
 * <p><b>两种模式</b>：tail（实时，从文件末尾往前翻）与 search（后端分页搜索）。
 * 两者共用同一个「加载更早」入口（组件只在滚到顶部时发 load-more）。</p>
 *
 * <p><b>历史坑（原样保留）</b>：搜索模式原先只有 page=1 一次请求，而旧后端从文件头
 * 收集并只留 page*size 条，导致日志页永远只能看到文件里最旧的那 500 行 ——
 * 用户因此以为新日志丢失了。后端现已改为「最新优先 + 滑动窗口」分页。</p>
 */
export function useLogsPage() {
  const PAGE_LINES = 12
  const LOAD_STEP = 12
  /**
   * 搜索模式每页条数。
   *
   * <p>为什么从 500 降下来：后端 /logs/search 已改为「最新优先 + 滑动窗口」分页，
   * page=1 返回的就是最新的一页；前端只要在滚动到顶部时递增 page 即可翻到更早的日志。
   * 用较小的页大小可以让首屏更快，也避免一次渲染 500 行 DOM 造成卡顿。</p>
   */
  const SEARCH_PAGE_SIZE = 200

  const mode = ref<'tail' | 'search'>('tail')
  const availableDates = ref<string[]>([])
  const searchDate = ref('')
  const total = ref(0)
  const loading = ref(false)
  const lines = ref<LogLineItem[]>([])
  const hasMore = ref(false)
  /** tail 模式已加载的行数，作为「加载更早」时的 skip 值 */
  const tailLoaded = ref(0)
  /** 搜索模式当前页码（滚动到顶部时 +1 向更早翻页） */
  const searchPage = ref(1)
  /** 搜索模式下「加载更早」复用同一次查询条件 */
  let lastQuery: { keyword?: string; level?: string; date?: string } = {}

  /** 行 id 自增，保证 v-for key 稳定 */
  let seq = 0

  /** 纯文本行 → 组件行模型（tail 无行号，搜索模式带后端行号） */
  function toLines(source: string[]): LogLineItem[] {
    return source.map(text => ({ id: `log-${seq++}`, text }))
  }

  /** 拉取有日志的日期列表（失败不阻断页面，仅清空下拉） */
  async function loadDates() {
    try {
      availableDates.value = await getLogDates()
    } catch (err) {
      availableDates.value = []
      toast.error(readErrorMessage(err, '加载日志日期失败'))
    }
  }

  /** 读取最新日志（tail 模式，重置游标） */
  async function loadLatest() {
    loading.value = true
    try {
      const latest = await tailLogs(PAGE_LINES, 0)
      tailLoaded.value = latest.length
      lines.value = toLines(latest)
      // 返回不足一页说明已到文件开头，没有更早的日志了
      hasMore.value = latest.length >= PAGE_LINES
    } catch (err) {
      lines.value = []
      tailLoaded.value = 0
      hasMore.value = false
      toast.error(readErrorMessage(err, '读取最新日志失败'))
    } finally {
      loading.value = false
    }
  }

  /** 刷新：回到实时模式并重新拉取最新日志 */
  function refresh() {
    mode.value = 'tail'
    searchDate.value = ''
    total.value = 0
    void loadLatest()
  }

  /** 搜索：走后端 /logs/search，保留后端返回的真实行号与来源文件 */
  async function search(query: LogSearchQuery) {
    mode.value = 'search'
    searchDate.value = query.date || ''
    lastQuery = { keyword: query.keyword, level: query.level, date: query.date }
    searchPage.value = 1
    loading.value = true
    try {
      const result = await searchLogs({
        keyword: query.keyword,
        level: query.level,
        date: query.date,
        page: 1,
        size: SEARCH_PAGE_SIZE
      })
      lines.value = result.lines.map(line => ({
        id: `log-${seq++}`,
        text: line.content,
        lineNumber: line.lineNumber,
        fileName: line.fileName
      }))
      total.value = result.total
      // 后端已改为「最新优先」，page=1 是最新一页；还有更早的才允许继续加载
      hasMore.value = result.lines.length >= SEARCH_PAGE_SIZE
    } catch (err) {
      lines.value = []
      total.value = 0
      hasMore.value = false
      toast.error(readErrorMessage(err, '搜索日志失败'))
    } finally {
      loading.value = false
    }
  }

  /** 从搜索结果切回实时视图：重新拉最新 tail，避免停留在旧快照 */
  function switchTail() {
    mode.value = 'tail'
    searchDate.value = ''
    total.value = 0
    void loadLatest()
  }

  /**
   * 加载更早的日志。两种模式共用同一个入口：
   *
   * - tail 模式：按 skip=已加载行数 从文件末尾继续往前读（tailLogs）；
   * - search 模式：page+1 向后端要更早的一页（后端已改为「最新优先」分页）。
   */
  async function loadMore() {
    if (!hasMore.value || loading.value) return
    loading.value = true
    try {
      if (mode.value === 'search') {
        const nextPage = searchPage.value + 1
        const result = await searchLogs({
          keyword: lastQuery.keyword,
          level: lastQuery.level,
          date: lastQuery.date,
          page: nextPage,
          size: SEARCH_PAGE_SIZE
        })
        if (!result.lines.length) {
          hasMore.value = false
          return
        }
        searchPage.value = nextPage
        lines.value = [
          ...result.lines.map(line => ({
            id: `log-${seq++}`,
            text: line.content,
            lineNumber: line.lineNumber,
            fileName: line.fileName
          })),
          ...lines.value
        ]
        total.value = result.total
        hasMore.value = result.lines.length >= SEARCH_PAGE_SIZE
        return
      }

      const older = await tailLogs(LOAD_STEP, tailLoaded.value)
      if (!older.length) {
        hasMore.value = false
        return
      }
      tailLoaded.value += older.length
      lines.value = [...toLines(older), ...lines.value]
      hasMore.value = older.length >= LOAD_STEP
    } catch (err) {
      toast.error(readErrorMessage(err, '加载更早日志失败'))
    } finally {
      loading.value = false
    }
  }

  function copyLine(text: string) {
    // 复制动作已在组件内完成；如需埋点或全局提示在此处理
    console.log('copy log line', text.slice(0, 60))
  }

  /** 触发浏览器下载（带 BOM，避免 Windows 记事本中文乱码） */
  function downloadText(content: string, fileName: string) {
    const blob = new Blob(['\uFEFF' + content], { type: 'text/plain;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = fileName
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  }

  /** 导出当前视图（前端拼接已加载行） */
  function exportView() {
    const current = lines.value
    if (!current.length) {
      toast.warning('当前没有可导出的日志行')
      return
    }
    const prefix = mode.value === 'tail' ? 'runtime' : 'search'
    downloadText(current.map(line => line.text).join('\n'), `codecraft-${prefix}-logs.log`)
    toast.success(`已导出当前视图 ${current.length} 行`)
  }

  /** 导出指定日期的完整日志（后端拼接归档文件 + 活跃文件） */
  async function exportFile() {
    try {
      const result = await exportLogFile(searchDate.value || undefined)
      if (!result.content) {
        toast.warning('该日期没有日志内容')
        return
      }
      const header =
        `# CodeCraft 运行日志导出\n` +
        `# 日期：${result.date}\n` +
        `# 文件：${(result.fileNames || []).join(', ') || '-'}\n` +
        `# 行数：${result.lineCount}　字符数：${result.charCount}\n\n`
      downloadText(header + result.content, `codecraft-${result.date || 'latest'}.log`)
      toast.success(`已导出 ${result.date} 完整日志（${result.lineCount} 行）`)
    } catch (err) {
      toast.error(readErrorMessage(err, '导出日志失败'))
    }
  }

  return {
    mode,
    availableDates,
    searchDate,
    total,
    loading,
    lines,
    hasMore,
    loadDates,
    loadLatest,
    refresh,
    search,
    switchTail,
    loadMore,
    copyLine,
    exportView,
    exportFile
  }
}
