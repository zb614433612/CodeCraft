import { fetchProjectSymbols } from '../api/project'

/**
 * 项目内「可跳转符号」的前端缓存。
 *
 * <p><b>解决什么问题</b>：编辑器按住 Ctrl 时会给候选词画虚线，此前是纯文本判断，
 * 导致 {@code String}、{@code List}、{@code HttpServletRequest} 这类 JDK / 三方库类型
 * 也画线 —— 后端索引里根本没有它们，点了跳不动。</p>
 *
 * <p><b>为什么只按项目缓存、不按文件区分</b>：同一个名字可能既是 A 文件的声明、
 * 又是 B 文件的调用（{@code LogController.getAvailableDates} 与
 * {@code logService.getAvailableDates()}）。按文件剔除名字会误伤调用处，
 * 所以「声明处不画线」交给编辑器按语法位置判断，这里只管「项目里有没有这个符号」。</p>
 */
const cache = new Map<string, Promise<Set<string>>>()

/**
 * 取某个项目的可跳转符号集合。
 *
 * @param root 项目根目录
 * @returns 符号集合；拉取失败时返回**空集合**（调用方据此退回「不过滤」，
 *          而不是把所有下划线都去掉 —— 那样等于功能失效）
 */
export function loadJumpSymbols(root: string): Promise<Set<string>> {
  if (!root) return Promise.resolve(new Set<string>())
  let pending = cache.get(root)
  if (!pending) {
    pending = fetchProjectSymbols(root)
      .then(res => {
        const set = new Set<string>()
        res.data?.types?.forEach(name => set.add(name))
        res.data?.methods?.forEach(name => set.add(name))
        return set
      })
      .catch(() => {
        // 失败就把缓存删掉，下次按 Ctrl 时重新尝试
        cache.delete(root)
        return new Set<string>()
      })
    cache.set(root, pending)
  }
  return pending
}
