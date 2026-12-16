import { defineStore } from 'pinia'
import { ref } from 'vue'
import { normalizeTheme, type ThemeMode } from '../utils/themes'
import { normalizeFontId } from '../utils/fonts'

export type { ThemeMode } from '../utils/themes'

// 执行模式
export type ExecutionMode = 'auto' | 'manual'

// 各助手的执行模式配置，手动为默认
export interface ExecutionModes {
  code_assistant: ExecutionMode
}

/**
 * 模型类型
 *
 * <p>v2 曾写死 DeepSeek 两个型号（deepseek-v4-pro / deepseek-v4-flash）；
 * v3 支持多 Provider（火山方舟 / 通义千问 / Anthropic / Ollama 等），
 * 实际可用模型名由 Provider 的 {@code defaultModel} 与 {@code modelList} 决定，
 * 故此处放开为字符串，避免新增 Provider 时前端类型需要同步改。</p>
 */
export type Model = string

// 思考模式类型（与后端 reasoning_effort 四档对齐）
// non-thinking  -> thinking.type=disabled（不思考）
// thinking_low  -> reasoning_effort=low   浅思考，仅适合读文件/改文案/跑命令等简单任务
// thinking      -> reasoning_effort=high  默认档
// thinking_max  -> reasoning_effort=max   最深思，适合疑难根因/协议设计/多方案权衡
export type ThinkingMode = 'non-thinking' | 'thinking_low' | 'thinking' | 'thinking_max'

// 各助手的模型配置
export interface Models {
  code_assistant: Model
}

// 各助手的思考模式配置
export interface ThinkingModes {
  code_assistant: ThinkingMode
}

// 主题模式：基础三态 + 皮肤。清单与明暗判定在 utils/themes.ts，这里 re-export 让既有引用继续可用；
// 皮肤只是 tokens.css 里一段变量覆盖，自带明暗基底（详见 utils/themes.ts 顶部说明）

/**
 * 界面密度
 *
 * <p>comfortable = 默认间距；compact = 收紧 --sp-* 与顶栏高度，给长会话多挤几行内容。
 * 纯本地偏好，由 AppShell 写到 `<html data-density>`，样式见 tokens.css 末尾的覆盖块。</p>
 */
export type UiDensity = 'comfortable' | 'compact'

/**
 * 聊天页工作台形态（代码视角 / 对话视角）
 *
 * <p>chat = 对话视角（现状：左侧栏 + 聊天主列 + 右侧工作区）；
 * code = 代码视角（活动栏 + 侧边面板 + 编辑区 + 右侧聊天面板）。</p>
 *
 * <p><b>为什么放 settings 而不是单独的 store</b>：它是「我怎么用这个软件」的持久化偏好，
 * 与主题 / 界面密度同一层语义，刷新 / 重启后要保持上次选择。
 * 代码视角的临时 UI 状态（面板选中、宽度、折叠）在 store/layout.ts。</p>
 *
 * <p><b>生效范围</b>：仅在 /chat 路由生效。进入管理页时 AppShell 仍按普通布局渲染，
 * 否则设置页会被迫挤进四区骨架。</p>
 */
export type LayoutMode = 'chat' | 'code'

/**
 * Markdown 视图模式（编辑器里的 .md 文件）
 *
 * <p>source = 只看源码；split = 左源码右预览；preview = 只看排版后的文档。
 * 这是「我怎么读文档」的偏好，随设备记忆，切文件 / 刷新都不丢。</p>
 */
export type MarkdownViewMode = 'source' | 'split' | 'preview'

