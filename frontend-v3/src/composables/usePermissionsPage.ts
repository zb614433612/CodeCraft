import { reactive, ref } from 'vue'
import {
  getMenuTree,
  createMenu,
  updateMenu,
  deleteMenu,
  getRoleList,
  getRoleMenuIds,
  assignMenusToRole,
  createRole,
  updateRole
} from '../api/menu'
import type { MenuItem as PermMenuItem } from '../components/MenuRow.vue'
import type { MenuSavePayload } from '../components/MenuEditDrawer.vue'
import type { RoleItem, RoleSavePayload } from '../components/RoleEditDrawer.vue'
import { confirmDelete } from '../utils/confirm'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 菜单权限页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第五批）。
 *
 * <p><b>数据接缝</b>（/api/menu、/api/role，均需管理员）：
 * GET /menu/tree · POST /menu/create · PUT /menu/update · DELETE /menu/delete/{id}
 * GET /role/list · GET /role/menus/{roleId} · POST /role/assign-menus · POST /role/create · PUT /role/update</p>
 *
 * <p><b>为什么要预取所有角色的菜单</b>：角色数量很少（种子 2 个），进页面时一次性把所有
 * 角色的菜单预取进 roleMenus，切换角色时视图直接从 map 读，无需再发请求。</p>
 *
 * <p><b>行为不变</b>：菜单删除连带角色授权（二次确认提示）、角色 code 创建后不可改、
 * 授权保存是全量覆盖语义（本地同步缓存），全部与拆前一致。</p>
 */
export function usePermissionsPage() {
  const menus = ref<PermMenuItem[]>([])
  const roles = ref<RoleItem[]>([])
  /** 角色 id → 已分配 menuId 列表 */
  const roleMenus = reactive<Record<number, number[]>>({})
  const loading = ref(false)
  const error = ref('')

  async function load() {
    loading.value = true
    error.value = ''
    try {
      const [menuRes, roleRes] = await Promise.all([getMenuTree(), getRoleList()])
      menus.value = (menuRes.data ?? []) as unknown as PermMenuItem[]
      roles.value = (roleRes.data ?? []) as unknown as RoleItem[]

      const map: Record<number, number[]> = {}
      await Promise.all(
        roles.value.map(async role => {
          try {
            const res = await getRoleMenuIds(role.id)
            map[role.id] = (res.data ?? []).map(Number)
          } catch {
            map[role.id] = []
          }
        })
      )
      // reactive map 不支持整体替换，逐个 key 同步
      Object.keys(roleMenus).forEach(key => {
        delete roleMenus[Number(key)]
      })
      Object.entries(map).forEach(([roleId, ids]) => {
        roleMenus[Number(roleId)] = ids
      })
    } catch (err) {
      error.value = readErrorMessage(err, '加载菜单权限失败')
    } finally {
      loading.value = false
    }
  }

  async function saveMenu(payload: MenuSavePayload) {
    const body = {
      name: payload.name,
      path: payload.path,
      icon: payload.icon,
      permissionCode: payload.permissionCode,
      menuType: payload.menuType,
      parentId: payload.parentId ? Number(payload.parentId) : undefined,
      sortOrder: payload.sortOrder ? Number(payload.sortOrder) : 0,
      visible: payload.visible,
      status: payload.status
    }
    try {
      if (payload.id) {
        await updateMenu({ id: Number(payload.id), ...body })
        toast.success('已保存菜单')
      } else {
        await createMenu({ ...body })
        toast.success('已创建菜单')
      }
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '保存菜单失败'))
    }
  }

  async function removeMenu(menu: PermMenuItem) {
    if (
      !(await confirmDelete('菜单', menu.name, {
        hint: '该菜单的角色授权会一并移除，此操作不可撤销。'
      }))
    ) {
      return
    }
    try {
      await deleteMenu(menu.id)
      toast.success('已删除菜单')
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '删除菜单失败'))
    }
  }

  async function saveRole(payload: RoleSavePayload) {
    const body = {
      name: payload.name,
      code: payload.code,
      description: payload.description,
      status: payload.status
    }
    try {
      if (payload.id) {
        // code 创建后不可改，后端 update 也只处理 name / description / status
        await updateRole({ id: Number(payload.id), ...body })
        toast.success('已保存角色')
      } else {
        await createRole({ ...body })
        toast.success('已创建角色')
      }
      await load()
    } catch (err) {
      toast.error(readErrorMessage(err, '保存角色失败'))
    }
  }

  async function assignMenus(payload: { roleId: number; menuIds: number[] }) {
    try {
      await assignMenusToRole(payload.roleId, payload.menuIds)
      // 后端是全量覆盖语义，本地同步缓存即可
      roleMenus[payload.roleId] = [...payload.menuIds]
      toast.success('已保存角色权限')
    } catch (err) {
      toast.error(readErrorMessage(err, '保存角色权限失败'))
    }
  }

  function refresh() {
    void load()
  }

  return { menus, roles, roleMenus, loading, error, load, saveMenu, removeMenu, saveRole, assignMenus, refresh }
}
