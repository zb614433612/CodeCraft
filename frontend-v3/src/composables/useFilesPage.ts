import { ref } from 'vue'
import {
  listFileAssetsPaged,
  uploadFileAsset,
  renameFileAsset,
  deleteFileAsset,
  getFilePreviewBlobUrl,
  invalidatePreviewCache,
  formatAssetSize,
  listCloudFiles,
  deleteCloudFile,
  type FileAssetData,
  type CloudFileListData
} from '../api/file-asset'
import type { FileItem } from '../components/FileRow.vue'
import type { CloudFileListModel } from '../components/CloudFilesDrawer.vue'
import { confirm, confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { normalizeTimeText } from '../utils/time-text'
import { toast } from '../utils/toast'

/**
 * 文件管理页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第三批）。
 *
 * <p><b>唯一外部依赖</b>：providerCode（聊天页选择的 Provider，用于上传目标与
 * 「云端文件」账号级视图）。它属于全局状态，由 App.vue 以 getter 注入。</p>
 *
 * <p><b>行为不变</b>：分页越界自动回退末页、搜索 300ms 防抖、上传逐文件循环且
 * 失败不中断、云端清单必须明确 Provider（不猜）、清理「仅云端」需二次确认。</p>
 */
export interface UseFilesPageOptions {
  /** 当前选择的 Provider code（空串=未选择，上传走本地存储、云端视图拒绝加载） */
  providerCode: () => string
}

export function useFilesPage(options: UseFilesPageOptions) {
  const { providerCode } = options

  /** 每页条数：与后端 /page 默认值一致（pageSize 上限 200） */
  const PAGE_SIZE = 20

  const files = ref<FileItem[]>([])
  const total = ref(0)
  const totalSize = ref(0)
  const page = ref(1)
  const pageSize = ref(PAGE_SIZE)
  const keyword = ref('')
  const storageFilter = ref<'all' | 'cloud' | 'local'>('all')
  const statusFilter = ref<'all' | 'active' | 'deleted' | 'orphan'>('all')
  const loading = ref(false)
  const error = ref('')

  /** 云端文件清单（服务端要拉 Provider 全量清单，可能较慢，故按需加载） */
  const cloud = ref<CloudFileListModel | null>(null)
  const cloudLoading = ref(false)

  /** 图片预览地址：preview 接口需鉴权头，用 fetch + blob 生成（api 层已按 id 缓存） */
  const previewSrc = ref('')

  /** 后端 FileAssetVO → 列表行（时间压成本地可读格式） */
  function toRow(vo: FileAssetData): FileItem {
    return {
      id: vo.id,
      fileId: vo.fileId ?? undefined,
      filename: vo.filename,
      displayName: vo.displayName,
      mimeType: vo.mimeType,
      storageType: vo.storageType,
      size: vo.size,
      source: vo.source,
      status: vo.status,
      providerCode: vo.providerCode ?? undefined,
      createdAt: normalizeTimeText(vo.createdAt),
      previewUrl: vo.previewUrl,
      references: vo.references
    }
  }

  /**
   * 拉取当前页文件（筛选与分页全部交给后端）。
   *
   * <p>total / totalSize 是后端在**同一筛选条件下**的全量统计，不受分页影响；
   * 「云端 / 本地 / 孤儿」三项后端没有全量口径，列表页按当前页统计并标注「本页」。</p>
   */
  async function load() {
    loading.value = true
    error.value = ''
    try {
      const res = await listFileAssetsPaged({
        page: page.value,
        pageSize: pageSize.value,
        order: 'desc',
        keyword: keyword.value.trim() || undefined,
        status: statusFilter.value === 'all' ? undefined : statusFilter.value,
        storageType: storageFilter.value === 'all' ? undefined : storageFilter.value,
        withRefs: true
      })
      const p = res.data
      files.value = (p?.records || []).map(toRow)
      total.value = Number(p?.total) || 0
      totalSize.value = Number(p?.totalSize) || 0
      // 删除末页最后一条后页码可能越界：回退到最后一页重查（只回退一次，避免死循环）
      if (!files.value.length && page.value > 1 && total.value > 0) {
        const lastPage = Math.max(1, Math.ceil(total.value / pageSize.value))
        if (lastPage < page.value) {
          page.value = lastPage
          await load()
        }
      }
    } catch (err) {
      files.value = []
      total.value = 0
      totalSize.value = 0
      error.value = readErrorMessage(err, '请确认后端服务已启动（端口 8084）')
    } finally {
      loading.value = false
    }
  }

  /** 搜索：300ms 防抖后回第一页重查（避免逐字符打接口） */
  let keywordTimer: number | undefined
  function search(kw: string) {
    keyword.value = kw
    page.value = 1
    if (keywordTimer) window.clearTimeout(keywordTimer)
    keywordTimer = window.setTimeout(() => {
      void load()
    }, 300)
  }

  function pageChange(next: number) {
    if (next < 1 || next === page.value) return
    page.value = next
    void load()
  }

  function filterChange(payload: {
    storageType: 'all' | 'cloud' | 'local'
    status: 'all' | 'active' | 'deleted' | 'orphan'
  }) {
    storageFilter.value = payload.storageType
    statusFilter.value = payload.status
    page.value = 1
    void load()
  }

  /**
   * 上传文件（后端为单文件接口，故按文件循环调用）。
   *
   * <p>uploadFileAsset 用原生 fetch（大文件可能超过通用 15s 超时），且返回值不抛异常，
   * 需自己判断 code !== 200；逐个失败不影响其余文件，最后统一汇报。</p>
   */
  async function upload(list: File[]) {
    if (!list.length) return
    const errors: string[] = []
    let ok = 0
    for (const file of list) {
      try {
        const res = await uploadFileAsset(file, {
          source: 'upload',
          // 只传「确定的 Provider」，未选择则走本地存储（不猜、不上传别家云端）
          providerCode: providerCode() || undefined
        })
        if (res.code === 200) ok += 1
        else errors.push(`${file.name}：${res.message || '上传失败'}`)
      } catch (err) {
        errors.push(`${file.name}：${readErrorMessage(err, '上传失败')}`)
      }
    }
    if (ok) toast.success(`已上传 ${ok} 个文件`)
    if (errors.length) toast.error(`${errors.length} 个文件上传失败`, { description: errors[0] })
    page.value = 1
    await load()
  }

  /** 打开详情抽屉时按需加载预览（仅图片有本地副本可预览；api 层按 id 缓存 objectURL） */
  async function open(file: FileItem) {
    previewSrc.value = ''
    if (!(file.mimeType || '').startsWith('image/')) return
    try {
      previewSrc.value = await getFilePreviewBlobUrl(Number(file.id))
    } catch (err) {
      // 抽屉内有「预览不可用」占位，本地副本可能已被清理，这里只记录不打扰用户
      console.warn('加载文件预览失败:', readErrorMessage(err, '未知错误'))
    }
  }

  /** 重命名：空串表示恢复显示原始文件名（PATCH 只改本地 displayName） */
  async function rename(payload: { id: number | string; displayName: string }) {
    try {
      await renameFileAsset(Number(payload.id), payload.displayName)
      toast.success(payload.displayName ? '已重命名' : '已恢复原始文件名')
      await load()
    } catch (err) {
      toast.error('重命名失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  async function remove(id: number | string) {
    const target = files.value.find(f => String(f.id) === String(id))
    const label = target?.displayName || target?.filename
    if (
      !(await confirmDelete('文件', label, {
        hint: '将同时清理云端文件（404 视为已删除）、引用记录与本地副本，此操作不可撤销。'
      }))
    ) {
      return
    }
    try {
      await deleteFileAsset(Number(id))
      invalidatePreviewCache(Number(id))
      previewSrc.value = ''
      toast.success('文件已删除')
      await load()
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 拉取云端文件清单（账号级；与本地记录比对标注「已登记 / 仅云端」） */
  async function loadCloud() {
    /*
      云端文件是「账号级视图」：必须明确要看哪一家 Provider 的账号 —— **不能猜**。
      后端已移除 getFirstProviderCode 兜底（那个兜底会取 id 最小的 Provider），
      猜错就会把别家平台的文件当成自己的列出来，甚至删到别家平台的文件。
    */
    const code = providerCode()
    if (!code) {
      cloud.value = null
      toast.info('请先选择 Provider', {
        description: '云端文件列表属于账号级视图，需先确定查看哪一家 Provider 的云端文件'
      })
      return
    }
    cloudLoading.value = true
    try {
      const res = await listCloudFiles(code)
      const data = res.data as CloudFileListData | null
      cloud.value = data
        ? {
            providerCode: data.providerCode,
            total: data.total,
            linkedCount: data.linkedCount,
            cloudOnlyCount: data.cloudOnlyCount,
            cloudOnlySize: data.cloudOnlySize,
            truncated: data.truncated,
            files: (data.files || []).map(f => ({
              fileId: f.fileId,
              filename: f.filename,
              bytes: f.bytes ?? undefined,
              createdAtEpoch: f.createdAtEpoch ?? undefined,
              expiresAtEpoch: f.expiresAtEpoch ?? undefined,
              linked: f.linked,
              linkedAssetId: f.linkedAssetId ?? undefined,
              linkedDisplayName: f.linkedDisplayName ?? undefined,
              linkedStatus: f.linkedStatus ?? undefined
            }))
          }
        : null
    } catch (err) {
      cloud.value = null
      toast.error('云端文件查询失败', { description: readErrorMessage(err, '请稍后重试') })
    } finally {
      cloudLoading.value = false
    }
  }

  /** 删除云端文件（幂等：404 视为已删除；已登记的本地记录由后端联动清理） */
  async function deleteCloud(fileId?: string) {
    if (!fileId) return
    const target = (cloud.value?.files || []).find(f => f.fileId === fileId)
    if (
      !(await confirmDelete('云端文件', target?.filename, {
        hint: '仅删除云端存储对象；已登记到本地文件库的记录会由后端联动清理。此操作不可撤销。'
      }))
    ) {
      return
    }
    try {
      await deleteCloudFile(fileId, cloud.value?.providerCode)
      if (target?.linkedAssetId != null) {
        invalidatePreviewCache(Number(target.linkedAssetId))
      }
      toast.success('云端文件已删除')
      await Promise.all([loadCloud(), load()])
    } catch (err) {
      toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
    }
  }

  /** 清理全部「仅云端」文件（后端无批量接口，逐条删除后统一刷新） */
  async function purgeCloud() {
    const purgeList = (cloud.value?.files || []).filter(f => !f.linked)
    if (!purgeList.length) {
      toast.info('没有需要清理的云端文件')
      return
    }
    const totalBytes = purgeList.reduce((sum, f) => sum + (Number(f.bytes) || 0), 0)
    const ok = await confirm({
      title: `清理 ${purgeList.length} 个仅云端文件`,
      content: `这些文件本地无记录（重装或清理数据后的残留），合计约 ${formatAssetSize(totalBytes)}。\n将逐个删除云端对象，此操作不可撤销。`,
      okText: '清理',
      type: 'danger'
    })
    if (!ok) return

    cloudLoading.value = true
    let done = 0
    const errors: string[] = []
    for (const f of purgeList) {
      // CloudFileItem.fileId 为可选（组件类型定义放宽），缺失的直接跳过
      const remoteId = f.fileId
      if (!remoteId) continue
      try {
        await deleteCloudFile(remoteId, cloud.value?.providerCode)
        done += 1
      } catch (err) {
        errors.push(`${f.filename}：${readErrorMessage(err, '删除失败')}`)
      }
    }
    cloudLoading.value = false
    if (done) toast.success(`已清理 ${done} 个云端文件`)
    if (errors.length) toast.error(`${errors.length} 个文件删除失败`, { description: errors[0] })
    await Promise.all([loadCloud(), load()])
  }

  async function refreshCloud() {
    await loadCloud()
  }

  return {
    files,
    total,
    totalSize,
    page,
    pageSize,
    keyword,
    storageFilter,
    statusFilter,
    loading,
    error,
    cloud,
    cloudLoading,
    previewSrc,
    load,
    search,
    pageChange,
    filterChange,
    upload,
    open,
    rename,
    remove,
    loadCloud,
    deleteCloud,
    purgeCloud,
    refreshCloud
  }
}
