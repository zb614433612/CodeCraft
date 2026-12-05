import { reactive, ref } from 'vue'
import { getUserList, createUser, updateUser, deleteUser, type UserItem as ApiUserItem } from '../api/user-admin'
import type { UserItem } from '../components/UserRow.vue'
import type { UserSavePayload } from '../components/UserEditDrawer.vue'
import { refreshProfile } from '../utils/session'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { normalizeTimeText } from '../utils/time-text'
import { toast } from '../utils/toast'

/**
 * 用户管理页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第四批）。
 *
 * <p><b>行为不变</b>：改自己时同步 store（侧栏与聊天气泡立即跟着变）、
 * 不能删除当前登录账号、后端 list 只支持 search 参数（角色/状态由视图本地过滤），
 * 全部与拆前一致。</p>
 *
 * <p><b>唯一外部依赖</b>：currentUserId（全局身份），用于「不能删自己」与「改自己同步」。</p>
 */
export interface UseUsersPageOptions {
  currentUserId: () => number | null
}

export function useUsersPage(options: UseUsersPageOptions) {
  const { currentUserId } = options

  const page = ref(1)
  const pageSize = ref(10)
  const total = ref(0)
  const users = ref<UserItem[]>([])
  const loading = ref(false)
  const error = ref('')
  const query = reactive({ keyword: '', role: '', status: '' })

  /** 后端 User → 行组件 UserItem（后端时间可能是 ISO，统一压成本地时间） */
  function toRow(user: ApiUserItem): UserItem {
    return {
      id: user.id,
      username: user.username,
      nickname: user.nickname || '',
      role: user.role,
      email: user.email || '',
      phone: user.phone || '',
      avatar: user.avatar || '',
      status: Number(user.status ?? 1),
      createTime: normalizeTimeText(user.createTime) ?? '',
      updateTime: normalizeTimeText(user.updateTime) ?? ''
    }
  }

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const res = await getUserList(page.value, pageSize.value, query.keyword)
      const p = res.data
      users.value = (p?.records ?? []).map(toRow)
      total.value = Number(p?.total ?? 0)
    } catch (err) {
      error.value = readErrorMessage(err, '加载用户列表失败')
    } finally {
      loading.value = false
    }
  }

  function search(keyword: string) {
    query.keyword = keyword
    page.value = 1
    void load()
  }

  function filterChange(payload: { role: string; status: string }) {
    query.role = payload.role
    query.status = payload.status
    // 后端 list 只提供 search 参数，角色 / 状态由视图对当前页本地过滤，无需重新请求
  }

  function pageChange(next: number) {
    page.value = next
    void load()
  }

  async function save(payload: UserSavePayload) {
    try {
      if (payload.id) {
        await updateUser({
          id: Number(payload.id),
          username: payload.username,
          nickname: payload.nickname,
          role: payload.role,
          status: payload.status,
          email: payload.email,
          phone: payload.phone,
          // 空串表示不修改（后端 Service 对空密码继承原值）
          password: payload.password,
          // 头像空串 = 清除（后端 updateUser 只在 avatar 为 null 时继承原值）
          avatar: payload.avatar
        })
        // 改的是自己 → 同步 store，侧栏与聊天气泡立即跟着变
        if (Number(payload.id) === currentUserId()) await refreshProfile()
        toast.success('已保存用户')
      } else {
        await createUser({
          username: payload.username,
          password: payload.password,
          nickname: payload.nickname,
          role: payload.role,
          email: payload.email,
          phone: payload.phone,
          avatar: payload.avatar
        })
        toast.success('已创建用户')
      }
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '保存用户失败'))
    }
  }

  async function remove(user: UserItem) {
    if (user.id === currentUserId()) {
      toast.warning('不能删除当前登录账号')
      return
    }
    if (!(await confirmDelete('用户', user.nickname || user.username))) return
    try {
      await deleteUser(user.id)
      toast.success('已删除用户')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '删除用户失败'))
    }
  }

  async function toggle(user: UserItem) {
    const nextStatus = user.status === 1 ? 0 : 1
    try {
      await updateUser({ id: user.id, status: nextStatus })
      toast.success(nextStatus === 0 ? '已停用该账号' : '已启用该账号')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '更新用户状态失败'))
    }
  }

  function refresh() {
    void load()
  }

  return { page, pageSize, total, users, loading, error, query, load, search, filterChange, pageChange, save, remove, toggle, refresh }
}
