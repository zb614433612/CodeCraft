import { ref } from 'vue'
import type { DirectoryEntry } from '../api/project'
import { baseNameOf } from '../utils/file-path'
import { resolveCompactChain } from '../utils/dir-compact'

/**
 * 文件树的「扁平行 + 展开集合 + 重建」（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p>树采用「扁平渲染 + 展开集合」而非递归组件：SFC 递归自身要写 name，
 * 扁平化后行高、缩进、键盘可达都更好控制。本 composable 负责把「目录树」摊平成
 * 「按当前展开状态排列的行列表」，渲染层只负责画。</p>
 *
 * <p><b>三个必须原样保留的机制</b>：</p>
 * <ol>
 *   <li><b>同层并行探测</b>：单链压缩要预取子目录，串行 await 会把「十几个子目录」
 *       放大成十几倍等待；预算按目录个数计（不是列表下标），一堆文件不该占掉探测名额；</li>
 *   <li><b>重建序号</b>：快速连续点开多个目录会有多次 rebuild 并发，不设序号会出现
 *       「后发起的先完成、先发起的后完成」，旧结果覆盖新结果 → 少展开一层；</li>
 *   <li><b>根目录也占一行</b>（level 0）：用户需要一个「整个项目」的锚点，
 *       折叠它整棵树收成一行，右键它能对项目根新建 / 粘贴。</li>
 * </ol>
 */
export interface TreeRow extends DirectoryEntry {
  level: number
  expanded: boolean
}

export interface UseFileTreeOptions {
  /** 当前浏览根目录的 getter */
  root: () => string
  /** 目录内容读取（由 useDirCache 提供，自带缓存） */
  loadChildren: (path: string) => Promise<DirectoryEntry[]>
}

/** 单层超过这么多目录只探测前 N 个，避免一次打几百个请求 */
const COMPACT_MAX_ENTRIES = 60

export function useFileTree(options: UseFileTreeOptions) {
  const rows = ref<TreeRow[]>([])
  const loading = ref(false)
  const error = ref('')
  /** 当前展开的目录路径集合 */
  const expanded = ref(new Set<string>())

  /** 单链压缩结果缓存：key = 起始目录路径 */
  const compactCache = new Map<string, { node: DirectoryEntry; label: string }>()

  /**
   * rebuild 序号：只应用最后一次 rebuild 的结果，过期结果直接丢弃。
   * 详见上方「重建序号」说明。
   */
  let rebuildSeq = 0

  /** 从 entry 一路向下合并「独占子目录」，返回末端节点与显示名（合并规则见 utils/dir-compact） */
  async function resolveCompact(entry: DirectoryEntry): Promise<{ node: DirectoryEntry; label: string }> {
    if (!entry.directory) return { node: entry, label: entry.name }
    const cached = compactCache.get(entry.path)
    if (cached) return cached
    const result = await resolveCompactChain(entry, options.loadChildren)
    compactCache.set(entry.path, result)
    return result
  }

  /** 按当前展开集合重建扁平行列表 */
  async function rebuild() {
    const rootPath = options.root()
    if (!rootPath) {
      rows.value = []
      return
    }
    const seq = ++rebuildSeq
    loading.value = true
    error.value = ''
    try {
      const out: TreeRow[] = []

      /*
       * 根目录本身也占一行（level 0），与 IDEA / VSCode 的项目树一致。
       * 用户需要一个「整个项目」的锚点：
       *   · 折叠它 → 整棵树收成一行，视觉上明确「当前在看哪个项目」；
       *   · 右键它 → 对项目根新建 / 粘贴（右键菜单的新建项只对目录行显示，根行天然满足）；
       *   · 它在 expanded 集合里，所以和普通目录共用同一套展开逻辑。
       * 子项从 level 1 起，缩进自然多一层。
       */
      const rootExpanded = expanded.value.has(rootPath)
      out.push({
        path: rootPath,
        name: baseNameOf(rootPath) || rootPath,
        directory: true,
        level: 0,
        expanded: rootExpanded
      })

      const walk = async (path: string, level: number) => {
        const list = await options.loadChildren(path)
        /*
         * 同层并行探测压缩链：串行 await 会把「十几个子目录」放大成十几倍等待。
         * 预算按「目录个数」计（不是列表下标）：前面一堆文件不该占掉目录的探测名额。
         */
        let probeBudget = COMPACT_MAX_ENTRIES
        const metas = await Promise.all(
          list.map(entry => {
            if (!entry.directory || probeBudget <= 0) {
              return Promise.resolve({ node: entry, label: entry.name })
            }
            probeBudget -= 1
            return resolveCompact(entry)
          })
        )
        for (const meta of metas) {
          const rowPath = meta.node.path
          const isExpanded = meta.node.directory && expanded.value.has(rowPath)
          out.push({ ...meta.node, name: meta.label, level, expanded: isExpanded })
          if (isExpanded) await walk(rowPath, level + 1)
        }
      }
      // 根折叠时不加载子项：省一次目录请求，也避免折叠态下混进不可见的行
      if (rootExpanded) await walk(rootPath, 1)
      // 过期结果直接丢弃：rows 只由最后一次 rebuild 写入
      if (seq !== rebuildSeq) return
      rows.value = out
    } catch (err) {
      if (seq !== rebuildSeq) return
      error.value = err instanceof Error ? err.message : '读取目录失败'
    } finally {
      if (seq === rebuildSeq) loading.value = false
    }
  }

  /** 清空单链压缩缓存（目录内容变了：新建 / 删除 / 重命名 / 换根） */
  function clearCompactCache() {
    compactCache.clear()
  }

  return { rows, loading, error, expanded, rebuild, clearCompactCache }
}