export const useSettingsStore = defineStore('settings', () => {
  // 各助手的执行模式，默认 manual
  const executionModes = ref<ExecutionModes>({
    code_assistant: 'manual'
  })

  // 各助手的模型，默认 deepseek-v4-flash
  const models = ref<Models>({
    code_assistant: 'deepseek-v4-flash'
  })

  // 各助手的思考模式，默认 non-thinking
  const thinkingModes = ref<ThinkingModes>({
    code_assistant: 'non-thinking'
  })

  // 主题模式（持久化，刷新不丢失）
  const theme = ref<ThemeMode>('auto')

  // 界面字体 id（外观设置「字体」：system / kai / … / zcoolkuaile；清单与分组见 utils/fonts.ts）
  const fontFamily = ref<string>('system')

  // ==================== 外观（背景图 / 透明度）持久化 ====================

  // 背景图 URL（'' 表示无背景图），形如 /api/appearance/file/xxx.png
  const bgImageUrl = ref('')

  // 背景图不透明度（0~1）
  const bgOpacity = ref(0.5)

  // 背景图模糊程度（px）
  const bgBlur = ref(0)

  // 窗口整体不透明度（0.2~1，Electron 窗口级；浏览器环境无效）
  const windowOpacity = ref(1)

  // 项目工作目录（持久化，刷新不丢失）
  const projectRoot = ref('')

  /**
   * 右侧面板形态（P4 · F02）
   *   true  = 多标签工作区（可拆分屏、可开网页）
   *   false = 传统单抽屉（旧习惯，随时可切回）
   * 默认工作区：新能力默认可见，不满意可在「外观设置」或工作区头部一键切回。
   */
  const workspaceMode = ref(true)

  /**
   * 聊天页工作台形态（代码视角）
   *
   * <p>默认 chat：不改变现有用户的习惯与肌肉记忆，新形态作为「可选视角」提供。
   * 切换入口：聊天页头部按钮 / 外观设置页下拉（两处都写同一份 store，改完立即生效）。</p>
   */
  const layoutMode = ref<LayoutMode>('chat')

  /**
   * 界面密度（v3 补全）
   *
   * <p>此前外观设置页里这个下拉只有一个本地 ref，既不入 store 也不落到 DOM，
   * 选了「紧凑」没有任何反应 —— 属于「假设置」。现在纳入 store 持久化，
   * 由 AppShell 写 `<html data-density>`，tokens.css 按该属性覆盖间距变量。</p>
   */
  const uiDensity = ref<UiDensity>('comfortable')

  // 切换右侧面板形态
  function setWorkspaceMode(value: boolean) {
    workspaceMode.value = value
  }

  // 切换工作台形态（对话 / 代码）
  function setLayoutMode(value: LayoutMode) {
    layoutMode.value = value === 'code' ? 'code' : 'chat'
  }

  /**
   * 代码补全（FIM）模式。
   *
   * <p>'auto' = 停止输入 350ms 后自动请求（默认，保持原有体验）；
   * 'manual' = 只有按 Alt+Q 才请求，输入时完全不发请求。</p>
   *
   * <p><b>为什么放前端而不是项目/Agent 配置</b>：它影响的是「我怎么打字」，
   * 不是「这个项目怎么构建」。放 store 里即时生效、无需重启，随设备记忆。</p>
   */
  const fimMode = ref<'auto' | 'manual'>('auto')

  function setFimMode(value: 'auto' | 'manual') {
    fimMode.value = value
  }

  /**
   * Markdown 默认视图：默认「对照」。
   *
   * <p>之所以默认就分栏而不是保持现状：这个能力本身就是「原文 + 排版对照」，
   * 打开 .md 还要再点一次才看到效果，等于把入口藏起来了。不喜欢的用户点一下「源码」即可，
   * 选择会被记住。</p>
   */
  const markdownView = ref<MarkdownViewMode>('split')

  /** 对照模式下预览的宽度占比（0.25~0.75），分隔条拖拽后写回 */
  const markdownSplitRatio = ref(0.5)

  function setMarkdownView(value: MarkdownViewMode) {
    markdownView.value = value
  }

  function setMarkdownSplitRatio(value: number) {
    const ratio = Number.isFinite(value) ? value : 0.5
    // 下限 25%：再窄预览就没法读了；上限 75%：源码侧同理
    markdownSplitRatio.value = Math.min(0.75, Math.max(0.25, ratio))
  }

  // 获取指定助手的执行模式
  function getMode(agentType: string): ExecutionMode {
    const key = agentType as keyof ExecutionModes
    return executionModes.value[key] || 'manual'
  }

  // 设置指定助手的执行模式
  function setMode(agentType: string, mode: ExecutionMode) {
    const key = agentType as keyof ExecutionModes
    if (key in executionModes.value) {
      executionModes.value[key] = mode
    }
  }

  // 切换指定助手的执行模式
  function toggleMode(agentType: string) {
    const key = agentType as keyof ExecutionModes
    if (key in executionModes.value) {
      executionModes.value[key] =
        executionModes.value[key] === 'auto' ? 'manual' : 'auto'
    }
  }

  // 获取指定助手的模型
  function getModel(agentType: string): Model {
    const key = agentType as keyof Models
    return models.value[key] || 'deepseek-v4-flash'
  }

  // 设置指定助手的模型
  function setModel(agentType: string, model: Model) {
    const key = agentType as keyof Models
    if (key in models.value) {
      models.value[key] = model
    }
  }

  // 获取指定助手的思考模式
  function getThinkingMode(agentType: string): ThinkingMode {
    const key = agentType as keyof ThinkingModes
    return thinkingModes.value[key] || 'non-thinking'
  }

  // 设置指定助手的思考模式
  function setThinkingMode(agentType: string, mode: ThinkingMode) {
    const key = agentType as keyof ThinkingModes
    if (key in thinkingModes.value) {
      thinkingModes.value[key] = mode
    }
  }

  // 获取主题模式（读时归一化：本地存储可能残留旧版本或不认识的取值，统一兜底到「跟随系统」）
  function getTheme(): ThemeMode {
    return normalizeTheme(theme.value)
  }

  // 设置主题模式（写入同样归一化，杜绝脏值落盘）
  function setTheme(mode: ThemeMode) {
    theme.value = normalizeTheme(mode)
  }

  // 获取界面字体 id（读时归一化，未知值兜底默认字体）
  function getFontFamily(): string {
    return normalizeFontId(fontFamily.value)
  }

  // 设置界面字体 id（写入同样归一化）
  function setFontFamily(id: string) {
    fontFamily.value = normalizeFontId(id)
  }

  // 恢复外观默认（背景图 / 背景不透明度 / 模糊 / 窗口整体透明度 / 界面密度 / 字体）
  function resetAppearance() {
    bgImageUrl.value = ''
    bgOpacity.value = 0.5
    bgBlur.value = 0
    windowOpacity.value = 1
    uiDensity.value = 'comfortable'
    fontFamily.value = 'system'
  }

  return {
    executionModes,
    models,
    thinkingModes,
    theme,
    fontFamily,
    projectRoot,
    workspaceMode,
    layoutMode,
    fimMode,
    markdownView,
    markdownSplitRatio,
    uiDensity,
    // 外观
    bgImageUrl,
    bgOpacity,
    bgBlur,
    windowOpacity,
    getMode,
    setMode,
    toggleMode,
    getModel,
    setModel,
    getThinkingMode,
    setThinkingMode,
    getTheme,
    setTheme,
    getFontFamily,
    setFontFamily,
    setWorkspaceMode,
    setLayoutMode,
    setFimMode,
    setMarkdownView,
    setMarkdownSplitRatio,
    resetAppearance
  }
}, {
  persist: true
})
