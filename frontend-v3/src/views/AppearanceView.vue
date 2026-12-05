<!--
  外观设置页（v2）
  ----------------------------------------------------------------------------
  布局：页面头（恢复默认）→ 内联统计 → 三块卡片（主题 / 窗口 / 背景图）
  数据接缝：
    theme           -> settingsStore.theme（light / dark / auto，localStorage 持久化）
    bgImageUrl      -> POST /api/appearance/background 返回的 /api/appearance/file/<uuid>.<ext>
    bgOpacity       -> settingsStore.bgOpacity（0~1，滑块用 0~100）
    bgBlur          -> settingsStore.bgBlur（0~20px）
    windowOpacity   -> settingsStore.windowOpacity（0.2~1，仅 Electron 窗口级生效）
    emit('upload-bg')      -> 父级上传（multipart，字段名 file，≤10MB，图片类型）
    emit('remove-bg')      -> 清空 bgImageUrl
    emit('reset')          -> 恢复默认（背景图空 / 不透明度 50% / 模糊 0 / 窗口 100%）
  说明：
    1) 后端只存背景图文件，设置项不入库（与旧前端 store/settings.ts 一致）；
    2) theme=auto 时由父级读取 prefers-color-scheme 决定实际明暗；
    3) 浏览器环境窗口整体透明度无效，卡片内已标注。
