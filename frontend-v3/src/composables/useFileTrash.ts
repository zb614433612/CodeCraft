import { ref } from 'vue'
import type { FsAction, FsPayload } from '../api/project'
import { toast } from '../utils/toast'

/**
 * 文件树的「删除 → 撤销栈」（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p><b>为什么先拆这块</b>：剪贴板 / 树加载 / 编辑器三块都与组件状态深耦合，
 * 只有「撤销栈」依赖最少（执行器 + 刷新 + 焦点三个注入），是最安全的起点。</p>
 *
 * <p><b>撤销栈的设计约束（原样保留）</b>：
 * · 用栈而不是只记最后一个 —— 用户删错三个文件会连按三次 Ctrl+Z；
 * · 只放内存 —— 删除本身已落盘到 .codecraft/trash/，关掉面板栈清空但文件仍在回收站；
 * · 上限 20 —— 够覆盖「手滑连删几个」，又不至于无限涨。</p>
 */
export interface UseFileTrashOptions {
  /** 执行一次文件操作（不弹提示、不刷新树，与组件内 execFs 同签名） */
  execFs: (
    action: FsAction,
    payload: Omit<FsPayload, 'root'>
  ) => Promise<{ ok: boolean; error?: string; data?: Record<string, string> | null }>
  /** 刷新树 */
  refresh: (keepExpanded?: boolean) => void
  /** 把焦点交还文件树（连续 Ctrl+Z 时第二次 keydown 才不会丢） */
  focusTree: () => void
}

export function useFileTrash(options: UseFileTrashOptions) {
  /** 撤销栈上限：够覆盖「手滑连删几个」的场景，又不至于无限涨 */
  const MAX_UNDO = 20

  /** 撤销栈：本次打开面板后删除过的条目（trashId 是后端回收站的钥匙） */
  const undoStack = ref<Array<{ trashId: string; name: string; path: string }>>([])

  /** 记一条删除（doDelete 成功且后端返回 trashId 时调用） */
  function pushDeleted(entry: { trashId: string; name: string; path: string }) {
    undoStack.value.push(entry)
    if (undoStack.value.length > MAX_UNDO) undoStack.value.shift()
  }

  /**
   * 撤销最近一次删除（Ctrl+Z）。
   *
   * <p>从栈顶取一条，让后端把它从 .codecraft/trash/ 搬回原路径。
   * 恢复失败时把条目塞回栈里——失败通常是「原位置已被别的文件占用」，
   * 用户腾出位置后应该还能再试一次。</p>
   */
  async function undoDelete() {
    const top = undoStack.value.pop()
    if (!top) {
      toast.error('没有可撤销的删除', { description: '只能撤销本次打开文件面板之后的删除' })
      return
    }
    const res = await options.execFs('restore', { trashId: top.trashId })
    if (!res.ok) {
      undoStack.value.push(top)
      toast.error('撤销失败', { description: res.error })
      return
    }
    options.refresh()
    toast.success(`已恢复：${top.name}`)
    // 保持焦点在树上：用户连续按 Ctrl+Z 撤销多个时，第二次的 keydown 才不会丢
    options.focusTree()
  }

  return { undoStack, pushDeleted, undoDelete }
}
