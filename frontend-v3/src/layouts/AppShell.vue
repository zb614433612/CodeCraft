<!--
  应用外壳（v3）
  ----------------------------------------------------------------------------
  职责：
    1) 渲染全局图标库（AppIcons）与两栏骨架（侧栏 + 主区）；
    2) 管理「侧栏折叠」状态；
    3) 把 settingsStore 的外观设置真正落到界面上：
         theme         -> <html data-theme="light|dark"> + <html data-skin="...">
 *                           基础态 auto 跟随 prefers-color-scheme；皮肤自带明暗基底（见 utils/themes.ts）
         bgImageUrl    -> .cc-app-bg 固定背景层（background-image）
         bgOpacity     -> 背景层 opacity
         bgBlur        -> 背景层 filter: blur()
    4) 把侧栏事件透传给上层（App.vue / 具体页面负责路由跳转与数据请求）。
  样式：assets/app.css 中 `.cc-shell` / `.cc-sidebar` / `.cc-main` / `.cc-app-bg`。
  注意：颜色全部来自 tokens.css，本组件不写任何颜色值。
  ----------------------------------------------------------------------------
  主题与背景为什么读 store 而不是 props：
    外观设置页（/appearance）写入 settingsStore，本组件读同一个 store，
    改完立刻生效，无需逐层透传；刷新后由 pinia 持久化插件从 localStorage 恢复。
-->
<template>
  <AppIcons />
  <!--
    窗口拖拽条不在这里渲染 —— 它挂在 App.vue 的分支之外（登录页也要能拖窗口）。
    本组件只负责把 `cc-electron` 类补挂到 <html> 上（index.html 已早期挂过一次，
    这里是对「直接打开子页面 / 早期脚本失效」的兜底）。
  -->
  <!-- 窗口背景层：fixed 铺满、pointer-events: none，位于内容之下 -->
  <!-- 图片走样式铺图（gif / 动图 webp 自动播放）；视频用 video 元素（静音 + 自动循环 + 内联播放） -->
  <div v-if="settings.bgImageUrl" class="cc-app-bg" :style="bgStyle">
    <video
      v-if="isVideoBg"
      ref="bgVideoRef"
      class="cc-app-bg__video"
      :src="settings.bgImageUrl"
      autoplay
      loop
      muted
      playsinline
      preload="auto"
    ></video>
  </div>
  <div
    class="cc-shell"
    :class="{ 'is-collapsed': collapsed, 'has-bg': !!settings.bgImageUrl, 'is-code-layout': isCodeLayout }"
  >
    <!--
      代码视角：左侧栏整条让位给 ChatView 内部的活动栏 + 侧边面板。
      这里用 v-if 不渲染而不是 display:none —— 侧栏的会话操作菜单是 Teleport 到 body 的，
      留着 DOM 只会多一份不可见的状态与键盘监听。
    -->
    <AppSidebar
      v-if="!isCodeLayout"
      :active-key="activeKey"
      :groups="groups"
      :active-conv-id="activeConvId"
      :user-name="userName"
      :user-avatar="userAvatar"
      :dark="isDark"
      :is-admin="isAdmin"
      :agents="agents"
      :current-agent-id="currentAgentId"
      :agent-activity="agentActivity"
      :activity-summary="activitySummary"
      :collapsed="collapsed"
      @select-menu="$emit('select-menu', $event)"
      @select-conv="$emit('select-conv', $event)"
      @rename-conv="$emit('rename-conv', $event)"
      @export-conv="$emit('export-conv', $event)"
      @delete-conv="$emit('delete-conv', $event)"
      @new-chat="$emit('new-chat')"
      @switch-agent="$emit('switch-agent', $event)"
      @open-activity="$emit('open-activity')"
      @open-profile="$emit('open-profile')"
      @logout="$emit('logout')"
      @toggle-collapse="collapsed = !collapsed"
      @toggle-theme="toggleTheme"
    />
    <main class="cc-main">
      <slot />
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import AppIcons from '../components/AppIcons.vue'
import AppSidebar from '../components/AppSidebar.vue'
import { APP_NAV_KEY } from '../components/ide/nav-injection'
import type { AgentPickerItem } from '../components/ChatAgentPicker.vue'
import type { AgentActivitySummary } from '../utils/agent-activity'
import { useSettingsStore } from '../store/settings'
import { bgMaskVars, isVideoBackground } from '../utils/appearance'
import { resolveBase, resolveSkin } from '../utils/themes'
import { normalizeFontId } from '../utils/fonts'
import type { ConversationGroup } from '../menu.config'

