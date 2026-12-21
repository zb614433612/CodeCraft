<!--
  应用入口（v2 示例装配）
  ----------------------------------------------------------------------------
  本文件演示「AppShell + ChatView」如何组装，以及所有数据接缝的位置。
  对接真实后端时：
    1) 删除下方 DEMO_* 常量，改为调用接口（api/chat.ts、api/conversation.ts …）；
    2) 保留事件处理函数签名，内部替换为真实请求；
    3) 流式消息通过 SSE 增量更新 messages 中最后一条 assistant 的 content/contentHtml。
  样式引入：把 assets/tokens.css 与 assets/app.css 拷贝到 src/styles/ 后，
           在 main.ts 里 `import './styles/tokens.css'; import './styles/app.css'`。
-->
<template>
  <!--
    Electron 桌面壳的顶部 32px（窗口控制按钮那条）
    ----------------------------------------------------------------------------
    必须放在登录页/主界面的分支**之外**：登录页（/login）是独立全屏布局，不套
    AppShell，若只把拖拽条写进 AppShell，用户在登录页就拖不动窗口（桌面壳是
    `titleBarStyle: 'hidden'` 的无边框窗口，没有原生标题栏）。
    浏览器环境 isElectron 为 false，这个元素不会渲染。

    为什么是「两段」而不是一条纯色条：
      壳把 titleBarOverlay 设成透明后，这 32px 透出的是**裸背景图**；而下方侧栏有
      74% 卡色 + 毛玻璃、顶栏有 62%，合成色比裸背景图亮一档 —— 顶部就会像「壳的一
      块」，与页面割裂。这里让左段对齐侧栏、右段对齐顶栏，颜色全走同一批 token，
      主题 / 壁纸 / 侧栏折叠都会自动跟随（样式见 app.css「Electron 桌面壳」一节）。
      登录页没有侧栏，用 is-plain 退化成整条页面底色。
  -->
  <div v-if="isElectron" class="cc-titlebar" :class="{ 'is-plain': isLoginPage }">
    <div class="cc-titlebar__side" />
    <div class="cc-titlebar__main" />
  </div>

  <!--
    独立全屏页（登录页 / 新手引导页）：不套 AppShell。
    登录页没有侧栏 / 会话列表 / 状态栏；引导页同理（还没进主界面，套进去会漏出「当前用户」「退出」这类东西）。
  -->
  <router-view v-if="isLoginPage" />

  <template v-else>
  <AppShell
    :active-key="activeKey"
    :groups="conversationGroups"
    :active-conv-id="activeConversationId"
    :user-name="userName"
    :user-avatar="userAvatar"
    :is-admin="isAdmin"
    :agents="agentPickerItems"
    :current-agent-id="currentAgentId"
    :agent-activity="agentActivityMap"
    :activity-summary="activitySummary"
    @select-menu="onSelectMenu"
    @select-conv="onSelectConversation"
    @rename-conv="onConversationRename"
    @export-conv="onConversationExport"
    @delete-conv="onConversationDelete"
    @new-chat="onNewChat"
    @switch-agent="onSwitchAgent"
    @open-activity="onOpenActivity"
    @open-profile="onOpenProfile"
    @logout="onLogout"
  >
    <!--
      页面容器（L5：v-if 链 → <router-view>）
      ----------------------------------------------------------------------------
      1) 页面组件由路由懒加载提供，App.vue 不再静态 import 任何 views，
         构建期那 16 条 INEFFECTIVE_DYNAMIC_IMPORT 警告随之消失；
      2) 每页的 props / 事件绑定集中在 script 内的 PAGE_BINDINGS，此处只做透传；
      3) 页面随路由真实挂载 / 卸载，因此「进入页面才拉数据」下沉为各 View 的
         onMounted 调用父级注入的 props.load（见 PAGE_BINDINGS 中的 load 字段）。
    -->
    <router-view v-slot="{ Component }">
      <component
        :is="Component"
        v-if="Component"
        ref="chatViewRef"
        v-bind="pageView.props"
        v-on="pageView.on"
      >
        <!--
          文件 / Git / 终端 抽屉内容（仅聊天页使用）
          三个组件都以「当前 Agent 工作目录」为根，切换 Agent 时由 chatProjectRoot 驱动重载
        -->
        <template #drawer="{ tab }">
          <!--
            @open-file：抽屉里的文件树是「内嵌编辑」模式，点文件直接在树下面打开。
            但用户有时想把它摊到右侧标签里（能分屏、能同时开多个），
            这个绑定就是「抽屉 → 标签」的出口。
          -->
          <ProjectFileTree
            v-if="tab === 'files'"
            :root="chatProjectRoot"
            @open-file="onDrawerOpenFile"
          />
          <GitChangePanel v-else-if="tab === 'git'" :root="chatProjectRoot" />
          <!-- 终端：多标签 + 会话保活（收起抽屉 / 切走 tab 都不结束 shell） -->
          <TerminalTabs v-else scope="drawer" :root="chatProjectRoot" />
        </template>
      </component>
    </router-view>

  </AppShell>

  <!-- 全局搜索（双击 Shift）：遮罩 + 结果列表，Teleport 到 body -->
  <GlobalSearchPalette
    v-model:open="globalSearchOpen"
    :root="chatProjectRoot"
    @open="onGlobalSearchOpen"
  />

  <!-- 聊天页附属浮层（Teleport 到 body / 隐藏 input，放在 AppShell 之外避免破坏 v-if 链） -->
  <ChatModelPicker
    v-model:open="chatModelPickerOpen"
    :providers="chatProviderOptions"
    :provider-code="chatProviderCode"
    :models="availableModels"
    :model="chatModel"
    :thinking-mode="chatThinkingMode"
    :execution-mode="chatExecutionMode"
    @apply="onChatModelApply"
  />
  <input
    ref="chatFileInput"
    type="file"
    multiple
    style="display: none"
    @change="onChatFileChange"
  />
  <!-- 改动回滚面板：由概览条「N 个文件改动」或状态栏「改动/回滚」打开，回滚成功后刷新统计 -->
  <ChangeReview
    v-model:open="chatChangesOpen"
    :session-id="chatSessionId"
    :turn-hints="chatSnapshotHints"
    :project-root="chatProjectRoot"
    @changed="loadChatChanges()"
  />

  <!-- 历史文件选择器：从聊天输入区的「附件 → 用历史文件」打开，选中后并入附件区 -->
  <FilePickerDialog
    v-model:open="chatFilePickerOpen"
    :attached-ids="chatAttachedIds"
    @pick="onFilePickerPick"
  />

  <!-- 本轮协作清单：消息行「🤖 子Agent / ⇄ 委托」标签点击后弹出 -->
  <TurnAgentsPopover
    v-if="collabPopoverTurnId"
    :items="collabPopoverItems"
    @close="collabPopoverTurnId = ''"
  />

  </template>

  <!--
    全局反馈层：Toast / Confirm / Prompt / 图片灯箱均 Teleport 到 body，不参与 AppShell 的栅格布局。
    放在 v-if / v-else 之外：登录页也要用（登录失败提示、退出确认框）。
  -->
  <ToastHost />
  <ConfirmHost />
  <PromptHost />
  <!-- F14：全站图片放大（调用方只需 import { openLightbox }） -->
  <LightboxHost />
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, isRef, nextTick, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppShell from './layouts/AppShell.vue'
import ToastHost from './components/ToastHost.vue'
import ConfirmHost from './components/ConfirmHost.vue'
import { toast } from './utils/toast'
/* 输出速率的 token 口径与消息用量、上下文统计共用一套，不另立公式 */
import { estimateTokenCount } from './utils/tokenCalculator'
import { confirm, confirmDelete } from './utils/confirm'
import { prompt } from './utils/prompt'
import PromptHost from './components/PromptHost.vue'
import LightboxHost from './components/LightboxHost.vue'
import { useUserStore } from './store/user'
import { useSettingsStore } from './store/settings'
import { useFileRefStore } from './store/file-ref'
import { clearSession } from './utils/session'
/* token 失效出口：聊天流里的 401 / 「登录已过期」必须把用户送回登录页（见 consumeChatStream 的 catch） */
/* 登录成功出口：重新登录后清掉各页残留的鉴权错误（否则「LLM 提供商」等页会一直显示「未登录」） */
import { notifyUnauthorized, onLoginSuccess, onAuthCleared, readStoredTokenFresh } from './utils/http-client'
import { logout as apiLogout } from './api/user'
import type { ApprovalPayload, ConversationDetail } from './views/ChatView.vue'
import ChatModelPicker from './components/ChatModelPicker.vue'
/*
 * 全局搜索（双击 Shift）：跨文件找「文件名 + 文件内容」。
 * 异步加载：它自带一套面板 + 搜索请求逻辑，而这个入口是低频的，
 * 没必要让首屏为它多下载几 KB（与终端、编辑器同一策略）。
 */
const GlobalSearchPalette = defineAsyncComponent(() => import('./components/GlobalSearchPalette.vue'))
import FilePickerDialog from './components/FilePickerDialog.vue'
import type { AgentPickerItem } from './components/ChatAgentPicker.vue'
import { useWorkspaceStore } from './store/workspace'
/* 聊天页右侧抽屉三件套：文件树 / Git 变更 / 终端（均以当前 Agent 工作目录为根） */
import ProjectFileTree from './components/ProjectFileTree.vue'
import GitChangePanel from './components/GitChangePanel.vue'
/*
 * 终端标签组按需加载：它引入了 xterm.js（约 300KB），而终端只是抽屉里的一个 tab。
 * 静态 import 会让 xterm 进入主 chunk、拖慢首屏；改成异步组件后只在第一次点「终端」时才加载。
 *
 * 换掉直接用 TerminalPanel 的原因：抽屉切到别的 tab 时 TerminalPanel 会被卸载，
 * 而它自己就是会话宿主（卸载即 kill PTY）—— 现在由 TerminalTabs 管标签、
 * 会话存在池子里，切 tab / 收起抽屉都不会把正在跑的 shell 关掉。
 */
const TerminalTabs = defineAsyncComponent(() => import('./components/TerminalTabs.vue'))
/* 聊天页改动回滚面板（快照 / 逐文件 / 全量回滚） */
import ChangeReview from './components/ChangeReview.vue'
import { executeRollback, getSessionChanges, listSnapshots, previewRollback } from './api/snapshot'
import type { SessionChanges } from './api/snapshot'
import type { AgentItem } from './components/AgentCard.vue'
import type { ScheduleTaskItem } from './components/ScheduleTaskRow.vue'
import type { FileItem } from './components/FileRow.vue'
import type { ProviderItem } from './components/ProviderRow.vue'
import type { ProviderBalanceModel } from './components/ProviderEditDrawer.vue'
import type { UserItem } from './components/UserRow.vue'
import type { UserSavePayload } from './components/UserEditDrawer.vue'
import { hasCharacterProfile } from './utils/character-profile'
import type { ChatMessageModel } from './components/ChatMessage.vue'
/* 任务清单类型与统计口径统一收敛在 utils/task-list（F12：补优先级 / 依赖 / 阻塞） */
import type { TaskItem } from './utils/task-list'
import type { Attachment } from './components/ChatComposer.vue'
import { groupConversationsByTime } from './menu.config'
/* ---- L1 数据层：真实接口（2026-12-05 容器化：Provider 列表/操作已下沉到 useProviderList / useProviderPage） ---- */
/* ---- L4 逐页接线：运行日志（2026-12-05 容器化：API 已下沉到 useLogsPage） ---- */
/* ---- 外观设置（2026-12-05 容器化：页面直连 settingsStore，App.vue 不再转发） ---- */
/* ---- L4 逐页接线：智能体（CRUD） ---- */
import {
  listAgentConfigs,
  createAgentConfig,
  updateAgentConfig,
  updateAgentRuntime,
  deleteAgentConfig,
  setDefaultAgentConfig
} from './api/agent-config'
import type { AgentConfig } from './api/agent-config'
import type { AgentProviderOption } from './components/AgentEditDrawer.vue'
/* ---- P2 / F18：工具注册表（智能体「工具集」的真实数据源，替代写死的假 key） ---- */
/* ---- AI 浏览器：窗口状态已拆到 composables/useSubAgentTracking.ts（2026-12-05） ---- */
import { ensureToolRegistry, parseToolNames, toToolGroups } from './utils/tool-catalog'
import type { ToolGroup } from './utils/tool-catalog'
/* ---- L4 逐页接线：聊天页（SSE 流式 + 审批回执 + 会话管理） ---- */
import {
  streamChat,
  taskStream,
  checkActiveTask,
  cancelTask,
  optimizePrompt,
  supplementRequest,
  getCompactionStatus
} from './api/chat'
import type { StreamChatEvent } from './api/chat'
import {
  getConversationList,
  getConversationMessages,
  getConversationMessagesPage,
  processMessageGroups,
  deleteConversation,
  deleteMessagesFromTurn,
  updateConversationName
} from './api/conversation'
import { submitAnswer } from './api/askUser'
/* uploadFileAsset 已由「文件资产」段统一导入（图片粘贴复用同一条通道） */
import {
  toChatMessages,
  parseTaskManagerOutput,
  toApprovalPayload,
  abbreviate
} from './utils/chat-mapper'
import type { AskUserEventData } from './utils/chat-mapper'
import type { ProcessItem, ToolCallItem, MessageFileAsset } from './components/ChatMessage.vue'
import { renderMarkdown, renderMarkdownLight } from './utils/markdown'
/* 技能命中解析：实时流（tool_call_start.summaries / 工具输出）与历史回放共用同一套规则 */
import {
  mergeSkillHits,
  parseSkillHitFromToolOutput,
  parseSkillHitsFromSummaries
} from './utils/skill-hit'
/* 工具输出展示截断：保头去尾（尾部特殊块 [TOOL_RESULT] / ---TASK_JSON--- 单独保留） */
import { clipToolDetail } from './utils/tool-render'
/* ---- 成本可观测：会话 / 单轮真实用量（聊天页每轮成本 + 输入区底部会话合计） ---- */
/* 2026-12-05：用量状态与拉取已拆到 composables/useChatUsage.ts，App.vue 只消费返回值 */
import { useChatUsage } from './composables/useChatUsage'
/* 2026-12-05：子Agent / 浏览器 / 委托心跳三套轮询已拆到独立 composable；
   2026-12-08：委托心跳再拆为 useDelegateTracking（SSE 驱动，与轮询域不同） */
import { useSubAgentTracking } from './composables/useSubAgentTracking'
import { useDelegateTracking } from './composables/useDelegateTracking'
import { fromSubAgentRun, fromInvokeRecord, groupByTurn, type CollaborationRef } from './utils/collaboration'
import TurnAgentsPopover from './components/TurnAgentsPopover.vue'
/* 2026-12-05：聊天 SSE 消费循环已拆到独立 composable */
import { useChatStream } from './composables/useChatStream'
/* 2026-12-05：聊天发送编排（发送/停止）已拆到独立 composable */
import { useChatSend, type ChatAttachment } from './composables/useChatSend'
/* 2026-12-05：Provider 列表（跨页共享）已下沉到模块级单例 */
import { useProviderList } from './composables/useProviderList'
/* 2026-12-05：Agent 列表（跨页共享）已下沉到模块级单例 */
import { useAgentList, type AgentRow } from './composables/useAgentList'
/* ---- F05 子Agent面板 + 委托心跳：状态与轮询已拆到 useSubAgentTracking（2026-12-05） ---- */
/* ---- 智能体互调（agent_invoke）全局活动：与 fork 子Agent 是两套东西 ---- */
import { fetchAgentActivity } from './api/agent-activity'
import type { AgentActivityItem, AgentActivitySnapshot } from './api/agent-activity'
import { summarizeAgentActivity, type AgentActivitySummary } from './utils/agent-activity'
import { mayForkSubAgent, parseServerTime } from './utils/agent-event'
/* ---- L4 逐页接线：技能（按 userId 隔离的 CRUD） ---- */
import { listSkills } from './api/skill'
/* ---- L4 逐页接线：MCP 服务器（2026-12-05 容器化：API 调用已下沉到 useMcpPage） ---- */
/* ---- L4 逐页接线：踩坑经验（2026-12-05 容器化：API 调用已下沉到 useLessonsPage） ---- */
/* ---- L4 逐页接线：数据库连接（2026-12-05 容器化：API 调用已下沉到 useDbPage） ---- */
/* ---- L4 逐页接线：文件资产（2026-12-05 容器化：分页/上传/删除/云端清理已下沉到 useFilesPage） ---- */
import {
  /* 消息附件历史回显：按 conversationId + withRefs 拉引用，再按 messageId 映射到气泡 */
  listFileAssets,
  /* 聊天附件缩略图 / 粘贴预览：preview 接口需鉴权头，仍由 App.vue 拉 blob */
  getFilePreviewBlobUrl,
  uploadFileAsset,
  formatAssetSize,
  fileAssetDisplayName,
  isImageMime,
  docTypeOf,
  docTypeIcon
} from './api/file-asset'
import type { FileAssetData } from './api/file-asset'
/* ---- 身份预热：技能页依赖 userId，首屏直达时身份可能还在异步拉取中 ---- */
import { ensureIdentity, refreshProfile } from './utils/session'
/* ---- L4 逐页接线：设备互联（2026-12-05 容器化：API 已下沉到 useP2pPage） ---- */
/* ---- L4 逐页接线：数据管理（2026-12-05 容器化：API 已下沉到 useDataPage） ---- */
/* ---- L4 逐页接线：用户管理（2026-12-05 容器化：API 已下沉到 useUsersPage） ---- */
/* ---- L4 逐页接线：菜单权限（2026-12-05 容器化：API 已下沉到 usePermissionsPage） ---- */

/* ============================ 通用工具 ============================ */
/* 2026-12-05：readErrorMessage 抽到 utils/api-error.ts（页面 composable 也要用同一份） */
import { readErrorMessage } from './utils/api-error'
/* 2026-12-05：后端时间串格式化抽到 utils/time-text.ts（多页共用） */
import { normalizeTimeText } from './utils/time-text'

/**
 * 本地时间格式化（`yyyy-MM-dd HH:mm:ss`）
 * ----------------------------------------------------------------------------
 * 原定义在「DEMO：定时任务」段里，L4 第四批把该段换成真实接口后仍需保留：
 * `daysAgoStr()` 以及聊天页的 DEMO 时间都依赖它。
 */
