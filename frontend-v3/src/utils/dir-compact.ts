/**
 * 单链目录压缩（对应 IDEA / VS Code 的 compact folders）。
 * ----------------------------------------------------------------------------
 * 规则：一个目录如果「只有一个子项，且子项也是目录」，就并成一行
 * （`com` + `example` + `agentdeepseek` → `com/example/agentdeepseek`）。
 * 有兄弟、有文件、空目录时立即停止合并 —— 有内容的地方必须让用户自己决定展开。
 *
 * <p>2026-12-05 从 ProjectFileTree 上收：这块是纯算法（输入目录、输出「末端节点 + 显示名」），
 * 原实现与缓存、请求、组件状态焊在一起，无法单测。现在探测回调由调用方注入，
 * 本函数只管「合并规则 + 深度上限」。</p>
 *
 * <p><b>两个保护（原样保留）</b>：</p>
 * <ol>
 *   <li>深度上限：超深链（node_modules 那种）最多合 6 段，避免一行吃掉整屏；</li>
 *   <li>读失败按当前层收手：压缩只是展示优化，不能因为一次请求失败把整棵树搞挂。</li>
 * </ol>
 *

 * <p><b>合并行的身份</b>取**链最深处**那个目录：展开、右键新建、拖拽落点都在最深层生效，
 * 与用户「我点的是 com/example/agentdeepseek」的直觉一致。</p>
 */

/** 超深链最多合并的段数 */
export const COMPACT_MAX_DEPTH = 6

/** 参与压缩的最小节点形状（与 api/project 的 DirectoryEntry 结构兼容） */
export interface CompactableEntry {
  path: string
  name: string
  directory: boolean
}

export interface CompactResult<T extends CompactableEntry> {
  /** 链最深处那个节点（合并行的身份） */
  node: T
  /** 合并后的显示名（用 / 连接各段） */
  label: string
}

/**
 * 从 entry 一路向下合并「独占子目录」，返回末端节点与显示名。
 *
 * @param entry       起始目录
 * @param loadChildren 探测子项的回调（调用方负责缓存与请求）
 * @param maxDepth    深度上限，默认 {@link COMPACT_MAX_DEPTH}
 */
export async function resolveCompactChain<T extends CompactableEntry>(
  entry: T,
  loadChildren: (path: string) => Promise<T[]>,
  maxDepth = COMPACT_MAX_DEPTH
): Promise<CompactResult<T>> {
  if (!entry.directory) return { node: entry, label: entry.name }

  let current = entry
  const names = [entry.name]
  for (let i = 0; i < maxDepth; i++) {
    let children: T[]
    try {
      children = await loadChildren(current.path)
    } catch {
      // 读不到就按当前层收手：压缩只是展示优化，不能因为一次请求失败把整棵树搞挂
      break
    }
    if (children.length !== 1) break
    const only = children[0]
    if (!only.directory) break
    current = only
    names.push(only.name)
  }

  return { node: current, label: names.join('/') }
}