const props = withDefaults(
  defineProps<{
    activeKey?: string
    groups?: ConversationGroup[]
    activeConvId?: string
    userName?: string
    /** 当前用户头像（图片 URL / emoji / 单字）：透传给侧栏左下角 */
    userAvatar?: string
    /** 是否管理员：透传给侧栏，用于过滤 adminOnly 菜单项 */
    isAdmin?: boolean
    /** 智能体切换器数据（聊天页侧栏顶部） */
    agents?: AgentPickerItem[]
    /** 当前智能体 id */
    currentAgentId?: number | string
    /** 智能体活动摘要（agent_invoke）：key=String(agentId) → 摘要，透传给侧栏与代码视角 */
    agentActivity?: Record<string, AgentActivitySummary>
    /** 侧栏一行摘要：正在协作的智能体数 */
    activitySummary?: { total: number; delegated: number; waiting: number }
  }>(),
  {
    activeKey: '/chat',
    groups: () => [],
    activeConvId: '',
    userName: '用户',
    userAvatar: '',
    isAdmin: false,
    agents: () => [],
    currentAgentId: '',
    agentActivity: () => ({}),
    activitySummary: () => ({ total: 0, delegated: 0, waiting: 0 })
  }
)

const emit = defineEmits<{
  (e: 'select-menu', key: string): void
  (e: 'select-conv', id: string): void
  (e: 'rename-conv', id: string): void
  (e: 'export-conv', id: string): void
  (e: 'delete-conv', id: string): void
  (e: 'new-chat'): void
  /** 聊天页侧栏切换智能体 */
  (e: 'switch-agent', id: number | string): void
  /** 侧栏账号菜单：打开个人信息页 */
  (e: 'open-profile'): void
  /** 侧栏账号菜单：退出登录 */
  (e: 'logout'): void
  /** 侧栏「N 个智能体正在协作」入口：打开智能体协作面板 */
  (e: 'open-activity'): void
}>()

const settings = useSettingsStore()

/**
 * 代码视角：隐藏左侧栏，把整宽交给 ChatView 内部的 IDE 四区
 * ----------------------------------------------------------------------------
 * 判定必须带 activeKey === '/chat'：
 *   layoutMode 是全局持久化偏好，设置页 / 技能页等管理页也会读同一个 store，
 *   若只看 layoutMode，用户切到设置页时左栏也会消失（管理页没有活动栏，等于没有导航）。
 * 只在聊天页让位，离开聊天页自动恢复原有「侧栏 + 主区」结构。
 */
const isCodeLayout = computed(() => settings.layoutMode === 'code' && props.activeKey === '/chat')

/**
 * 应用导航数据（会话列表 / 智能体）：代码视角的四区骨架渲染在 ChatView 内部，
 * 拿不到 AppShell 的 props，这里 provide 一份只读快照 + 操作函数。
 * 用 computed 包一层而不是直接传数组：父级重新拉会话列表时要能实时反映到侧栏。
 */
