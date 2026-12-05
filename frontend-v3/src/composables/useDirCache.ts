import type { DirectoryEntry } from '../api/project'

/**
 * 文件树的目录内容缓存（从 ProjectFileTree 拆出，2026-12-05，P1-12 步骤 2）。
 *
 * <p><b>为什么单独一层</b>：树是懒加载的（点开一层拉一层），同一次会话里
 * 折叠再展开、单链压缩探测、搜索结果定位都会反复读同一批目录——
 * 缓存命中率很高，且「什么时候必须失效」是独立于渲染的规则：
 * · 刷新（新建 / 删除 / 重命名后）：目录内容变了，必须清空；
 * · 换根目录：整棵树换了，必须清空；
 * · 切换 Agent（props.root 变化）：同换根目录。</p>
 *
 * <p>这三处失效点漏一个，就会出现「新建了文件但树里看不到」。抽成本层后，
 * 失效入口只剩一个 {@link clearDirCache}，调用点不会散落在各处。</p>
 */
export function useDirCache(fetcher: (path: string) => Promise<DirectoryEntry[]>) {
  /** 目录内容缓存：key = 目录绝对路径 */
  const cache = new Map<string, DirectoryEntry[]>()

  /** 目录内容：命中缓存直接返回，否则请求一次并写入缓存 */
  async function loadChildren(path: string): Promise<DirectoryEntry[]> {
    const cached = cache.get(path)
    if (cached) return cached
    const list = await fetcher(path)
    cache.set(path, list)
    return list
  }

  /** 清空缓存（刷新 / 换根目录 / 切换 Agent 时调用） */
  function clearDirCache() {
    cache.clear()
  }

  return { loadChildren, clearDirCache }
}
