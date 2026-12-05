import { ref } from 'vue'
import { fetchDataStats, exportSystemData, importSystemData, resetAllData } from '../api/system'
import { clearLocalAppData } from '../utils/update'
import type { DataImportResult } from '../utils/data-transfer'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 数据管理页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第四批）。
 *
 * <p><b>行为不变</b>：导出直接触发浏览器下载并记录「最近导出」时间、导入后刷新统计、
 * 重置时同步清理本机升级备份（桌面端）并清空导入结果，全部与拆前一致。</p>
 */
export function useDataPage() {
  const stats = ref<Record<string, number>>({})
  const exporting = ref(false)
  const importing = ref(false)
  const importResult = ref<DataImportResult | null>(null)
  const resetting = ref(false)
  /** 「最近导出」由前端记录，接口不返回 */
  const lastExportAt = ref('')

  async function load() {
    try {
      stats.value = await fetchDataStats()
    } catch (err) {
      toast.error(readErrorMessage(err, '读取数据统计失败'))
    }
  }

  function refresh() {
    void load()
  }

  /* ---------- 导出备份 ---------- */
  async function exportData(types: string[]) {
    if (!types.length || exporting.value) return
    exporting.value = true
    try {
      const { blob, filename } = await exportSystemData(types)
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = filename
      document.body.appendChild(a)
      a.click()
      document.body.removeChild(a)
      window.setTimeout(() => URL.revokeObjectURL(url), 1000)
      const now = new Date()
      const p = (n: number) => String(n).padStart(2, '0')
      lastExportAt.value =
        now.getFullYear() + '-' + p(now.getMonth() + 1) + '-' + p(now.getDate()) + ' ' +
        p(now.getHours()) + ':' + p(now.getMinutes()) + ':' + p(now.getSeconds())
      toast.success('已导出备份', { description: filename })
    } catch (err) {
      toast.error(readErrorMessage(err, '导出备份失败'))
    } finally {
      exporting.value = false
    }
  }

  /* ---------- 导入备份 ---------- */
  async function importFile(file: File) {
    if (!file || importing.value) return
    importing.value = true
    importResult.value = null
    try {
      const res = await importSystemData(file)
      importResult.value = res.data ?? null
      if (importResult.value) {
        const r = importResult.value
        toast.success('导入完成：新增 ' + r.inserted + ' 行，更新 ' + r.updated + ' 行')
      }
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '导入备份失败'))
    } finally {
      importing.value = false
    }
  }

  function clearImport() {
    importResult.value = null
  }

  /* ---------- 重置所有数据 ---------- */
  async function reset() {
    if (resetting.value) return
    resetting.value = true
    try {
      await resetAllData()
      // 桌面端：清掉升级前备份（内含数据库副本）与已下载安装包，让「清空」是彻底清空
      // 浏览器环境 clearLocalAppData() 直接返回 null，不会报错也不会有副作用
      const cleaned = await clearLocalAppData()
      importResult.value = null
      lastExportAt.value = ''
      await load()
      toast.success('已重置全部数据并恢复出厂状态', {
        description: cleaned?.removed?.length ? `同时清理本机：${cleaned.removed.join('、')}` : undefined
      })
    } catch (err) {
      toast.error(readErrorMessage(err, '重置数据失败'))
    } finally {
      resetting.value = false
    }
  }

  return { stats, exporting, importing, importResult, resetting, lastExportAt, load, refresh, exportData, importFile, clearImport, reset }
}