provide(APP_NAV_KEY, {
  groups: computed(() => props.groups ?? []),
  activeConvId: computed(() => props.activeConvId ?? ''),
  agents: computed(() => props.agents ?? []),
  currentAgentId: computed(() => props.currentAgentId ?? ''),
  agentActivity: computed(() => props.agentActivity ?? {}),
  userName: computed(() => props.userName ?? ''),
  userAvatar: computed(() => props.userAvatar ?? ''),
  isAdmin: computed(() => props.isAdmin),
  selectConv: (id: string) => emit('select-conv', id),
  renameConv: (id: string) => emit('rename-conv', id),
  exportConv: (id: string) => emit('export-conv', id),
  deleteConv: (id: string) => emit('delete-conv', id),
  newChat: () => emit('new-chat'),
  switchAgent: (id: number | string) => emit('switch-agent', id)
})

/**
 * 是否运行在 Electron 桌面壳里。
 *
 * <p>`preload.js` 会往 window 注入 `electronAPI`（浏览器环境为 undefined）。
 * 判定结果同时写到 `<html class="cc-electron">`，让 app.css 给 `.cc-shell`
 * 让出顶部 32px（原生窗口按钮的高度），避免右上角内容被最小化/关闭按钮压住。</p>
 */
const isElectron = typeof window !== 'undefined' && Boolean((window as any).electronAPI)

if (isElectron && typeof document !== 'undefined') {
  document.documentElement.classList.add('cc-electron')
}

/**
 * 侧栏折叠。
 *
 * <p>持久化到 localStorage：折叠属于「工作习惯」而不是本次会话的临时状态，
 * 刷新后突然又展开会让人以为折叠按钮没生效。键名与主题等本地偏好保持一致的
 * `codecraft.` 前缀。</p>
 */
const COLLAPSE_KEY = 'codecraft.sidebar-collapsed'
const collapsed = ref(
  typeof localStorage === 'undefined' ? false : localStorage.getItem(COLLAPSE_KEY) === '1'
)

/**
 * 把「侧栏折叠 / 是否启用壁纸」同步到 `<html>` 的类名上。
 *
 * <p>顶部自绘标题栏（App.vue 的 `.cc-titlebar`）在 `.cc-shell` 之外，读不到本组件的
 * props / state，只能靠 html 上的类名来决定「左段多宽」「两段用哪一档透明度」：
 *   cc-sidebar-collapsed -> 左段宽度切到 --sidebar-w-collapsed
 *   cc-has-bg            -> 两段改用 74% / 62% 半透明卡色（与外壳同口径）
 * 这两件事都必须跟着状态实时变，否则折叠后顶部会和侧栏错位、切壁纸后顶部颜色断层。</p>
 */
function syncChromeFlags() {
  if (typeof document === 'undefined') return
  const el = document.documentElement
  el.classList.toggle('cc-sidebar-collapsed', collapsed.value)
  el.classList.toggle('cc-has-bg', Boolean(settings.bgImageUrl))
  /*
   * 代码视角：把「侧栏让位」也同步到 <html>。
   * Electron 的自绘标题栏（.cc-titlebar）在 .cc-shell 之外，读不到本组件的状态，
   * 只能靠 html 上的类名把两段式标题栏收成一整条 —— 否则左侧会留一条 268px 的色块。
   */
  el.classList.toggle('cc-code-layout', isCodeLayout.value)
}

/**
 * 界面密度 → `<html data-density>`。
 *
 * <p>为什么落在 `<html>` 而不是 `.cc-shell`：密度要影响抽屉 / 弹窗（它们 Teleport 到 body），
 * 那些节点不在 shell 子树里，只有 html 上的属性才能同时覆盖到。</p>
 */
function syncDensity() {
  if (typeof document === 'undefined') return
  document.documentElement.setAttribute(
    'data-density',
    settings.uiDensity === 'compact' ? 'compact' : 'comfortable'
  )
}

/**
 * 窗口整体透明度 → Electron 主进程。
 *
 * <p>v3 之前外观页的滑块只改 store 里的数字，从没调用过 electronAPI，
 * 于是「整体透明度」怎么拖窗口都不变（经典版是即时生效的）。
 * 浏览器环境没有 electronAPI，函数体自然短路，不影响网页版。</p>
 */
