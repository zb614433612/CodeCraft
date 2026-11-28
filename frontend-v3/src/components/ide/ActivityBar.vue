<!--
  代码视角 · 活动栏
  ----------------------------------------------------------------------------
  对应布局：最左侧 48px 图标竖排，点图标切换侧边面板，再点当前项收起面板
  （与 VS Code 的活动栏行为一致）。

  图标只放「代码视角真正需要、且项目已有实现」的四项：
    project  项目文件树     → ProjectFileTree
    git      源代码管理     → GitChangePanel
    sessions 会话列表       → AppShell 注入的 groups
    agents   智能体切换     → ChatAgentPicker
  底部固定：设置页入口（跳 /settings）+ 账号（跳个人信息）。

  为什么没有「搜索」：项目当前没有全局文件内容搜索能力（后端也没有对应接口），
  预览稿里那个搜索面板是画出来的示意，不能作为真实入口。
-->
<template>
  <aside class="cc-ide-rail" aria-label="活动栏">
    <button
      v-for="item in ITEMS"
      :key="item.key"
      type="button"
      class="cc-ide-rail__btn"
      :class="{ 'is-on': panel === item.key }"
      :title="item.title + COLLAPSE_HINT"
      @click="emit('select-panel', item.key)"
    >
      <svg class="cc-i"><use :href="'#' + item.icon" /></svg>
      <!-- 会话面板：有后台运行中的会话时亮一个圆点（数据来自 groups） -->
      <span v-if="item.key === 'sessions' && runningCount > 0" class="cc-ide-rail__dot" />
    </button>

    <span class="cc-ide-rail__spacer" />

    <button type="button" class="cc-ide-rail__btn" title="设置" @click="emit('open-settings')">
      <svg class="cc-i"><use href="#i-cog" /></svg>
    </button>
    <button
      type="button"
      class="cc-ide-rail__avatar"
      :title="userName ? `账号：${userName}` : '账号'"
      @click="emit('open-profile')"
    >
      <img v-if="avatarIsImage" :src="userAvatar" :alt="userName" />
      <template v-else>{{ userInitial }}</template>
    </button>
  </aside>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { isImageAvatar } from '../../utils/avatar'
import type { IdeSidePanel } from '../../store/layout'

const props = withDefaults(
  defineProps<{
    /** 当前选中的面板 */
    panel?: IdeSidePanel
    /** 后台运行中的会话数（>0 时「会话」图标亮圆点） */
    runningCount?: number
    userName?: string
    userAvatar?: string
  }>(),
  {
    panel: 'project',
    runningCount: 0,
    userName: '',
    userAvatar: ''
  }
)

const emit = defineEmits<{
  /** 点活动栏图标（收起 / 切换由父级 store 决定） */
  (e: 'select-panel', key: IdeSidePanel): void
  (e: 'open-settings'): void
  (e: 'open-profile'): void
}>()

const ITEMS: Array<{ key: IdeSidePanel; icon: string; title: string }> = [
  { key: 'project', icon: 'i-folder', title: '项目' },
  { key: 'git', icon: 'i-git', title: '源代码管理' },
  { key: 'sessions', icon: 'i-chat', title: '会话' },
  { key: 'agents', icon: 'i-agent', title: '智能体' }
]

/** 二次点击 = 收起，标题里说明这个交互（否则用户以为是没反应） */
const COLLAPSE_HINT = '（再点一次收起 / 展开）'

const userInitial = computed(() => (props.userName || 'U').charAt(0).toUpperCase())

/** 头像是否为图片地址（emoji / 单字不能塞进 img.src，会裂图） */
const avatarIsImage = computed(() => isImageAvatar(props.userAvatar))
</script>
