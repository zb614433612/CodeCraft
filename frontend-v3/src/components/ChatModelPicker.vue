<!--
  模型与运行模式选择（v3 聊天页）
  ----------------------------------------------------------------------------
  聊天页 Composer 的「模型」按钮点开本弹层，共 4 组设置：
    1. Provider   —— LLM 提供商切换（对齐旧版 CodeAssistantView「更多设置 → Provider」）
    2. 模型        —— 随 Provider 联动，只列该 Provider 的 modelList
    3. 思考模式
    4. 执行模式

  数据来源：
    providers    来自「模型配置」页已启用 Provider（App.vue 的 agentProviderOptions 派生）
    providerCode 当前生效的 Provider（Agent 绑定值 / 本会话临时覆盖值）

  交互：
    应用 → emit('apply', { providerCode, model, thinkingMode, executionMode })
         → 父组件把这几项写回 Agent 运行时
    切 Provider → 若当前模型不在新 Provider 模型表里，自动改成 defaultModel / 列表首项
                （只在用户手动切换时纠正，打开弹层回填不触发，避免改坏历史配置）

  布局（v2 视觉重构）：
    统一「标签 → 控件 → 说明」的纵向节奏，控件高度一律 34px、圆角一律 --r-sm，
    不再让原生 select / 圆角 chips / 分段按钮三种形态混排：
      · 下拉框自绘 chevron（原生箭头各系统观感不一，是「乱」的主要来源）
      · 模型列表改成整宽单选行（模型名普遍偏长，chips 会换行参差不齐）

  显隐：`.is-open` 类控制（基础态 display:none），与静态预览共用同一条 CSS 规则，
        不要改回 v-show（v-show 只清内联 display，覆盖不了样式表里的 display:none）。
-->
<template>
  <Teleport to="body">
    <div class="cc-modelpick" :class="{ 'is-open': open }">
      <div class="cc-modelpick__mask" @click="close" />
      <div class="cc-modelpick__box" role="dialog" aria-modal="true" aria-label="模型与运行模式">
        <div class="cc-modelpick__head">
          <span>模型与运行模式</span>
          <button class="cc-icon-btn cc-icon-btn--sm" title="关闭" @click="close">
            <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
          </button>
        </div>

        <div class="cc-modelpick__body">
          <!-- 1. Provider：决定后端用哪家 LLM（ChatRequest.providerCode 优先级高于 Agent 绑定） -->
          <div v-if="providers.length" class="cc-mpk">
            <div class="cc-mpk__label">提供商</div>
            <div class="cc-mpk__select">
              <select v-model="draftProvider" class="cc-select" @change="onProviderChange">
                <option v-for="p in providers" :key="p.code" :value="p.code">
                  {{ p.name || p.code }}<template v-if="p.isDefault">（默认）</template>
                </option>
              </select>
              <svg class="cc-i cc-i--sm cc-mpk__caret"><use href="#i-chev" /></svg>
            </div>
          </div>

          <!-- 2. 模型：只列当前 Provider 的 modelList，未配置时回退全局合集 -->
          <div class="cc-mpk">
            <div class="cc-mpk__label">
              模型
              <span v-if="activeProviderName" class="cc-mpk__sub">{{ activeProviderName }}</span>
            </div>
            <div class="cc-mpk__models">
              <button
                v-for="item in modelOptions"
                :key="item"
                class="cc-mpk__model"
                :class="{ 'is-active': item === draftModel }"
                :title="item"
                @click="draftModel = item"
              >
                <span class="cc-mpk__model-name">{{ item }}</span>
                <svg class="cc-i cc-i--sm cc-mpk__tick"><use href="#i-check" /></svg>
              </button>
              <div v-if="!modelOptions.length" class="cc-mpk__models-empty">
                当前提供商未配置模型列表，请先到「模型配置」页补 modelList
              </div>
            </div>
          </div>

          <!-- 3. 思考模式 / 执行模式 -->
          <div class="cc-mpk__row">
            <div class="cc-mpk">
              <div class="cc-mpk__label">
                思考模式
                <span v-if="isAutoBailianModel" class="cc-mpk__sub">由平台自动选择</span>
              </div>
              <div class="cc-mpk__select" :class="{ 'is-disabled': isAutoBailianModel }">
                <select v-model="draftThinking" class="cc-select" :disabled="isAutoBailianModel">
                  <option v-if="isAutoBailianModel" value="">自动</option>
                  <template v-else>
                    <option value="">默认</option>
                    <option value="thinking_low">浅思考</option>
                    <option value="thinking">思考</option>
                    <option value="thinking_max">深度思考</option>
                    <option value="non-thinking">关闭思考</option>
                  </template>
                </select>
                <svg class="cc-i cc-i--sm cc-mpk__caret"><use href="#i-chev" /></svg>
              </div>
            </div>
            <div class="cc-mpk">
              <div class="cc-mpk__label">执行模式</div>
              <div class="cc-mpk__select">
                <select v-model="draftExecution" class="cc-select">
                  <option value="auto">自动执行</option>
                  <option value="manual">手动确认</option>
                </select>
                <svg class="cc-i cc-i--sm cc-mpk__caret"><use href="#i-chev" /></svg>
              </div>
            </div>
          </div>
        </div>

        <div class="cc-modelpick__foot">
          <button class="cc-btn" @click="close">取消</button>
          <button class="cc-btn cc-btn--primary" @click="apply">应用</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { QWEN_TEMPLATES } from '../utils/provider-capability'