function syncWindowOpacity() {
  const api = (window as unknown as { electronAPI?: { setWindowOpacity?: (v: number) => void } })
    .electronAPI
  api?.setWindowOpacity?.(settings.windowOpacity)
}

watch(collapsed, value => {
  try {
    localStorage.setItem(COLLAPSE_KEY, value ? '1' : '0')
  } catch {
    // 隐私模式 / 存储被禁用时 localStorage 可能抛错，折叠功能本身不受影响
  }
  syncChromeFlags()
})

watch(() => settings.bgImageUrl, syncChromeFlags)
/* 代码视角切换：html 上的 cc-code-layout 要实时跟着变（标题栏单列 / 侧栏让位） */
watch(isCodeLayout, syncChromeFlags)
/* 界面密度 / 窗口透明度：改完立刻生效（都落在外观设置页的滑块 / 下拉里） */
watch(() => settings.uiDensity, syncDensity)
watch(() => settings.windowOpacity, syncWindowOpacity)
/* 界面字体：改完立刻生效（字体声明在 tokens.css 按 html[data-font] 覆盖字体变量） */
watch(() => settings.fontFamily, syncFont)

// setup 阶段先同步一次：否则首帧顶部左段宽度与透明度会用默认值，出现一次可见跳变
syncChromeFlags()
syncDensity()
syncWindowOpacity()
syncFont()

/** 系统外观是否为深色：theme === 'auto' 时用它决定实际明暗 */
const systemDark = ref(false)
let media: MediaQueryList | null = null

/** 实际是否深色：明暗基底统一由 utils/themes 解析（基础态 light/dark/auto，皮肤取自带基底） */
const isDark = computed(() => resolveBase(settings.theme, systemDark.value) === 'dark')

/**
 * 背景遮罩强度 → `<html>` 上的 CSS 变量（app.css 第 37 节 / 56.7 消费）。
 *
 * <p>为什么落在 `<html>`：`.cc-app-bg`（背景层）与 `.cc-shell`（外壳）是兄弟节点，
 * Electron 自绘标题栏还挂在 `.cc-shell` 之外 —— 只有 html 上的一处变量能同时覆盖到。</p>
 *
 * <p>为什么跟着「背景不透明度」滑块走：滑块以前只改背景图自身 opacity，外面页面的纸面 /
 * 卡片 / 侧栏仍是写死的固定百分比，拉到 100% 图仍然被压着一层底色（雾蒙蒙）。
 * 现在滑块统一驱动整条遮罩链（换算规则见 utils/appearance 的 bgMaskVars）。</p>
 */
function syncBgMask() {
  if (typeof document === 'undefined') return
  const style = document.documentElement.style
  const vars = bgMaskVars(settings.bgOpacity, isDark.value)
  for (const [name, value] of Object.entries(vars)) style.setProperty(name, value)
}
watch([() => settings.bgOpacity, isDark], syncBgMask)
syncBgMask()

/**
 * 把主题写到 `<html data-theme>`（颜色 token 在 tokens.css 里按该属性切换）。
 *
 * <p>同时通知 Electron 主进程：窗口控制按钮（titleBarOverlay）的符号色与原生菜单主题
 * 跟着切换。经典版的 App.vue 一直有这个调用，v3 漏了这步 —— 表现是「页面切了深色，
 * 右上角最小化/关闭按钮还是深灰色的浅色配色」，看起来像主题只生效了一半。</p>
 */
function syncTheme() {
  const root = document.documentElement
  const base = resolveBase(settings.theme, systemDark.value)
  const skin = resolveSkin(settings.theme)
  root.setAttribute('data-theme', base)
  // 皮肤与明暗基底配套写入；切回基础主题时移除，避免残留上一套皮肤的变量覆盖
  if (skin) root.setAttribute('data-skin', skin)
  else root.removeAttribute('data-skin')
  // Electron 原生窗口按钮只认 light / dark，传解析后的基底即可（皮肤不传）
  const api = (window as unknown as { electronAPI?: { setTheme?: (mode: string) => void } })
    .electronAPI
  api?.setTheme?.(base)
}

