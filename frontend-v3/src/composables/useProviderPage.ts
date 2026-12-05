import { ref } from 'vue'
import { createProvider, updateProvider, deleteProvider, getProviderBalance } from '../api/llm-provider'
import type { ProviderItem } from '../components/ProviderRow.vue'
import type { ProviderBalanceModel, ProviderSavePayload } from '../components/ProviderEditDrawer.vue'
import { confirmDelete } from '../utils/confirm'
import { toast } from '../utils/toast'
import { useProviderList } from './useProviderList'

/**
 * 模型配置页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第三批）。
 *
 * <p>列表数据来自 useProviderList 的模块级单例（与智能体页 / 聊天页共享）；
 * 本文件只管本页的保存 / 删除 / 启停 / 余额查询。</p>
 *
 * <p><b>行为不变</b>：保存失败写回 providerError 并 toast、删除前二次确认、
 * 余额查询的字段归一（balanceType null → undefined）与失败提示，全部与拆前一致。</p>
 */
export function useProviderPage() {
  const { providerError, load } = useProviderList()

  /** 余额查询结果 */
  const balance = ref<ProviderBalanceModel | null>(null)
  const balanceLoading = ref(false)
  const balanceError = ref('')

  /**
   * 保存：有 id → PUT /api/llm-providers/{id}；无 id → POST。
   * 「apiKey / extraConfig 留空 = 不修改」由后端兜底（update 跳过空值与 ****）
   */
  async function save(payload: ProviderSavePayload) {
    providerError.value = ''
    try {
      if (payload.id) {
        await updateProvider(payload.id, payload)
      } else {
        await createProvider(payload)
      }
      await load()
      toast.success(payload.id ? '已保存模型配置' : '已创建模型配置')
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error)
      providerError.value = message
      toast.error('保存模型配置失败', { description: message })
    }
  }

  /** 删除：DELETE /api/llm-providers/{id} */
  async function remove(provider: ProviderItem) {
    if (!provider.id) return
    if (!(await confirmDelete('模型配置', provider.name, { hint: '删除后 code 会被释放，可用同名重建。' }))) {
      return
    }
    providerError.value = ''
    try {
      await deleteProvider(provider.id)
      await load()
      toast.success(`已删除「${provider.name}」`)
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error)
      providerError.value = message
      toast.error('删除模型配置失败', { description: message })
    }
  }

  /**
   * 启用开关：PUT /api/llm-providers/{id}，只提交 enabled（后端只写非 null 字段）。
   *
   * <p>注意：页面上的开关当前是只读的（ProviderRow 的 toggle-disabled），
   * 因为后端列表接口只返回 enabled=1 的记录 —— 停用后该项立即从列表消失，
   * 且 code 已被占用无法重建，属于不可撤销操作。这里保留完整实现，等后端补上
   * 「查全部」能力后放开开关即可。</p>
   */
  async function toggle(provider: ProviderItem) {
    if (!provider.id) return
    const nextEnabled = provider.enabled === 0 ? 1 : 0
    providerError.value = ''
    try {
      await updateProvider(provider.id, { enabled: nextEnabled })
      await load()
      toast.success(nextEnabled ? '已启用该模型配置' : '已停用该模型配置')
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error)
      providerError.value = message
      toast.error('切换启用状态失败', { description: message })
    }
  }

  /**
   * 余额查询：GET /api/llm-providers/{code}/balance（登录用户即可，非管理员接口）。
   *
   * <p>后端 ProviderBalanceVO 与页面 ProviderBalanceModel 字段一一对应，但 balanceType
   * 实际可能为 null（老数据/未标注），需归一成 undefined，否则模板里
   * balanceType === 'quota' 的分支虽然正确，类型上却对不上。</p>
   */
  async function queryBalance(code: string) {
    balanceLoading.value = true
    balanceError.value = ''
    balance.value = null
    try {
      const res = await getProviderBalance(code)
      const data = res.data
      if (!data) {
        balanceError.value = `Provider「${code}」未返回余额数据`
        toast.warning('余额查询无结果', { description: `Provider「${code}」未返回余额数据` })
        return
      }
      balance.value = {
        providerCode: data.providerCode || code,
        balanceType:
          data.balanceType === 'balance' || data.balanceType === 'quota' ? data.balanceType : undefined,
        isAvailable: data.isAvailable !== false,
        balanceInfos: (data.balanceInfos || []).map(info => ({ ...info })),
        updatedAt: data.updatedAt
      }
      toast.success(`已获取「${code}」余额`)
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error)
      balanceError.value = message
      toast.error('余额查询失败', { description: message })
    } finally {
      balanceLoading.value = false
    }
  }

  function clearBalance() {
    balance.value = null
    balanceError.value = ''
    balanceLoading.value = false
  }

  /** 刷新：重新拉取列表（密钥仍为 **** 掩码） */
  function refresh() {
    void load()
  }

  return { balance, balanceLoading, balanceError, save, remove, toggle, queryBalance, clearBalance, refresh }
}