function toLocalStr(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:00`
}

/** 相对今天 N 天的本地时间串（仅 DEMO 数据用；真实数据的时间由后端返回） */
function daysAgoStr(days: number): string {
  return toLocalStr(new Date(Date.now() - days * 86_400_000))
}



/* ============================ 全局 UI 状态 ============================ */
const route = useRoute()
const router = useRouter()

/**
 * 当前页面 = 当前路由 path（L0 装配时打通）
 * ----------------------------------------------------------------------------
 * 骨架原本是 `const activeKey = ref('/chat')` + `v-if` 切页面，地址栏完全不参与，导致：
 *   · 刷新后永远回到聊天页，无法保持当前位置；
 *   · 无法用 URL 直达某个管理页（/logs、/users …），router/index.ts 的路由表形同虚设；
 *   · 侧栏「更多」里的一级导航与浏览器前进/后退失效。
 * 改成与 route.path 双向绑定后，`activeKey.value = '/logs'` 等价于 `router.push('/logs')`，
 * 因此 App.vue 内原有的赋值写法（onSelectMenu / onSettingsNavigate / onAgentSelect …）无需改动。
 */
const activeKey = computed({
  get: () => route.path,
  set: (path: string) => {
    if (path !== route.path) void router.push(path)
  }
})

/**
 * 当前是否停在独立全屏页（登录页 / 新手引导页）。
 *
 * <p>这两页要脱离 AppShell（无侧栏 / 会话列表 / 状态栏 / 用户菜单），
 * 模板据此在两套布局之间切换。用判等而非前缀匹配：两页都是唯一入口，没有子路由。</p>
 */
const isLoginPage = computed(() => route.path === '/login' || route.path === '/welcome')

/**
 * 是否运行在 Electron 桌面壳里（`preload.js` 注入的 `window.electronAPI`）。
 *
 * <p>模板据此渲染窗口拖拽条 `.cc-titlebar`。桌面壳是 `titleBarStyle: 'hidden'`
 * 的无边框窗口：没有拖拽条就拖不动窗口，且右上角内容会被原生窗口按钮压住。
 * 拖拽条放在登录页/主界面分支之外，两套布局都能拖。</p>
 *
 * <p>`<html>` 上的 `cc-electron` 类由 index.html 的早期脚本先挂一次（避免首帧闪动），
 * 这里只做渲染判定，不重复操作 DOM。</p>
 */
const isElectron = typeof window !== 'undefined' && Boolean((window as any).electronAPI)
/* ============================ 身份（L3 路由权限） ============================ */
/**
 * 全局用户状态：userInfo 由 `utils/session.ts` 的 `ensureIdentity()` 拉取
 * （`GET /api/user/current`）并持久化，因此刷新后侧栏权限不会闪变。
 */
const userStore = useUserStore()

/**
 * 全局外观状态（主题 / 背景图 / 透明度 / 模糊）
 * ----------------------------------------------------------------------------
 * 由 `store/settings.ts` 统一持有并持久化到 localStorage；
 * 只有背景图文件本身走后端（`POST /api/appearance/background`），其余设置不入库
 * （与旧前端 `frontend/src/store/settings.ts` 一致）。
 * `layouts/AppShell.vue` 直接读同一个 store 应用主题与背景，因此这里改设置界面立刻生效。
 */
const settings = useSettingsStore()

/**
 * 跨页文件引用（文件管理页「引用到聊天」→ 聊天附件区）。
 * 轻量、无持久化：只在一次页面跳转之间传递，取走即清空。
 */
const fileRefStore = useFileRefStore()

/** 是否管理员：侧栏菜单过滤与设置页入口共用，与路由守卫 meta.adminOnly 同源 */
const isAdmin = computed(() => userStore.isAdmin)

/** 用户名：真实身份优先；后端不可用时回落演示名，避免顶部信息空白 */
const userName = computed(
  () => userStore.userInfo?.nickname || userStore.userInfo?.username || '程序员小王'
)

/**
 * 当前用户头像（图片 URL / emoji / 单字）。
 *
 * <p>数据来源：`ensureIdentity()` 在拿到 `/user/current` 后会补一次 `/user/profile`，
 * 把 avatar / nickname 一并写进 pinia（已持久化，刷新不闪）。空串时由组件用昵称首字兜底。</p>
 */
const userAvatar = computed(() => userStore.userInfo?.avatar || '')

/**
 * 当前登录用户 id
 * ----------------------------------------------------------------------------
 * `GET /api/skills` 的 `userId` 是**必填**参数（后端按 user_id 隔离技能），
 * 且 `PUT/DELETE /skills/{id}` 会校验技能归属，传错会抛 SecurityException。
 * 身份由 `utils/session.ts` 的 `ensureIdentity()`（`GET /api/user/current`）写入 store，
 * 隐形登录默认账号为 admin（userId=1）。
 */
const currentUserId = computed(() =>
  Number(userStore.userInfo?.id ?? userStore.userInfo?.userId ?? 0)
)

/* ============================ 聊天页：真实接口 ============================ */
/**
 * 数据接缝（`/api/conversation` + `/api/deepseek`）：
 *   GET    /conversation/list?agentConfigId=      → 会话列表（侧栏分组）
 *   GET    /conversation/{id}/messages/page       → 按轮次分页的历史消息（游标 beforeId）
 *   DELETE /conversation/{id}                     → 删除会话（连带消息）
 *   POST   /deepseek/chat/stream                  → SSE 流式对话（content/thinking/tool_call_start/ask_user/task_error）
 *   POST   /deepseek/answer                       → ask_user 回执（approve / approve_all / reject / custom）
 *   GET    /deepseek/task/{id}                    → 后台任务状态（刷新页面后重连）
 *   GET    /deepseek/task/{id}/stream?cursor=     → 后台任务增量事件流
 *   POST   /deepseek/task/{id}/cancel             → 取消后台任务
 *   POST   /deepseek/upload                       → 附件暂存（LLM 用 chat_attachment 工具读取）
 *
 * 与旧项目的差异（有意简化）：
 *  1) 只维护「当前会话」的消息数组，不做多会话并行流（旧项目 backgroundStreams）；
 *  2) 历史消息里的「文件改动统计」需要快照接口，本轮未接 → 概览条只显示工具调用与上下文；
 *  3) 会话重命名未做（旧项目走 Input 弹窗），仅提供删除。
 */
/** 聊天附件类型已随发送编排下沉到 composables/useChatSend.ts（2026-12-05） */

/** 历史消息分页轮数（一轮 = 一次提问 + 该轮全部回复） */
const CHAT_PAGE_ROUNDS = 5

/**
 * 当前页面组件实例（动态组件 + 同名 ref）
 * ----------------------------------------------------------------------------
 * 只有聊天页真正实现 getDraft / setDraft（见 ChatView 的 defineExpose），
 * 其余页面拿到的是自身实例，调用处一律用可选链兜底。
 */
const chatViewRef = ref<{
  getDraft?: () => string
  setDraft?: (value: string) => void
  /** 回填优化结果并记录撤销快照（快照由 ChatView 持有，草稿再变即失效） */
  applyOptimizedDraft?: (before: string, result: string) => void
  /** 打开「智能体协作」面板（侧栏协作入口用；ChatView 未挂载时可选链兜底） */
  openActivityPanel?: () => void
} | null>(null)
const chatFileInput = ref<HTMLInputElement | null>(null)

/** 右侧工作区（多标签）：抽屉里的「在标签中打开」需要它来开标签 */
const workspace = useWorkspaceStore()

/**
 * 抽屉里的文件树请求「在标签中打开」。
 *
 * <p>抽屉的文件树是内嵌编辑模式（点文件直接在树下面打开），标签区则是另一个独立实例
 * （{@code external-open}，点文件开新标签）。两者是同一份文件的两个视图，
 * 用户会想「这个文件我摊开看」——这就是那个出口。</p>
 *
 * <p>打开失败只可能是标签数到上限（{@code openTab} 返回 null），必须告诉用户，
 * 否则表现为「点了没反应」。</p>
 */
function onDrawerOpenFile(path: string) {
  const id = workspace.openTab('file', { path })
  if (!id) {
    toast.error('标签已达上限', { description: '请先关闭几个标签再试' })
  }
}

/* ---------------- 全局搜索（双击 Shift） ---------------- */

const globalSearchOpen = ref(false)

/**
 * 双击 Shift 唤起全局搜索。
 *
 * <p>只统计「单独按下 Shift」的 keydown（带 repeat 的不算：一直按住会连发），
 * 两次间隔 < 400ms 视为双击。不监听 keyup：部分输入法 / 系统会把 Shift 的 keyup 吞掉，
 * 用 keydown 最稳。</p>
 *
 * <p>不拦截默认行为：Shift 本身不产生字符，双击不会污染输入框。</p>
 */
let lastShiftAt = 0
function onGlobalSearchKeydown(event: KeyboardEvent) {
  if (event.key !== 'Shift' || event.repeat) return
  /*
   * 输入框 / 多行文本框里不接管：中文输入法切中英文就是按 Shift，
   * 在聊天框里打字时弹一个全屏搜索面板会直接打断输入。
   * CodeMirror 编辑区是 contenteditable，这里刻意不排除 —— 那正是「在编辑器里双击 Shift」的场景。
   */
  const target = event.target as HTMLElement | null
  const tag = target?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA') return
  const now = Date.now()
  if (now - lastShiftAt < 400) {
    lastShiftAt = 0
    globalSearchOpen.value = true
    return
  }
  lastShiftAt = now
}

onMounted(() => window.addEventListener('keydown', onGlobalSearchKeydown))
onBeforeUnmount(() => window.removeEventListener('keydown', onGlobalSearchKeydown))

/** 搜索结果点击：开文件标签，命中文本时带上行号跳过去 */
function onGlobalSearchOpen(payload: { path: string; line: number }) {
  const id = workspace.openTab('file', { path: payload.path, line: payload.line || undefined })
  if (!id) toast.error('标签已达上限', { description: '请先关闭几个标签再试' })
}

/** 侧栏会话列表（真实数据） */
const conversationList = ref<
  Array<{
    id: string
    title: string
    updatedAt: number
    running?: boolean
    pending?: boolean
    /** 该会话所属 Agent（后端 Conversation.agentConfigId）：历史消息头据此还原 Agent 名与头像 */
    agentConfigId?: number | null
  }>
>([])
const conversationLoading = ref(false)
const conversationError = ref('')
/**
 * 会话 → 所属 Agent 的登记表（跨 Agent 保留）。
 *
 * <p>侧栏列表只装「当前 Agent」的会话，切换 Agent 后旧会话就不在列表里了。
 * 但多任务并行时，任务浮层要展示别处（可能属于另一个 Agent）的进度，
 * 点进去还得先切回那个 Agent —— 所以归属关系单独记一份，不随列表清空。</p>
 */
const conversationAgentMap = ref<Record<string, number>>({})
/**
 * 会话标题登记表（跨 Agent 保留）。
 * 切到别的 Agent 后旧会话不在列表里，但任务浮层、后台完成提示仍要显示它的名字。
 */
const conversationTitleMap = ref<Record<string, string>>({})

/**
 * 侧栏分组：在真实会话列表上叠加「运行中 / 等待确认 / 任务进度」三个实时标记。
 *
 * <p>running 表示该会话的 SSE 流正在本页后台消费；pending 表示它在等 ask_user 回执；
 * taskDone/taskTotal 是它的 task_manager 清单进度。三者都由下面的分片状态派生，
 * 不写进 conversationList（避免刷新列表时被覆盖）。</p>
 *
 * <p>多任务并行时，用户在当前会话里看不到后台会话的任务进度，侧栏这个
 * `3/5` 徽章是唯一的全局视图（点开任务浮层还能看到分组明细）。</p>
 */
const conversationGroups = computed(() =>
  groupConversationsByTime(
    conversationList.value.map(item => {
      const list = taskMap.value[item.id] ?? []
      return {
        ...item,
        running: !!streamingMap.value[item.id],
        pending: !!pendingMap.value[item.id],
        taskDone: list.filter(t => t.status === 'done').length,
        taskTotal: list.length
      }
    })
  )
)

const activeConversationId = ref('')

/* ------------------------------------------------------------------ *
 * 多会话并行流（C 档）
 * ------------------------------------------------------------------
 * 早期实现是单例：messages / isStreaming / approval / chatAbort 各只有一份，
 * 切会话必须先 abort 前端流，否则两条会话的增量会写进同一个数组。
 *
 * 现在按「会话 key」分片存放，切走**不再 abort**：后台继续消费 SSE，
 * 切回来直接看到已经长出来的内容（与旧项目 backgroundStreams 同思路）。
 *
 * 会话 key 有两种形态：
 *   1) 已落库会话 → `String(conversationId)`，如 "2"；
 *   2) 新会话（后端尚未在首个 SSE 事件返回 id）→ `draft-<时间戳>`，
 *      首事件带回真实 id 后整体迁移（见 migrateConversationKey）。
 */
/** 新会话草稿 key 前缀 */
const DRAFT_PREFIX = 'draft-'

/** 每个会话的消息数组（key 见上） */
const messagesMap = ref<Record<string, ChatMessageModel[]>>({})

/**
 * 会话 → 上下文压缩运行状态。
 *
 * <p>两个来源：</p>
 * <ul>
 *   <li>守卫压缩：请求内 SSE {@code compaction_status} 事件，每 15s 一条 running；</li>
 *   <li>异步预压缩：请求结束后才开始，SSE 已关闭，只能轮询 {@code /compaction/status}。</li>
 * </ul>
 *
 * <p>同一个会话只保留「最新一条」——新状态直接覆盖旧状态，
 * 不会再像 reasoning 通道那样把「已用 15s / 已用 30s…」累加成一串。</p>
 */
const compactionMap = ref<Record<string, {
  running: boolean
  elapsedSec: number
  phase?: string
  message?: string
  /** 分批进度：第几批 / 总批数（0 表示无批次信息） */
  batch?: number
  totalBatches?: number
}>>({})

/** 当前会话的压缩状态（ChatView / ChatComposer 据此显示状态条并锁定输入） */
const chatCompaction = computed(() => {
  const key = activeConversationId.value
  return key ? compactionMap.value[key] : undefined
})

/** 会话 → 压缩状态轮询定时器 */
const compactionPollTimers = new Map<string, ReturnType<typeof setInterval>>()
/** 连续探测到「未压缩」的次数：异步任务在请求结束后才提交，前两次 false 不能立刻停 */
const compactionPollMisses = new Map<string, number>()

function setCompactionState(
  key: string,
  state: { running: boolean; elapsedSec: number; phase?: string; message?: string; batch?: number; totalBatches?: number }
) {
  /*
    内容完全相同时不重写（2026-12-06）。

    <p>压缩期间状态有两个来源（请求内 SSE + 请求外轮询），同一条状态会被重复推上来；
    原实现每次都生成新对象，依赖它的 computed 与页面视图跟着重算，等于整页重渲染。</p>

    <p>注意：running 期间 elapsedSec 会持续递增，那种情况本来就需要更新 —— 这条挡的是
    「字段全等」的重复推送，不是「不刷新界面」。</p>
   */
  const prev = compactionMap.value[key]
  if (prev
      && prev.running === state.running
      && prev.elapsedSec === state.elapsedSec
      && prev.phase === state.phase
      && prev.message === state.message
      && prev.batch === state.batch
      && prev.totalBatches === state.totalBatches) {
    return
  }
  compactionMap.value = { ...compactionMap.value, [key]: state }
}

function stopCompactionPoll(key: string) {
  const timer = compactionPollTimers.get(key)
  if (timer !== undefined) {
    clearInterval(timer)
    compactionPollTimers.delete(key)
  }
  compactionPollMisses.delete(key)
}

async function pollCompactionStatus(key: string) {
  const conversationId = Number(key)
  if (!Number.isFinite(conversationId) || conversationId <= 0) {
    stopCompactionPoll(key)
    return
  }
  const status = await getCompactionStatus(conversationId)
  if (status.compacting) {
    compactionPollMisses.set(key, 0)
    setCompactionState(key, {
      running: true,
      elapsedSec: status.elapsedSec || 0,
      phase: status.phase,
      message: '正在整理历史上下文…',
      batch: status.batch || 0,
      totalBatches: status.totalBatches || 0
    })
    return
  }
  const misses = (compactionPollMisses.get(key) || 0) + 1
  compactionPollMisses.set(key, misses)
  // 连续 3 次 false（约 6s）才认定结束：异步压缩在流 doOnComplete 后才提交，
  // 前端 finally 可能先于后端挂锁，第一次探测几乎必然读到 false。
  if (misses >= 3) {
    stopCompactionPoll(key)
    setCompactionState(key, { running: false, elapsedSec: 0 })
    // 异步压缩已结束：真实上下文大小可能刚变小，拉一次后端口径覆盖旧值
    void refreshRealContextTokens(key)
  }
}

/** 开始轮询某会话的异步压缩状态（请求流结束后调用；已有轮询则复用） */
function startCompactionPoll(key: string) {
  if (compactionPollTimers.has(key)) return
  compactionPollMisses.set(key, 0)
  void pollCompactionStatus(key)
  const timer = setInterval(() => void pollCompactionStatus(key), 2000)
  compactionPollTimers.set(key, timer)
}

/** 当前会话的消息（模板与 ChatView 只关心这个派生值） */
const messages = computed<ChatMessageModel[]>(() => messagesMap.value[activeConversationId.value] ?? [])

/**
 * 本轮协作项（按 turnId 分组）：fork 子Agent（内存列表含终态）+ 委托历史（落库）。
 *
 * <p>消息行只挂「该轮最后一条 assistant 消息」，与用量展示口径一致；
 * 无 turnId 的项不参与挂载（不虚构归属），只出现在面板里。</p>
 */
const collaborationsByTurn = computed<Record<string, CollaborationRef[]>>(() => {
  const key = activeConversationId.value
  const refs: CollaborationRef[] = []
  for (const run of subAgentMap.value[key] ?? []) {
    refs.push(fromSubAgentRun(run, key))
  }
  for (const record of chatDelegateHistory.value) {
    refs.push(fromInvokeRecord(record, key))
  }
  return groupByTurn(refs)
})

/** 消息 + 协作入口（只在有协作项时替换对象，避免无协作时无谓重渲染） */
const messagesWithCollaborations = computed<ChatMessageModel[]>(() => {
  const list = messages.value
  const byTurn = collaborationsByTurn.value
  if (!Object.keys(byTurn).length) return list
  const lastAssistantByTurn: Record<string, number> = {}
  list.forEach((msg, index) => {
    if (msg.role === 'assistant' && msg.turnId) lastAssistantByTurn[msg.turnId] = index
  })
  return list.map((msg, index) => {
    if (msg.role !== 'assistant' || !msg.turnId) return msg
    const refs = byTurn[msg.turnId]
    if (!refs || lastAssistantByTurn[msg.turnId] !== index) return msg
    return { ...msg, collaborations: refs }
  })
})

/** 本轮协作清单浮层（turnId 为空=关闭） */
const collabPopoverTurnId = ref('')
const collabPopoverItems = computed(() => collaborationsByTurn.value[collabPopoverTurnId.value] ?? [])

function onOpenCollaborations(msg: ChatMessageModel) {
  if (!msg.turnId) return
  collabPopoverTurnId.value = msg.turnId
}

/* 委托历史：切会话拉一次（草稿没有落库 id，等转正后再拉） */
watch(
  () => activeConversationId.value,
  key => {
    const sessionId = keyToSessionId(key)
    if (sessionId) void loadDelegateHistory(key, sessionId)
  },
  { immediate: true }
)

/** 取某个会话的消息数组（不存在则建空数组，便于直接 push） */
function convMessages(key: string): ChatMessageModel[] {
  if (!messagesMap.value[key]) messagesMap.value[key] = []
  return messagesMap.value[key]
}

/** 会话显示名（用于后台完成 / 等待确认的提示文案） */
function conversationTitleOf(key: string): string {
  return conversationList.value.find(c => c.id === key)?.title || conversationTitleMap.value[key] || '新会话'
}

/**
 * 某个会话所属 Agent 的名称/头像。
 *
 * <p>消息表里不存「这条回复来自哪个 Agent」，只能按会话的 `agentConfigId` 在 Agent 列表里反查。
 * 不直接用「当前选中的 Agent」：多会话并行后，后台会话可能属于另一个 Agent，用当前 Agent
 * 兜底会把别人的名字/头像挂到它的回复上。</p>
 *
 * <p>反查不到（Agent 列表还没加载完 / 会话指向已删除的 Agent）时才回落到当前 Agent，
 * 最终由 ChatMessage 组件用「编码助手」兜底。</p>
 */
function agentMetaOf(agentConfigId?: number | null): { name?: string; avatar?: string } {
  const id = agentConfigId ? Number(agentConfigId) : currentAgentId.value
  const found = id ? agentList.value.find(a => Number(a.id) === id) : undefined
  return {
    name: found?.name || currentAgent.value?.name,
    avatar: found?.avatar || currentAgent.value?.avatar
  }
}

/* ==================== 任务计时与实时输出速率 ==================== */

/**
 * 会话 → 本轮任务真实开始时间（epoch 毫秒）。
 *
 * <p>为什么挂在 App 上：ChatView 随路由真实卸载，组件里记的 Date.now() 跟着消失，
 * 用户切到別的页面再回来就会看到计时从 0 重来 —— 那是页面存活时长，不是任务用时。
 * 这个值还必须能被「刷新页面后从后端恢复」写入（checkChatActiveTask 用 agent_task.created_at）。</p>
 */
const runStartedAtMap = ref<Record<string, number>>({})

/** 会话 → 实时输出速率（token/s）；0 = 暂无数据 */
const streamRateMap = ref<Record<string, number>>({})

/**
 * 速率统计中间量（普通 Map，不参与渲染）。
 *
 * <p>存的是**最近几秒的增量样本**，而不是「本轮累计」：累计平均会被开头的慢速段
 * 长期拖住 —— 跑了十分钟的任务，数字几乎不动，根本看不出「现在快不快」。
 * 样本滑出窗口就丢弃，算出来的才是真实时速率。</p>
 */
const streamRateStat = new Map<string, { samples: Array<{ at: number; tokens: number }>; lastAt: number; pushedAt: number }>()

/** 相邻两帧间隔超过它即视为「不在生成」（工具执行 / 等接口 / 网络空闲） */
const GEN_GAP_LIMIT = 2500
/** 速率滑动窗口（毫秒）：3 秒足够平滑，又不至于迟钝到看不出变化 */
const RATE_WINDOW = 3000
/** 速率写回响应式的节流间隔：增量帧可达每秒数十次，没必要每帧都触发渲染 */
const RATE_PUSH_INTERVAL = 300

/**
 * 用滑动窗口算当前速率（token/s）。
 *
 * <p>先后两帧间隔 > GEN_GAP_LIMIT 的那一段不进分母（那是工具执行 / 等接口的空档），
 * 分子仍然计 tokens —— 空档前后的产出都是模型真的生成的。</p>
 */
function currentRate(samples: Array<{ at: number; tokens: number }>): number {
  if (samples.length < 2) return 0
  let tokens = 0
  let genMs = 0
  for (let i = 0; i < samples.length; i += 1) {
    tokens += samples[i].tokens
    if (i > 0) {
      const gap = samples[i].at - samples[i - 1].at
      if (gap <= GEN_GAP_LIMIT) genMs += gap
    }
  }
  if (genMs <= 0) return 0
  return tokens / (genMs / 1000)
}
/**
 * 会话 → 「很久没有增量了」的定时器。
 *
 * <p>速率是「近期输出速度」，不是「历史平均速度」：模型去跑工具时 SSE 会安静下来，
 * 如果不把旧数字抹掉，用户会看到一个不动的 45 tok/s 而以为模型还在吐字。
 * 静默超过 GEN_GAP_LIMIT 就把该会话的速率清空（runbar 不再显示这一项）。</p>
 */
const rateIdleTimers = new Map<string, number>()

/**
 * 记录一次流式增量，更新该会话的输出速率。
 *
 * @param text 本次增量文本（思考与正文都算 —— 推理模型的 token 大头常在思考里）
 */
function noteStreamDelta(key: string, text: string) {
  if (!key || !text) return
  const now = Date.now()
  const tokens = estimateTokenCount(text)
  let stat = streamRateStat.get(key)
  if (!stat) {
    stat = { samples: [], lastAt: now, pushedAt: 0 }
    streamRateStat.set(key, stat)
  }
  /*
    丢弃滑出窗口的样本，但至少保留 1 个更早的：
    只留窗口内的样本时，首尾两个间隔算不出来，窗口越短误差越大。
  */
  const cutoff = now - RATE_WINDOW
  while (stat.samples.length > 1 && stat.samples[0].at < cutoff) stat.samples.shift()
  stat.samples.push({ at: now, tokens })
  stat.lastAt = now
  /*
    静默抹除：超过 GEN_GAP_LIMIT 没有任何增量，就当成「不在生成」。
    每次增量重置一次定时器，等价于一个「最后活动时刻」监视器，但不用额外维护时间戳比较。
  */
  const idleTimer = rateIdleTimers.get(key)
  if (idleTimer) window.clearTimeout(idleTimer)
  rateIdleTimers.set(
    key,
    window.setTimeout(() => {
      rateIdleTimers.delete(key)
      if (key in streamRateMap.value) {
        const next = { ...streamRateMap.value }
        delete next[key]
        streamRateMap.value = next
      }
    }, GEN_GAP_LIMIT)
  )
  if (now - stat.pushedAt < RATE_PUSH_INTERVAL) return
  stat.pushedAt = now
  streamRateMap.value = {
    ...streamRateMap.value,
    [key]: currentRate(stat.samples)
  }
}

/** 清理某个会话的计时与速率（流结束 / 会话被删时调用） */
function clearRunMetrics(key: string) {
  if (!key) return
  streamRateStat.delete(key)
  const idleTimer = rateIdleTimers.get(key)
  if (idleTimer) {
    window.clearTimeout(idleTimer)
    rateIdleTimers.delete(key)
  }
  if (key in streamRateMap.value) {
    const nextRate = { ...streamRateMap.value }
    delete nextRate[key]
    streamRateMap.value = nextRate
  }
  if (key in runStartedAtMap.value) {
    const nextStart = { ...runStartedAtMap.value }
    delete nextStart[key]
    runStartedAtMap.value = nextStart
  }
}

/** 写某个会话的流式状态；顺带维护本轮任务的开始时间 */
function setStreaming(key: string, value: boolean) {
  if (!key) return
  streamingMap.value = { ...streamingMap.value, [key]: value }
  if (value) {
    /*
      起点只建一次：同一轮里 setStreaming(true) 可能被调多次（发送编排 + 恢复流），
      每次覆盖会把手动刷新时从后端取回的真实起点冲成「刚才」。
    */
    if (!runStartedAtMap.value[key]) {
      runStartedAtMap.value = { ...runStartedAtMap.value, [key]: Date.now() }
    }
  } else {
    clearRunMetrics(key)
  }
}

/** 写某个会话的审批卡片（同时维护「等待确认」标记与 uuid） */
function setApproval(key: string, payload: ApprovalPayload | null) {
  if (!key) return
  approvalMap.value = { ...approvalMap.value, [key]: payload }
  pendingMap.value = { ...pendingMap.value, [key]: !!payload }
  if (!payload) pendingUuidMap.delete(key)
}

/** 覆盖某个会话的消息数组（重新生成 / 全量刷新用） */
function setConvMessages(key: string, list: ChatMessageModel[]) {
  // 历史消息里的技能命中可能只有 "#12"（后端查名失败时的兜底）：
  // 若技能表已经在内存里，这里顺手把编号换成名字，切会话/刷新后也能显示技能名。
  messagesMap.value[key] = withSkillNames(list)
  // 历史回放没有实时流可依赖：只要看到 "#id" 就补一次技能表，否则永远只能是编号
  if (!Object.keys(skillNameMap.value).length
    && list.some(m => m.hitSkills?.some(n => /^#\d+$/.test(n)))) {
    void ensureSkillNameMap()
  }
}

/**
 * 删除某个会话的全部分片状态（会话被删 / 草稿废弃时调用）。
 *
 * <p><b>⚠️ 新增任何「按会话 key 分片」的 ref 时，必须同步加进本函数和
 * {@link migrateConversationKey}。</b>这两处此前都漏掉过同一批状态
 * （snapshotCountMap / snapshotHintMap / cursorMap / hasMoreMap / browserTabsMap /
 * conversationAgentMap / conversationTitleMap），造成的后果是「删除会话后
 * 徽章残留」「草稿转正后分页游标丢失」这类难排查的静默问题。</p>
 */
function dropConversationState(key: string) {
  if (!key) return
  const dropKey = <T>(map: Record<string, T>) => {
    if (!(key in map)) return
    const next = { ...map }
    delete next[key]
    return next
  }
  const m1 = dropKey(messagesMap.value)
  if (m1) messagesMap.value = m1 as Record<string, ChatMessageModel[]>
  const m2 = dropKey(streamingMap.value)
  if (m2) streamingMap.value = m2
  const m3 = dropKey(pendingMap.value)
  if (m3) pendingMap.value = m3
  const m4 = dropKey(approvalMap.value)
  if (m4) approvalMap.value = m4
  const m6 = dropKey(changesMap.value)
  if (m6) changesMap.value = m6
  const m7 = dropKey(supplementMap.value)
  if (m7) supplementMap.value = m7
  const m8 = dropKey(taskMap.value)
  if (m8) taskMap.value = m8
  // 子Agent / 浏览器缓存（2026-12-05 拆到 useSubAgentTracking 后统一清理，含轮询定时器）
  dropTrackingState(key)
  // 委托缓存（2026-12-08 拆到 useDelegateTracking）
  dropDelegateState(key)
  // 用量缓存：会话删了就没必要留着（数字只对那个会话有意义）
  // 用量缓存（2026-12-05 拆到 useChatUsage 后统一清理）
  dropUsageState(key)
  /*
    以下是此前遗漏的 7 个分片状态（2026-11-16 补齐）。逐个说明「不清会怎样」：
      · snapshotCountMap  —— 状态栏「N 轮可回滚」徽章常驻，删了会话还显示可回滚轮数
      · snapshotHintMap   —— 改动面板的轮次摘要占位，残留旧会话的文本
      · cursorMap / hasMoreMap —— 会话 id 若被复用（DB 自增一般不复用，但草稿 key 会），
                             新会话首次上滑会拿着旧游标，表现为「加载出重复/空的更早历史」
      · browserTabsMap    —— AI 浏览器入口在别的会话下继续显示本会话的标签
      · conversationAgentMap / conversationTitleMap —— 会话已删除，仍长期保留其标题与归属，
                             属纯内存泄漏；任务浮层也不会再引用一个已删除的会话
   */
  const m13 = dropKey(snapshotCountMap.value)
  if (m13) snapshotCountMap.value = m13
  const m14 = dropKey(snapshotHintMap.value)
  if (m14) snapshotHintMap.value = m14 as Record<string, Record<string, string>>
  const m15 = dropKey(cursorMap.value)
  if (m15) cursorMap.value = m15 as Record<string, number | null>
  const m16 = dropKey(hasMoreMap.value)
  if (m16) hasMoreMap.value = m16

  const m18 = dropKey(conversationAgentMap.value)
  if (m18) conversationAgentMap.value = m18
  const m19 = dropKey(conversationTitleMap.value)
  if (m19) conversationTitleMap.value = m19
  /*
    上下文压缩边界（2026-11-17 新增，遵循本函数注释里的约定：新增分片 ref 必须登记）。
    不清的后果：会话 id 被复用（草稿 key / DB 自增一般不重用但草稿会）时，
    新会话会继承旧会话的压缩边界 ——「上下文 xx」把不该排除的消息排掉，
    口径直接错位，且很难从界面看出原因。
  */
  const m20 = dropKey(compactedUpToMap.value)
  if (m20) compactedUpToMap.value = m20 as Record<string, number | null>
  const m21 = dropKey(compactedSummaryTokensMap.value)
  if (m21) compactedSummaryTokensMap.value = m21
  // 真实上下文大小（2026-11-25）：会话 id 被复用时会继承旧会话的数字，必须一起清

  streamAborts.delete(key)
  streamTaskIds.delete(key)
  pendingUuidMap.delete(key)
  // 会话都没了，针对它的子Agent轮询也必须停（否则定时器会一直空转）
  stopSubAgentPolling(key)
  /*
    上下文压缩状态（2026-11-26 新增，遵循本函数注释里的约定：新增分片 ref 必须登记）。
    不清的后果：
      · compactionMap 残留 → 会话 id 被复用（草稿 key 会复用）时，新会话继承旧会话的
        「正在整理上下文」锁定状态，输入框莫名其妙被锁；
      · 轮询定时器继续按已删除的会话 id 打后端。
  */
  const m23 = dropKey(compactionMap.value)
  if (m23) compactionMap.value = m23 as Record<string, { running: boolean; elapsedSec: number; phase?: string; message?: string }>
  stopCompactionPoll(key)
  // 计时与速率同样是按会话分片的临时状态，会话没了必须一起清（否则 id 被复用时继承旧计时）
  clearRunMetrics(key)
}

/**
 * 会话 key 迁移：新会话拿到真实 id 后，把草稿 key 下的一切搬到 `String(id)`。
 *
 * <p>必须整体迁移而不是「继续用草稿 key」：切走再切回时用户点的是侧栏的真实会话 id，
 * 消息、审批卡片、改动统计都要能从那个 key 取到，否则后台跑完的内容看起来凭空消失。</p>
 */
function migrateConversationKey(from: string, to: string) {
  if (!from || !to || from === to) return
  const move = <T>(map: Record<string, T>): Record<string, T> | null => {
    if (!(from in map)) return null
    const next = { ...map }
    next[to] = next[from]
    delete next[from]
    return next
  }
  const m1 = move(messagesMap.value)
  if (m1) messagesMap.value = m1 as Record<string, ChatMessageModel[]>
  const m2 = move(streamingMap.value)
  if (m2) streamingMap.value = m2
  const m3 = move(pendingMap.value)
  if (m3) pendingMap.value = m3
  const m4 = move(approvalMap.value)
  if (m4) approvalMap.value = m4
  const m6 = move(changesMap.value)
  if (m6) changesMap.value = m6
  const m7 = move(supplementMap.value)
  if (m7) supplementMap.value = m7
  const m8 = move(taskMap.value)
  if (m8) taskMap.value = m8
  // 子Agent / 浏览器缓存（2026-12-05 拆到 useSubAgentTracking 后统一迁移，含轮询定时器换 key）
  migrateTrackingKey(from, to)
  // 委托缓存（2026-12-08 拆到 useDelegateTracking）
  migrateDelegateKey(from, to)
  // 用量缓存：首轮对话时草稿 key 已经拉过一次数据和聚合结果，不迁移就要等下次刷新才显示
  // 用量缓存（2026-12-05 拆到 useChatUsage 后统一迁移）
  migrateUsageKey(from, to)
  /*
    以下 5 个是此前漏迁移的分片状态（2026-11-16 补齐）。
    迁移时机是「新会话首个 SSE 事件带回真实 id」，此刻这些值多数还没写入，
    所以漏迁移不会立刻出错；但只要在首个事件之前写过（如切会话时拉过一次
    快照计数、或浏览器标签已加载），草稿 key 上那份数据就会永久孤立：
      · snapshotCountMap —— 「N 轮可回滚」徽章丢失，新会话看不到历史可回滚轮次
      · snapshotHintMap   —— 改动面板轮次摘要丢失（缺失时显示占位文案）
      · cursorMap / hasMoreMap —— 分页游标丢失，首次上滑可能重复加载或拿空页
      · browserTabsMap    —— 「AI 浏览器」入口在本会话消失，直到下次轮询重建
    注意：这里刻意不迁移 conversationAgentMap / conversationTitleMap ——
    它们由 loadConversations 按真实 id 直接写入，草稿 key 上本来就没有有效值。
   */
  const m13 = move(snapshotCountMap.value)
  if (m13) snapshotCountMap.value = m13
  const m14 = move(snapshotHintMap.value)
  if (m14) snapshotHintMap.value = m14 as Record<string, Record<string, string>>
  const m15 = move(cursorMap.value)
  if (m15) cursorMap.value = m15 as Record<string, number | null>
  const m16 = move(hasMoreMap.value)
  if (m16) hasMoreMap.value = m16

  /*
    上下文压缩边界随会话 key 一起迁移（2026-11-17 新增）。
    草稿转正时若漏迁，新 key 上读不到边界 →「上下文 xx」把已折叠的历史又算一遍，
    表现为草稿转正后数字突然跳大，用户会以为压缩失效了。
  */
  const m20 = move(compactedUpToMap.value)
  if (m20) compactedUpToMap.value = m20 as Record<string, number | null>
  const m21 = move(compactedSummaryTokensMap.value)
  if (m21) compactedSummaryTokensMap.value = m21
  // 真实上下文大小（2026-11-25）：草稿转正时漏迁 → 新 key 读不到，数字回退成前端估算

  /*
    上下文压缩状态随会话 key 一起迁移（2026-11-26 新增，遵循本函数注释里的约定）。
    草稿转正时若漏迁，新 key 读不到「正在整理上下文」状态 → 输入框提前解锁；
    轮询定时器也要跟着换 key，否则草稿 key 下的定时器会一直查不到会话、空转到停止。
  */
  const m23 = move(compactionMap.value)
  if (m23) compactionMap.value = m23 as Record<string, { running: boolean; elapsedSec: number; phase?: string; message?: string }>
  if (compactionPollTimers.has(from)) {
    stopCompactionPoll(from)
    startCompactionPoll(to)
  }

  /*
    任务计时与输出速率也挂在会话 key 上（2026-12-08 新增）。
    草稿 key 在首个 SSE 事件后才转正；漏迁会表现为「新会话第一轮计时消失、速率归零」——
    起跑线挂在 draft-xxx 上，界面读的却是真实 id。
  */
  const m24 = move(runStartedAtMap.value)
  if (m24) runStartedAtMap.value = m24 as Record<string, number>
  const m25 = move(streamRateMap.value)
  if (m25) streamRateMap.value = m25 as Record<string, number>
  const rateStat = streamRateStat.get(from)
  if (rateStat) {
    streamRateStat.delete(from)
    streamRateStat.set(to, rateStat)
  }

  const abort = streamAborts.get(from)
  if (abort) {
    streamAborts.delete(from)
    streamAborts.set(to, abort)
  }
  const resumedTaskId = streamTaskIds.get(from)
  if (resumedTaskId !== undefined) {
    streamTaskIds.delete(from)
    streamTaskIds.set(to, resumedTaskId)
  }
  const uuid = pendingUuidMap.get(from)
  if (uuid) {
    pendingUuidMap.delete(from)
    pendingUuidMap.set(to, uuid)
  }
  // 用户正在看这个会话：把「当前会话」也一起指过去，否则输入框与消息区会突然空掉
  if (activeConversationId.value === from) activeConversationId.value = to
}
/**
 * 任务清单按会话隔离（key = 会话 id 字符串）。
 *
 * <p>原先是全局单 ref：切到另一个会话时会看到上一个会话的任务进度，
 * 刷新页面后清单直接丢（任务清单只存在于工具输出里，没有独立的持久化表）。</p>
 */
const taskMap = ref<Record<string, TaskItem[]>>({})
/** 当前会话的任务清单（模板与 ChatView 只关心这个派生值） */
const tasks = computed<TaskItem[]>(() => {
  const key = activeConversationId.value
  return key ? taskMap.value[key] ?? [] : []
})

/* ============================ F05 子Agent面板 ============================ */
/* 子Agent / 浏览器 / 委托心跳（2026-12-05 从本文件拆出到 composables/useSubAgentTracking.ts） */
const {
  subAgentMap,
  chatSubAgents,
  loadSubAgents,
  startSubAgentPolling,
  stopSubAgentPolling,
  browserTabsMap,
  browserAvailable,
  chatBrowserTabs,
  loadBrowserSessions,
  stopBrowserPoll,
  onBrowserShow,
  onBrowserClose,
  refreshBrowserOnToolCall,
  dropTrackingState,
  migrateTrackingKey
} = useSubAgentTracking({
  activeConversationId,
  keyToSessionId
})

/* 委托心跳（2026-12-08 从 useSubAgentTracking 拆出：SSE 事件驱动，与子Agent 轮询是两套生命周期） */
const {
  chatDelegates,
  chatDelegateHistory,
  loadDelegateHistory,
  noteDelegateProgress,
  dropDelegateState,
  migrateDelegateKey
} = useDelegateTracking({ activeConversationId })

/**
 * 刷新「本轮协作」数据：子Agent 列表（含终态）+ 委托历史。
 *
 * <p>两者都是消息行固定入口的数据源：流式结束、切会话时一起刷新，
 * 否则会出现「面板有、消息行没有」的不一致。草稿会话没有落库 id，
 * 委托历史拉不到（子Agent 列表同样会因 keyToSessionId 为空而跳过）。</p>
 */
function refreshCollaborations(key: string = activeConversationId.value) {
  const sessionId = keyToSessionId(key)
  void loadSubAgents(key)
  if (sessionId) void loadDelegateHistory(key, sessionId)
}

/*
  详情页「返回主智能体」的兜底：无历史栈时详情页用 ?focus=<会话id> 回聊天页，
  这里等会话列表加载完成后切过去（最多等 2 秒）。
  用 watch 而不是 onMounted：App 已挂载时路由跳转不会重新触发 mounted。
*/
watch(
  () => route.query.focus,
  focus => {
    if (typeof focus !== 'string' || !focus) return
    let tries = 0
    const timer = window.setInterval(() => {
      tries += 1
      if (conversationList.value.some(c => String(c.id) === focus)) {
        window.clearInterval(timer)
        void onSelectConversation(focus)
      } else if (tries > 20) {
        window.clearInterval(timer)
      }
    }, 100)
  },
  { immediate: true }
)


/** 各会话的待审批卡片（按会话 key 分片，切走再切回不会丢） */
const approvalMap = ref<Record<string, ApprovalPayload | null>>({})
/** 当前会话的审批卡片 */
const approval = computed<ApprovalPayload | null>(() => approvalMap.value[activeConversationId.value] ?? null)
const attachments = ref<ChatAttachment[]>([])
/** 历史文件选择器开关（附件 → 用历史文件） */
const chatFilePickerOpen = ref(false)
/** 附件区已有的文件资产 id：选择器里置灰去重，避免同一个文件挂两遍 */
const chatAttachedIds = computed(() => attachments.value.filter(a => a.fileAssetId).map(a => a.fileAssetId!))

/* ------------------------------------------------------------------ *
 * 技能命中名补齐（#id → 真实技能名）
 * ------------------------------------------------------------------
 * 后端 buildSkillHitSummary 在「技能查名失败」时只回传 "#12"（见 DeepSeekServiceImpl），
 * 前端标签就会变成一个没有语义的编号 —— 用户看到的就是「没显示技能名称」。
 * 这里懒加载一次技能表把编号映射回名字；拿不到（未登录 / 接口失败）就保持原样，
 * 由 ChatMessage 统一渲染成「技能 #12」，不影响聊天主流程。
 */
const skillNameMap = ref<Record<string, string>>({})
let skillNameLoading = false
/** 接口失败后不再重试（避免每条命中都打一次失败请求）；技能表本身是可选增强 */
let skillNameFailed = false

/** 懒加载技能表并建立 `#id → name` 映射（只会真正请求一次） */
async function ensureSkillNameMap() {
  if (skillNameLoading || skillNameFailed || Object.keys(skillNameMap.value).length) return
  const uid = currentUserId.value
  if (!uid) return
  skillNameLoading = true
  try {
    const list = (await listSkills(uid)).data || []
    const map: Record<string, string> = {}
    for (const item of list) {
      if (item.id != null && item.name) map[`#${item.id}`] = item.name
    }
    skillNameMap.value = map
  } catch {
    /* 静默：标签继续显示「技能 #12」，不打断聊天 */
    skillNameFailed = true
  } finally {
    skillNameLoading = false
  }
}

/** 命中名映射：已加载技能表就替换，未命中映射的原样返回 */
function mapSkillHitNames(names: string[]): string[] {
  const map = skillNameMap.value
  return names.map(n => map[n] || n)
}

/**
 * 给一组消息套上技能名映射（技能表未加载时原样返回，调用方据此判断是否有变化）。
 * 返回同一个数组引用 = 没有任何消息需要改，避免无意义的整表替换。
 */
function withSkillNames(list: ChatMessageModel[]): ChatMessageModel[] {
  const map = skillNameMap.value
  if (!Object.keys(map).length) return list
  let changed = false
  const next = list.map(msg => {
    if (!msg.hitSkills?.length) return msg
    const mapped = msg.hitSkills.map(n => map[n] || n)
    if (mapped.every((v, i) => v === msg.hitSkills![i])) return msg
    changed = true
    return { ...msg, hitSkills: mapped }
  })
  return changed ? next : list
}

/**
 * 追加技能命中（替代裸 mergeSkillHits 调用）。
 * 含 `#id` 时顺手触发技能表懒加载，加载完成后由下方 watch 回填。
 */
function appendSkillHits(message: ChatMessageModel, names: string[]) {
  if (!names.length) return
  message.hitSkills = mergeSkillHits(message.hitSkills, mapSkillHitNames(names))
  if (names.some(n => /^#\d+$/.test(n))) void ensureSkillNameMap()
}

/** 技能表就绪后，把消息里残留的 "#12" 换成真实名字（只改真正有变化的消息对象） */
watch(skillNameMap, map => {
  if (!Object.keys(map).length) return
  for (const key of Object.keys(messagesMap.value)) {
    const list = messagesMap.value[key]
    const next = withSkillNames(list)
    if (next !== list) messagesMap.value = { ...messagesMap.value, [key]: next }
  }
})

/** 哪些会话正在流式生成（后台流也计入：侧栏圆点与 composer 状态都读它） */
const streamingMap = ref<Record<string, boolean>>({})
/** 当前会话是否在生成中 */
const isStreaming = computed(() => !!streamingMap.value[activeConversationId.value])
/** 当前会话本轮任务的真实开始时间（0 = 未知，组件按「不显示计时」处理） */
const chatRunStartedAt = computed(() => runStartedAtMap.value[activeConversationId.value] ?? 0)
/** 当前会话的实时输出速率（token/s） */
const chatStreamRate = computed(() => streamRateMap.value[activeConversationId.value] ?? 0)
/** 哪些会话在等 ask_user 回执（侧栏黄色感叹号） */
const pendingMap = ref<Record<string, boolean>>({})
/**
 * 运行中的 SSE 中断器（按会话 key）。
 *
 * <p>用普通 Map 而非 ref：AbortController 不参与渲染，塞进响应式代理反而会因为
 * 深度代理导致 `abort()` 内部 this 指向代理对象。</p>
 */
const streamAborts = new Map<string, AbortController>()
/**
 * 会话 key → 本地这条流「接的是哪个后端任务」（taskId）。
 *
 * <p>只有恢复流（checkChatActiveTask 订阅 taskStream）会写：用户自己发消息那条流由后端新建任务，
 * 前端此刻拿不到 taskId。切回会话时用它识别「被外部取消 / 已被新任务顶替」的断头流，
 * 见 reconcileStaleStream。</p>
 */
const streamTaskIds = new Map<string, number>()

const chatLoading = ref(false)
const chatError = ref('')
/**
 * 当前会话的真实 id（新会话草稿态为 null）。
 * 由 activeConversationId 派生：草稿 key 不是数字，取不到 id。
 */
const chatSessionId = computed<number | null>(() => keyToSessionId(activeConversationId.value))

/** 会话 key → 落库 id（草稿 key 返回 null） */
function keyToSessionId(key: string): number | null {
  const id = Number(key)
  return Number.isFinite(id) && id > 0 ? id : null
}

/**
 * 会话改动统计（GET /api/snapshots/session-changes）。
 * 用于两处：概览条的「N 个文件改动 +A -D」，以及改动回滚面板的初始数据。
 */
const changesMap = ref<Record<string, SessionChanges | null>>({})
const chatSessionChanges = computed<SessionChanges | null>(
  () => changesMap.value[activeConversationId.value] ?? null
)
/** 改动回滚面板显隐 */
const chatChangesOpen = ref(false)
/**
 * 会话 → 可回滚的快照轮次数（运行状态栏「改动/回滚」按钮的徽章数据源）。
 *
 * <p>为什么需要它：回滚按钮挂在「本轮产生过快照」的 AI 消息上，而最近几轮常常没有文件改动，
 * 于是页面上一个按钮都看不到，用户会以为功能没做。这个计数让状态栏能如实说明
 * 「本会话历史上有 N 轮改动可回滚」，把入口暴露在常驻位置上。</p>
 */
const snapshotCountMap = ref<Record<string, number>>({})
const chatSnapshotCount = computed<number>(
  () => snapshotCountMap.value[activeConversationId.value] ?? 0
)
/**
 * 会话 → { turnId: 该轮用户提问摘要 }。
 *
 * <p>「改动与回滚」面板的按快照列表用它标注每一轮聊的是什么 —— 只有时间戳和文件数
 * 根本认不出是哪一轮。摘要来自已加载进内存的消息，更早的轮次翻页后才补齐（缺失时显示占位文案）。</p>
 */
const snapshotHintMap = ref<Record<string, Record<string, string>>>({})
const chatSnapshotHints = computed<Record<string, string>>(
  () => snapshotHintMap.value[activeConversationId.value] ?? {}
)
/**
 * 「补充需求」发送状态（ChatView 只负责展示，真实请求与结果都在这里）。
 * done 会让 ChatView 清空并收起输入条；error 保留输入内容，方便直接重试。
 * 按会话分片：后台会话的 error 不该污染当前会话的输入条。
 */
const supplementMap = ref<Record<string, 'idle' | 'sending' | 'done' | 'error'>>({})
const chatSupplementState = computed<'idle' | 'sending' | 'done' | 'error'>(
  () => supplementMap.value[activeConversationId.value] ?? 'idle'
)
/** 写某个会话的补充需求状态（默认当前会话） */
function setSupplementState(value: 'idle' | 'sending' | 'done' | 'error', key = activeConversationId.value) {
  if (!key) return
  supplementMap.value = { ...supplementMap.value, [key]: value }
}

/**
 * 后端遗留「运行中」标记的会话（僵尸任务）。
 *
 * <p>后端因重启 / 进程异常退出可能残留 `status=running` 但早已没有事件的 task 记录。
 * 前端一旦据此判定 running，就会把输入框永久锁死（用户看到的是「聊天框坏了」）。
 * 这里登记被判定为遗留的会话 key：这些会话不锁输入，状态栏给一条「清理标记」的出口。</p>
 */
const staleTaskKeys = ref<Record<string, boolean>>({})
/** 当前会话是否为遗留运行标记 */
const staleTask = computed(() => !!staleTaskKeys.value[activeConversationId.value])

/**
 * 历史消息分页状态（按会话 key 隔离）。
 *
 * <p>原先是全局单例：快速切换会话时，A 会话的旧请求晚返回会把游标写成 A 的，
 * 而界面已经在 B 会话上 —— 于是「上滑加载更早」用错游标（拿到空页或重复页）。
 * 改成按 key 存，读取时取当前会话那一份。</p>
 */
const cursorMap = ref<Record<string, number | null>>({})
const hasMoreMap = ref<Record<string, boolean>>({})

/*
  上下文压缩边界（按会话 key 隔离，2026-11-17 新增）。

  后端压缩后重建上下文只用「system + 压缩摘要 + 摘要之后的消息」，
  被压缩的历史不再计入上下文（原文仍保留、翻页可查）。
  前端「上下文 xx」若不跟随这个口径，长会话会虚高数倍（把已经折叠进摘要的
  几十万字符又算一遍），用户看到的是假数字。

  compactedUpToMap        会话 → 已折叠进摘要的最后一条消息 id（含）；null = 未压缩
  compactedSummaryTokensMap 会话 → 被折叠那段历史压缩成摘要后占用的 token

  ⚠️ 这两个是「按会话 key 分片」的 ref，必须同时登记到
  dropConversationState（删除会话）与 migrateConversationKey（草稿转正），
  否则会出现「删了会话徽章还在」或「草稿转正后上下文口径丢失」——见那两处的注释约定。
*/
const compactedUpToMap = ref<Record<string, number | null>>({})
const compactedSummaryTokensMap = ref<Record<string, number>>({})

/** 当前会话的分页游标：本页最早一条消息 id */
const chatCursor = computed(() => cursorMap.value[activeConversationId.value] ?? null)
const chatHasMore = computed(() => hasMoreMap.value[activeConversationId.value] ?? false)
const chatLoadingMore = ref(false)
/**
 * 聊天记录加载失败原因（**只**用于分页加载）。
 *
 * <p>不要复用 chatError：那个承载「发送失败 / 任务中断」，直接复用会让
 * 「发送失败」在空态里显示成「聊天记录加载失败」，语义完全错位。</p>
 */
const chatLoadError = ref('')

/**
 * 提示词优化（✨）的进行中标记。
 *
 * <p>为什么要显式持有：`/api/prompt/optimize` 是同步等 LLM 返回的接口
 * （后端 15s 超时、前端 30s 兜底），没有这个标记时按钮只是「点了没反应」，
 * 用户会连点好几次，每次都在后端排一个 LLM 请求。</p>
 *
 * <p>撤销快照不放在这里：它要跟着草稿走（用户改一个字就该失效），而草稿是
 * ChatView 内部状态。挂在 App 上会让每次输入都触发整个 App 重渲染，长会话下代价太大。</p>
 */
const optimizingPrompt = ref(false)

/**
 * 待回执的 ask_user uuid（按会话 key）。
 * 用普通 Map：只在提交回执时读取，不需要驱动渲染。
 */
const pendingUuidMap = new Map<string, string>()

/** 当前智能体 id：决定 systemPrompt / 工具集 / 工作目录 / 模型 */
const currentAgentId = ref(0)
/** 模型与运行模式（可从「模型与运行模式」弹层临时切换，并持久化到 Agent） */
const chatModel = ref('')
const chatThinkingMode = ref('')
const chatExecutionMode = ref('auto')
const chatModelPickerOpen = ref(false)

/** 当前智能体（未加载时退回默认 / 第一个） */
const currentAgent = computed<AgentRow | undefined>(() => {
  const list = agentList.value
  if (!list.length) return undefined
  return (
    list.find(a => Number(a.id) === currentAgentId.value) ??
    list.find(a => a.isDefault) ??
    list[0]
  )
})

/** 当前智能体名（审批卡片「来自 xx」与消息头展示） */
function chatAgentName(): string {
  return currentAgent.value?.name || '编码助手'
}

/**
 * 消息里本地路径的解析基准：当前 Agent 的工作目录。
 * 相对路径（如 `src/utils/markdown.ts`）经后端 `/project/resolve` 按后缀匹配，
 * 命中后与这个根目录拼成绝对路径再读取。
 *
 * <p>优先级：<b>会话级覆盖</b>（用户在文件树里切的目录）＞ Agent 配置 ＞ settingsStore 的
 * 持久化兜底。旧版（frontend/）里 `settingsStore.projectRoot` 就是这条链路的兜底，
 * v3 之前只读 Agent 配置，等于把「切了目录却没用上」写死在了实现里。</p>
 */
const chatProjectRootOverride = ref('')
const chatProjectRoot = computed(
  () => chatProjectRootOverride.value || currentAgent.value?.workDir || settings.projectRoot || ''
)

/**
 * 把文件树里选中的目录应用为「当前会话的工作目录」。
 *
 * <p>为什么需要这个函数：ProjectFileTree 的目录切换原先只改面板自己的浏览根
 * （注释写的是「不改 Agent 配置」），于是聊天请求 / Git / 终端仍旧用旧 workDir，
 * 用户看到的现象就是「切换工作目录没生效」。这里补上后半段链路：</p>
 * <ol>
 *   <li>先写会话级覆盖 —— 无论后端写回成功与否，本次会话立刻按新目录工作；</li>
 *   <li>再尽力写回 Agent 配置（对齐经典版 `saveRuntime()`），成功后由 Agent 接管，
 *       清掉覆盖避免两套真相互相漂移；</li>
 *   <li>用户选「仅浏览」时返回 false，文件树保留自己的浏览根，不改任何配置。</li>
 * </ol>
 */
async function applyWorkspaceRoot(path: string): Promise<boolean> {
  const next = path.trim()
  if (!next) return false
  if (next === chatProjectRoot.value) return true

  const agentId = currentAgentId.value
  if (agentId && next !== (currentAgent.value?.workDir || '')) {
    const ok = await confirm({
      title: '把该目录设为工作目录？',
      content: `设为工作目录后，AI 的文件操作、Git 变更与终端都会以「${next}」为根；\n选「仅浏览」则只切换文件树的浏览范围。`,
      okText: '设为工作目录',
      cancelText: '仅浏览'
    })
    if (!ok) return false
  }

  chatProjectRootOverride.value = next
  settings.projectRoot = next

  if (agentId) {
    try {
      await updateAgentRuntime(agentId, { workDir: next })
      await loadAgents()
      // 写回成功：Agent 已是新值，清掉会话覆盖（否则切换 Agent 时会残留旧目录）
      chatProjectRootOverride.value = ''
    } catch (err) {
      toast.warning('已应用于本次会话，但未能写回智能体配置', {
        description: readErrorMessage(err, '可稍后在「智能体」页手动保存工作目录')
      })
    }
  }
  return true
}

/* 文件树等深层组件通过 inject 取这个回调：它们不该知道自己挂在哪个 Agent 下 */
provide('ccApplyWorkDir', applyWorkspaceRoot)

/** 切换 Agent：会话级工作目录覆盖立即失效（新 Agent 有自己的 workDir） */
watch(currentAgentId, () => {
  chatProjectRootOverride.value = ''
})

/** 当前 Agent 头像：聊天页助手消息的兜底（消息自身记录 agentAvatar 时优先用它） */
const agentAvatar = computed(() => currentAgent.value?.avatar || '')

/** 除当前会话外，还有几个会话在后台跑流（状态栏「N 个会话后台运行中」） */
const backgroundCount = computed(() => {
  const current = activeConversationId.value
  return Object.keys(streamingMap.value).filter(key => streamingMap.value[key] && key !== current).length
})

/**
 * 其他会话的任务清单摘要（多任务并行时的任务面板分组）。
 *
 * <p>为什么单独派生：任务浮层原本只渲染 `tasks`（当前会话），并行跑多个会话时
 * 用户看不到别处的进度，只能一个个点进去翻。这里把「有清单且不是当前会话」的会话
 * 汇总成 `{ 标题, 已完成/总数, 是否仍在跑 }`，浮层里以只读分组展示，点击可跳过去。</p>
 *
 * <p>排序：仍在跑的排前面，其次按会话 id 倒序（越新的越靠前）。</p>
 */
const backgroundTasks = computed<
  Array<{ key: string; title: string; done: number; total: number; running: boolean }>
>(() => {
  const current = activeConversationId.value
  return Object.keys(taskMap.value)
    .filter(key => key !== current && (taskMap.value[key]?.length ?? 0) > 0)
    .map(key => {
      const list = taskMap.value[key]
      const conv = conversationList.value.find(c => c.id === key)
      return {
        key,
        title: conv?.title || conversationTitleMap.value[key] || `会话 #${key}`,
        done: list.filter(t => t.status === 'done').length,
        total: list.length,
        running: !!streamingMap.value[key]
      }
    })
    .sort((a, b) => {
      if (a.running !== b.running) return a.running ? -1 : 1
      return Number(b.key) - Number(a.key)
    })
})

/**
 * 切到后台运行中的会话（状态栏提示的点击行为）。
 * 取「最近开始的那一个」而不是随便一个：多个后台会话时，用户更可能想看刚发起的那条。
 */
function onSwitchBackground() {
  const current = activeConversationId.value
  const keys = Object.keys(streamingMap.value).filter(key => streamingMap.value[key] && key !== current)
  if (!keys.length) return
  const target = keys.sort((a, b) => Number(b) - Number(a))[0]
  void onSelectConversation(target)
}

/**
 * 切到指定的「其他会话」（任务浮层里的其他会话分组）。
 * 与 onSwitchBackground 的区别：那个只能挑最近一个在跑的，这个由用户点名，
 * 目标可能已经跑完（只是任务清单还在），所以不校验 streamingMap。
 *
 * <p>多智能体并行时，目标会话可能属于另一个 Agent —— 那种情况下侧栏列表里根本没有它，
 * 直接 onSelectConversation 会加载失败。所以先按登记的归属切 Agent（会重拉列表），
 * 再选中会话。</p>
 */
async function onSwitchBackgroundTask(key: string) {
  if (!key || key === activeConversationId.value) return
  const ownerAgent = conversationAgentMap.value[key]
  if (ownerAgent && ownerAgent !== currentAgentId.value) {
    currentAgentId.value = ownerAgent
    syncChatRuntime()
    conversationList.value = []
    // force=true：Agent 已切换，飞行中的旧请求拉的是「上一个 Agent」的列表，绝不能复用
    await loadConversations(true)
    toast.info(`已切换到「${currentAgent.value?.name || `#${ownerAgent}`}」`)
  }
  await onSelectConversation(key)
}

/**
 * 协作面板里点「前往会话」：切到被委托智能体的会话。
 *
 * <p><b>跨 Agent 归属</b>：目标会话可能属于另一个智能体（agent_invoke 的常态），
 * 那种情况下侧栏列表里根本没有它，直接 onSelectConversation 会加载失败。</p>
 *
 * <p><b>⚠️ 优先用调用方传入的 agentId</b>：`conversationAgentMap` 只在
 * `loadConversations()`（按 currentAgentId 过滤）时登记，而委托目标会话是后端新建的、
 * 用户从未切到那个 Agent —— map 里没有它。只靠 map 判断会漏掉「切 Agent」这一步，
 * 随后列表判空 → 误报「该会话暂时找不到」。所以面板把快照里的 agentId 一路带下来。</p>
 */
async function onOpenSubagentSession(sessionId: number, agentId?: number) {
  const key = String(sessionId)
  if (!key || key === activeConversationId.value) return
  const ownerAgent = agentId ?? conversationAgentMap.value[key]
  if (ownerAgent && ownerAgent !== currentAgentId.value) {
    currentAgentId.value = ownerAgent
    syncChatRuntime()
    conversationList.value = []
    // force=true：Agent 已切换，飞行中的旧请求拉的是「上一个 Agent」的列表，绝不能复用
    await loadConversations(true)
  }
  if (!conversationList.value.some(item => item.id === key)) {
    // force=true：会话可能刚由另一处创建/迁移，需穿透去重拿到最新列表再判断
    await loadConversations(true)
    if (!conversationList.value.some(item => item.id === key)) {
      toast.warning('该会话暂时找不到', { description: '可能已被删除，或所属智能体尚未加载' })
      return
    }
  }
  await onSelectConversation(key)
}

/** 可选模型：各启用 Provider 的 modelList 合集（去重，保持 Provider 顺序） */
const availableModels = computed<string[]>(() => {
  const seen = new Set<string>()
  const list: string[] = []
  for (const provider of providerList.value) {
    for (const model of provider.parsedModelList ?? []) {
      if (!model || seen.has(model)) continue
      seen.add(model)
      list.push(model)
    }
  }
  return list
})

/**
 * 用户在「模型与运行模式」弹层里临时切换的 Provider。
 *
 * <p>与旧版 `CodeAssistantView.onProviderSwitch` 的语义一致：切换后写回 Agent 运行时
 * （`PUT /agent-configs/{id}/runtime { providerCode }`），所以正常情况下这个 ref 会一直是空串，
 * Provider 由 Agent 的 `providerCode` 决定。</p>
 *
 * <p>为什么还要保留它：写回是异步的，且 `loadAgents()` 重新拉列表也可能失败
 * （后端不可用、权限不足）。此时用本 ref 兜住用户的选择，保证「本次会话立刻按新 Provider 发请求」，
 * 避免出现「弹层里选了 A、实际仍在用 B」的错觉。</p>
 */
const chatProviderOverride = ref('')

/**
 * 当前会话使用的 Provider code。
 *
 * <p>优先级：本次临时切换 > Agent 显式指定的 providerCode > isDefault 项 > 列表第一项。
 * 后三档与后端 `LLMClientManager` 的选型兜底顺序一致 —— 空串在这里会被解析成一个具体 code，
 * 但真正发给后端时仍按「是否与 Agent 绑定值相同」决定传不传（见 onSend），
 * 以免把「跟随默认」这一语义固化成某个具体 Provider。</p>
 */
const chatProviderCode = computed(() => {
  if (chatProviderOverride.value) return chatProviderOverride.value
  const explicit = currentAgent.value?.providerCode || ''
  if (explicit) return explicit
  const fallback = providerList.value.find(p => p.isDefault === 1) ?? providerList.value[0]
  return fallback?.code || ''
})

/**
 * 上传图片时使用的 Provider code —— **只取「确定的值」，绝不含 isDefault / 列表首个兜底**。
 *
 * <p>为什么不能用 `chatProviderCode`：它末位会兜底成 `providerList[0]`，而本项目里
 * `is_default` 两个 Provider 都是 0，于是兜底结果就是 id 最小的 **deepseek**。
 * 后端此前又用 `getFirstProviderCode()` 做同样的猜测，两者叠加的后果是：
 * 用户在**火山方舟**下粘贴的图片被静默上传到 **DeepSeek 官网云端文件库**
 * （实测 `file_asset` 记录：provider_code=deepseek / storage_type=cloud / file_id=file-api-xxx）。</p>
 *
 * <p>上传图片是「把用户文件送出本机」的操作，口径必须比对话更严：
 * 只有用户明确切换过 Provider（`chatProviderOverride`）或 Agent 明确绑定了 Provider，
 * 才算「用户选过」；否则传空串让后端走本地存储 + base64 注入，谁家云端都不碰。</p>
 */
const chatUploadProviderCode = computed(
  () => chatProviderOverride.value || currentAgent.value?.providerCode || ''
)

/*
  真实用量 + 余额（2026-12-05 从本文件拆出到 composables/useChatUsage.ts）。
  拆出原因：App.vue 长期 8000+ 行、20+ 页面状态集中，这一块与聊天主流程耦合最低，
  作为「先拆数据、再拆页面」的第一块。方法签名与行为保持不变，调用方零改动。
*/
const {
  realContextTokensMap,
  contextTokensMap,
  chatContextTokens,
  formatTokens,
  formatContextTokens,
  refreshContextTokens,
  refreshRealContextTokens,
  sessionUsageMap,
  turnUsageMap,
  refreshTurnUsage,
  refreshSessionUsage,
  refreshUsageAfterTurn,
  chatBalanceText,
  chatBalanceCode,
  loadChatBalance,
  dropUsageState,
  migrateUsageKey
} = useChatUsage({
  activeConversationId,
  chatProviderCode,
  messagesMap,
  keyToSessionId,
  compactedUpToMap,
  compactedSummaryTokensMap
})





















/** 会话详情：全部由当前状态派生（模板只读） */
const conversation = computed<ConversationDetail>(() => {
  const item = conversationList.value.find(c => c.id === activeConversationId.value)
  const toolCalls = messages.value.reduce((sum, msg) => sum + (msg.tools?.length ?? 0), 0)
  const changeStat = chatSessionChanges.value
  return {
    id: activeConversationId.value,
    title: item?.title || '新会话',
    model: chatModel.value || '',
    executionMode: chatExecutionMode.value === 'manual' ? '手动确认' : '自动执行',
    // 压缩详情面板：Provider 决定窗口上限（不同 Provider 窗口不同，不传会算错百分比）；
    // contextTokensRaw 是数值口径，面板用它算「已用 % / 距自动压缩还差多少」
    providerCode: chatProviderCode.value || undefined,
    contextTokensRaw: contextTokensMap.value[activeConversationId.value] ?? 0,
    // 余额来自 GET /llm-providers/{code}/balance，静默查询，查不到就不显示（见 loadChatBalance）
    balance: chatBalanceText.value || undefined,
    // 整个会话的真实用量：来自 llm_token_usage 汇总（见 refreshSessionUsage），
    // 与 stats.contextTokens（前端估算的当前上下文）是两个口径，输入区底部并排展示
    usage: sessionUsageMap.value[activeConversationId.value],
    updatedAt: item ? new Date(item.updatedAt).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' }) : '',
    stats: messages.value.length
      ? {
          toolCalls,
          // 没有改动时不传字段，概览条整段隐藏（显示「0 个文件改动 +0 -0」只是噪音）
          changedFiles: changeStat && changeStat.totalFiles > 0 ? changeStat.totalFiles : undefined,
          added: changeStat && changeStat.totalFiles > 0 ? changeStat.totalLinesAdded : undefined,
          deleted: changeStat && changeStat.totalFiles > 0 ? changeStat.totalLinesDeleted : undefined,
          // 上下文：优先后端透传的真实口径（= 实际要发送的请求体，与模型窗口上限同口径；
          // 压缩完成后立刻变小），缺省回退前端字符估算。
          // 详见 formatContextTokens / refreshContextTokens / realContextTokensMap
          contextTokens: formatContextTokens(activeConversationId.value)
        }
      : undefined
  }
})

/* ============================ 聊天页：会话数据（真实接口） ============================ */
/**
 * 写入某个会话的任务清单。
 * @param key 会话 key，默认当前会话 —— 后台流必须显式传自己的 key，
 *            否则会把别的会话的任务进度写到用户正在看的这一条上。
 */
function setSessionTasks(list: TaskItem[], key = activeConversationId.value) {
  if (!key) return
  taskMap.value = { ...taskMap.value, [key]: list }
}

/** 清掉某个会话的任务清单（默认当前会话） */
function clearSessionTasks(key?: string) {
  const target = key ?? activeConversationId.value
  if (!target || !taskMap.value[target]) return
  const next = { ...taskMap.value }
  delete next[target]
  taskMap.value = next
}

/**
 * 历史回放：从已加载的消息里回溯最近一次 task_manager 清单。
 *
 * <p>任务清单没有独立落库，只存在于工具输出的 `---TASK_JSON---` 段落里，
 * 所以刷新/切回会话只能从消息内容还原。倒序找最近一条能解析出清单的消息，
 * 找到就停 —— 更早的清单已被后续调用覆盖，回放它只会显示过时进度。</p>
 *
 * <p>优先取 `msg.taskSnapshot`：由 chat-mapper 用**未截断**的工具输出原文解析得来。
 * 下面的兜底通道只扫正文字符串，而工具卡片 detail 被截断到 4000 字符，长输出会把清单切掉，
 * 实测会出现「只捞到几百轮之前的旧清单」或干脆空面板。</p>
 */
function restoreTasksFromMessages(conversationId: number, key = String(conversationId)) {
  const target = key || String(conversationId)
  if (taskMap.value[target]?.length) return
  const list = messagesMap.value[target] ?? []
  for (let i = list.length - 1; i >= 0; i -= 1) {
    const msg = list[i]
    if (msg.role !== 'assistant') continue
    // 主通道：mapper 阶段解析好的快照（未截断原文 → 不会因超长丢 JSON）
    if (msg.taskSnapshot?.length) {
      taskMap.value = { ...taskMap.value, [target]: msg.taskSnapshot.map(t => ({ ...t })) }
      return
    }
    // 兜底通道：老数据/流式期间未写快照时，扫正文与工具摘要
    const sources: string[] = [msg.content || '']
    for (const part of msg.process ?? []) sources.push(part.text)
    for (const tool of msg.tools ?? []) sources.push(tool.detail || '')
    const parsed = parseTaskManagerOutput(sources.join('\n'))
    if (parsed) {
      taskMap.value = { ...taskMap.value, [target]: parsed }
      return
    }
  }
}

/** 历史消息游标分页：滚动到顶部时加载更早的 5 轮 */
async function loadConversationMessages(conversationId: string, before?: number | null) {
  const convId = Number(conversationId)
  if (!convId || Number.isNaN(convId)) return
  const key = String(conversationId)
  chatLoading.value = true
  chatLoadError.value = ''
  try {
    const res = await getConversationMessagesPage(convId, before ?? null, CHAT_PAGE_ROUNDS)
    const page = res.data
    if (!page) return
    // Agent 身份按「会话所属 Agent」反查：否则刷新/切回会话后消息头会从「圆圆」退化成「编码助手」
    const convAgentId = conversationList.value.find(c => c.id === key)?.agentConfigId ?? null
    const mapped = toChatMessages(page.messages || [], chatModel.value, agentMetaOf(convAgentId))
    if (before) {
      const previous = messagesMap.value[key] ?? []
      const existing = new Set(previous.map(m => m.id))
      setConvMessages(key, [...mapped.filter(m => !existing.has(m.id)), ...previous])
    } else {
      setConvMessages(key, mapped)
    }
    hasMoreMap.value = { ...hasMoreMap.value, [key]: !!page.hasMore }
    cursorMap.value = { ...cursorMap.value, [key]: page.nextBeforeId ?? null }
    /*
      上下文压缩边界由后端分页接口回传（见 MessagePageResponse 注释）。
      字段缺失时写成 null / 0 → 语义是「不排除任何消息」，与改动前完全一致（向后兼容）。
      注意：这两个值必须与 hasMore/cursor 一样「每次都覆盖写」——压缩随时可能发生，
      沿用旧边界会让上下文估算长期停在过期值上。
    */
    compactedUpToMap.value = {
      ...compactedUpToMap.value,
      [key]: page.compactedUpToMessageId ?? null
    }
    compactedSummaryTokensMap.value = {
      ...compactedSummaryTokensMap.value,
      [key]: page.compactedSummaryTokens ?? 0
    }
    /*
      真实上下文大小（2026-11-25）：后端 /messages/page 按「实际要发给模型的请求体」算好回传，
      直接覆盖前端「只统计已加载 5 轮」的估算。
      缺省（旧后端）时删掉该 key → refreshContextTokens 回退到原有前端估算，行为与改动前一致。
    */
    const nextRealCtx = { ...realContextTokensMap.value }
    if (page.contextTokens && page.contextTokens > 0) {
      nextRealCtx[key] = {
        tokens: page.contextTokens,
        // real = 最近一次请求的真实 prompt_tokens；estimate = 压缩后的即时估算
        source: page.contextTokensSource || 'real',
        lastPromptTokens: page.lastPromptTokens ?? 0
      }
    } else {
      delete nextRealCtx[key]
    }
    realContextTokensMap.value = nextRealCtx
    // 任务清单没有独立存储：从刚加载的消息里回溯最近一次 task_manager 输出
    restoreTasksFromMessages(convId, key)
    // 上下文估算随消息变化，加载完重算一次（正文 + 思考 + 工具返回）
    refreshContextTokens(key)
    // 真实用量：会话汇总 + 按轮明细（历史消息的「本轮成本」靠这一步点亮）
    void refreshSessionUsage(key)
    void refreshTurnUsage(key)
    // 历史消息里的「回滚改动」按钮要靠快照列表点亮（异步，不阻塞消息渲染）
    void matchSnapshotsForMessages(convId, key)
    // 子Agent（F05）：历史会话也要能看到 fork 出来的子Agent + 委托历史（读库一次即可）
    refreshCollaborations(key)
    // 消息附件回显（图片缩略图 / 文档 chip）：与消息分开拉，失败不影响正文
    void loadMessageFileRefs(key, convId)
  } catch (err) {
    const message = readErrorMessage(err, '聊天记录加载失败')
    chatLoadError.value = message
    /*
      分页加载（before 非空）失败时列表里已经有内容，空态里的错误条不会显示，
      这里补一条 toast 明确告诉用户「更早的历史没拉到」，而不是静默失败。
    */
    if (before) toast.error('加载更早的聊天记录失败', { description: message })
  } finally {
    chatLoading.value = false
  }
}

/**
 * 消息附件历史回显（图片缩略图 / 文档 chip）。
 *
 * <p>后端把「文件 ↔ 消息」的关系存在 `file_reference` 表里，`GET /api/files?conversationId=X&withRefs=true`
 * 会把每个资产的 references（含 messageId）一起返回。这里按 messageId 分组挂到对应消息上；
 * 图片再用**带鉴权的 blob URL** 异步补缩略图（`<img src>` 无法携带 Authorization 头）。</p>
 *
 * <p>幂等：已有 fileAssets 的消息直接跳过；加载更多 / 重新进入会话重复调用没有副作用。
 * 失败静默 —— 附件回显只是气泡的补充信息，不该阻塞正文展示。</p>
 */
async function loadMessageFileRefs(key: string, conversationId: number) {
  if (!key || !conversationId) return
  const list = messagesMap.value[key]
  if (!list?.length) return
  try {
    const res = await listFileAssets({ conversationId, withRefs: true, limit: 200 })
    const assets = res.data ?? []
    if (!assets.length) return

    // messageId → 该消息引用的资产（同一资产可能被多条消息引用）
    const byMessage = new Map<number, MessageFileAsset[]>()
    for (const asset of assets) {
      const kind: MessageFileAsset['kind'] = (asset.mimeType || '').startsWith('image/')
        ? 'image'
        : 'doc'
      for (const ref of asset.references ?? []) {
        if (!ref.messageId) continue
        const bundle: MessageFileAsset = {
          id: asset.id,
          filename: asset.filename,
          displayName: asset.displayName,
          mimeType: asset.mimeType,
          size: asset.size,
          kind
        }
        const bucket = byMessage.get(ref.messageId)
        if (bucket) {
          if (!bucket.some(item => item.id === bundle.id)) bucket.push(bundle)
        } else {
          byMessage.set(ref.messageId, [bundle])
        }
      }
    }
    if (!byMessage.size) return

    let changed = false
    for (const msg of list) {
      if (msg.role !== 'user' || msg.fileAssets?.length) continue
      const mid = Number(msg.id)
      if (!Number.isFinite(mid)) continue
      const bucket = byMessage.get(mid)
      if (!bucket?.length) continue
      msg.fileAssets = bucket
      changed = true
    }
    if (!changed) return
    // 消息数组整体替换，确保 ChatMessage 重新渲染出附件区
    messagesMap.value[key] = [...list]

    // 图片缩略图：带鉴权 blob URL（api 层有缓存，重复调用不会重复请求）
    const images = list.flatMap(m =>
      (m.fileAssets ?? []).filter(asset => asset.kind === 'image' && asset.id > 0)
    )
    for (const asset of images) {
      if (asset.previewUrl) continue
      getFilePreviewBlobUrl(asset.id)
        .then(url => {
          asset.previewUrl = url
          // 嵌套字段变更不在数组替换的监听范围内，再触发一次刷新
          const cur = messagesMap.value[key]
          if (cur) messagesMap.value[key] = [...cur]
        })
        .catch(() => {
          /* 缩略图失败：保留占位图，不影响文件名与正文 */
        })
    }
  } catch {
    /* 静默：附件回显失败不阻塞聊天主流程 */
  }
}

/**
 * 侧栏会话列表。
 *
 * <p>并发调用复用同一次请求：原先「加载中直接 return」会让首轮结束后触发的那次刷新被丢弃，
 * 表现为「刚发出的新会话在侧栏消失」。</p>
 *
 * <p><b>⚠️ 但「强制刷新」必须能穿透去重（2026-11-16 修复「删除会话后列表没变」）</b>：</p>
 * <p>旧实现只要 {@code conversationsInFlight} 非空就无条件返回那笔旧请求的 Promise。
 * 删除会话时这个时序很容易踩中：流式收尾 / 后台轮询 / 切会话都可能正在飞一次
 * {@code loadConversations}，于是删除后调用的 `await loadConversations()` 拿到的是
 * <b>删除之前</b>那笔请求的结果 —— 被删的会话原样留在侧栏里，用户以为删除没生效
 * （点进去才发现已经 404）。刷新一次浏览器才消失。</p>
 * <p>修复：加 {@code force} 参数。需要「拿到删除/新增之后的最新状态」的调用方（删除会话、
 * 新增会话成功、重连后台任务等写操作后的刷新）传 {@code force=true}：它会等旧的飞行请求
 * 落地后再发一笔新请求，保证结果反映最新服务端状态。普通读路径仍走去重复用，
 * 保留原来「并发刷新只发一次请求」的收益。</p>
 */
let conversationsInFlight: Promise<void> | null = null
async function loadConversations(force = false) {
  if (conversationsInFlight) {
    if (!force) return conversationsInFlight
    /*
      强制刷新：先等旧请求结束（吞掉它的错误，避免旧请求失败连带影响本次），
      再继续走下面的「发新请求」流程。这里不能直接 return 旧 Promise —— 那正是 bug 本身。
      注意用 try/catch 而不是裸 await：旧请求若抛错，不能让它阻断这次的强制刷新。
    */
    await conversationsInFlight.catch(() => {})
  }
  /*
    再检查一次：等旧请求期间可能又有人发起了新请求。此时若已有「更新的」请求在飞，
    直接复用它即可（它一定比旧的那笔新，语义上满足 force 的要求）。
  */
  if (conversationsInFlight) return conversationsInFlight
  conversationsInFlight = (async () => {
    conversationLoading.value = true
    conversationError.value = ''
    try {
      const res = await getConversationList(undefined, currentAgentId.value || undefined)
      conversationList.value = (res.data ?? []).map(item => ({
        id: String(item.id),
        title: item.name,
        updatedAt: new Date(item.updatedAt).getTime() || Date.now(),
        agentConfigId: item.agentConfigId ?? null
      }))
      // 登记归属与标题：切到别的 Agent 后这些会话不在当前列表里，任务浮层跳转仍要知道它属于谁
      for (const item of conversationList.value) {
        if (item.agentConfigId) conversationAgentMap.value[item.id] = item.agentConfigId
        conversationTitleMap.value[item.id] = item.title
      }
      // 首次进入没有选中会话时，自动打开最新一个，避免右侧空白
      if (!activeConversationId.value && conversationList.value.length) {
        void onSelectConversation(conversationList.value[0].id)
      }
    } catch (err) {
      conversationError.value = readErrorMessage(err, '会话列表加载失败')
    } finally {
      conversationLoading.value = false
      conversationsInFlight = null
    }
  })()
  return conversationsInFlight
}

/* 任务清单 / 审批 / 附件 / 流式状态均已在上面的「聊天页：真实接口」段声明 */

/* ============================ 智能体管理页：真实接口 ============================ */
/**
 * 数据接缝（`/api/agent-configs`）：
 *   GET    /list?userId=   → AgentConfig[]（userId 可选，为空返回全部）
 *   POST   /create         → AgentConfig
 *   PUT    /{id}           → AgentConfig
 *   PUT    /{id}/default   → AgentConfig（设为默认，独立接口）
 *   DELETE /{id}
 *
 * 字段差异（前端 AgentItem ↔ 后端 AgentConfig）：
 *   model      ← modelName（后端没有 model 字段）
 *   toolsCount ← toolNames 逗号串拆分后的数量；toolNames 为空串 = 「全部工具」
 *   isDefault / isBuiltin 后端是 0|1，前端收成 boolean
 *
 * 抽屉回填需要 systemPrompt / thinkingMode / temperature / tools，AgentItem 没有这些字段，
 * 因此用 AgentRow 扩展一层（结构上是 AgentItem 的子类型，传给子组件无需断言）。
 */
/*
  Agent 列表不是「智能体页私有」：聊天页的当前 Agent、定时任务页 / 技能页的作用域下拉
  都依赖它。故下沉到 useAgentList 的模块级单例（2026-12-05 容器化）。
*/
const { agentList, agentLoading, agentOptions, load: loadAgentList } = useAgentList()

/**
 * 加载 Agent 列表 + 聊天运行时副作用。
 *
 * <p>副作用不能放单例里（依赖聊天状态），所以统一在这里包装：
 * 回落当前 Agent（未选中或被删）→ 同步 chatModel / thinkingMode / executionMode。</p>
 */
async function loadAgents() {
  await loadAgentList()
  // 聊天页依赖「当前 Agent」：未选中或选中项已被删除时，回落到默认 Agent / 第一个
  if (!currentAgentId.value || !agentList.value.some(a => Number(a.id) === currentAgentId.value)) {
    const fallback = agentList.value.find(a => a.isDefault) ?? agentList.value[0]
    currentAgentId.value = fallback ? Number(fallback.id) : 0
  }
  syncChatRuntime()
}

/* ---- 工具注册表（F18）：智能体抽屉「工具集」的真实选项 ---- */
/** 工具分组；空数组时抽屉回退内置快照（见 utils/tool-catalog） */
const toolGroups = ref<ToolGroup[]>([])
const toolGroupsLoading = ref(false)
const toolGroupsError = ref('')

/**
 * 拉取工具注册表
 *
 * <p>只在智能体页首次进入时拉一次：注册表随后端版本变化，不需要每次进页都刷新。
 * 失败不弹 toast —— 抽屉里有内置快照兜底，静默降级比打断用户更合适。</p>
 */
async function loadToolGroups() {
  if (toolGroupsLoading.value) return
  toolGroupsLoading.value = true
  toolGroupsError.value = ''
  try {
    /*
      与聊天页共用同一个 Promise：注册表里同时带「工具来源（内置 / MCP）」与后端错误前缀表，
      聊天页渲染 MCP 工具、历史消息推断成败都依赖它，不能只在本页按需拉。
    */
    const data = await ensureToolRegistry()
    if (!data) {
      toolGroupsError.value = '工具注册表加载失败'
      return
    }
    toolGroups.value = toToolGroups(data)
    if (!toolGroups.value.length) toolGroupsError.value = '工具注册表为空'
  } finally {
    toolGroupsLoading.value = false
  }
}

/* ============================ 技能管理页：真实接口 ============================ */
/** 相对时间/天数换算基准（定时任务页与经验库时间展示复用） */
const DAY = 86_400_000












/* ============================ 事件处理（对接后端时替换内部实现） ============================ */

function onSelectMenu(key: string) {
  // activeKey 已与 route.path 双向绑定，此处等价于 router.push(key)
  activeKey.value = key
}

/** 打开个人资料页（侧栏用户菜单的第一项） */
function onOpenProfile() {
  activeKey.value = '/profile'
}

/**
 * 退出登录：后端作废 token → 清本地会话 → 回登录页。
 *
 * <p>顺序不能反：必须先带着 token 调 {@code POST /user/logout}，再清本地 token。
 * 反过来后端收到的是「无 Authorization 的注销请求」，它对该分支直接返回成功，
 * 等于 token 没被作废（虽然前端已不可用，但服务端仍认为那次登录有效）。</p>
 *
 * <p>后端调不通也继续本地清理 —— 用户点了退出就必须退出去，
 * 不能因为服务异常把人卡在界面里（本地 token 已是唯一凭据）。</p>
 */
async function onLogout() {
  const ok = await confirm({
    title: '退出登录',
    content: '退出后需要重新输入用户名和密码才能继续使用。',
    okText: '退出登录',
    type: 'danger'
  })
  if (!ok) return

  try {
    await apiLogout()
  } catch {
    // 后端不可用 / token 已失效：忽略，本地照样清
  }

  clearSession()
  userStore.clearUserInfo()
  // 会话分片状态留在内存里没意义：下一个登录用户不该看到上一个人的对话与任务
  // （chatSupplementState 是按会话派生的 computed，不能直接赋值，这里清它的底层 map）
  supplementMap.value = {}
  chatError.value = ''
  toast.success('已退出登录')
  void router.replace('/login')
}

/**
 * 附件体积展示（KB / MB）
 */
function formatAttachmentSize(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${bytes} B`
}

/**
 * 切换会话：加载历史消息，并检查是否有后台任务需要重连。
 *
 * <p>**不再 abort 前端流**：C 档下切走即转后台，原会话的 SSE 继续消费并写入它自己的
 * 消息分片，切回来直接看到已经长出来的内容（旧实现必须先 abort，否则两条会话的增量
 * 会写进同一个数组）。</p>
 */
async function onSelectConversation(id: string) {
  if (!id) return
  // 侧栏会话在任意页面都可点：不在聊天页时先跳回聊天页
  // （路由切换会触发旧页面卸载 / 聊天页挂载，随后再加载目标会话消息）
  if (route.path !== '/chat') {
    await router.push('/chat')
  }
  const previous = activeConversationId.value
  // 离开一个「没发过消息的空草稿」时顺手回收，避免反复切换堆一堆空数组
  if (previous && previous !== id && previous.startsWith(DRAFT_PREFIX) && !streamingMap.value[previous]) {
    dropConversationState(previous)
  }
  activeConversationId.value = id
  // 只回收「没被任何消息引用」的预览：已随消息发出的 objectURL 不能碰，否则气泡裂图
  releaseUnusedLocalPreviews()
  attachments.value = []
  chatError.value = ''
  chatChangesOpen.value = false
  // 分页游标 / 是否还有历史按会话 key 存（见 cursorMap / hasMoreMap），切会话不必重置
  chatLoadError.value = ''
  /*
    浏览器标签是会话级资源：切会话要立刻换成目标会话那一份。
    放在下面的「已缓存消息」提前 return 之前 —— 否则从跑流的会话切回去时，
    头部的浏览器入口还停留在上一个会话的数据上。
  */
  void loadBrowserSessions()
  /*
    该会话正在本页后台跑流：内存里就是最新态，用 DB 覆盖反而会丢正在写的增量。
    但**内存里一条消息都没有**时必须照常加载基线（典型场景：刚重载页面、后台流刚建立、
    或某次加载失败留下了空数组）—— 否则消息区会一直空白，
    用户看到的就是「点了会话没加载」，而且连重试入口都没有。
  */
  const hasCachedMessages = (messagesMap.value[id]?.length ?? 0) > 0
  const locallyStreaming = streamingMap.value[id] || streamAborts.has(id)
  /*
    本地还挂着这条会话的流（后台流 / 恢复流）：先与后端对一次账，掐掉「后端已不认」的断头流。
    只对「恢复流」对账（streamTaskIds 有记录）：用户刚发出的流在后台建任务之前（压缩前置流
    可能持续几十秒）checkActiveTask 会返回无活跃任务，误判会把一条正常在跑的流掐掉。
  */
  if (locallyStreaming && streamTaskIds.has(id)) void reconcileStaleStream(id)
  if (hasCachedMessages && locallyStreaming) return
  /*
    消息加载与活跃任务检查并行：checkChatActiveTask 内部复用同一个 messagesReady，
    避免原先「先 await load → 再发起 check → check 里又 load 一次」的三段串行。
    后台委托场景下这段串行会叠加成数秒空白，用户切过去会以为会话已经结束了。
  */
  const messagesReady = loadConversationMessages(id).catch(() => {})
  void checkChatActiveTask(Number(id), messagesReady)
  await messagesReady
  // 改动统计与消息分开拉：快照接口慢且不影响首屏渲染
  void loadChatChanges(Number(id))
}

/**
 * 会话重命名：输入弹窗 → `PUT /api/conversation/{id}?name=`
 * 后端名称为空会被拒绝，前端先做空值/长度校验，避免一次无效请求。
 */
async function onConversationRename(id: string) {
  const item = conversationList.value.find(c => c.id === id)
  const current = item?.title || ''
  const name = await prompt({
    title: '重命名会话',
    label: '仅修改侧栏显示名称，不会改动聊天记录内容。',
    value: current,
    placeholder: '请输入会话名称',
    okText: '保存',
    validate: value => {
      if (!value) return '名称不能为空'
      if (value.length > 60) return '名称不能超过 60 个字符'
      return ''
    }
  })
  if (name === null || name === current) return
  try {
    await updateConversationName(Number(id), name)
    // 本地即时更新，避免整表重拉导致列表闪动
    if (item) item.title = name
    toast.success('会话已重命名')
  } catch (err) {
    toast.error('重命名失败', { description: readErrorMessage(err, '请稍后重试') })
  }
}

/** 会话「删除」：二次确认后删除会话及其全部聊天记录 */
async function onConversationDelete(id: string) {
  const item = conversationList.value.find(c => c.id === id)
  const ok = await confirmDelete('会话', item?.title || `#${id}`, {
    hint: '会话及其全部聊天记录将被删除，不可撤销。'
  })
  if (!ok) return
  try {
    await deleteConversation(Number(id))
    toast.success('会话已删除')
    // 该会话可能还在后台跑流：先掐掉再清分片状态，否则流会继续往已删除的数组里写
    const abort = streamAborts.get(id)
    if (abort) {
      abort.abort()
      streamAborts.delete(id)
    }
    dropConversationState(id)
    if (activeConversationId.value === id) onNewChat()
    // force=true：必须穿透并发去重，否则可能拿到「删除之前」那笔飞行请求的结果（被删会话仍留在侧栏）
    await loadConversations(true)
  } catch (err) {
    toast.error('删除失败', { description: readErrorMessage(err, '请稍后重试') })
  }
}

/**
 * 拉取会话改动统计。
 *
 * <p>`getSessionChanges` 内部已 try/catch（失败返回 null），这里不需要再包一层错误处理；
 * 拿不到就当作「本会话没有改动记录」，概览条对应片段自然隐藏。</p>
 */
async function loadChatChanges(sessionId?: number | null, key?: string) {
  const sid = sessionId ?? chatSessionId.value
  const target = key ?? (sid ? String(sid) : activeConversationId.value)
  if (!sid) {
    if (target) changesMap.value = { ...changesMap.value, [target]: null }
    return
  }
  const data = await getSessionChanges(sid)
  changesMap.value = { ...changesMap.value, [target || String(sid)]: data }
}

/**
 * 用快照列表点亮「回滚改动」按钮（挂在每条 AI 消息的操作区上）。
 *
 * <p>数据接缝：`GET /api/snapshots/list?sessionId=` → `SnapshotSummary[]`（含 turnId / rolledBack）。</p>
 *
 * <p>为什么按 turnId 匹配：后端只给 **user** 消息落了 `turn_id`，assistant / tool 行为空；
 * 而按钮在 AI 消息上。chat-mapper 已让 assistant 继承前一条 user 的 turnId，
 * 这里两边对上即可一一对应（旧项目也是这个思路，只是按钮当时挂在 user 消息上）。</p>
 *
 * <p>两个保护：① 已回滚（rolledBack）的快照不再点亮，避免重复回滚；
 * ② 消息上已有 snapshotId 就不覆盖 —— 否则用户刚回滚完，下一次匹配又把按钮点亮。</p>
 */
async function matchSnapshotsForMessages(sessionId?: number | null, key?: string) {
  const sid = sessionId ?? chatSessionId.value
  if (!sid) return
  const target = key ?? String(sid)
  const snapshots = await listSnapshots(sid)

  /*
    先记「可回滚轮次数」，再判断是否要点亮按钮。
    顺序很关键：最近几轮往往没有文件改动（本轮没动代码），此时一条按钮都不该出现，
    但会话历史上可能仍有十几个快照可回滚 —— 计数如实上报，状态栏才有东西可提示。
  */
  snapshotCountMap.value = {
    ...snapshotCountMap.value,
    [target]: snapshots.filter(s => !s.rolledBack).length
  }

  if (!snapshots.length) return

  // turnId → snapshotId；同一轮若存在多个快照，取列表里靠后的（更新的）那个
  const byTurn = new Map<string, string>()
  for (const snap of snapshots) {
    if (!snap.turnId || snap.rolledBack) continue
    byTurn.set(snap.turnId, snap.snapshotId)
  }

  /*
    轮次提问摘要：快照只有 turnId / 时间 / 文件数，改动面板里根本认不出是哪一轮。
    把已加载消息里的用户提问按 turnId 归档传过去，面板即可显示「本轮聊的是什么」。
    只统计 role=user（assistant 也继承了 turnId，不能重复计入）。
  */
  const hints: Record<string, string> = { ...(snapshotHintMap.value[target] ?? {}) }
  for (const msg of messagesMap.value[target] ?? []) {
    if (msg.role !== 'user' || !msg.turnId || hints[msg.turnId]) continue
    const text = (msg.content || '').replace(/\s+/g, ' ').trim()
    if (text) hints[msg.turnId] = text.length > 40 ? `${text.slice(0, 40)}…` : text
  }
  snapshotHintMap.value = { ...snapshotHintMap.value, [target]: hints }

  if (!byTurn.size) return

  let changed = false
  for (const msg of messagesMap.value[target] ?? []) {
    if (msg.role !== 'assistant' || msg.snapshotId || !msg.turnId) continue
    const hit = byTurn.get(msg.turnId)
    if (!hit) continue
    msg.snapshotId = hit
    changed = true
  }
  // 按钮状态变了说明快照有增删，顺带刷新顶部「N 个文件改动」统计
  if (changed) void loadChatChanges(sid, target)
}

/**
 * 回滚某一轮的代码改动（AI 消息操作区的「回滚改动」）。
 *
 * <p>数据接缝：
 *   GET  /api/snapshots/preview?snapshotId=       本次要动哪些文件（restore / delete）
 *   POST /api/snapshots/rollback { snapshotId }   执行回滚</p>
 *
 * <p>破坏性操作，必须二次确认并列出文件清单（对齐旧项目 `handleRollback` 的交互）。
 * 成功后清掉 `msg.snapshotId` 让按钮消失 —— 同一轮重复回滚没有意义，还会覆盖用户后续改动。</p>
 */
async function onRollbackMessage(msg: ChatMessageModel) {
  const snapshotId = msg.snapshotId
  if (!snapshotId) return

  const previewToast = toast.loading('正在读取回滚预览…')
  const preview = await previewRollback(snapshotId)
  toast.dismiss(previewToast)
  if (!preview) {
    toast.error('无法获取回滚预览', { description: '快照可能已被清理，刷新会话后再试' })
    return
  }

  const files = preview.files || []
  // 清单只列前 12 个：确认弹窗里塞几十上百行没人看得完，剩下的用一行汇总
  // 注意 ConfirmHost 的 content 是 white-space: pre-line（保留换行、压缩连续空格），
  // 所以不要用空格做对齐，改成「动作 · 路径」的单行结构。
  const lines = files
    .slice(0, 12)
    .map(f => `${f.action === 'delete' ? '删除' : '恢复'} · ${f.relativePath}`)
  if (files.length > 12) lines.push(`…另有 ${files.length - 12} 个文件`)

  const ok = await confirm({
    title: '回滚这一轮的代码改动',
    content: files.length
      ? `将把 ${files.length} 个文件恢复到本轮修改前的状态：\n\n${lines.join('\n')}`
      : '该快照没有记录到文件，回滚不会有任何变化。',
    okText: '确认回滚',
    type: 'danger'
  })
  if (!ok) return

  const busyToast = toast.loading('正在回滚…')
  const success = await executeRollback(snapshotId)
  toast.dismiss(busyToast)
  if (!success) {
    toast.error('回滚失败', { description: '快照可能已失效，或目标文件被其他程序占用' })
    return
  }

  msg.snapshotId = undefined
  toast.success('已回滚本轮代码改动', {
    description: files.length ? `${files.length} 个文件已恢复` : '本轮没有文件变化'
  })
  if (chatSessionId.value) void loadChatChanges(chatSessionId.value)
}

/** 概览条 / 运行状态栏的「改动」点击：打开改动与回滚面板 */
function onChatOpenChanges() {
  if (!chatSessionId.value) {
    toast.info('当前会话还没有可回滚的改动')
    return
  }
  // 打开前刷新一次：面板本身也会拉，但这里先同步概览条徽章，避免显示过期数字
  void loadChatChanges()
  chatChangesOpen.value = true
}

/**
 * 生成过程中补充需求（POST /api/deepseek/supplement）。
 *
 * 语义：消息被塞进后端 SupplementStore 队列，正在跑的 ToolLoop 下一轮迭代自动取用 ——
 * 不中断当前任务、不新开一轮对话，所以前端**不插入任何消息**（正式消息由后端随后落库）。
 *
 * 后端只做软校验（拿不到 activeTask 也仅记 warn 仍入队），因此这里只挡住
 * 「会话还没建立（新会话首个事件尚未返回）」这一种前端可判定的情况。
 * 该接口不走统一的 ApiResponse 包装，成功与否只看返回体的 success 字段。
 */
async function onChatSupplement(text: string) {
  const key = activeConversationId.value
  const sid = keyToSessionId(key)
  if (!sid) {
    setSupplementState('error', key)
    toast.warning('会话还没建立，稍等片刻再补充需求')
    return
  }
  setSupplementState('sending', key)
  try {
    const res = await supplementRequest(sid, text)
    if (res?.success) {
      setSupplementState('done', key)
      toast.success('补充需求已发送', { description: 'AI 会在下一轮处理时收到' })
    } else {
      setSupplementState('error', key)
      toast.error(res?.error || '补充需求发送失败')
    }
  } catch (err: any) {
    setSupplementState('error', key)
    toast.error(readErrorMessage(err, '补充需求发送失败'))
  }
}

/**
 * 会话导出（Markdown）
 *
 * <p>走 `GET /api/conversation/{id}/messages`（全量，不是 /page 的最近 5 轮），
 * 再用与聊天页同一套 `processMessageGroups` 聚合轮次，保证导出段落结构与界面对得上。</p>
 *
 * <p>只导出正文与思考过程：工具调用原始返回体量极大（单个会话可上千条），
 * 塞进 Markdown 既不可读也会让浏览器卡住。</p>
 */
async function onConversationExport(id: string) {
  const item = conversationList.value.find(c => c.id === id)
  const title = item?.title || `会话 ${id}`
  const toastId = toast.loading('正在导出会话…')
  try {
    const res = await getConversationMessages(Number(id))
    const list = processMessageGroups(res.data || []) as Array<{
      role: string
      content?: string
      thinking?: string
    }>
    if (!list.length) {
      toast.update(toastId, { type: 'warning', message: '该会话没有可导出的消息' })
      return
    }

    const lines: string[] = [
      `# ${title}`,
      '',
      `> 会话 ID：${id} · 导出时间：${new Date().toLocaleString('zh-CN')} · 共 ${list.length} 条消息`,
      ''
    ]
    for (const msg of list) {
      if (msg.role === 'user') {
        lines.push('## 我', '', String(msg.content || '').trim(), '')
        continue
      }
      lines.push('## AI', '')
      const thinking = String(msg.thinking || '').trim()
      if (thinking) {
        // 折叠块：思考过程默认收起，避免导出的文档一屏全是推理
        lines.push('<details><summary>思考过程</summary>', '', thinking, '', '</details>', '')
      }
      lines.push(String(msg.content || '').trim(), '')
    }

    // 文件名去掉 Windows 非法字符，否则 a[download] 会被浏览器改名成 download
    const safeTitle = title.replace(/[\\/:*?"<>|]/g, '_').slice(0, 60) || 'conversation'
    const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${safeTitle}.md`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)

    toast.update(toastId, {
      type: 'success',
      message: `已导出「${title}」`,
      description: `${list.length} 条消息 · ${a.download}`
    })
  } catch (err) {
    toast.update(toastId, {
      type: 'error',
      message: '导出会话失败',
      description: readErrorMessage(err, '请稍后重试')
    })
  }
}

/**
 * 新建会话：只切一个空草稿 key，首条消息发出后由后端创建真实会话。
 *
 * <p>**不 abort 任何在跑的流**：C 档下切走即转后台，反复点「新建会话」也不会
 * 把上一个会话的生成掐断（旧实现在这里 abort，是全量并行化后最需要拿掉的一处）。</p>
 */
function onNewChat() {
  // 在管理页点「新建会话」时先回到聊天页，否则清空了状态也看不到输入框
  if (route.path !== '/chat') void router.push('/chat')
  const current = activeConversationId.value
  // 上一份是「没有发过消息的空草稿」才回收：正在跑流的草稿必须留着，否则后台写入会丢
  if (current.startsWith(DRAFT_PREFIX) && !streamingMap.value[current]) {
    dropConversationState(current)
  }
  activeConversationId.value = `${DRAFT_PREFIX}${Date.now()}`
  // 新会话没有 id，tasks / 审批 / 改动 / 分页状态都由新 key 派生为空，无需逐个清
  // 同上：已发出的图片预览还在旧会话的气泡里，不能整体 revoke
  releaseUnusedLocalPreviews()
  attachments.value = []
  chatError.value = ''
  chatLoadError.value = ''
  chatChangesOpen.value = false
}

/**
 * 切换 Agent 后自动选中该 Agent 最近活跃的会话。
 *
 * <p><b>为什么不在 loadConversations 里统一处理</b>：那里已有的自动选中条件是
 * {@code !activeConversationId}，而切换 Agent 的调用方都会先 {@link onNewChat}()
 * 把当前会话置成草稿 key（非空），条件永远不成立 —— 这正是「切完 Agent 右侧还是空白草稿」
 * 的直接原因。</p>
 *
 * <p>列表由后端按 {@code updated_at DESC} 返回，所以 {@code [0]} 就是侧栏显示的第一个会话；
 * 该 Agent 还没有任何会话时保持草稿，不强行选中。</p>
 */
async function selectFirstConversationIfAny() {
  const first = conversationList.value[0]
  if (!first || first.id === activeConversationId.value) return
  await onSelectConversation(first.id)
}

/**
 * 消费 SSE 事件流并增量更新一条 assistant 消息。
 *
 * 事件语义（后端 DeepSeekServiceImpl）：
 *  thinking        思考增量；**工具输出也走这个通道**（`----工具调用:----` 标记之后是工具结果）
 *  content         正文增量；thinking→content 切换时补换行（与历史消息渲染保持一致）
 *  tool_call_start 工具开始执行，先建 running 卡片，结果回来再转 done
 *  ask_user        需要用户确认（permission / clarification / iteration_confirm）
 *  task_error      LLM 接口错误导致任务中断（标题 + 原因 + 建议），可据此提示用户重试
 *  complete        本轮结束（sessionId 即新会话 id）
 */

/* 聊天 SSE 消费（2026-12-05 拆出到 composables/useChatStream.ts）
   只搬「消费已建立的事件流」的循环；发送编排（附件/请求参数/AbortController）仍在本文件。 */
const { consumeChatStream } = useChatStream({
  activeConversationId,
  chatError,
  pendingUuidMap,
  migrateConversationKey,
  loadConversations,
  setSessionTasks,
  appendSkillHits,
  loadSubAgents: refreshCollaborations,
  refreshBrowserOnToolCall,
  setApproval,
  chatAgentName,
  conversationTitleOf,
  noteDelegateProgress,
  setCompactionState,
  startCompactionPoll,
  refreshRealContextTokens,
  noteStreamDelta
})

/* 聊天发送编排（2026-12-05 拆出到 composables/useChatSend.ts） */
const { onSend, onStop, abortAll } = useChatSend({
  activeConversationId,
  currentAgentId,
  attachments,
  streamingMap,
  streamAborts,
  chatError,
  chatModel,
  chatThinkingMode,
  chatExecutionMode,
  chatProjectRoot,
  chatProviderOverride,
  agentAvatar,
  approvalMap,
  loadAgents,
  convMessages,
  clearSessionTasks,
  setApproval,
  setStreaming,
  refreshAgentActivity,
  chatAgentName,
  keyToSessionId,
  consumeChatStream,
  refreshContextTokens,
  refreshRealContextTokens,
  refreshUsageAfterTurn,
  matchSnapshotsForMessages,
  loadChatBalance,
  loadConversations,
  conversationTitleOf
})

/**
 * 忽略后端遗留的运行标记（僵尸任务的出口）。
 *
 * <p>进入会话时若后端报 running 但 2.5 秒内事件零增长，会被判为遗留标记并解除输入锁定。
 * 但「零增长」也可能只是任务在长时间思考 / 等外部接口（打补丁式的慢任务），
 * 贸然调 cancel 会把用户真正在跑的活儿掐断 —— 本页曾经这么做过，风险太大。</p>
 *
 * <p>所以这里只在前端忽略这条标记：不请求后端、不中断任务。
 * 真要停止，用户在会话里点「停止生成」或重新发送即可，由用户显式决定。</p>
 */
function onClearStaleTask() {
  const key = activeConversationId.value
  if (!key) return
  const next = { ...staleTaskKeys.value }
  delete next[key]
  staleTaskKeys.value = next
  toast.success('已忽略运行标记', {
    description: '只影响本页显示，未中断后端任务（它可能仍在慢速产出）'
  })
}

/**
 * 「未配置 Provider」引导页：去配置 → 跳「模型配置」页。
 *
 * <p>只做导航，不在聊天页重复造一套 Provider 表单：
 * 新增/编辑涉及 API Key、extraConfig JSON、余额查询等一堆字段，
 * 那一页已经做完了，这里再造一份必然两边不一致。</p>
 */
function onChatConfigureProvider() {
  void router.push('/providers')
}

/** 引导页：刷新 → 重新拉一次 Provider 列表（管理员刚配完回来点一下即可） */
function onChatRefreshProviders() {
  void loadProviders()
}

/**
 * 提交审批回执（action：approve / approve_all / reject / custom）
 * @param successText 自定义成功提示（迭代确认等场景文案与通用审批不同）
 */
async function submitChatAnswer(answer: string, action: string, successText = '') {
  const key = activeConversationId.value
  const uuid = pendingUuidMap.get(key) || ''
  if (!uuid) return
  const previous = approvalMap.value[key] ?? null
  setApproval(key, null)
  pendingUuidMap.delete(key)
  try {
    const res = await submitAnswer(uuid, answer, action)
    if (res?.data && res.data.success === false) throw new Error(res.message || '提交失败')
    if (successText) toast.success(successText)
    else if (action === 'reject') toast.success('已拒绝')
    else if (action === 'approve_all') toast.success('已同意本会话后续全部操作')
    else if (action === 'custom') toast.success('回答已发送')
    else toast.success('已同意')
  } catch (err) {
    // 失败时把卡片放回去，避免用户以为已提交
    setApproval(key, previous)
    pendingUuidMap.set(key, uuid)
    toast.error('提交失败', { description: readErrorMessage(err, '请稍后重试') })
  }
}

function onApprove() {
  void submitChatAnswer('', 'approve')
}

function onApproveAll() {
  void submitChatAnswer('', 'approve_all')
}

function onReject() {
  // 迭代确认的「结束任务」与工具授权「拒绝」语义不同，提示文案分开
  const isIteration = approval.value?.askType === 'iteration_confirm'
  void submitChatAnswer('', 'reject', isIteration ? '已结束任务' : '')
}

function onAnswer(text: string) {
  void submitChatAnswer(text, 'custom')
}

/**
 * 迭代确认「继续 +N 次」。
 * 后端把 answer 当作「本次扩容的迭代次数」解析，action 仍为 approve
 * （与旧版 handleIterationDecision('continue', n) 的提交语义完全一致）。
 */
function onContinue(additional: number) {
  void submitChatAnswer(String(additional), 'approve', `已继续执行（扩容 ${additional} 次）`)
}

/** 选择附件「上传新文件」→ 打开隐藏的 file input */
function onAttach() {
  chatFileInput.value?.click()
}

/** 选择附件「用历史文件」→ 打开文件库选择器（引用已有资产，不重复上传） */
function onAttachHistory() {
  chatFilePickerOpen.value = true
}

/**
 * 历史文件选择确认：并入附件区。
 *
 * 只记 `fileAssetId`，不重新上传 —— 发送时后端按 file_id 复用同一份资产
 * （图片注入 vision 内容块，文档注入读取提示）。重复选择同一文件直接跳过。
 */
function onFilePickerPick(items: FileAssetData[]) {
  let added = 0
  for (const f of items) {
    if (attachments.value.some(a => a.fileAssetId === f.id)) continue
    const img = isImageMime(f.mimeType)
    const att: ChatAttachment = {
      id: `ref-${f.id}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      name: fileAssetDisplayName(f),
      size: formatAssetSize(f.size),
      icon: img ? '🖼️' : docTypeIcon(docTypeOf(f.filename, f.mimeType)),
      isImage: img,
      fileAssetId: f.id
    }
    attachments.value.push(att)
    // 图片附件异步补缩略图（F14）：带鉴权的 blob 预览，失败保持图标形态
    if (img) void fillAttachmentPreview(att)
    added += 1
  }
  if (added) toast.success(`已引用 ${added} 个历史文件`)
  else toast.info('这些文件已经在附件里了')
}

/**
 * 文件管理页「引用到聊天」：先写入 file-ref store，再跳聊天页。
 *
 * 不直接改 attachments —— 引用发生时聊天页可能还没挂载，且两个页面组件并不共存。
 * store 是跨页一次性传递的载体，聊天页激活时消费（见 tryConsumePendingRefs）。
 */
function onFileReference(file: FileItem) {
  const id = Number(file.id)
  if (!id || Number.isNaN(id)) return
  fileRefStore.addRefs([
    {
      id,
      fileId: file.fileId,
      filename: file.filename || `#${id}`,
      displayName: file.displayName,
      mimeType: file.mimeType,
      storageType: file.storageType,
      size: file.size
    }
  ])
  toast.success('已加入聊天附件', { description: '发送时按 fileAssetId 复用，不会重新上传' })
  void router.push('/chat')
}

/**
 * 消费跨页引用（文件管理页 → 聊天页）。
 *
 * 触发时机：应用启动（用户可能直接从文件页带着引用进来）与每次路由切换。
 * 消费是「取走即清空」语义，所以重复触发不会重复加文件（store 里已空）。
 */
function tryConsumePendingRefs() {
  const refs = fileRefStore.consumeRefs()
  if (!refs.length) return
  let added = 0
  for (const r of refs) {
    if (attachments.value.some(a => a.fileAssetId === r.id)) continue
    const img = isImageMime(r.mimeType)
    const att: ChatAttachment = {
      id: `ref-${r.id}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      name: r.displayName || r.filename || `#${r.id}`,
      size: formatAssetSize(r.size),
      icon: img ? '🖼️' : docTypeIcon(docTypeOf(r.filename, r.mimeType)),
      isImage: img,
      fileAssetId: r.id
    }
    attachments.value.push(att)
    // 图片附件异步补缩略图（走带鉴权的 blob 预览；失败保持图标形态）
    if (img) void fillAttachmentPreview(att)
    added += 1
  }
  if (added) toast.success(`已引用 ${added} 个文件到附件`)
}

// 引用消费时机：① 应用启动（可能带着引用直接落在聊天页）；② 每次切到聊天页。
// 消费语义是取走即清空，重复触发不会重复加文件。
onMounted(() => {
  tryConsumePendingRefs()
  /*
   * ★ 头像兜底：头像只存在于 /user/profile（/user/login 与 /user/current 都不带），
   *   快照里「有身份但没头像」时补拉一次 —— 兕住老版本引导页登录没回填、
   *   或某次 /user/profile 网络抖动失败的情况（否则侧栏一直显示昵称首字，
   *   而进个人信息面板又能看到原头像）。
   */
  if (userStore.userInfo && !userStore.userInfo.avatar) void refreshProfile()
  // 智能体互调活动：启动即拉一次，并跟随页面可见性暂停/恢复轮询
  void loadAgentActivity()
  document.addEventListener('visibilitychange', onAgentActivityVisibilityChange)
})

/*
  卸载时清掉所有长期定时器（2026-11-16 补齐）。
  根组件通常不会卸载，但热更新（HMR）会反复重建，不定时清理就会累积多个 interval；
  三类定时器各自有独立的启动条件，必须逐个收掉：
    · delegateClock    —— 委托心跳的过期判定时钟（1s）
    · subAgentTimers   —— 子Agent状态轮询（3s，按会话 key）
    · browserPollTimer —— AI 浏览器标签轮询（4s）
  遗漏 browserPollTimer 会导致每次 HMR 多一个 4 秒轮询，累积后持续打后端。
 */
onBeforeUnmount(() => {
  releaseAllLocalPreviews()
  /*
    在飞 SSE：先中断再清空（光清表会丢掉中断能力 → 僵尸流）。
    顺序放在定时器清理之前：先断流、再停轮询，避免轮询在中断后还去访问已销毁的状态。
    根组件通常不卸载，但 HMR 会反复重建 —— 不断流会累积挂起的连接并持续消耗后端 token（P1-11）。
  */
  abortAll()
  // 子Agent轮询 / 浏览器轮询：清理已随 useSubAgentTracking 内部注册（2026-12-05）
  // 委托时钟：由 useDelegateTracking 内部 onBeforeUnmount 清理（2026-12-08）
  // 压缩状态轮询（2s/会话）：HMR 会反复重建根组件，不清理会累积多个 interval 打后端
  for (const key of compactionPollTimers.keys()) stopCompactionPoll(key)
  // 智能体活动轮询（3s/10s 自适应）：同上，且要解绑 visibilitychange
  stopAgentActivityPoll()
  document.removeEventListener('visibilitychange', onAgentActivityVisibilityChange)
})
watch(
  () => route.path,
  path => {
    if (path === '/chat') tryConsumePendingRefs()
    // 路由变化时重试一次（连续失败 3 次会停轮询，这里给一个恢复点）
    if (path === '/chat') refreshAgentActivity()
  }
)

/*
  本地 objectURL 的生命周期（2026-12-06）。

  <p>图片附件用 objectURL 出缩略图，它持有整张图的二进制，不释放就一直在内存里。
  但「文件库来的预览」也是 blob URL，那是按 id 缓存的、后续还会复用 —— 一律 revoke
  会导致第二次打开同一张图裂掉。所以只释放「本模块自己创建的」。</p>
 */
const localPreviewUrls = new Set<string>()

/** 创建本地预览地址并登记（只登记本模块创建的） */
function createLocalPreview(file: File): string {
  const url = URL.createObjectURL(file)
  localPreviewUrls.add(url)
  return url
}

/** 释放一个本地预览地址；非本模块创建（文件库缓存）的忽略 */
function releaseLocalPreview(url?: string): void {
  if (!url || !localPreviewUrls.has(url)) return
  URL.revokeObjectURL(url)
  localPreviewUrls.delete(url)
}

/**
 * 释放「不再被任何消息引用」的本地预览地址（切会话 / 新建会话时）。
 *
 * <p><b>为什么不能无条件全部 revoke（2026-12-16 修复）</b>：发送时 useChatSend 会把附件的
 * `previewUrl`（就是这个 objectURL）原样挂到 user 消息的 `fileAssets` 上，附件区随即清空 ——
 * 从这一刻起 URL 的引用方只剩消息气泡。若切会话/新建会话时照旧一古脑 revoke，缓存里的
 * 消息缩略图就变成死链接（`blob:` 已失效 → 只剩 alt 文字、裂图）。
 * 更要命的是「正在跑流的会话」：切回来时 onSelectConversation 命中「内存里有缓存 + 还在
 * 流式」会直接 return，不再走 loadMessageFileRefs 重新拉 blob 补缩略图，裂图就一直留着
 * （现象：桌面端发完图缩略图裂开，但模型能正常看图）。
 *
 * <p>现在的口径：消息还在用就留着；等消息列表被服务端历史替换掉（下次切回来）后，
 * 这些孤儿 URL 会在那一次调用里被回收，不会永久泄漏。
 */
function releaseUnusedLocalPreviews(): void {
  const inUse = new Set<string>()
  for (const list of Object.values(messagesMap.value)) {
    for (const msg of list) {
      for (const asset of msg.fileAssets ?? []) {
        if (asset.previewUrl) inUse.add(asset.previewUrl)
      }
    }
  }
  for (const url of Array.from(localPreviewUrls)) {
    if (inUse.has(url)) continue
    URL.revokeObjectURL(url)
    localPreviewUrls.delete(url)
  }
}

/** 无差别释放全部本地预览地址（页面卸载时用：即将销毁，不必再判引用） */
function releaseAllLocalPreviews(): void {
  for (const url of localPreviewUrls) {
    URL.revokeObjectURL(url)
  }
  localPreviewUrls.clear()
}

/**
 * 附件上传：文档走文件资产通道 /api/files（fileAssetId），与图片同一条通道。
 *
 * <p><b>为什么不能走 /deepseek/upload</b>：那是临时附件通道 —— 只落临时目录 +
 * 内存缓存（30 分钟过期），<b>既不写 file_asset 也不建 file_reference</b>。
 * 后果是消息落库后气泡里再也看不到这个附件（历史回显按 file_reference.messageId 挂载，
 * 查不到就什么都不显示），也没有资产 id 可供下载（前端只能提示「旧版临时通道，已无法下载」）。</p>
 *
 * <p>改走文件资产通道后：文档落本地存储（storage_type=local），发送时后端按
 * fileAssetIds 建立 file_reference 并注入 file_asset_id 提示（chat_attachment
 * action=read_by_file_asset 读取），历史重建时能按 messageId 回显、点击可下载。</p>
 */
async function uploadChatAttachment(file: File) {
  const tempId = `att-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
  const isImage = file.type.startsWith('image/')
  attachments.value.push({
    id: tempId,
    name: file.name,
    size: formatAttachmentSize(file.size),
    icon: isImage ? '🖼️' : docTypeIcon(docTypeOf(file.name, file.type)),
    // 图片走「文件选择框」而不是粘贴时也会进这个分支：立即用本地 objectURL 出缩略图
    isImage,
    previewUrl: isImage ? createLocalPreview(file) : undefined,
    uploading: true
  })
  try {
    // 不传 providerCode：文档仅本地存储，与用户选择的 Provider 无关（后端会忽略）
    const res = await uploadFileAsset(file, { source: 'upload' })
    if (res.code !== 200 || !res.data) throw new Error(res.message || '上传失败')
    const target = attachments.value.find(a => a.id === tempId)
    if (target) {
      target.fileAssetId = res.data.id
      target.fileSize = res.data.size
      target.fileMime = res.data.mimeType
      target.uploading = false
    }
  } catch (err) {
    // 失败时附件会被移出列表：本地预览地址必须一起释放，否则彻底没人持有它了
    const failed = attachments.value.find(a => a.id === tempId)
    releaseLocalPreview(failed?.previewUrl)
    attachments.value = attachments.value.filter(a => a.id !== tempId)
    toast.error('附件上传失败', { description: readErrorMessage(err, file.name) })
  }
}

/** 图片上传（粘贴截图）：走文件资产通道，发送时作为 fileAssetIds 注入 vision 内容块 */
async function uploadChatImage(file: File) {
  const tempId = `img-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
  attachments.value.push({
    id: tempId,
    name: file.name || '截图',
    size: formatAttachmentSize(file.size),
    icon: '🖼️',
    isImage: true,
    // 本地 objectURL 先出缩略图（不等上传完成），上传成功后不需要替换：
    // 内容是同一张图，换 URL 反而会让 <img> 闪一下
    previewUrl: createLocalPreview(file),
    uploading: true
  })
  try {
    const res = await uploadFileAsset(file, {
      source: 'paste',
      // 只传「确定的 Provider」：未明确选择时传 undefined → 后端走本地存储 + base64 注入，
      // 绝不因为兜底猜 Provider 而把图片传到用户没选的平台云端
      providerCode: chatUploadProviderCode.value || undefined
    })
    if (res.code !== 200 || !res.data) throw new Error(res.message || '上传失败')
    const target = attachments.value.find(a => a.id === tempId)
    if (target) {
      target.fileAssetId = res.data.id
      target.fileSize = res.data.size
      target.fileMime = res.data.mimeType
      target.uploading = false
    }
  } catch (err) {
    // 同上：失败路径也要释放，否则 blob 随附件一起失联
    const failedImg = attachments.value.find(a => a.id === tempId)
    releaseLocalPreview(failedImg?.previewUrl)
    attachments.value = attachments.value.filter(a => a.id !== tempId)
    toast.error('图片上传失败', { description: readErrorMessage(err, '请稍后重试') })
  }
}

/**
 * 给「来自文件库」的图片附件补缩略图（F14）。
 *
 * 文件资产预览需要鉴权头，浏览器无法直接 `<img src>`，只能走
 * `getFilePreviewBlobUrl`（api 层已按 id 缓存 blob）。这里异步补，失败就保持
 * 图标形态 —— 缩略图是锦上添花，不该因为取不到预览就把附件标成错误。
 */
async function fillAttachmentPreview(att: ChatAttachment) {
  if (!att.isImage || att.previewUrl || !att.fileAssetId) return
  try {
    const url = await getFilePreviewBlobUrl(att.fileAssetId)
    if (url) att.previewUrl = url
  } catch {
    /* 预览拿不到 → 保留图标形态 */
  }
}

/**
 * 文件选择框回调。
 *
 * 图片与文档现已统一走文件资产通道（`/api/files` → fileAssetId）：
 * 图片注入 vision 内容块，文档落本地存储并由 chat_attachment(read_by_file_asset) 读取。
 * 两者都写 file_asset + 发送时建 file_reference，所以历史重建后气泡里能回显、点得动。
 */
async function onChatFileChange(ev: Event) {
  const input = ev.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  await addChatFiles(files)
}

/**
 * 把一批本地文件加进附件区（图片 / 文档分流）。
 *
 * <p><b>三条入口共用这一份分流规则</b>：文件选择框（onChatFileChange）、
 * 粘贴（onPaste）、拖拽（onChatDropFiles）。规则只写一处，避免三条通道各判一次、
 * 将来改分流策略时漏改其中一条。</p>
 *
 * <p>分流依据：图片走 uploadChatImage（带 providerCode，可能上云端 Files API），
 * 文档走 uploadChatAttachment（不传 providerCode，仅本地存储）。两条最终都走
 * `/api/files`，区别只在参数与展示形态。</p>
 */
async function addChatFiles(files: File[]): Promise<void> {
  for (const file of files) {
    /*
     * 拖进来的是文件夹时，Chromium 给的是一个 type 为空、size 为 0 的 File 占位对象。
     * 直接上传只会得到一个 0 字节的假附件（后端读不到内容，发送时还会报错），所以跳过。
     *
     * 判据必须是「两者同时成立」：某些系统上无扩展名的空文件也可能 size 为 0，
     * 而正常的 .md / .txt 即使 type 为空，size 也不为 0。
     */
    if (!file.type && file.size === 0) {
      toast.error('无法添加文件夹', { description: `${file.name}：附件只支持单个文件` })
      continue
    }
    if (file.type.startsWith('image/')) await uploadChatImage(file)
    else await uploadChatAttachment(file)
  }
}

/**
 * 输入框拖入文件 → 加入附件区。
 *
 * <p>与点「上传新文件」完全同一条通道，用户不必区分「点按钮选」还是「直接拖进来」。</p>
 */
function onChatDropFiles(files: File[]): void {
  if (!files.length) return
  void addChatFiles(files)
}

/**
 * 粘贴：同时支持截图与「复制的文件」。
 *
 * - 截图在 `clipboardData.items` 里（`getAsFile()` 才拿得到完整数据）；
 * - 资源管理器里 Ctrl+C 的文件在 `clipboardData.files` 里（items 拿不到）。
 *
 * 两条通道都收，但要过滤掉 files 里的图片：同一张图可能既在 items 又在 files，
 * 不过滤会重复上传同一份文件。
 */
async function onPaste(ev: ClipboardEvent) {
  const dt = ev.clipboardData
  if (!dt) return
  const images = Array.from(dt.items ?? [])
    .filter(item => item.type.startsWith('image/'))
    .map(item => item.getAsFile())
    .filter((file): file is File => !!file)
  const plainFiles = Array.from(dt.files ?? []).filter(file => !file.type.startsWith('image/'))
  if (!images.length && !plainFiles.length) return
  ev.preventDefault()
  for (const file of images) await uploadChatImage(file)
  for (const file of plainFiles) await uploadChatAttachment(file)
}

/**
 * 提示词优化的输入上限（字符）。
 *
 * <p>后端 `PromptOptimizeService` 用 `max_tokens=500` 输出，输入过长时优化结果会被
 * 截断成一小段（信息反而丢失）；超过这个长度直接引导用户拆段，而不是让他等 10 秒
 * 拿到一个更差的版本。</p>
 */
const OPTIMIZE_MAX_INPUT = 6000

/**
 * AI 优化提示词：读取 Composer 草稿 → 调接口 → 回填。
 *
 * <p>接口是同步等 LLM 返回（通常 3~10 秒，后端 15s 超时 / 前端 30s 兜底），
 * 所以这里必须给足反馈：按钮转圈 + 输入区状态条 + 常驻 toast 计时，
 * 成功/失败/无变化/被打断四种结局分别提示，不再统一说「没有得到更好的表述」。</p>
 */
async function onOptimize() {
  if (optimizingPrompt.value) {
    toast.info('AI 正在优化中，请稍候…')
    return
  }

  const draft = chatViewRef.value?.getDraft?.() ?? ''
  if (!draft.trim()) {
    toast.info('先输入一点内容，再让 AI 优化提示词')
    return
  }
  // 超长草稿优化结果会被 max_tokens=500 截断，反而丢信息；先劝用户拆段
  if (draft.length > OPTIMIZE_MAX_INPUT) {
    toast.warning('内容太长，不适合整段优化', {
      description: `当前 ${draft.length} 字，建议拆成 ${Math.ceil(draft.length / OPTIMIZE_MAX_INPUT)} 段分别优化`
    })
    return
  }

  const originKey = activeConversationId.value
  optimizingPrompt.value = true
  const toastId = toast.loading('AI 正在优化提示词…', {
    description: `原文 ${draft.length} 字 · 通常 3–10 秒`
  })

  try {
    // ★ 2026-11-17：传「当前会话的 Provider」，让优化也随主会话走
    //   （后端已不再回退默认 Provider，不传就会直接返回「未指定 Provider」失败）
    const result = await optimizePrompt(draft, chatProviderCode.value)
    const seconds = ((result.elapsedMs ?? 0) / 1000).toFixed(1)

    if (!result.ok) {
      toast.update(toastId, {
        type: 'error',
        message: '提示词优化失败',
        description: `${result.error ?? '请稍后重试'}（${seconds}s）`,
        duration: 6000
      })
      return
    }

    if (!result.optimized || result.optimized === draft.trim()) {
      toast.update(toastId, {
        type: 'info',
        message: '提示词已经足够清晰，保持原样',
        description: `耗时 ${seconds}s`,
        duration: 3200
      })
      return
    }

    if (activeConversationId.value !== originKey) {
      toast.update(toastId, {
        type: 'warning',
        message: '已切换会话，优化结果未回填',
        description: '回到原会话重新点击 ✨ 即可'
      })
      return
    }

    // 等待期间用户自己改了草稿：以用户输入为准，不覆盖
    const latest = chatViewRef.value?.getDraft?.() ?? ''
    if (latest !== draft) {
      toast.update(toastId, {
        type: 'warning',
        message: '输入内容已变化，优化结果未覆盖',
        description: '确认无误后请重新点击 ✨'
      })
      return
    }

    chatViewRef.value?.applyOptimizedDraft?.(draft, result.optimized)
    toast.update(toastId, {
      type: 'success',
      message: `提示词已优化（${seconds}s）`,
      description: `${draft.length} 字 → ${result.optimized.length} 字${result.model ? ` · ${result.model}` : ''}`,
      duration: 3200
    })
  } catch (err) {
    toast.update(toastId, {
      type: 'error',
      message: '提示词优化失败',
      description: readErrorMessage(err, '请稍后重试'),
      duration: 6000
    })
  } finally {
    optimizingPrompt.value = false
  }
}

function onSelectModel() {
  chatModelPickerOpen.value = true
}

/**
 * 应用「模型与运行模式」弹层的结果。
 *
 * <p>四组设置均属 Agent 级，写回当前 Agent 运行时，
 * 与旧版 `onProviderSwitch` + `saveRuntime()` 语义一致，切 Agent 或刷新后仍生效。</p>
 */
async function onChatModelApply(payload: {
  providerCode: string
  model: string
  thinkingMode: string
  executionMode: string
}) {
  chatModel.value = payload.model
  chatThinkingMode.value = payload.thinkingMode
  chatExecutionMode.value = payload.executionMode
  // 临时覆盖先兜住：即使后面的写回失败，本次会话也已按新 Provider 生效
  chatProviderOverride.value = payload.providerCode || ''

  const id = currentAgentId.value
  if (!id) {
    toast.info('已切换（当前未绑定智能体，仅本次会话生效）')
    return
  }

  /*
    Provider 只在用户**确实改了绑定**时才写回。

    否则「跟随默认 Provider」（Agent.providerCode 为空）会被一次「只改执行模式」的应用
    固化成某个具体 code —— 之后在「模型配置」页换默认 Provider 时这个 Agent 不再跟随，
    属于静默的语义漂移（onSend 里对请求参数已经做过同样的区分）。
  */
  const providerChanged =
    (payload.providerCode || '') !== (currentAgent.value?.providerCode || '')

  // 反查选中 Provider 的 id（与 onAgentSave 同一约定）：后端运行时按 providerId 选型，
  // 只写 providerCode 会让 providerId 残留旧值 → 切换 Provider 后请求仍发往旧端点
  // （报错特征：模型名是新 Provider 的、端点却是旧的，如 DeepSeek 收到 GLM 模型名）
  const nextProvider = providerChanged
    ? agentProviderOptions.value.find(p => p.code === payload.providerCode)
    : undefined

  try {
    await updateAgentRuntime(id, {
      modelName: payload.model,
      thinkingMode: payload.thinkingMode,
      executionMode: payload.executionMode,
      ...(providerChanged
        ? // providerCode 必须单独写：AgentConfigServiceImpl.update() 不处理该字段，只有 updateRuntime() 处理
          { providerCode: payload.providerCode || '', providerId: nextProvider?.id }
        : {})
    })
    toast.success('模型与运行模式已更新')
    // 写回成功：Agent 已是新值，清掉本地覆盖，后续完全跟随 Agent（避免两套真相互相漂移）
    chatProviderOverride.value = ''
    await loadAgents()
    // Provider 变了 → 余额要重新查（watch(chatProviderCode) 只在 code 变化时触发，
    // 而这里 loadAgents 后 chatProviderCode 可能回到与覆盖值相同的 code，靠 force 保证刷新）
    void loadChatBalance(true)
  } catch (err) {
    toast.error('保存失败', {
      description: readErrorMessage(err, '已按所选设置应用于本次会话，但未能写回智能体配置')
    })
  }
}

function onRemoveAttachment(id: string) {
  const target = attachments.value.find(a => a.id === id)
  releaseLocalPreview(target?.previewUrl)
  attachments.value = attachments.value.filter(a => a.id !== id)
}

async function onCopy(msg: ChatMessageModel) {
  const text = msg.content || ''
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      // file:// / 非安全上下文下降级
      const el = document.createElement('textarea')
      el.value = text
      document.body.appendChild(el)
      el.select()
      document.execCommand('copy')
      el.remove()
    }
    toast.success('已复制')
  } catch {
    toast.error('复制失败，请手动选择文本复制')
  }
}

/**
 * 重新生成：丢弃该轮（及其后）的消息，用同一条提问重新跑一遍。
 *
 * <p>与早期实现的区别：早期只在前端截断数组就重发，DB 里的旧回复仍在 ——
 * 刷新页面后旧回复又回来，历史里出现两条并存的答案。现在先调
 * `DELETE /api/conversation/{id}/messages?turnId=` 真删，再重发。</p>
 *
 * <p>三种特殊情况：
 *  ① 生成中禁止（后端任务还在写库，删掉会被写回来）；
 *  ② 找不到 turnId（早于 turnId 落库的旧消息）→ 提示「本次重发不会清理历史」，仍允许重发；
 *  ③ 该轮之后还有对话 → 二次确认，说明会一并丢弃。</p>
 */
async function onRegenerate(msg: ChatMessageModel) {
  if (isStreaming.value) {
    toast.warning('正在生成中，请先停止再重新生成')
    return
  }
  const idx = messages.value.findIndex(m => m.id === msg.id)
  if (idx < 0) return

  // 往前找这条 AI 回复对应的用户提问
  let userIdx = -1
  for (let i = idx - 1; i >= 0; i -= 1) {
    if (messages.value[i].role === 'user') {
      userIdx = i
      break
    }
  }
  if (userIdx < 0) {
    toast.info('找不到对应的提问，无法重新生成')
    return
  }

  const question = messages.value[userIdx].content
  // assistant 已在 chat-mapper 里继承了前一条 user 的 turnId，这里双保险各取一次
  const turnId = msg.turnId || messages.value[userIdx].turnId || ''
  const convId = chatSessionId.value
  const laterCount = messages.value.length - idx - 1

  if (laterCount > 0) {
    const ok = await confirm({
      title: '重新生成这一轮',
      content: `该轮之后还有 ${laterCount} 条消息，重新生成会一并丢弃。`,
      okText: '继续',
      type: 'warning'
    })
    if (!ok) return
  }

  if (convId && turnId) {
    const busy = toast.loading('正在丢弃旧回复…')
    try {
      await deleteMessagesFromTurn(convId, turnId)
    } catch (err) {
      toast.dismiss(busy)
      // 后端未重启（接口 404）时会走到这里：明确告知原因，不做静默降级污染历史
      toast.error('重新生成失败', {
        description: readErrorMessage(err, '无法删除旧回复，请确认后端已更新并重启')
      })
      return
    }
    toast.dismiss(busy)
  } else {
    toast.warning('这一轮没有轮次 ID（旧数据），本次重新生成不会清理历史回复')
  }

  // 前端同步截断到提问之前，再原样重发（onSend 会生成新的 turnId）
  setConvMessages(activeConversationId.value, messages.value.slice(0, userIdx))
  refreshContextTokens()
  await onSend(question)
}

/** 滚动到顶部：加载更早的历史消息（游标分页，防重入） */
async function onChatLoadMore() {
  if (chatLoadingMore.value || chatLoading.value) return
  if (!chatHasMore.value || chatCursor.value == null) return
  if (!activeConversationId.value) return
  chatLoadingMore.value = true
  try {
    await loadConversationMessages(activeConversationId.value, chatCursor.value)
  } finally {
    chatLoadingMore.value = false
  }
}

/**
 * 聊天记录加载失败后的「重试」。
 *
 * <p>重试前把该会话的分页状态清掉：失败的那一页可能已经把游标写坏了（比如拿到空页），
 * 继续用旧游标重试只会再失败一次。</p>
 */
async function onChatReload() {
  const key = activeConversationId.value
  if (!key) return
  hasMoreMap.value = { ...hasMoreMap.value, [key]: false }
  cursorMap.value = { ...cursorMap.value, [key]: null }
  await loadConversationMessages(key)
}

/**
 * 本地流与后端任务对账：切回一个「本地还在 streaming」的会话时调用。
 *
 * <p><b>为什么需要</b>（2026-12-18 用户反馈：A 用 agent_invoke 取消 B 的任务后，B 的会话
 * 永远停在「执行中」，切会话也没用，直到在 B 里点一次「停止」才渲染出之后的内容）：</p>
 * <ol>
 *   <li>取消任务不走任务完成回调，旧实现取消时只把事件通道从总线摘掉、不 complete sink，
 *       B 的恢复流永远收不到结束信号；后端 15s 心跳又让它一直有数据，前端 120s 空闲超时
 *       也永远不触发，streamingMap 于是永久为 true；</li>
 *   <li>切回该会话时 onSelectConversation 看到「本地有缓存消息 + 正在流式」直接 return，
 *       连库里新落的内容都不再拉，于是 A 重新委托出来的第二轮永远不显示。</li>
 * </ol>
 *
 * <p>这里向后端确认一次：任务已结束（外部取消 / 已跑完）或已换成另一个任务（taskId 不同），
 * 就掐掉旧流、清状态并按最新落库内容重载；后端确有新任务时重新接流。
 * 探测本身失败（网络抖动）时维持现状，交给下一次切换再对账。</p>
 */
async function reconcileStaleStream(key: string) {
  const convId = keyToSessionId(key)
  if (!convId) return
  try {
    const task = await checkActiveTask(convId)
    if (task?.probeFailed) return
    const attachedTaskId = streamTaskIds.get(key)
    const replacedByNewTask =
      task?.active === true &&
      task.taskId !== undefined &&
      attachedTaskId !== undefined &&
      task.taskId !== attachedTaskId
    // 后端还有同一个任务在跑：本地这条流是活的，不干预
    if (task?.active === true && !replacedByNewTask) return
    const abort = streamAborts.get(key)
    if (abort) {
      abort.abort()
      streamAborts.delete(key)
    }
    streamTaskIds.delete(key)
    setStreaming(key, false)
    if (activeConversationId.value === key) {
      await loadConversationMessages(key)
    }
    // 旧流是被新任务顶替的（任务仍在跑）：按新任务重新接流
    if (task?.active === true) {
      void checkChatActiveTask(convId)
    }
  } catch {
    // 探测失败：维持现状，下一次切回再对账
  }
}

/**
 * 进入会话时检查后台任务：
 *  - 运行中 → 订阅增量事件流继续渲染（cursor = 已消费序号，避免历史重放）
 *  - 有待审批问题 → 恢复审批卡片（页面刷新后不丢授权入口）
 *
 * 续接策略（修复「切回来单开一段会话」）：
 *   cursor 模式下进入之前的事件不会重放，DB 里的内容才是基线。
 *   所以要先拉一次最新消息，再把增量**续写到最后一条 assistant 消息**上，
 *   而不是无脑 push 一条新消息 —— 否则同一轮对话会被切成两条 AI 回复，看起来像断开重开。
 *   只有「最后一条是用户提问」（本轮 AI 还没落库任何内容）时才新建占位消息。
 */
async function checkChatActiveTask(conversationId: number, waitForMessages?: Promise<void>) {
  if (!conversationId || Number.isNaN(conversationId)) return
  const key = String(conversationId)
  // 本页已经在消费这个会话的流：不要重复订阅，否则同一段增量会被写两遍
  if (streamingMap.value[key] || streamAborts.has(key)) return
  try {
    const task = await checkActiveTask(conversationId)
    if (!task?.active) {
      /*
       * 压缩感知（2026-11-26）：进入会话 / 刷新页面时，异步压缩可能仍在后台进行，
       * 但没有任何 SSE 会让前端知道。这里启动一次轮询，恢复「整理中」状态与输入锁定。
       */
      startCompactionPoll(key)
      /*
       * 任务已结束：若上次是异常中断（非正常完成），把原因告诉用户。
       * 典型场景：浏览器关掉/刷新后回来，用户只看到「AI 没回复完」，不知道发生了什么。
       * 用 toast 而不是 chatError：ChatView 没有错误条 prop，而这条信息是「一次性提示」性质。
       */
      const last = task?.lastTask
      if (
        last?.errorMessage &&
        last.status !== 'COMPLETED' &&
        activeConversationId.value === String(conversationId)
      ) {
        toast.warning('上次任务已中断', { description: last.errorMessage })
      }
      return
    }

    if (task.pendingQuestionUuid) {
      const text = task.pendingQuestionText || '请确认是否继续执行'
      pendingUuidMap.set(key, task.pendingQuestionUuid)
      setApproval(
        key,
        toApprovalPayload(
          {
            uuid: task.pendingQuestionUuid,
            question: text,
            askType: text.startsWith('【任务迭代确认】') ? 'iteration_confirm' : 'permission'
          },
          chatAgentName()
        )
      )
    }
    if (task.status !== 'running') return

    /*
     * 僵尸任务探测（只在后端报 running 时才走，罕见路径，代价 2.5 秒）：
     * 连续两次查询 seq / eventCount 都不变 = 该任务已经不再产出任何事件，
     * 多半是后端重启或异常退出遗留的标记。此时绝不能锁输入，
     * 否则用户看到的就是「聊天框永久禁用、发不出消息」。
     * 间隔取 2.5 秒：真实任务每轮迭代、每次工具调用都会推进 seq，2.5 秒完全静止概率极低。
     */
    const firstSeq = task.seq ?? -1
    const firstEvents = task.eventCount ?? -1
    /*
      僵尸任务探测已改为「后台并行」，不再阻塞首屏流恢复。

      原实现固定 sleep 2.5 秒后才续流：用户切到后台执行的会话时，要等
      2.5 秒 + 两次 checkActiveTask + 两次 loadConversationMessages 才看到增量，
      观感上像「这个会话已经结束了」。现在先恢复流，探测放后台跑；
      只有确认 2.5 秒内 seq/eventCount 完全静止，才中断流并提示清理。
    */

    // 期间用户可能已切到别的会话：切走就放弃恢复，避免把当前会话的消息覆盖掉
    if (activeConversationId.value !== key) return
    // 先刷新 DB 基线（进入之前已产出的内容都在库里），再决定续接到哪条消息。
    // 调用方已在并行加载时直接复用那次请求，避免重复拉一遍消息拖慢首屏。
    if (waitForMessages) {
      await waitForMessages.catch(() => {})
    } else {
      await loadConversationMessages(key)
    }
    if (activeConversationId.value !== key) return
    // 刷新期间用户可能又切回来并触发了别的订阅：再判一次，避免双流把增量写两遍
    if (streamingMap.value[key]) return

    const list = convMessages(key)
    const last = list[list.length - 1]
    let assistant: ChatMessageModel
    if (last && last.role === 'assistant') {
      // 续写：直接复用被中断的那条 AI 消息（内容/思考/工具卡片都在里面）
      assistant = last
      assistant.streaming = true
      assistant.model = assistant.model || chatModel.value
      if (!assistant.tools) assistant.tools = []
      if (!assistant.process) assistant.process = []
    } else {
      // 本轮 AI 还没产出任何落库内容（最后一条是用户提问）：新建占位
      list.push({
        id: `a-resume-${Date.now()}`,
        role: 'assistant',
        content: '',
        agentName: chatAgentName(),
        agentAvatar: agentAvatar.value,
        model: chatModel.value,
        streaming: true,
        process: [],
        tools: []
      })
      assistant = list[list.length - 1]
    }

    const abort = new AbortController()
    streamAborts.set(key, abort)
    /*
      恢复计时：这一轮可能在我们切页 / 刷新之前就已经在跑，起点必须取后端 agent_task.created_at。
      必须先于 setStreaming(true) 写入 —— 那边的逻辑是「没有起点才用当前时间兜底」，
      顺序反过来会把真实起点冲成「刚才」。
    */
    const resumedStart = parseServerTime(task.startedAt)
    if (resumedStart) {
      runStartedAtMap.value = { ...runStartedAtMap.value, [key]: resumedStart }
    }
    setStreaming(key, true)
    // 记住这条流接的是哪个后端任务：切回会话时据此识别「已被外部取消 / 已被新任务顶替」的断头流
    if (task.taskId !== undefined) streamTaskIds.set(key, task.taskId)
    // 僵尸探测放后台（不阻塞流恢复，也不中断流）：只提示，避免误杀长工具调用
    probeStaleTask(key, conversationId, firstSeq, firstEvents)
    let finalKey = key
    try {
      finalKey = await consumeChatStream(taskStream(conversationId, abort, task.seq ?? 0), key, assistant)
    } finally {
      /*
        只有「本条流仍是这个会话的当前流」才允许收尾：被 reconcileStaleStream / 新流顶替后，
        旧流的 finally 迟到不得清掉新流的状态（否则新流会被判成已完成、输入框提前解锁）。
        流已被 onStop 摘掉（表里查不到）时仍按原语义收尾：清状态 + 回读 DB。
      */
      const ownerAbort = streamAborts.get(finalKey) ?? streamAborts.get(key)
      if (ownerAbort === undefined || ownerAbort === abort) {
        if (streamAborts.get(finalKey) === abort) streamAborts.delete(finalKey)
        if (streamAborts.get(key) === abort) streamAborts.delete(key)
        streamTaskIds.delete(finalKey)
        streamTaskIds.delete(key)
        setStreaming(finalKey, false)
        // 任务收尾后再对齐一次 DB：让分段落库的思考/工具/正文合并成完整的一轮，
        // 避免内存态与持久化内容不一致（下次进来又「看起来少了一段」）
        if (activeConversationId.value === finalKey) {
          await loadConversationMessages(finalKey).catch(() => {})
        }
      }
    }
  } catch {
    // 后端不可达 / 任务已结束：静默忽略，不打扰用户
  }
}

/**
 * 后台僵尸任务探测（不阻塞流恢复、也不中断流）。
 *
 * <p>2.5 秒内 seq / eventCount 都不变 → 标记为「可能卡住 / 后端遗留标记」并提示；
 * 否则静默撤掉可能误判的遗留标记。</p>
 *
 * <p>⚠️ 这里**只提示、不 abort 流**：B 执行长工具（mvn compile 等）时几十秒没有事件
 * 是正常现象，按静止判定去中断会把真实输出掐掉。宁可多提示一次，也不误杀。</p>
 *
 * <p>为什么放后台：原实现把这 2.5 秒放在续流之前，用户切到后台执行的会话时
 * 会先干等 2.5 秒才看到增量，观感像「会话已经结束」。现在先恢复流，再探测。</p>
 */
function probeStaleTask(
  key: string,
  conversationId: number,
  firstSeq: number,
  firstEvents: number
) {
  void (async () => {
    try {
      await new Promise(resolve => setTimeout(resolve, 2500))
      const probe = await checkActiveTask(conversationId).catch(() => null)
      const stagnant =
        !!probe &&
        probe.active === true &&
        probe.status === 'running' &&
        (probe.seq ?? -2) === firstSeq &&
        (probe.eventCount ?? -2) === firstEvents
      if (!stagnant) {
        // 事件恢复增长：说明是真在跑，撤掉之前可能误判的遗留标记
        if (staleTaskKeys.value[key]) {
          const next = { ...staleTaskKeys.value }
          delete next[key]
          staleTaskKeys.value = next
        }
        return
      }
      staleTaskKeys.value = { ...staleTaskKeys.value, [key]: true }
      if (activeConversationId.value === key) {
        toast.warning('该会话可能卡住或有后端遗留的运行标记', {
          description: '2.5 秒内没有事件增长；若长时间没有输出，可点状态栏「清理标记」'
        })
      }
    } catch {
      // 探测失败不影响正常流
    }
  })()
}


/** 把当前 Agent 的模型 / 思考模式 / 执行模式同步到聊天页运行时 */
function syncChatRuntime() {
  const agent = currentAgent.value
  chatModel.value = resolveChatModel(agent?.model)
  chatThinkingMode.value = agent?.thinkingMode || ''
  chatExecutionMode.value = agent?.executionMode || 'auto'
  // 切 Agent 时清掉上一轮的 Provider 临时覆盖：新 Agent 有自己的 provider 绑定，沿用旧覆盖会张冠李戴
  chatProviderOverride.value = ''
}

/**
 * 选出当前真正可用的模型。
 *
 * <p><b>为什么不能直接用 agent.model</b>：种子数据里的 model_name 是 v2 时代的
 * deepseek-v4-flash，而用户配的 Provider（如火山方舟）很可能没有这个模型。
 * 直接选中它会表现为「页头显示一个模型名，一发消息就报错」，
 * 而用户完全不知道要先手动切换。</p>
 *
 * <p>规则：Agent 配的模型只在「确实存在于某个 Provider 的模型列表」时才采用；
 * 否则回退到第一个有模型的 Provider 的默认模型；一个 Provider 都没有时返回空串
 * （让界面显示「未配置」，而不是一个必然报错的假模型）。</p>
 */
function resolveChatModel(agentModel?: string): string {
  // 不能假设 availableModels 已就绪：syncChatRuntime 可能在 setup 早期、甚至
  // Provider 列表还没拉回来时就被调用（此时 value 可能是 undefined），
  // 直接 .includes 会抛 TypeError 并中断整个初始化，表现为「模型选择器空白」。
  const pool = availableModels?.value
  if (Array.isArray(pool) && pool.length) {
    if (agentModel && pool.includes(agentModel)) return agentModel
    // availableModels 是「各 Provider 模型列表的合集，保持 Provider 顺序」，
    // 取首元素即第一个有模型的 Provider 的第一个模型，必然真实存在。
    return pool[0] || ''
  }
  // 还没有任何 Provider 时保留 Agent 配的模型：等 Provider 拉回来，下面的 watch 会重算。
  return agentModel || ''
}

/*
 * 说明：这里原本还有一个 watch(() => availableModels.value, ...) 用来在
 * Provider 列表变化时重算模型。实测该 watch 会在 setup 早期读取与它存在
 * 声明顺序冲突的变量，触发 TDZ（控制台 "Cannot access 'xx' before initialization"），
 * 因此移除。「配好第一个 Provider 后自动选中」暂由 syncChatRuntime 在
 * Agent/会话切换时完成；若后续要补，宜把这段逻辑移到独立的 composable 里，
 * 避免在本文件 4000 行的作用域中与既有声明顺序纠缠。
 */

/** 点击智能体卡片 → 切到该 Agent 的会话（聊天页按 agentConfigId 过滤会话列表） */
async function onAgentSelect(id: number | string) {
  const agentId = Number(id)
  if (agentId) currentAgentId.value = agentId
  syncChatRuntime()
  onNewChat()
  conversationList.value = []
  activeKey.value = '/chat'
  // force=true：Agent 已切换 + 列表已清空，必须发一笔新请求（复用飞行中的旧请求会拿回上个 Agent 的列表）
  await loadConversations(true)
  // 自动选中该 Agent 最近活跃的会话；没有任何会话时保持草稿
  await selectFirstConversationIfAny()
}

/* ============================ 智能体互调活动（agent_invoke） ============================ */
/*
 * 与 fork 子Agent（agent 工具，读 sub_agent_log）严格分开：这里只消费
 * GET /api/agent-activity 的全局快照，且只取 kind === 'DELEGATION' 的项。
 *
 * 为什么必须走全局接口：委托心跳（delegate_progress）只推给发起方会话，
 * 前端 delegateMap 又按会话分片 —— 切走会话就看不见。全局快照是唯一能
 * 「不管在哪个会话都能看到谁在协作」的数据源。
 */
const agentActivitySnapshot = ref<AgentActivitySnapshot | null>(null)
let agentActivityTimer: number | undefined
let agentActivityFailCount = 0
const AGENT_ACTIVITY_ACTIVE_MS = 3000
const AGENT_ACTIVITY_IDLE_MS = 10000

/** 本机会话流式数（按 Agent 聚合），与现有 runningCount 口径一致 */
const localRunningByAgent = computed<Record<string, number>>(() => {
  const map: Record<string, number> = {}
  for (const key of Object.keys(streamingMap.value)) {
    if (!streamingMap.value[key]) continue
    const agentId = conversationAgentMap.value[key] ?? currentAgentId.value
    if (!agentId) continue
    map[String(agentId)] = (map[String(agentId)] ?? 0) + 1
  }
  return map
})

/** 只取跨智能体委托（agent_invoke）；fork 子Agent 不在这里 */
const globalActivities = computed<AgentActivityItem[]>(() =>
  (agentActivitySnapshot.value?.activities ?? []).filter(item => item.kind === 'DELEGATION')
)

const agentActivityMap = computed<Record<string, AgentActivitySummary>>(() =>
  summarizeAgentActivity(globalActivities.value, agentList.value, localRunningByAgent.value)
)

/**
 * 侧栏一行摘要：正在协作的智能体数。
 *
 * <p>只统计跨智能体委托（delegated / waiting）。`running` 表示「本机自己正在流式输出」，
 * 属于用户自己的对话而不是协作——把它算进来会导致「只有自己执行」时也显示
 * 「1 个智能体正在协作」，与事实不符。</p>
 */
const activitySummary = computed(() => {
  const list = Object.values(agentActivityMap.value)
  return {
    total: list.filter(s => s.state === 'delegated' || s.state === 'waiting').length,
    delegated: list.filter(s => s.state === 'delegated').length,
    waiting: list.filter(s => s.state === 'waiting').length
  }
})

function stopAgentActivityPoll() {
  if (agentActivityTimer !== undefined) {
    window.clearTimeout(agentActivityTimer)
    agentActivityTimer = undefined
  }
}

/** 排下一次轮询：有活跃项 3s，否则 10s；页面隐藏 / 未登录时不排 */
function scheduleAgentActivityPoll() {
  stopAgentActivityPoll()
  if (document.hidden || !currentUserId.value) return
  const hasActive = globalActivities.value.some(
    item => item.status === 'RUNNING' || item.status === 'PENDING' || item.status === 'STALE'
  )
  agentActivityTimer = window.setTimeout(() => {
    void loadAgentActivity()
  }, hasActive ? AGENT_ACTIVITY_ACTIVE_MS : AGENT_ACTIVITY_IDLE_MS)
}

/**
 * 拉一次全局活动快照。
 *
 * <p>失败静默（保留上次数据，不弹 toast 打断对话）；连续失败 3 次停止轮询，
 * 等下次路由变化 / 发送消息 / 切换 Agent 时由 {@link refreshAgentActivity} 重新拉起。</p>
 *
 * <p><b>⚠️ 必须自带超时</b>：`request` 内建 15s 超时，但一旦某次请求挂死（网络半开、
 * 后端线程卡住），轮询链就停在那里 —— 后续 schedule 永远不会执行，界面永久停在旧数据。
 * 这里用 Promise.race 兜 8s，超时按失败计数，保证轮询链能继续走。</p>
 */
const AGENT_ACTIVITY_TIMEOUT_MS = 8000

async function loadAgentActivity() {
  if (!currentUserId.value) return
  try {
    const res = await Promise.race([
      fetchAgentActivity(),
      new Promise<never>((_, reject) =>
        window.setTimeout(() => reject(new Error('agent-activity timeout')), AGENT_ACTIVITY_TIMEOUT_MS)
      )
    ])
    agentActivitySnapshot.value = res.data ?? null
    agentActivityFailCount = 0
  } catch {
    agentActivityFailCount += 1
    if (agentActivityFailCount >= 3) {
      stopAgentActivityPoll()
      return
    }
  }
  scheduleAgentActivityPoll()
}

/** 手动刷新（发送消息、切换 Agent 后调用）：重置失败计数并立即拉一次 */
function refreshAgentActivity() {
  agentActivityFailCount = 0
  void loadAgentActivity()
}

/**
 * 页面可见性变化。
 *
 * <p>恢复可见时<b>立即</b>拉一次，而不是只排下一次调度：用户切回窗口的第一眼
 * 就该看到最新状态，等 3~10 秒才更新会显得「界面卡住了」。</p>
 */
function onAgentActivityVisibilityChange() {
  if (document.hidden) {
    stopAgentActivityPoll()
    return
  }
  agentActivityFailCount = 0
  void loadAgentActivity()
}

/** 侧栏「N 个智能体正在协作」入口：切到聊天页并打开协作面板 */
async function onOpenActivity() {
  activeKey.value = '/chat'
  /*
    路由切换是异步的：紧接着调用时 ChatView 可能还没挂载（chatViewRef 为 null），
    可选链会静默吞掉这次调用，用户点了没反应。等一帧再调。
  */
  await nextTick()
  chatViewRef.value?.openActivityPanel?.()
}

/**
 * 聊天页侧栏的智能体切换器数据。
 *
 * <p>runningCount 统计「该 Agent 名下正在后台跑流的会话数」：多智能体并行时，
 * 用户切到另一个 Agent 前需要知道原来那个是不是还在干活（切走不会中断）。
 * 草稿会话（还没有 id）归属当前 Agent。</p>
 *
 * <p>delegatedCount / waitingCount / state / actionText 来自 agent_invoke 全局快照，
 * 与 runningCount 口径互不覆盖（方向不同，徽章分开显示）。</p>
 */
const agentPickerItems = computed<AgentPickerItem[]>(() => {
  const runningByAgent: Record<number, number> = {}
  for (const key of Object.keys(streamingMap.value)) {
    if (!streamingMap.value[key]) continue
    const agentId = conversationAgentMap.value[key] ?? currentAgentId.value
    if (!agentId) continue
    runningByAgent[agentId] = (runningByAgent[agentId] ?? 0) + 1
  }
  return agentList.value.map(a => {
    const activity = agentActivityMap.value[String(a.id)]
    return {
      id: a.id,
      name: a.name,
      avatar: a.avatar,
      model: a.model,
      isDefault: a.isDefault,
      runningCount: runningByAgent[Number(a.id)] ?? 0,
      delegatedCount: activity?.delegatedCount ?? 0,
      waitingCount: activity?.waitingCount ?? 0,
      state: activity?.state ?? 'idle',
      actionText: activity?.actionText ?? '',
      peerName: activity?.peerName ?? ''
    }
  })
})

/**
 * 切换智能体（聊天页内，不离开当前页面）。
 *
 * <p>与智能体管理页的 onAgentSelect 区别：这里**不 abort 任何后台流**，也不跳页。
 * 切走后会话列表按新 Agent 重拉，旧 Agent 的会话与后台流仍按 key 分片保留；
 * 切回来时侧栏会重新拉到那些会话，消息内容直接从分片状态取（无需重放 SSE）。</p>
 */
async function onSwitchAgent(id: number | string) {
  const agentId = Number(id)
  if (!agentId || agentId === currentAgentId.value) return
  const prevName = currentAgent.value?.name || '原智能体'
  currentAgentId.value = agentId
  syncChatRuntime()
  // 当前会话属于旧 Agent，先切到该 Agent 的空草稿；旧会话的后台流不受影响
  onNewChat()
  conversationList.value = []
  // force=true：Agent 已切换 + 列表已清空，必须发新请求拿到该 Agent 的会话
  await loadConversations(true)
  // 自动选中该 Agent 最近活跃的会话；没有任何会话时保持草稿
  await selectFirstConversationIfAny()
  // 切 Agent 后活动归属可能变化（委托方/被委托方换人）：立即刷新一次全局快照
  refreshAgentActivity()
  const name = currentAgent.value?.name || `#${agentId}`
  const running = backgroundCount.value
  toast.success(`已切换到「${name}」`, {
    description: running
      ? `${running} 个会话仍在后台运行；切回「${prevName}」可在侧栏继续查看`
      : undefined
  })
}



/* ============================ 定时任务页：真实接口 ============================ */
/**
 * 数据接缝（/api/schedule-task，均需管理员）：
 *   GET    /list          → ScheduleTask[]
 *   POST   /create        → { name, agentType, agentConfigId, instruction, cronExpression, executeTime, maxExecuteCount }
 *   PUT    /update        → 全量覆盖 8 列，必须带齐 agentType / status，缺字段会被写成 NULL
 *   DELETE /delete/{id}
 *   POST   /enable/{id}   → 启用；cron 任务会顺带重算 execute_time（下次执行时间）
 *   POST   /disable/{id}
 *   POST   /run/{id}      → 立即执行一次：建会话 + 异步跑指令，返回会话 id；
 *                           不改 status / execute_time（不打乱调度计划），仅累加执行统计
 * 两个后端语义要点：
 *   1) 调度器每 30s 扫 status='ENABLED' AND (execute_time IS NULL OR execute_time <= NOW())，
 *      新建 cron 任务时 execute_time 为 NULL → 会被立刻执行一次；故保存后追加 enable 让它先算出下次时间；
 *   2) 手动「立即执行」与定时触发共用同一套执行流程，但不会把任务算成「已到期」。
 */

/** 跳到该任务最近一次执行产生的会话（聊天页已接真实接口，直接复用切会话逻辑） */
function onScheduleViewConversation(task: ScheduleTaskItem) {
  if (!task.lastConversationId) {
    toast.info('该任务还没有执行过')
    return
  }
  void onSelectConversation(String(task.lastConversationId))
}





/* ============================ 模型配置（Provider）：真实接口 ============================ *//* ============================ 模型配置（Provider）：真实接口 ============================ */

/* ============================ 模型配置页：跨页共享数据（2026-12-05 容器化） ============================ */
/*
  Provider 列表不是「模型配置页私有」：智能体编辑抽屉的模型下拉、聊天页的模型选择弹层
  都要用同一份数据。故下沉到 useProviderList 的模块级单例，这里解构保持原有引用名。
*/
const {
  providerList,
  providerLoading,
  providerError,
  load: loadProviders,
  agentProviderOptions,
  chatProviderOptions
} = useProviderList()



/* ============================ 设置（聚合导航）页 ============================ */
function onSettingsNavigate(key: string) {
  // activeKey 已与 route.path 双向绑定，此处等价于 router.push(key)
  activeKey.value = key
}

/* ============================ 重新登录后的状态复位 ============================ */
/**
 * 清空各页「鉴权失败残留」的错误态。
 *
 * <h3>为什么必须做这件事</h3>
 * <p>PAGE_BINDINGS 里每个页面的 load 闸门都是「<b>列表为空 && 没有 error</b> 才请求」。
 * 这套语义在单次会话内是合理的 —— 失败后不自动重试，避免后端不可用时每次切页都白等一次超时。</p>
 *
 * <p>但它默认「错误态会随页面一起消失」，而 App.vue 在 SPA 里<b>从不卸载</b>：</p>
 * <ol>
 *   <li>后端重启 / token 过期 → 启动时的并发请求全部 401；</li>
 *   <li>http-client 清 token 并把用户送到 /login，各页 error 里留下
 *       「未登录，请先登录」「登录已过期，请重新登录」；</li>
 *   <li>用户重新登录成功 → 回到业务页 → load 闸门看到 error 非空 → <b>直接跳过加载</b>；</li>
 *   <li>页面就一直停在那句「未登录」，只有手点页面上的「刷新」才恢复
 *       —— 「LLM 提供商」页那句「加载失败：未登录，请先登录」正是这么来的。</li>
 * </ol>
 *
 * <p>所以这里订阅 http-client 的登录成功事件，把鉴权类错误统一清空。
 * 清空后列表仍为空，下次进入页面即会重新拉取，不需要重启应用。</p>
 *
 * <p>刻意<b>不</b>清列表数据：错误期间的列表多半是上一次成功加载的旧数据，
 * 清掉会让页面闪成空态；保留旧数据 + 清错误 = 用户看到内容，同时后台重新拉一次。</p>
 */
function resetStaleAuthErrors(): void {
  conversationError.value = ''
  chatError.value = ''
  chatLoadError.value = ''
  toolGroupsError.value = ''
  // 技能 / MCP / 定时任务 / 经验库 / 数据库 / 文件 / 模型配置 / 设备互联页的错误已随容器化下沉到页面内部，重进页面会重新拉取（2026-12-05）
}

/*
  订阅：只在「拿到新 token（重新登录 / 切换账号）」时触发一次。
  取消订阅函数不需要保存 —— App.vue 与整个应用同生命周期，没有需要注销的场景。
*/
onLoginSuccess(resetStaleAuthErrors)

/* ============================ 桌宠 token 同步（REQ-20261220-002） ============================ */
/**
 * 主窗是桌宠主进程 token 的**权威推送方**（PC-2 / PC-4）。
 * · 幂等推送：只调一次 IPC，**不与主进程状态比对**（比对要新增 IPC，R3 禁）；
 * · token 只过内存：不打印、不落盘。
 */
function pushPetAuth(token: string): void {
  const pet = (window as unknown as {
    electronAPI?: { pet?: { setAuthToken?: (t: string | null) => Promise<{ ok: boolean }> } }
  }).electronAPI?.pet
  if (!pet || typeof pet.setAuthToken !== 'function') return
  void pet.setAuthToken(token || null)
}

/** 按 http-client 的同一口径读当前 token → 幂等推送（**空也推**，主窗权威） */
function syncPetAuthFromStore(): void {
  pushPetAuth(readStoredTokenFresh())
}

syncPetAuthFromStore()                                // ① 应用启动对齐
onLoginSuccess(syncPetAuthFromStore)                  // ② 登录成功 / 换账号
onAuthCleared(() => pushPetAuth(''))                  // ③ 登出 / 清 token / 判废 → 立刻推空
window.addEventListener('visibilitychange', () => {    // ④ 可见 / 聚焦对齐
  if (!document.hidden) syncPetAuthFromStore()
})
window.addEventListener('focus', syncPetAuthFromStore)

/* ============================ 页面绑定（L5：router-view） ============================ */
/**
 * 每个路由对应页面组件的 props / 事件绑定
 * ----------------------------------------------------------------------------
 * 为什么用映射表而不是 router 的 props 配置：
 *   1) 各页 props 名差异极大（agents / files / providers …），且值全部来自本文件里的
 *      ref / computed，无法用静态 props 声明表达；
 *   2) 集中一处才能一眼看清「哪一页用哪些数据、接哪些事件」，也便于后续把某一页的
 *      state + handler 整体下沉为独立的页面容器组件（届时删掉对应分支即可）；
 *   3) computed 里 switch 只求值命中的分支，未被访问的 ref 不建立依赖，切页不会互相触发重算。
 *
 * load 字段 = 原 PAGE_LOADERS 的逻辑，现由各 View 在自己的 onMounted 调用：
 *   页面随路由真实挂载 / 卸载，所以「进入某页才拉数据」终于有了正确的表达位置；
 *   每个 load 内部都带「已加载 / 加载中 / 已失败」三重跳过，避免重复请求与失败刷屏。
 */
type PageEventHandler = (...args: any[]) => void

interface PageBinding {
  /** 传给页面组件的 props（v-bind 对象形式，键用 camelCase） */
  props: Record<string, unknown>
  /** 页面组件事件（v-on 对象形式，键为事件名，不含 on 前缀） */
  on: Record<string, PageEventHandler>
}

/**
 * 把可能含 Ref 的 props 对象解包成普通值
 * ----------------------------------------------------------------------------
 * `<component v-bind="obj">` 的对象形式**不会**自动解包 ref：模板的自动解包只覆盖
 * `:prop="someRef"` 这种单值写法。不在这里解包，页面组件收到的会是 Ref 对象本身
 * （表现为 `props.agents.filter is not a function`）。
 * 解包时逐个读取 `.value`，同时也让外层 computed 正确依赖到每个 ref 的值变化。
 */
function unwrapProps(source: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {}
  for (const key of Object.keys(source)) {
    const value = source[key]
    out[key] = isRef(value) ? value.value : value
  }
  return out
}

/*
 * Provider 变化（切 Agent / 换 Agent 绑定的 Provider）时补查余额。
 *
 * 注意：这个 watch 必须放在**所有被依赖的状态定义之后**。
 * watch 注册时会立刻求值一次 getter，而 `chatProviderCode` 依赖 `currentAgent` → `agentList`；
 * 若把 watch 写在 agentList 声明之前，setup 阶段会直接抛
 * `ReferenceError: Cannot access 'agentList' before initialization`（TDZ），整个应用白屏。
 * 只在实际停留在聊天页时触发：Provider 列表是全局状态，在别的页面加载完成时没必要白跑一次请求。
 */
watch(chatProviderCode, code => {
  if (!code || route.path !== '/chat') return
  if (code === chatBalanceCode.value) return
  void loadChatBalance()
})

const pageView = computed((): PageBinding => {
  // 内层立即执行：先拿到「值仍是 Ref 的原始绑定」，再统一解包成普通值（见下方 unwrapProps）
  const raw = ((): PageBinding => {
  switch (route.path) {
    /* ---------------- 聊天页（SSE 流式 + 审批回执 + 会话管理） ---------------- */
    case '/chat':
      return {
        props: {
          conversation,
          messages: messagesWithCollaborations,
          tasks,
          approval,
          attachments,
          isStreaming,
          // 本轮任务真实开始时间（切页 / 刷新后仍准确）与实时输出速率
          runStartedAt: chatRunStartedAt,
          streamRate: chatStreamRate,
          // 任务中断的错误文案（2026-12-05 修 D2）：ChatView 在消息流末尾渲染成持久错误卡
          errorMessage: chatError,
          // 上下文压缩状态（2026-11-26）：running 时 ChatView 显示状态条并锁定输入
          compaction: chatCompaction,
          // 消息里的本地路径（相对路径）以当前 Agent 工作目录为基准解析
          projectRoot: chatProjectRoot,
          // 「补充需求」的发送态（真实请求在 onChatSupplement 里，组件只负责展示）
          supplementState: chatSupplementState,
          // 头像：用户头像来自 /user/profile，Agent 头像来自 Agent 配置（消息上也有各自快照）
          userAvatar,
          userName,
          agentAvatar,
          // 其他会话的后台任务数（C 档：当前会话空闲但别处还在跑，状态栏给提示入口）
          backgroundCount,
          // 其他会话的任务清单摘要：任务浮层里分组展示，多任务并行时也能看到别处进度
          backgroundTasks,
          // 后端遗留运行标记：为 true 时输入框已解锁，状态栏给「清理标记」出口
          staleTask,
          // 历史可回滚轮次数：消息级回滚按钮只在「本轮有快照」时出现，这个数字让入口常驻可见
          snapshotCount: chatSnapshotCount,
          // 子Agent（F05）：fork 记录读库轮询 + 委托调用心跳，面板里分块展示
          subAgents: chatSubAgents,
          delegateCalls: chatDelegates,
          // 智能体互调（agent_invoke）全局委托：与上面的 fork 子Agent 是两套数据源
          activities: globalActivities,
          /*
           * 「未配置 Provider」引导页（F15）：
           * 三个状态一起传 —— 组件要区分「真的没有 Provider」「还在加载」「后端连不上」，
           * 只有第一种才该显示配置引导，后两种显示引导会误导用户白改配置。
           */
          providers: providerList,
          providerLoading,
          providerError,
          // 引导页「去配置」按钮是否需要管理员权限（Provider 读写接口都 checkAdmin）
          isAdmin,
          /*
            聊天记录加载态：切换会话 / 上滑加载更早时的反馈。

            不传的话 ChatView 只能看到空的 messages，于是落到「开始新对话」空态 ——
            分页请求还在路上（或已失败），用户观感就是「点了会话没加载 / 聊天记录丢了」。
          */
          loading: chatLoading,
          loadingMore: chatLoadingMore,
          loadError: chatLoadError,
          // 提示词优化进行中：Composer 的 ✨ 按钮转圈 + 输入区状态条（优化是同步等 LLM）
          optimizingPrompt,
          // AI 浏览器：有窗口时头部出现入口（标签数 + 地址 + 显示/关闭）
          browserTabs: chatBrowserTabs,
          browserAvailable,
          // 会话列表依赖「当前 Agent」，必须先有 Agent 列表；Provider 列表用于模型下拉
          load: () => {
            if (!agentList.value.length && !agentLoading.value) {
              void loadAgents().then(() => {
                if (!conversationList.value.length && !conversationLoading.value) {
                  void loadConversations()
                }
              })
            } else if (!conversationList.value.length && !conversationLoading.value) {
              void loadConversations()
            }
            if (!providerList.value.length && !providerError.value && !providerLoading.value) {
              // Provider 列表是余额查询的前置：要知道当前 Agent 走哪个 Provider 才能查余额
              void loadProviders().then(() => void loadChatBalance())
            } else {
              void loadChatBalance()
            }
          }
        },
        on: {
          send: onSend,
          stop: onStop,
          approve: onApprove,
          'approve-all': onApproveAll,
          reject: onReject,
          answer: onAnswer,
          continue: onContinue,
          attach: onAttach,
          'attach-history': onAttachHistory,
          optimize: onOptimize,
          'select-model': onSelectModel,
          paste: onPaste,
          'drop-files': onChatDropFiles,
          'remove-attachment': onRemoveAttachment,
          copy: onCopy,
          regenerate: onRegenerate,
          rollback: onRollbackMessage,
          'open-collaborations': onOpenCollaborations,
          'load-more': onChatLoadMore,
          // 聊天记录加载失败后点「重试」：清掉坏游标重新拉首页
          reload: onChatReload,
          'open-changes': onChatOpenChanges,
          supplement: onChatSupplement,
          'switch-background': onSwitchBackground,
          'switch-background-task': onSwitchBackgroundTask,
          'clear-stale': onClearStaleTask,
          // 子Agent面板里「前往会话」：被委托智能体的会话可能在别的 Agent 名下
          'open-subagent-session': onOpenSubagentSession,
          // AI 浏览器入口：显示/隐藏某个标签、关闭标签、手动刷新
          'browser-show': onBrowserShow,
          'browser-close': onBrowserClose,
          'browser-refresh': () => void loadBrowserSessions(),
          // 「未配置 Provider」引导页的两个出口：跳模型配置 / 重新拉列表
          'configure-provider': onChatConfigureProvider,
          'refresh-providers': onChatRefreshProviders,
          // 手动压缩结束：后端上下文已变小，重拉真实 token 数刷新「上下文 xx」
          'context-refresh': () => void refreshRealContextTokens(),
          // 关闭消息流末尾的「任务执行中断」错误卡
          'dismiss-error': () => { chatError.value = '' }
        }
      }

    /* ---------------- 智能体管理（2026-12-05 容器化：列表在单例，页面操作已下沉） ---------------- */
    case '/agents':
      return {
        props: {
          models: availableModels,
          // 工具集选项来自后端工具注册表（F18）；为空时抽屉内回退内置快照
          toolGroups: toolGroups,
          // 工具注册表按需加载（Agent 列表 / Provider 列表已由页面内部各自拉取）
          loadToolGroups: () => {
            if (!toolGroups.value.length && !toolGroupsLoading.value) void loadToolGroups()
          }
        },
        on: {
          // 点击卡片切到该 Agent 的会话属于应用级导航，仍由 App.vue 处理
          select: onAgentSelect
        }
      }

    /* ---------------- 技能管理（2026-12-05 容器化：列表/保存/删除已下沉到页面） ---------------- */
    case '/skills':
      return {
        props: {
          agents: agentOptions,
          userId: currentUserId,
          // Agent 列表是全局状态，页面需要它补作用域名 / 做筛选：按需触发一次
          loadAgents: () => {
            if (!agentList.value.length && !agentLoading.value) void loadAgents()
          }
        },
        // 页面容器化后不再需要事件接线（导入/导出也已在页面内部）
        on: {}
      }

    /* ---------------- MCP 服务器（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/mcp':
      return {
        // 页面自持有列表与全部操作（onMounted 自拉），无全局依赖需要注入
        props: {},
        on: {}
      }

    /* ---------------- 定时任务（2026-12-05 容器化：data/操作已下沉到页面） ---------------- */
    case '/tasks/schedule':
      return {
        props: {
          agents: agentOptions,
          // Agent 列表是全局状态，页面需要它补 agentName / 做筛选：按需触发一次
          loadAgents: () => {
            if (!agentList.value.length && !agentLoading.value) void loadAgents()
          }
        },
        on: {
          'view-conversation': onScheduleViewConversation
        }
      }

    /* ---------------- 踩坑经验（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/lessons':
      return {
        // 页面自持有列表与全部操作（onMounted 自拉），无全局依赖需要注入
        props: {},
        on: {}
      }

    /* ---------------- 数据库连接（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/databases':
      return {
        // 页面自持有连接列表 / 测试 / 执行 SQL / 结构浏览，无全局依赖需要注入
        props: {},
        on: {}
      }

    /* ---------------- 文件管理（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/files':
      return {
        props: {
          // 唯一全局依赖：聊天页选择的 Provider（上传目标与云端账号级视图）
          providerCode: chatUploadProviderCode
        },
        on: {
          // 引用到聊天属于应用级导航（写 file-ref store + 跳聊天页），仍由 App.vue 处理
          reference: onFileReference
        }
      }

    /* ---------------- 设备互联（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/p2p':
      return {
        // 页面自持有设备列表 / 连接 / 授权 / 认证状态，无全局依赖
        props: {},
        on: {}
      }

    /* ---------------- 模型配置（Provider）（2026-12-05 容器化：列表在单例，页面操作已下沉） ---------------- */
    case '/providers':
      return {
        // 页面自持有列表（单例）与保存/删除/余额，无全局依赖需要注入
        props: {},
        on: {}
      }

    /* ---------------- 运行日志（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/logs':
      return {
        // 页面自持有 tail / search 两种模式与全部操作，无全局依赖
        props: {},
        on: {}
      }

    /* ---------------- 数据管理（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/data':
      return {
        // 页面自持有统计 / 导出 / 导入 / 重置，无全局依赖
        props: {},
        on: {}
      }

    /* ---------------- 用户管理（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/users':
      return {
        props: {
          // 唯一全局依赖：当前登录用户 id（禁用删除/禁用本人、改自己时同步 store）
          selfId: currentUserId
        },
        on: {}
      }

    /* ---------------- 菜单权限（2026-12-05 容器化：数据/操作已下沉到页面） ---------------- */
    case '/menu-permission':
      return {
        // 页面自持有菜单树 / 角色 / 授权缓存与增删改，无全局依赖
        props: {},
        on: {}
      }

    /* ---------------- 外观设置（2026-12-05 容器化：页面直连 settingsStore） ---------------- */
    case '/appearance':
      return {
        // 所有设置均在 settingsStore（AppShell 读同一份），页面自包含
        props: {},
        on: {}
      }

    /* ---------------- 个人信息（组件自包含：内部直调 /user/profile 与 /user/password） ---------------- */
    case '/profile':
      return {
        props: {},
        on: {
          // 资料 / 头像变更后刷新身份快照：侧栏名字、头像、聊天气泡都读 store
          changed: () => {
            void refreshProfile()
          }
        }
      }

    /* ---------------- 版本与更新（F06，组件自包含：内部直调 electronAPI.update 与 /system/version） ---------------- */
    case '/about':
      // 无需 props / 事件：更新状态与后端版本都由 AboutView → VersionCard 自己拉取
      // （主进程 IPC 只在桌面端存在，组件内部按 isUpdateSupported() 降级，父级不参与判定）
      return { props: {}, on: {} }

    /* ---------------- 设置（聚合导航，纯前端） ---------------- */
    case '/settings':
      return {
        props: { isAdmin },
        on: { navigate: onSettingsNavigate }
      }

    default:
      return { props: {}, on: {} }
  }
  })()

  // 统一解包：`v-bind="obj"` 的对象形式**不会**自动解包 ref
  // （模板里的自动解包只作用于 `:prop="someRef"` 这种单值写法），
  // 这里逐个读 .value，顺带让 computed 正确依赖到每个 ref 的值变化。
  return { props: unwrapProps(raw.props), on: raw.on }
})

</script>