/**
 * 侧栏「亮 / 暗」按钮
 * 当前是 auto 时，按实际观感取反后落到明确两态（避免按钮点了没反应）
 */
function toggleTheme() {
  settings.setTheme(isDark.value ? 'light' : 'dark')
}

/** 背景 URL 是否为视频（渲染层据此选 video 元素还是样式铺图） */
const isVideoBg = computed(() => isVideoBackground(settings.bgImageUrl))
const bgVideoRef = ref<HTMLVideoElement | null>(null)

/**
 * 背景层内联样式：图片 + 不透明度 + 模糊。
 * 视频背景不吃模糊 —— 高斯模糊要按帧重算，播一段视频就够把 GPU 拉满，只保留不透明度。
 */
const bgStyle = computed(() => ({
  backgroundImage: isVideoBg.value ? 'none' : `url("${settings.bgImageUrl}")`,
  opacity: String(settings.bgOpacity),
  filter: !isVideoBg.value && settings.bgBlur ? `blur(${settings.bgBlur}px)` : 'none'
}))

/**
 * 视频背景的播放控制：
 *   · 窗口不可见时暂停（最小化后继续解码只是白耗电），回到前台自动续播；
 *   · play() 前再设一次 muted —— 个别环境标签属性晚于首帧生效，会使自动播放被拦。
 */
function syncBgVideoPlayback() {
  const video = bgVideoRef.value
  if (!video || !isVideoBg.value) return
  if (document.hidden) {
    video.pause()
    return
  }
  video.muted = true
  void video.play().catch(() => {
    // 自动播放被拦：保留首帧画面，不打断界面
  })
}

/** 切换背景后主动播一次（动态换 src 时仅靠 autoplay 属性不一定生效） */
watch([isVideoBg, () => settings.bgImageUrl], () => nextTick(syncBgVideoPlayback))

/** 主题变化（含 auto 下系统切换、皮肤切换）立即生效；同基底皮肤间切换时 isDark 不变，所以还要盯 theme 本身 */
watch([isDark, () => settings.theme], syncTheme)

/**
 * 把界面字体写到 `<html data-font>`（字体声明在 tokens.css 里按该属性覆盖 --font / --font-chat）。
 * 「默认」也写 'system'：CSS 没为 system 写覆盖块，写上去等于沿用 :root 的默认字体栈。
 */
function syncFont() {
  document.documentElement.setAttribute('data-font', normalizeFontId(settings.fontFamily))
}

function onSystemThemeChange(event: MediaQueryListEvent) {
  systemDark.value = event.matches
}

// setup 阶段先同步一次，避免「深色用户刷新后闪一下浅色」
if (typeof window !== 'undefined') {
  systemDark.value = window.matchMedia('(prefers-color-scheme: dark)').matches
  syncTheme()
}

onMounted(() => {
  media = window.matchMedia('(prefers-color-scheme: dark)')
  systemDark.value = media.matches
  media.addEventListener('change', onSystemThemeChange)
  syncTheme()
  // 视频背景：切到后台暂停、回前台续播
  document.addEventListener('visibilitychange', syncBgVideoPlayback)
})

onBeforeUnmount(() => {
  media?.removeEventListener('change', onSystemThemeChange)
  media = null
  document.removeEventListener('visibilitychange', syncBgVideoPlayback)
  // 退出登录后 AppShell 会被卸载、换成 LoginView（没有侧栏，也没有背景图层）：
  // 这几个类名若留在 <html> 上，登录页顶部会误用「折叠宽度 / 半透明档位 / 单列标题栏」。
  if (typeof document !== 'undefined') {
    document.documentElement.classList.remove('cc-sidebar-collapsed', 'cc-has-bg', 'cc-code-layout')
    // 登录页没有密度概念，属性留在 <html> 上会让登录表单跟着变紧凑
    document.documentElement.removeAttribute('data-density')
  }
})
</script>