-->
<template>
  <div class="cc-page-scroll cc-look">
    <div class="cc-page-inner">
      <!-- 页面头 -->
      <div class="cc-page-head">
        <div class="cc-page-head__icon">
          <svg class="cc-i"><use href="#i-brush" /></svg>
        </div>
        <div>
          <h1 class="cc-page-head__title">外观设置</h1>
          <p class="cc-page-head__sub">
            主题、窗口背景图与透明度；设置仅保存在本机（背景图上传：/api/appearance/background）
          </p>
        </div>
        <div class="cc-page-head__actions">
          <button class="cc-btn" @click="resetLook">
            <svg class="cc-i cc-i--sm"><use href="#i-refresh" /></svg>恢复默认
          </button>
        </div>
      </div>

      <!-- 统计 -->
      <div class="cc-stats-inline" style="margin-bottom: var(--sp-4)">
        <span>当前主题 <b>{{ themeLabel }}</b></span><span class="cc-dot" />
        <span>背景图 <b>{{ bgImageUrl ? '已设置' : '未设置' }}</b></span><span class="cc-dot" />
        <span>背景不透明度 <b>{{ opacityPercent }}%</b></span><span class="cc-dot" />
        <span>模糊 <b>{{ bgBlur }}px</b></span><span class="cc-dot" />
        <span>右侧面板 <b>{{ workspaceMode ? '工作区' : '抽屉' }}</b></span>
      </div>

      <div class="cc-look-grid">
        <!-- ========== 主题 ========== -->
        <section class="cc-look-card">
          <div class="cc-look-card__head">
            <div class="cc-look-card__icon">
              <svg class="cc-i cc-i--sm"><use href="#i-sun" /></svg>
            </div>
            <div>
              <div class="cc-look-card__title">主题</div>
              <div class="cc-look-card__desc">跟随系统时由操作系统外观决定</div>
            </div>
          </div>
          <div class="cc-look-themes">
            <button
              v-for="opt in THEME_OPTIONS"
              :key="opt.value"
              class="cc-look-theme"
              :class="{ 'is-on': theme === opt.value }"
              @click="theme = opt.value"
            >
              <span class="cc-look-theme__swatch" :class="'is-' + opt.value" />
              {{ opt.label }}
            </button>
          </div>
          <div class="cc-look-note">浅色 / 深色即时生效；「跟随系统」读取 prefers-color-scheme。</div>
        </section>

        <!-- ========== 窗口 ========== -->
        <section class="cc-look-card">
          <div class="cc-look-card__head">
            <div class="cc-look-card__icon">
              <svg class="cc-i cc-i--sm"><use href="#i-fold" /></svg>
            </div>
            <div>
              <div class="cc-look-card__title">窗口</div>
              <div class="cc-look-card__desc">整体不透明度仅桌面客户端生效</div>
            </div>
          </div>
          <div class="cc-look-range">
            <span class="cc-look-range__label">整体透明度</span>
            <input
              type="range"
              min="30"
              max="100"
              step="1"
              :value="windowOpacityPercent"
              @input="onWindowOpacityInput"
            />
            <span class="cc-look-range__val">{{ windowOpacityPercent }}%</span>
          </div>
          <div class="cc-look-range">
            <span class="cc-look-range__label">界面密度</span>
            <select class="cc-select" style="flex: 1" :value="uiDensity" @change="onDensityChange">
              <option value="comfortable">舒适（默认）</option>
              <option value="compact">紧凑</option>
            </select>
            <span class="cc-look-range__val">{{ uiDensity === 'compact' ? '紧凑' : '舒适' }}</span>
          </div>
          <!--
            P4：右侧面板形态开关。
            工作区 = 多标签 + 可拆分屏 + 内嵌网页；抽屉 = 原来的单面板。
            两套实现并存，随时可切回 —— 新形态万一有兼容问题，用户不必等修版。
          -->
          <div class="cc-look-range">
            <span class="cc-look-range__label">右侧面板</span>
            <select class="cc-select" style="flex: 1" :value="workspaceMode ? 'workspace' : 'drawer'" @change="onPanelModeChange">
              <option value="workspace">多标签工作区（可分屏 / 开网页）</option>
              <option value="drawer">传统单抽屉</option>
            </select>
            <span class="cc-look-range__val">—</span>
          </div>
          <!--
            P5：聊天页工作台形态。
            对话视角 = 现状（聊天为主 + 右侧工作区）；代码视角 = 活动栏 + 文件树 + 编辑器 + 右侧聊天。
            只在聊天页生效（管理页始终是普通布局）；聊天页头部也有快捷切换按钮。
          -->
          <div class="cc-look-range">
            <span class="cc-look-range__label">界面布局</span>
            <select class="cc-select" style="flex: 1" :value="layoutMode" @change="onLayoutModeChange">
              <option value="chat">对话视角（聊天为主）</option>
              <option value="code">代码视角（编辑器为主）</option>
            </select>
            <span class="cc-look-range__val">{{ layoutMode === 'code' ? '代码' : '对话' }}</span>
          </div>
          <div class="cc-look-note">
            浏览器环境整体透明度无效；界面密度只影响间距 token，不影响功能。
            右侧面板形态在聊天页头部点「文件 / Git / 终端」时生效，也可在工作区头部一键切回抽屉。
            界面布局只影响聊天页；代码视角下点聊天头部视角按钮（或 Ctrl+Shift+L）可切回。
          </div>
        </section>

        <!-- ========== 背景图 ========== -->
        <section class="cc-look-card cc-look-card--wide">
          <div class="cc-look-card__head">
            <div class="cc-look-card__icon">
              <svg class="cc-i cc-i--sm"><use href="#i-image" /></svg>
            </div>
            <div>
              <div class="cc-look-card__title">窗口背景图</div>
              <div class="cc-look-card__desc">支持 png / jpg / webp / gif / bmp，单张 ≤10MB</div>
            </div>
            <span class="cc-look-card__hint">{{ bgImageUrl ? '已设置' : '未设置' }}</span>
          </div>

          <div class="cc-look-bg">
            <div
              v-if="bgImageUrl"
              class="cc-look-bg__img"
              :style="previewStyle"
            />
            <div v-else class="cc-look-bg__empty">
              <svg class="cc-i" style="width: 22px; height: 22px"><use href="#i-image" /></svg>
              <span>尚未设置背景图</span>
            </div>
          </div>

          <div class="cc-look-bg__ops">
            <input
              ref="fileRef"
              type="file"
              accept="image/png,image/jpeg,image/jpg,image/gif,image/webp,image/bmp"
              style="display: none"
              @change="onFileChange"
            />
            <button class="cc-btn cc-btn--primary" :disabled="uploading" @click="pickFile">
              <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>
              {{ uploading ? '上传中…' : bgImageUrl ? '更换图片' : '上传图片' }}
            </button>
            <button class="cc-btn" :disabled="!bgImageUrl" @click="removeBg">
              <svg class="cc-i cc-i--sm"><use href="#i-trash" /></svg>移除
            </button>
          </div>

          <div class="cc-look-range">
            <span class="cc-look-range__label">不透明度</span>
            <input type="range" min="0" max="100" step="1" :value="opacityPercent" @input="onOpacityInput" />
            <span class="cc-look-range__val">{{ opacityPercent }}%</span>
          </div>
          <div class="cc-look-range">
            <span class="cc-look-range__label">模糊</span>
            <input type="range" min="0" max="20" step="1" :value="bgBlur" @input="onBlurInput" />
            <span class="cc-look-range__val">{{ bgBlur }}px</span>
          </div>

          <div class="cc-look-note">
            上传走 POST /api/appearance/background（multipart，字段名 file），返回
            /api/appearance/file/&lt;uuid&gt;.&lt;ext&gt; 直接作为 background-image；不透明度与模糊即时生效。
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
/* 2026-12-05 容器化：设置读写下沉到页面 composable（直连 settingsStore） */
import { useAppearancePage } from '../composables/useAppearancePage'

