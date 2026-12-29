import { computed, ref } from 'vue'
import { listProviders, parseModelList } from '../api/llm-provider'
import type { ProviderItem } from '../components/ProviderRow.vue'
import type { AgentProviderOption } from '../components/AgentEditDrawer.vue'
import { refreshCapabilities } from '../utils/provider-capability'

/**
 * Provider 列表的**跨页共享数据源**（2026-12-05，T4 容器化第三批）。
 *
 * <p><b>为什么不用页面内 composable</b>：Provider 列表不是「模型配置页私有的」——
 * 智能体编辑抽屉的模型下拉、聊天页的模型选择弹层都要用同一份数据。如果跟着页面下沉，
 * 这两处就断了数据源。所以这里用**模块级单例**：任何页面调用 useProviderList() 都拿到
 * 同一份 providerList / loading / error，一次加载全局共享。</p>
 *
 * <p><b>三个后端语义必须记住</b>：
 * 1) apiKey 与 extraConfig 里的密钥类字段在列表接口被脱敏成 `****` —— 表示「已配置」，
 *    不是空值；编辑时留空 = 不修改；
 * 2) isDefault 后端没有单独设置接口（创建强制 0、更新不处理该字段），页面只读展示；
 * 3) 列表接口走 selectAllEnabled()，只返回 enabled = 1 的记录，所以「已停用」筛选下
 *    永远是空的 —— 停用后该项不再出现在列表里（已知项）。</p>
 */
const providerList = ref<ProviderItem[]>([])
const providerLoading = ref(false)
const providerError = ref('')

/**
 * 智能体页 / 聊天页的 Provider 选项（模型下拉联动的数据源）。
 *
 * <p>只映射联动需要的字段，models 取自后端 modelList：listProviders() 已在响应映射阶段
 * 解析出 parsedModelList（首选）；万一该字段缺失，回落到 parseModelList(modelList)。
 * 空 models 不在这里过滤掉：Provider 仍可作为「绑定对象」被选中，只是模型下拉会回退到
 * 「全部 Provider 模型合集」，抽屉里有对应提示。</p>
 */
const agentProviderOptions = computed<AgentProviderOption[]>(() =>
  providerList.value.map(p => ({
    id: p.id,
    code: p.code,
    name: p.name,
    models: p.parsedModelList?.length ? p.parsedModelList : parseModelList(p.modelList),
    defaultModel: p.defaultModel,
    isDefault: p.isDefault === 1,
    // 请求模板（bailian / qwen / …）：聊天页靠它识别「阿里百炼适配器 + auto 模型」的只读思考模式
    template: p.requestTemplate
  }))
)

/** 聊天页「模型与运行模式」弹层的 Provider 选项：与智能体编辑共用同一份（别名而非拷贝） */
const chatProviderOptions = agentProviderOptions

export function useProviderList() {
  /** 拉取 Provider 列表（刷新按钮 / 增删改后复用） */
  async function load() {
    providerLoading.value = true
    providerError.value = ''
    try {
      const res = await listProviders()
      providerList.value = (res.data || []) as ProviderItem[]
    } catch (error) {
      providerError.value = error instanceof Error ? error.message : String(error)
      providerList.value = []
    } finally {
      providerLoading.value = false
    }
    /*
      能力档案预热：让 ProviderRow / ProviderEditDrawer 的徽章用后端结论，
      而不是前端那套推导演算出来的旧结论。

      刻意放在 finally 之后、且不 await：能力只是展示辅助，绝不能因为它慢或失败
      而拖住 Provider 列表渲染。失败时 refreshCapabilities 内部静默吞掉，
      deriveCapabilities 会自动退回本地兜底规则 —— 界面不会空白，只是结论旧一点。
    */
    void refreshCapabilities()
  }

  return { providerList, providerLoading, providerError, load, agentProviderOptions, chatProviderOptions }
}
