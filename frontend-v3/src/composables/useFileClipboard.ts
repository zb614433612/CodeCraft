import { ref } from 'vue'
import type { FsAction, FsPayload } from '../api/project'
import { baseNameOf, parentDirOf } from '../utils/file-path'
import { toast } from '../utils/toast'

/**
 * 文件树的「复制 / 剪切 / 粘贴」（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p><b>边界</b>：只管「剪贴板状态 + 三种粘贴语义」，不管菜单包装（doCopy/doCut/doPaste
 * 需要 menu 状态，留在组件）、也不管系统剪贴板读取（桌面端集成，留在组件）。</p>
 *
 * <p><b>目标目录规则（与组件原实现逐字一致）</b>：
 * · 目标是目录 → 放进目录；
 * · 目标是文件 → 放进它所在的目录（用户在某个文件上按 Ctrl+V，期待的是「放到这个文件旁边」）。</p>
 */
export interface FileTreeRowLike {
  path: string
  name: string
  directory: boolean
}

export interface UseFileClipboardOptions {
  /** 单次操作便利封装：执行 + 成功提示 + 刷新树（组件内的 runFs） */
  runFs: (action: FsAction, payload: Omit<FsPayload, 'root'>, okText: string) => Promise<boolean>
  /**
   * 当前浏览根目录的 getter。
   *
   * <p>必须传 getter 而不是 ref 本身：本 composable 的调用点在组件前半段，
   * 而 `localRoot` 这个 const 定义在组件后半段——直接解构会撞上暂时性死区。</p>
   */
  root: () => string
}

export function useFileClipboard(options: UseFileClipboardOptions) {
  /** 剪贴板：记路径 + 是复制还是剪切 */
  const clipboard = ref<{ path: string; name: string; cut: boolean } | null>(null)

  /** 复制一个节点（菜单与 Ctrl+C 共用） */
  function copyRow(row: FileTreeRowLike) {
    clipboard.value = { path: row.path, name: row.name, cut: false }
    toast.success('已复制', { description: `${row.name}（Ctrl+V 或右键「粘贴到此处」）` })
  }

  /** 剪切一个节点（菜单与 Ctrl+X 共用） */
  function cutRow(row: FileTreeRowLike) {
    clipboard.value = { path: row.path, name: row.name, cut: true }
    toast.success('已剪切', { description: `${row.name}（Ctrl+V 或右键「粘贴到此处」）` })
  }

  /** 把剪贴板内容粘贴到目标节点 */
  async function pasteInto(row: FileTreeRowLike) {
    const clip = clipboard.value
    if (!clip) {
      toast.error('剪贴板为空', { description: '先用 Ctrl+C 或右键「复制」选一个文件' })
      return
    }
    const targetDir = row.directory ? row.path : parentDirOf(row.path)
    const targetName = row.directory ? row.name : baseNameOf(targetDir)
    if (clip.cut) {
      const ok = await options.runFs('move', { source: clip.path, targetDir }, `已移动到 ${targetName}`)
      if (ok) clipboard.value = null
    } else {
      await options.runFs('copy', { source: clip.path, targetDir }, `已复制到 ${targetName}`)
    }
  }

  /**
   * 粘贴到「当前根目录」。
   *
   * <p><b>补的是哪一块</b>：右键菜单的「粘贴」必须依托某一行，而根目录本身不是一行——
   * 用户复制/剪切一个文件后想粘到项目根下，此前根本没有入口，只能先随便粘到某个子目录、
   * 或者先建一个子目录再粘进去。工具栏这个按钮把这个缺口补上。</p>
   */
  async function pasteToRoot() {
    const root = options.root()
    if (!root) {
      toast.error('当前没有打开的工作目录')
      return
    }
    await pasteInto({
      path: root,
      name: baseNameOf(root) || root,
      directory: true
    })
  }

  return { clipboard, copyRow, cutRow, pasteInto, pasteToRoot }
}