/** 主题三态（与旧前端 store/settings.ts 的 ThemeMode 一致） */
export type ThemeMode = 'light' | 'dark' | 'auto'

/** 界面密度（与 store/settings.ts 的 UiDensity 同构；本页只做展示与回传，不直连 store） */
export type UiDensity = 'comfortable' | 'compact'

/** 聊天页工作台形态（与 store/settings.ts 的 LayoutMode 同构；本页只做展示与回传） */
export type LayoutMode = 'chat' | 'code'

/*
  数据与操作下沉（2026-12-05 页面容器化）：
  外观设置全部在 settingsStore（AppShell 读同一份），本页直接读写 store，
  App.vue 不再做「双向 computed + 事件转发」的中间层。
*/
const {
  theme,
  bgImageUrl,
  bgOpacity,
  bgBlur,
  windowOpacity,
  workspaceMode,
  layoutMode,
  uiDensity,
  uploading,
  uploadBg,
  removeBg,
  resetLook
} = useAppearancePage()

const THEME_OPTIONS: Array<{ label: string; value: ThemeMode }> = [
  { label: '浅色', value: 'light' },
  { label: '深色', value: 'dark' },
  { label: '跟随系统', value: 'auto' }
]

const fileRef = ref<HTMLInputElement | null>(null)

const opacityPercent = computed(() => Math.round((bgOpacity.value ?? 0.5) * 100))
const windowOpacityPercent = computed(() => Math.round((windowOpacity.value ?? 1) * 100))

const themeLabel = computed(() => {
  const hit = THEME_OPTIONS.find(opt => opt.value === theme.value)
  return hit ? hit.label : '浅色'
})

const previewStyle = computed(() => ({
  backgroundImage: `url("${bgImageUrl.value}")`,
  opacity: String(opacityPercent.value / 100),
  filter: bgBlur.value ? `blur(${bgBlur.value}px)` : 'none'
}))

function pickFile() {
  fileRef.value?.click()
}

function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  // 类型/大小校验与提示统一在 useAppearancePage.uploadBg 内
  void uploadBg(file)
}

function onOpacityInput(event: Event) {
  const value = Number((event.target as HTMLInputElement).value)
  bgOpacity.value = value / 100
}

function onBlurInput(event: Event) {
  bgBlur.value = Number((event.target as HTMLInputElement).value)
}

function onWindowOpacityInput(event: Event) {
  const value = Number((event.target as HTMLInputElement).value)
  windowOpacity.value = value / 100
}

/** 右侧面板形态切换（工作区 ↔ 抽屉），直接写 settingsStore 并持久化 */
function onPanelModeChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  workspaceMode.value = value === 'workspace'
}

/** 界面布局切换（对话 ↔ 代码），直接写 settingsStore 并持久化 */
function onLayoutModeChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  layoutMode.value = value === 'code' ? 'code' : 'chat'
}

/** 界面密度切换：写 settingsStore，AppShell 写到 <html data-density>，tokens.css 据此收紧间距 */
function onDensityChange(event: Event) {
  const value = (event.target as HTMLSelectElement).value
  uiDensity.value = value === 'compact' ? 'compact' : 'comfortable'
}

/**
 * 外观页无数据加载：「进入页面」无需拉接口（背景图 URL 来自 settingsStore 持久化）。
 */
</script>
