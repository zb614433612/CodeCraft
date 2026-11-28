import { defineStore } from 'pinia'
import { ref } from 'vue'

/**
 * 代码视角 · 工作台 UI 状态
 * ----------------------------------------------------------------------------
 * 只存「代码视角」独有的临时状态，不存业务数据：
 *
 *   panel        活动栏选中项（项目 / Git / 会话 / 智能体）
 *   sideOpen     侧边面板是否展开（Ctrl+B）
 *   sideWidth    侧边面板宽度（拖拽）
 *   chatWidth    右侧聊天面板宽度（拖拽）
 *   chatCollapsed 聊天面板是否折叠（折叠后活动栏「会话」图标显示角标）
 *   termOpen     底部终端是否展开（Ctrl+J）
 *   bottomHeight 底部终端高度（拖拽）
 *
 * 为什么持久化：宽度 / 折叠属于「工作习惯」，刷新后突然变回默认值会让人以为拖拽没生效。
 * 键名带 `v3.` 前缀，与项目其它 v3 独有本地状态保持一致。
 *
 * 编辑器全屏（zen）**不放在这里**：它是「临时专注模式」，刷新后应该回到正常布局，
 * 由 ChatView 的 local ref 管理。
 */

/** 活动栏面板标识 */
export type IdeSidePanel = 'project' | 'git' | 'sessions' | 'agents'

/**
 * 各面板宽度上下限（px）：低于下限内容会挤成一条缝。
 * 侧边面板上限放到 520：长路径文件树（Java 包 / 深层目录）需要更宽的阅读区；
 * 真正拖拽时 IdeSidePanel 还会按「编辑区最小保留 420px」再收一道，不会把编辑器压没。
 */
export const MIN_SIDE_W = 190
export const MAX_SIDE_W = 520
export const MIN_CHAT_W = 340
/**
 * 聊天面板上限 720：代码视角下用户经常要「一边看 AI 输出、一边对照代码」，
 * 640 在 2K 屏上偏窄；真正拖拽时 ChatView 还会按「编辑区最小 420px」再收一道。
 */
export const MAX_CHAT_W = 720
export const MIN_BOTTOM_H = 120
export const MAX_BOTTOM_H = 480

function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value))
}

export const useLayoutStore = defineStore(
  'ideLayout',
  () => {
    /** 活动栏选中项 */
    const panel = ref<IdeSidePanel>('project')
    /** 侧边面板展开 */
    const sideOpen = ref(true)
    /** 侧边面板宽度 */
    const sideWidth = ref(260)
    /** 聊天面板宽度 */
    const chatWidth = ref(400)
    /** 聊天面板折叠 */
    const chatCollapsed = ref(false)
    /** 底部终端展开 */
    const termOpen = ref(false)
    /** 底部终端高度 */
    const bottomHeight = ref(190)

    /** 点活动栏：切面板；再点当前项 = 收起 / 展开（与 VS Code 一致） */
    function selectPanel(next: IdeSidePanel) {
      if (panel.value === next && sideOpen.value) {
        sideOpen.value = false
        return
      }
      panel.value = next
      sideOpen.value = true
    }

    function setPanel(next: IdeSidePanel) {
      panel.value = next
    }

    function toggleSide() {
      sideOpen.value = !sideOpen.value
    }

    function setSideOpen(value: boolean) {
      sideOpen.value = value
    }

    function setSideWidth(value: number) {
      sideWidth.value = clamp(Number.isFinite(value) ? value : 260, MIN_SIDE_W, MAX_SIDE_W)
    }

    function setChatWidth(value: number) {
      chatWidth.value = clamp(Number.isFinite(value) ? value : 400, MIN_CHAT_W, MAX_CHAT_W)
    }

    function setChatCollapsed(value: boolean) {
      chatCollapsed.value = value
    }

    function toggleChat() {
      chatCollapsed.value = !chatCollapsed.value
    }

    function toggleTerm() {
      termOpen.value = !termOpen.value
    }

    function setTermOpen(value: boolean) {
      termOpen.value = value
    }

    function setBottomHeight(value: number) {
      bottomHeight.value = clamp(Number.isFinite(value) ? value : 190, MIN_BOTTOM_H, MAX_BOTTOM_H)
    }

    /** 活动栏四个合法取值（normalize 用它做兜底校验） */
    const PANEL_KEYS: readonly string[] = ['project', 'git', 'sessions', 'agents']

    /**
     * 把状态收敛回合法区间（幂等）。
     *
     * <p>为什么需要：persist 是从 localStorage 反序列化后<b>直接覆盖</b> ref 的，
     * 绕过 setXxx 的 clamp。持久化数据可能来自旧版本、被手工改过、或写坏成 0 / null /
     * 字符串 —— 直接信任的话，表现为「刷新后面板宽度 0 / 侧栏消失」，而且拖拽也救不回来
     * （拖拽仍然走 setXxx，但起点已经是坏值）。</p>
     *
     * <p>调用时机：ChatView 的 setup（persist 对 localStorage 是同步恢复，此时已就绪）。
     * 不用插件的 afterRestore 钩子 —— 当前 pinia-plugin-persistedstate 版本的类型里没有它。</p>
     */
    function normalize() {
      setSideWidth(sideWidth.value)
      setChatWidth(chatWidth.value)
      setBottomHeight(bottomHeight.value)
      if (!PANEL_KEYS.includes(String(panel.value))) panel.value = 'project'
    }

    return {
      panel,
      sideOpen,
      sideWidth,
      chatWidth,
      chatCollapsed,
      termOpen,
      bottomHeight,
      selectPanel,
      setPanel,
      toggleSide,
      setSideOpen,
      setSideWidth,
      setChatWidth,
      setChatCollapsed,
      toggleChat,
      toggleTerm,
      setTermOpen,
      setBottomHeight,
      normalize
    }
  },
  {
    persist: {
      key: 'v3.ide-layout'
    }
  }
)