/** Provider 选项（与 App.vue 的 AgentProviderOption 结构兼容，只取本弹层需要的字段） */
export interface ModelPickerProvider {
  code: string
  name?: string
  models?: string[]
  defaultModel?: string
  isDefault?: boolean
  /** 请求模板（bailian / qwen / dashscope / tongyi = 阿里百炼适配器） */
  template?: string
}

const props = withDefaults(
  defineProps<{
    open?: boolean
    /** Provider 列表（已启用），空数组时不渲染 Provider 下拉 */
    providers?: ModelPickerProvider[]
    /** 当前生效的 Provider code */
    providerCode?: string
    /** 兜底模型列表（Provider 未配置 modelList 时使用） */
    models?: string[]
    model?: string
    thinkingMode?: string
    executionMode?: string
  }>(),
  {
    open: false,
    providers: () => [],
    providerCode: '',
    models: () => [],
    model: '',
    thinkingMode: '',
    executionMode: 'auto'
  }
)

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  (
    e: 'apply',
    payload: {
      providerCode: string
      model: string
      thinkingMode: string
      executionMode: string
    }
  ): void
}>()

const draftProvider = ref(props.providerCode)
const draftModel = ref(props.model)
const draftThinking = ref(props.thinkingMode)
const draftExecution = ref(props.executionMode)

/** 当前选中的 Provider（找不到时返回 undefined，此时模型列表回退全局合集） */
const activeProvider = computed(() => props.providers.find(p => p.code === draftProvider.value))

const activeProviderName = computed(() => activeProvider.value?.name || '')

/**
 * 当前选中的是不是「阿里百炼适配器 + 模型 auto」。
 *
 * <p>auto 是百炼 Token Plan 的自动路由档位（平台自己按任务复杂度选 经济 / 均衡 / 性能），
 * 没有可挑的思考档：思考模式只读显示「自动」，提交时传空串（后端视为不限制，交给平台默认策略）。</p>
 *
 * <p>判定同时看 template 与 code：providerCode 是用户自起的，template 才是适配器的真相源
 * （与后端 ProviderRegistry 的前缀语义保持一致）。</p>
 */
const isAutoBailianModel = computed(() => {
  const model = String(draftModel.value || '').trim().toLowerCase()
  if (model !== 'auto') return false
  const provider = activeProvider.value
  const keys = [provider?.template, provider?.code, draftProvider.value]
    .map(key => String(key || '').trim().toLowerCase())
    .filter(Boolean)
  return keys.some(key => QWEN_TEMPLATES.some(tpl => key === tpl || key.startsWith(tpl)))
})

/**
 * 模型候选：
 *   1) 当前 Provider 配置了 modelList → 只列它（切 Provider 就等于换模型集）
 *   2) Provider 没配置 → 回退全部 Provider 合集（props.models）
 *   3) 当前已选模型始终插到首位，避免历史配置被静默替换成别的模型
 */
const modelOptions = computed<string[]>(() => {
  const own = activeProvider.value?.models ?? []
  const base = own.length ? own : props.models
  const current = draftModel.value
  if (!current) return [...base]
  if (base.includes(current)) return [...base]
  return [current, ...base]
})

/**
 * 切 Provider 后纠正模型。
 *
 * 只在用户手动切换时触发（@change），打开弹层回填不会走到这里 ——
 * 否则编辑一个「模型不属于当前 Provider」的历史配置时会被悄悄改掉。
 */
function onProviderChange() {
  const own = activeProvider.value?.models ?? []
  const pool = own.length ? own : props.models
  if (!pool.length) return
  if (pool.includes(draftModel.value)) return
  draftModel.value = activeProvider.value?.defaultModel || pool[0]
}

/** 每次打开都从父组件的当前值重新初始化，避免残留上次未应用的修改 */
watch(
  () => props.open,
  open => {
    if (!open) return
    draftProvider.value = props.providerCode || props.providers[0]?.code || ''
    draftModel.value = props.model || props.models[0] || ''
    // auto 模型没有可挑的思考档：清成空串（= 自动），别把历史配置里的思考档位带进来
    draftThinking.value = isAutoBailianModel.value ? '' : props.thinkingMode || ''
    draftExecution.value = props.executionMode || 'auto'
  }
)

// 切换 Provider / 模型后如果落在 auto 上，同样要把思考档位清成「自动」
watch(isAutoBailianModel, auto => {
  if (auto) draftThinking.value = ''
})

function close() {
  emit('update:open', false)
}

function apply() {
  emit('apply', {
    providerCode: draftProvider.value,
    model: draftModel.value,
    // auto 模型：思考档位交给平台 → 传空串（select 被禁用后残留的旧值也不会带出去）
    thinkingMode: isAutoBailianModel.value ? '' : draftThinking.value,
    executionMode: draftExecution.value
  })
  close()
}
</script>
