<!--
  聊天消息（v3）
  ----------------------------------------------------------------------------
  两种形态：
    user      —— 浅紫气泡、右对齐、纯文本（保留换行）
    assistant —— 全宽无气泡：头部（头像 + 名称 + 模型标签）
                 → 思考折叠（只放思考，不再混入工具输出）
                 → 工具调用区（独立区域，默认折叠成一行汇总）
                 → markdown 正文 → 操作

  正文渲染：`contentHtml`（由 utils/markdown 渲染，v-html 输出）；
           没有则组件内兜底调用 renderMarkdown(message.content)。

  数据接缝：
    message.content      -> 后端 markdown 原文（复制、重新生成都用它）
    message.contentHtml  -> 前端渲染后的 HTML（流式期间用轻量版，收尾后完整版）
    message.process      -> 思考过程（仅思考，工具调用不在此处）
    message.tools        -> 工具调用明细（独立展示，可展开看参数与结果）
    message.turnId       -> 轮次 id：回滚按钮按它匹配代码快照、重新生成按它定位删除范围
    message.snapshotId   -> 本轮代码快照 id（有值才出现「回滚改动」按钮）

  ★ 操作区（hover 出现）三件套：复制 / 重新生成 / 回滚改动。
    「回滚改动」从旧项目的用户消息头部搬到这里，与另外两个操作放在同一排，
    破坏性操作会先出预览 + 二次确认（逻辑在 App.vue 的 onRollbackMessage）。
-->
<template>
  <!--
    用户消息：气泡右对齐 + 右侧头像（与助手消息的头像位置对称）。

    ★ 附件（图片 / 文档）渲染在气泡内上方：发送时由 App.vue 直接挂到消息上（不必等刷新），
    历史消息由 loadMessageFileRefs 按 file_reference 回填。
    以前用户发的图片 / 文件在气泡里完全看不出来，只剩一句文本（甚至空气泡）。
  -->
  <!--
    项目说明书加载提示（role=notice）：一行轻量提示，告诉用户「已经读到项目里的 AGENTS.md」。
    刻意不做成可点击卡片、不加展开按钮——它的作用是「让用户知道功能生效了」，
    而不是让人去读一遍文件（文件本身用户随时能打开）。
  -->
  <div v-if="message.role === 'notice'" class="cc-msg-notice" :data-msg-id="message.id">
    <span class="cc-msg-notice__icon">📄</span>
    <span class="cc-msg-notice__text">{{ message.content }}</span>
  </div>

  <div v-else-if="message.role === 'user'" class="cc-msg-me" :data-msg-id="message.id">
    <div class="cc-msg-me__col">
      <div v-if="message.fileAssets?.length" class="cc-msg-me__files">
        <template v-for="asset in message.fileAssets" :key="`${asset.kind}-${asset.id || asset.filename}`">
          <!-- 图片：48×48 缩略图，点击打开灯箱 -->
          <button
            v-if="asset.kind === 'image'"
            class="cc-msg-file is-image"
            :title="assetDisplayName(asset)"
            @click="previewMessageImage(asset)"
          >
            <img v-if="asset.previewUrl" :src="asset.previewUrl" :alt="asset.filename" @error="onAssetImageError(asset)" />
            <span v-else class="cc-msg-file__ph">🖼️</span>
          </button>
          <!-- 文档：图标 + 文件名 + 大小，点击下载（旧临时通道无法下载时给出提示） -->
          <button
            v-else
            class="cc-msg-file is-doc"
            :title="assetDisplayName(asset)"
            @click="downloadMessageAsset(asset)"
          >
            <span class="cc-msg-file__icon">{{ assetDocIcon(asset) }}</span>
            <span class="cc-msg-file__name">{{ assetDisplayName(asset) }}</span>
            <span v-if="asset.size" class="cc-msg-file__size">{{ assetSizeText(asset.size) }}</span>
          </button>
        </template>
      </div>
      <!--
        用户长消息折叠：贴一段日志 / 堆栈常常几十上百行，会把整屏挤满。
        超过 10 行先折起来（is-collapsed），下面那行按钮用来展开 / 收起；
        是否超过阈值由脚本实测行数判断（见 measureUserText），没超阈值时不渲染任何折叠 UI。
      -->
      <div
        v-if="message.content"
        class="cc-msg-me__bubble"
        :class="{ 'is-collapsed': userTextCollapsed && userTextOverflow }"
      >
        <div ref="userTextRef" class="cc-msg-me__text">{{ message.content }}</div>
      </div>
      <button
        v-if="userTextOverflow"
        type="button"
        class="cc-msg-me__toggle"
        :aria-expanded="!userTextCollapsed"
        :title="userTextCollapsed ? '展开整条消息' : '收起'"
        @click="toggleUserText"
      >
        {{ userTextToggleLabel }}
        <svg class="cc-i cc-i--sm cc-msg-me__toggle-caret" :class="{ 'is-open': !userTextCollapsed }"><use href="#i-chev" /></svg>
      </button>
    </div>
    <span class="cc-msg-me__avatar" :title="userName || '我'">
      <img v-if="userAvatarIsImage" :src="userAvatar" :alt="userName || '我'" />
      <template v-else>{{ userAvatarText }}</template>
    </span>
  </div>

  <!-- 助手消息 -->
  <div v-else ref="msgRootRef" class="cc-msg-ai" :data-msg-id="message.id">
    <div class="cc-msg-ai__head">
      <span class="cc-msg-ai__avatar" :title="message.agentName || '编码助手'">
        <img v-if="aiAvatarIsImage" :src="aiAvatarRaw" :alt="message.agentName || 'AI'" />
        <template v-else>{{ aiAvatarText }}</template>
      </span>
      <!-- 名字给类比内联样式更好维护：主文字色 + 600，模型标签仍走 accent，一眼分得清「谁」和「用哪个模型」 -->
      <span class="cc-msg-ai__name">{{ message.agentName || '编码助手' }}</span>
      <span v-if="message.model" class="cc-tag cc-tag--accent">{{ message.model }}</span>
      <span v-if="message.streaming" class="cc-msg-ai__status">生成中…</span>
    </div>

    <!--
      思考过程 + 技能命中：思考区只承载思考文本，工具输出已移出（见下方工具调用区）。

      技能命中标签与思考按钮同一行（与经典版 thinking-header 的布局一致）：
      没有思考过程、只执行了技能时也能看到「🎯 命中技能」，不会被 v-if 一起吞掉。
    -->
    <template v-if="hasProcess || hitSkills.length || collaborations.length">
      <div class="cc-proc">
        <button
          v-if="hasProcess"
          class="cc-proc__btn"
          :class="{ 'is-open': procOpen }"
          @click="toggleProcess"
        >
          <svg class="cc-i cc-i--sm cc-proc__caret"><use href="#i-chev" /></svg>
          {{ processLabel }}
        </button>
        <span
          v-for="name in hitSkills"
          :key="name"
          class="cc-skill-hit"
          :title="`本次已执行的技能：${hitSkills.join('、')}`"
        >🎯 命中技能：{{ name }}</span>
        <!--
          本轮协作固定入口（2026-12-08 修复）：同一轮可能派多个子Agent / 委托，
          消息行只显示一个汇总标签——点开就是本轮协作清单；
          逐个用名字堆在消息行会挤爆一行，且任务多时视觉噪音很大。
        -->
        <span
          v-if="collaborations.length"
          class="cc-skill-hit cc-collab-hit"
          :title="collabSummaryTitle"
          @click.stop="$emit('open-collaborations', message)"
        >
          {{ collabSummaryLabel }}
          <template v-if="collabRunning"> · 运行中</template>
        </span>
      </div>
      <!--
        思考区是独立滚动容器（max-height 320px）：它内部自己贴底，
        与整个消息流的贴底是两套独立逻辑（外层由 ChatView 的 follow 负责）。
        wrap 只做定位基准，让「回到最新思考」按钮悬浮在思考区右下角。

        ★ v-if="procOpen"：折叠态**完全不进 DOM**。
        以前是「内容常驻 DOM + CSS display:none」：一条几万字的思考虽然看不见，
        却已经跑完 markdown 并挂了几千个节点 —— 十几个这样的历史消息就能让切会话卡死。
        经典版（CodeAssistantView）也是 `v-if="getThinkingVisible(id)"`，这里对齐。
      -->
      <div v-if="procOpen" class="cc-proc__wrap">
        <div
          ref="procBodyEl"
          class="cc-proc__body"
          :class="{ 'is-open': procOpen }"
          @scroll.passive="onProcScroll"
        >
          <div v-for="(p, i) in visibleProcess" :key="i" class="cc-proc__item">
            <span v-if="visibleProcess.length > 1 || p.tag !== '思考'" class="cc-proc__tag">{{ p.tag }}</span>
            <!-- 思考过程同样是 markdown：代码块 / ```diff 改动红绿 / 列表 / 表格都要正常渲染 -->
            <div class="cc-md cc-proc__text" v-html="processHtml(p)" />
          </div>
        </div>
        <!--
          超长思考的二次渲染门槛：默认只渲染尾部 6 万字（见 PROC_RENDER_LIMIT），
          更早的内容等用户主动点这一下 —— 展开一条 50 万字的推理不该同步卡住主线程。
        -->
        <button v-if="procTruncated" class="cc-proc__more" type="button" @click="renderFullProcess">
          渲染完整思考（共 {{ processCharCount.toLocaleString() }} 字）
        </button>
        <!-- 用户上滑查看更早思考时出现；点一下恢复自动跟随（对齐旧项目 think-scroll-btn） -->
        <button
          v-if="procOpen && procShowJump"
          class="cc-proc__jump"
          type="button"
          title="回到最新思考"
          @click="procScrollToBottom"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-chev" /></svg>
        </button>
      </div>
    </template>

    <!-- 工具调用：独立区域（默认折叠，避免几十上百次调用撑爆消息流） -->
    <div v-if="tools.length" class="cc-tools">
      <button class="cc-tools__btn" :class="{ 'is-open': toolsOpen }" @click="toggleTools">
        <svg class="cc-i cc-i--sm cc-proc__caret"><use href="#i-chev" /></svg>
        <svg class="cc-i cc-i--sm"><use href="#i-term" /></svg>
        <span>{{ toolsLabel }}</span>
      </button>

      <div class="cc-tools__body" :class="{ 'is-open': toolsOpen }">
        <div
          v-for="(tool, i) in tools"
          :key="i"
          class="cc-tool-card"
          :class="{ 'is-open': openTools.has(i) }"
        >
          <button class="cc-tool-card__head" @click="toggleTool(i)">
            <svg class="cc-i cc-i--sm cc-proc__caret" :style="{ transform: openTools.has(i) ? 'rotate(90deg)' : '' }">
              <use href="#i-chev" />
            </svg>
            <span class="cc-tool-card__name">{{ tool.name }}</span>
            <!--
              折叠态摘要：工具名只是技术标识，用户要看的是「做了什么」——
              `file_writer` → 「写入 · …/utils/x.ts  +185 -0」，
              `command` → 「执行命令 · npm run build  退出码 0」。
              解析只走 toolHeadline（前几行 + TOOL_RESULT 徽章），不碰全文。
            -->
            <span class="cc-tool-card__summary" :title="tool.summary || undefined">
              <template v-if="tool.preparing">
                正在生成参数…
                <template v-if="tool.target"> · {{ tool.target }}</template>
                <template v-if="tool.progressChars">（已 {{ formatProgress(tool.progressChars) }}）</template>
              </template>
              <template v-else>
                {{ headlines[i]?.label || tool.summary }}
                <template v-if="headlines[i]?.target"> · {{ headlines[i]!.target }}</template>
              </template>
            </span>
            <span
              v-if="headlines[i]?.badge && !tool.preparing"
              class="cc-tool-card__badge"
              :class="`is-${headlines[i]!.tone || 'muted'}`"
            >{{ headlines[i]!.badge }}</span>
            <span class="cc-tool-card__state" :class="stateClass(tool.state)">
              {{ tool.preparing ? '准备中' : stateText(tool.state) }}
            </span>
          </button>
          <!-- 展开态：结构化卡片（按工具类型渲染文件改动 / 终端块 / 命中列表 …） -->
          <div v-if="openTools.has(i) && !tool.preparing" class="cc-tool-card__body is-card">
            <ToolResultCard
              :name="tool.name"
              :detail="tool.detail"
              :action="tool.action"
              :meta="tool.meta"
              :state="tool.state"
              :source="toolSourceOf(tool.name)"
            />
          </div>
        </div>
      </div>
    </div>

    <!-- 媒体生成（图像 / 视频）：生成中显示加载卡片，完成后原地替换为真实资源 -->
    <div v-if="mediaTools.length" class="cc-mgen-list">
      <MediaGenerationCard
        v-for="(mt, mi) in mediaTools"
        :key="mt.key || mt.callId || `${mt.name}#${mi}`"
        :tool="mt"
      />
    </div>

    <!-- 正文（markdown） -->
    <div class="cc-msg-ai__body" :class="{ 'is-streaming': message.streaming }">
      <div class="cc-md" v-html="renderedContent" />
      <span v-if="message.streaming" class="cc-caret" />
    </div>

    <!--
      未被正文引用的页面（AI 调了 render_page 却没写 ![标题](cc-page:编号)）：
      兑底渲染在正文之后，保证「调了工具就一定看得见」。
    -->
    <div v-if="loosePages.length && !message.streaming" class="cc-page-loose">
      <div class="cc-page-loose__note">以下页面未在正文中引用</div>
      <div
        v-for="pid in loosePages"
        :key="`loose-${pid}`"
        class="cc-page-embed"
        :data-cc-page="pid"
      ></div>
    </div>

    <!-- 悬浮操作（复制 / 重新生成 / 回滚本轮改动）+ 本轮真实用量 -->
    <div v-if="!message.streaming" class="cc-msg-ai__foot">
      <!--
        本轮用量：常显（不随 hover 隐藏）。
        依据是「成本要能被看见才会被优化」——藏在 hover 里的数字没人会看。
        顺序放在操作按钮之前：按钮 hover 渐显时只会向右挤占空白，不会把这段文字来回推动。
      -->
      <span v-if="message.usage" class="cc-msg-ai__usage" :title="usageTitle">
        <!-- 金额段按需渲染：模型未配置单价时后端拿不到 cost，宁可不显示也不能显示 ¥0 -->
        <template v-if="usageCost">
          <span class="cc-msg-ai__usage-item">{{ usageCost }}</span>
          <span class="cc-msg-ai__usage-dot" />
        </template>
        <span class="cc-msg-ai__usage-item">缓存 <b>{{ usageHitRate }}</b></span>
        <span class="cc-msg-ai__usage-dot" />
        <span class="cc-msg-ai__usage-item"><b>{{ usageTokens }}</b> tokens</span>
        <span v-if="message.usage.requestCount && message.usage.requestCount > 1" class="cc-msg-ai__usage-rounds">
          {{ message.usage.requestCount }} 次请求
        </span>
        <!--
          自动路由换池提示（2026-12-30）：只在后端发现「响应模型 ≠ 下发模型」时渲染。
          指定固定模型时 routedModels 为空，整段不出现——用户不需要看见一个恒定不变的值。
        -->
        <template v-if="usageRoutedModels">
          <span class="cc-msg-ai__usage-dot" />
          <span class="cc-msg-ai__usage-rounds">路由 {{ usageRoutedModels }}</span>
        </template>
      </span>

      <div class="cc-msg-ai__actions">
        <button class="cc-icon-btn cc-icon-btn--sm" title="复制" @click="$emit('copy', message)">
          <svg class="cc-i cc-i--sm"><use href="#i-copy" /></svg>
        </button>
        <button class="cc-icon-btn cc-icon-btn--sm" title="重新生成" @click="$emit('regenerate', message)">
          <svg class="cc-i cc-i--sm"><use href="#i-refresh" /></svg>
        </button>
        <!--
          回滚本轮改动：本轮产生过代码快照时才出现（snapshotId 由 App.vue 按 turnId 匹配快照写入）。
          做成「图标 + 文字」而非纯图标：破坏性操作需要一眼能看懂，不靠猜图标含义。
        -->
        <button
          v-if="message.snapshotId"
          class="cc-msg-ai__rollback"
          title="把这一轮改过的文件恢复到修改前的状态"
          @click="$emit('rollback', message)"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-undo" /></svg>
          回滚改动
        </button>
      </div>
      <!--
        完成时间（2026-12-08）：放在操作按钮之后（最右侧）。
        只在 AI 消息上出现 —— 用户消息的发送时间没有标注价值，
        每条都标一遍只会让消息区更吵。
      -->
      <span v-if="message.finishedAt" class="cc-msg-ai__time">
        {{ formatMessageTime(message.finishedAt) }}
      </span>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { renderMarkdown, renderMarkdownLight } from '../utils/markdown'
/* 完成时间展示口径（今天 HH:mm，往前 M月D日 HH:mm）与侧栏会话时间共用 utils/time-text */
import { formatMessageTime } from '../utils/time-text'
import { isImageAvatar, avatarFallback } from '../utils/avatar'
import { toolHeadline } from '../utils/tool-render'
/* 工具来源（MCP / 内置）：MCP 工具名无统一前缀，渲染策略必须靠注册表给的 source 分流 */
import { toolSourceOf } from '../utils/tool-catalog'
/* 真实用量展示：金额 / 命中率 / token 缩写的统一口径（与底部会话统计共用） */
import { costUnavailableReason, formatCost, formatHitRate, formatUsageTokens, isCostAvailable } from '../utils/tokenCalculator'
import type { TaskItem } from '../utils/task-list'
import type { CollaborationRef } from '../utils/collaboration'
/* 用户消息附件：图片点开灯箱、文档走 blob 下载（<a href> 无法带鉴权头） */
import { openLightbox } from '../utils/lightbox'
import { toast } from '../utils/toast'
/* 页面嵌入（render_page 工具产物）：占位节点 → 沙箱 iframe 宿主 */
import { extractPageIds, mountPageEmbed } from '../utils/page-embed'
import {
  downloadFileAsset,
  docTypeIcon,
  docTypeOf,
  fileAssetDisplayName,
  formatAssetSize,
  getFilePreviewBlobUrl
} from '../api/file-asset'
import ToolResultCard from './ToolResultCard.vue'
import MediaGenerationCard from './MediaGenerationCard.vue'

export interface ProcessItem {
  /** 标签：目前只有「思考」，保留字段便于后续扩展（如子 Agent 事件） */
  tag: string
  text: string
  /**
   * 预渲染好的 HTML（可选，优先于 text）。
   * 历史消息由 chat-mapper 一次性渲染；流式消息由 App.vue 节流写入
   * （过程用轻量版、收尾用完整版），避免组件里对几万字思考反复跑 markdown。
   */
  html?: string
}

export interface ToolCallItem {
  /** 归并键（callId 优先；旧数据为 name#序号）——同名工具连续调用不再错配 */
  key?: string
  callId?: string
  name: string
  /** 归一动作（后端下发；旧数据可能为空，由策略从文本推断） */
  action?: string
  /** 后端展示元数据（action / target / summary …，来自 tool_result.meta） */
  meta?: Record<string, unknown>
  summary: string
  /** 展开后的参数/结果文本 */
  detail?: string
  /**
   * 五态：done=成功 / running=执行中 / failed=失败 / cancelled=已取消 / unknown=未返回结果。
   *
   * <p>「未返回」不能归到 failed：流结束时没等到结果（中止 / 断连 / 拒绝授权）与
   * 工具真的报错是两回事，混在一起会让用户去排查一个并不存在的错误。</p>
   */
  state?: 'done' | 'running' | 'failed' | 'cancelled' | 'unknown'
  /**
   * 参数还在生成中（tool_call_progress 占位态，2026-12-18 新增）：
   * true 时卡片显示「准备中」+ 已生成字数；正式的工具调用开始事件到达后原地清掉。
   */
  preparing?: boolean
  /** 已生成的参数字符数（preparing 期间展示） */
  progressChars?: number
  /** 参数里提前解析出的目标（文件路径 / 命令 / URL） */
  target?: string
  /** 媒体生成进度（media_progress 瞬时事件：阶段 / 文案 / 时间） */
  mediaProgress?: { stage?: string; message?: string; at?: number }
}

/**
 * 消息气泡里展示的文件（图片 → 缩略图；文档 → 图标 chip）。
 *
 * <p>数据来源两条：本轮发送直接取输入区附件（`App.vue` 的 `attachments`）；
 * 历史回显由 `loadMessageFileRefs` 用 `GET /api/files?conversationId=X&withRefs=true`
 * 拿文件名/类型，再按 `file_reference.messageId` 映射到具体消息。</p>
 */
export interface MessageFileAsset {
  /** file_asset 主键（旧版临时通道的文档为 0：只能展示，不能下载/预览） */
  id: number
  filename: string
  displayName?: string
  mimeType?: string
  size?: number
  /** image=图片（渲染缩略图）/ doc=文档（渲染图标 + 文件名） */
  kind: 'image' | 'doc'
  /** 图片缩略图 blob URL（异步填充；文档不填） */
  previewUrl?: string
}

export interface ChatMessageModel {
  id: string
  /** notice：系统级轻提示（如「已读取项目说明书」），不是对话内容，不参与 API 上下文 */
  role: 'user' | 'assistant' | 'notice'
  content: string
  /** 前端渲染后的 HTML（可选，优先于 content） */
  contentHtml?: string
  agentName?: string
  model?: string
  streaming?: boolean
  /**
   * 生成完成时间（epoch 毫秒）。
   *
   * <p>历史消息取后端 created_at（该轮最后一条消息的时间），实时消息在流收尾时写入。
   * 两者都是「这一轮跑完的时刻」而不是开始时刻；notice / 用户消息不标注。</p>
   */
  finishedAt?: number
  /** 过程摘要（折叠展示，只含思考） */
  process?: ProcessItem[]
  /** 过程折叠标题，如「思考 1234 字」 */
  processLabel?: string
  /**
   * 技能命中（本次真正执行过 skill action=load 的技能名，去重）。
   *
   * <p>数据来源两条：实时流看 `tool_call_start.summaries` 的「🎯 命中技能：xxx」；
   * 历史回放看工具输出里的「【技能详情】xxx (ID:n)」（解析逻辑统一在 utils/skill-hit.ts）。</p>
   */
  hitSkills?: string[]
  /**
   * 本轮协作项（fork 子Agent / agent_invoke 委托），由 App.vue 按 turnId 挂载。
   *
   * <p>与「🎯 命中技能」同一行展示：那一轮到底派了谁、跑得怎么样，
   * 不随任务结束消失。点击后先弹「本轮协作清单」，再进入详情页。</p>
   */
  collaborations?: CollaborationRef[]
  /** 用户消息附带的文件资产（图片缩略图 / 文档 chip；发送时与历史回显共用同一结构） */
  fileAssets?: MessageFileAsset[]
  tools?: ToolCallItem[]
  /**
   * 轮次 id（后端 turn_id，只有 user 消息落库时有值，assistant 继承前一条 user 的）。
   * 用途：① 回滚按钮按它匹配代码快照；② 重新生成时按它删除该轮及其后的消息。
   */
  turnId?: string
  /**
   * 本轮的代码快照 id（由 App.vue 用 listSnapshots 按 turnId 匹配后写入）。
   * 有值 = 本轮改过文件且尚未回滚 → 操作区出现「回滚改动」。
   */
  snapshotId?: string
  /**
   * 本条回复携带的 task_manager 任务清单快照（历史回放用）。
   *
   * 为什么挂在消息上：任务清单没有独立落库，只存在于工具输出的 `---TASK_JSON---` 段里，
   * 而工具卡片展示用的 `tools[].detail` 会被截断，长输出会把尾部的 JSON 切掉。
   * 所以在 chat-mapper 里用**未截断的原文**解析一次并挂在这里，App.vue 回放时直接取用。
   *
   * 类型来自 utils/task-list（含 priority / dependsOn / failed，F12），
   * 该模块不依赖任何组件，不会与 ChatView 构成循环引用。
   */
  taskSnapshot?: TaskItem[]

  /**
   * 生成本条回复的 Agent 头像（图片 URL / emoji / 单字）。
   * 记录在消息上而不是统一取「当前 Agent」：多会话并行后，后台会话可能属于另一个 Agent，
   * 用当前 Agent 兜底会把别人的头像挂在它的回复上。
   */
  agentAvatar?: string

  /**
   * 本轮真实用量（成本 / 缓存命中率 / token）。
   *
   * <p>数据来源 {@code GET /api/token-usage/turns?conversationId=}：后端按 {@code turn_id}
   * 把工具循环内的多次请求聚合成「这一轮」。v3.0.9 及更早的存量数据没有 turnId，
   * 匹配不到就是 undefined —— 此时整块用量信息不渲染，不显示「¥0」误导用户。</p>
   */
  usage?: TurnUsage
}

/**
 * 单轮用量（精简自 api/token-usage 的 TokenUsageTurn）。
 *
 * <p>刻意只声明展示需要的字段：这是消息模型，不该把整张统计 VO 挂到每条消息上。</p>
 */
export interface TurnUsage {
  turnId?: string
  /** 本轮有 usage 的 API 请求次数（未返回 usage 的请求不计入） */
  requestCount?: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  cacheHitTokens?: number
  cacheMissTokens?: number
  reasoningTokens?: number
  /** 估算费用（元）；模型未配置单价时为 0，需配合 pricedRequestCount 判断是否显示 */
  costEstimate: number
  /**
   * 本轮「有单价、可估算成本」的请求条数。
   * <p>为 0 表示该模型没有配置单价，此时不显示金额（只显示 token / 缓存命中率），
   * 否则会把「不知道多少钱」渲染成「¥0」，令人误以为免费。</p>
   */
  pricedRequestCount?: number
  /** 缓存命中率（0~1）；-1 表示 Provider 未返回缓存字段 */
  cacheHitRate: number
  /**
   * 该会话生效的计费模式：TOKEN / QUOTA（套餐次数制）/ FREE（本地免费）。
   * <p>金额不可用时用它区分原因：套餐制本来就没有 token 单价，
   * 说成「未配置单价」会让用户去找一个不存在的配置项。</p>
   */
  pricingMode?: 'TOKEN' | 'QUOTA' | 'FREE'
  /**
   * 本轮被平台实际路由到的模型（按请求顺序去重）。
   * <p>只在「响应模型 ≠ 下发模型」时非空——即自动路由档位（百炼 auto 等）换了后端模型。
   * 缓存按模型隔离不共享，出现第二个名字就意味着本轮发生过一次换池。指定固定模型时不填。</p>
   */
  routedModels?: string[]
}

const props = withDefaults(
  defineProps<{
    message: ChatMessageModel
    /** 当前用户头像（图片 URL / emoji / 单字），渲染在用户气泡右侧 */
    userAvatar?: string
    /** 当前用户昵称（无头像时取首字） */
    userName?: string
    /** 当前 Agent 头像：消息自身没带 agentAvatar 时兜底 */
    agentAvatar?: string
  }>(),
  {
    userAvatar: '',
    userName: '',
    agentAvatar: ''
  }
)

/** 用户头像：图片走 <img>，其余（emoji / 单字）直接显示文本 */
const userAvatarIsImage = computed(() => isImageAvatar(props.userAvatar))
const userAvatarText = computed(() => avatarFallback(props.userName || '我', '我'))

/** AI 头像：消息级优先，其次当前 Agent，最后退回 "AI" 字样 */
const aiAvatarRaw = computed(() => props.message.agentAvatar || props.agentAvatar || '')
const aiAvatarIsImage = computed(() => isImageAvatar(aiAvatarRaw.value))
const aiAvatarText = computed(() =>
  aiAvatarRaw.value && !aiAvatarIsImage.value
    ? aiAvatarRaw.value
    : avatarFallback(props.message.agentName, 'AI')
)

/** 协作项状态文案（与面板、清单保持同一口径） */
function collabStatusLabel(ref: CollaborationRef): string {
  return ref.status === 'running' ? '运行中'
    : ref.status === 'completed' ? '已完成'
      : ref.status === 'failed' ? '失败'
        : ref.status === 'timeout' ? '超时'
          : ref.status === 'cancelled' ? '已取消'
            : '状态未知'
}

/** 本轮协作项（消息上由 App.vue 挂载；无则为空数组） */
const collaborations = computed<CollaborationRef[]>(() => props.message.collaborations ?? [])

/** 是否存在运行中的协作项（标签上的状态提示用） */
const collabRunning = computed(() => collaborations.value.some(r => r.status === 'running'))

/**
 * 汇总标签文案：单个显示名字（有信息量），多个按类型计数。
 * 例：单个 → 「🤖 子Agent：验证 README 读取」；多个 → 「🤖 协作：子Agent 2 / 委托 1」。
 */
const collabSummaryLabel = computed(() => {
  const list = collaborations.value
  if (!list.length) return ''
  if (list.length === 1) {
    const only = list[0]
    return `${only.kind === 'fork' ? '🤖 子Agent' : '⇄ 委托'}：${only.name}`
  }
  const forks = list.filter(r => r.kind === 'fork').length
  const invokes = list.length - forks
  const parts: string[] = []
  if (forks) parts.push(`子Agent ${forks}`)
  if (invokes) parts.push(`委托 ${invokes}`)
  return `🤖 协作：${parts.join(' / ')}`
})

/** hover 文案：逐个列出本轮协作项及状态（消息行只一个入口，详情放 title 里） */
const collabSummaryTitle = computed(() =>
  collaborations.value.map(r => `${r.kind === 'fork' ? '子Agent' : '委托'}：${r.name}（${collabStatusLabel(r)}）`).join('\n')
  + '\n点击查看本轮协作清单'
)

const emit = defineEmits<{
  (e: 'copy', message: ChatMessageModel): void
  (e: 'regenerate', message: ChatMessageModel): void
  /** 回滚本轮代码改动（App.vue 负责 preview → 二次确认 → execute） */
  (e: 'rollback', message: ChatMessageModel): void
  /** 打开本轮协作清单（子Agent / 委托；父级弹浮层后进入详情页） */
  (e: 'open-collaborations', message: ChatMessageModel): void
  /**
   * 用户主动展开「思考过程 / 工具调用」：说明他在关注最新进展，
   * 父级据此恢复「跟随底部」，否则展开后新增内容会被当成「用户在读历史」而不再贴底。
   */
  (e: 'expand', kind: 'process' | 'tools'): void
}>()

/* ============================ 本轮真实用量（成本 / 缓存 / token） ============================ */

/**
 * 用量展示是「只读快照」：数据由 App.vue 按 turnId 从 /api/token-usage/turns 拉取后挂在消息上。
 *
 * <p>为什么不在组件里自己请求：一个会话有几十条 AI 回复，逐条请求会把接口打爆；
 * 父级一次拿到整个会话的按轮聚合结果，再按 turnId 分发，只需 1 次网络往返。</p>
 */
/**
 * 金额是否可用。
 *
 * <p>后端只为「{@code llm.pricing.models} 里配过单价的模型」计算费用，未配置时
 * {@code cost_estimate} 落 NULL。此时若照样渲染 {@code ¥0}，会被读成「这个模型免费」——
 * 因此改用 {@code pricedRequestCount} 判定，无价就整段不渲染，只留 token 与缓存命中率。</p>
 */
const usageCostAvailable = computed(() => {
  const u = props.message.usage
  if (!u) return false
  return isCostAvailable(u.pricedRequestCount, u.costEstimate)
})
const usageCost = computed(() =>
  usageCostAvailable.value ? formatCost(props.message.usage?.costEstimate) : ''
)
const usageHitRate = computed(() => formatHitRate(props.message.usage?.cacheHitRate))
const usageTokens = computed(() => formatUsageTokens(props.message.usage?.totalTokens))

/**
 * 本轮实际路由到的模型（2026-12-30）。
 *
 * <p>百炼 auto 这类自动路由档位由平台按任务复杂度换后端模型，而缓存按模型隔离——
 * 出现第二个名字就意味着那一发的整段前缀按未命中重算过。超过 3 个折叠成「+N」，
 * 避免长会话里一行放不下。</p>
 */
const usageRoutedModels = computed(() => {
  const list = props.message.usage?.routedModels
  if (!list?.length) return ''
  const shown = list.slice(0, 3).join(' → ')
  return list.length > 3 ? `${shown} +${list.length - 3}` : shown
})

/** 悬停说明：把「构成」讲清楚，避免用户把轮次数当成消息条数 */
const usageTitle = computed(() => {
  const u = props.message.usage
  if (!u) return ''
  const parts = [
    usageCostAvailable.value
      ? `本轮估算费用 ${formatCost(u.costEstimate)}（按单价表估算，非账单）`
      : `本轮费用未估算：${costUnavailableReason(u.pricingMode)}`,
    `输入 ${formatUsageTokens(u.promptTokens)} tokens（缓存命中 ${formatUsageTokens(u.cacheHitTokens || 0)} / 未命中 ${formatUsageTokens(u.cacheMissTokens || 0)}）`,
    `输出 ${formatUsageTokens(u.completionTokens)} tokens（含思考链 ${formatUsageTokens(u.reasoningTokens || 0)}）`,
    `缓存命中率 ${formatHitRate(u.cacheHitRate)}`
  ]
  if (u.requestCount && u.requestCount > 1) {
    parts.push(`本轮 ${u.requestCount} 次模型请求计入成本统计（未返回 usage 的请求不计入）`)
  }
  if (usageRoutedModels.value) {
    parts.push(`本轮平台实际路由：${usageRoutedModels.value}（缓存按模型隔离，换档那一发整段前缀按未命中重算）`)
  }
  return parts.join('\n')
})

/**
 * 思考折叠默认收起（信息密度优先）；展开时通知父级恢复跟随
 */
const procOpen = ref(false)

/**
 * 技能命中列表（父级解析好直接传，本组件只负责展示）。
 *
 * <p>这里再做一层**展示清洗**，因为后端摘要有两处会退化成「看不出是哪个技能」：</p>
 * <ul>
 *   <li>技能已被删除 / 查名失败时，摘要里只有 `#12` 这种 ID 兜底 ——
 *       直接渲染成「🎯 命中技能：#12」，补上「技能」二字才读得懂；</li>
 *   <li>摘要体可能带 `**` 加粗或尾部空白 —— 在标签上显示成星号非常刺眼。</li>
 * </ul>
 * <p>清洗后为空的名字直接丢弃：宁可少一个标签，也不要在界面上留一个只有图标的空胶囊。</p>
 */
const hitSkills = computed(() =>
  (props.message.hitSkills ?? [])
    .map(raw => {
      const name = (raw || '')
        .replace(/^\s*[>*\-\s]+/, '')
        .replace(/\*+/g, '')
        .replace(/^[:：`'"]\s*/, '')
        .replace(/\s*[`'"]$/, '')
        .trim()
      if (!name) return ''
      /*
        展示层最后一道闸门：占位符 / 文件名一律不渲染。
        历史消息里可能残留过「误把示例文本当命中」的数据（解析逻辑已修，但旧数据不会自动消失），
        与其让用户看到「命中技能：xxx」这种看不懂的胶囊，不如直接不显示。
      */
      if (/^x{2,}$/i.test(name) || /^(技能名|示例|name|skill)$/i.test(name)) return ''
      if (/\.(ts|tsx|js|cjs|mjs|vue|java|kt|md|json|ya?ml|css|scss|html|xml|py|go|rs|sh|bat)$/i.test(name)) return ''
      // 后端拿不到技能名时只回传 "#12"：补成「技能 #12」，否则用户不知道这是什么
      return /^#\d+$/.test(name) ? `技能 ${name}` : name
    })
    .filter((name, index, arr) => name && arr.indexOf(name) === index)
)

/* ---------------- 用户消息附件 ---------------- */

/** 附件显示名：优先 displayName，其次 filename */
function assetDisplayName(asset: MessageFileAsset): string {
  return fileAssetDisplayName({
    id: asset.id,
    filename: asset.filename,
    displayName: asset.displayName
  })
}

/** 文档图标（pdf / word / excel / text） */
function assetDocIcon(asset: MessageFileAsset): string {
  return docTypeIcon(docTypeOf(asset.filename, asset.mimeType))
}

/** 附件大小文案（仅文档展示；0/未知时不显示） */
function assetSizeText(size?: number): string {
  return size && size > 0 ? formatAssetSize(size) : ''
}

/** 缩略图自愈重试过的资产（防止拿到新 URL 仍失败时无限重试） */
const assetPreviewRetried = new Set<number>()

/**
 * 附件缩略图加载失败时自愈（2026-12-16）。
 *
 * <p>现场：用户消息气泡的缩略图 src 可能是发送时创建的本地 objectURL（`blob:`）。一旦那个
 * URL 被回收（切会话 / 新建会话时的清理逻辑曾无差别 revoke），`<img>` 就裂成 alt 文字；
 * 而历史消息的缩略图是走带鉴权的 fetch 转 blob，不会裂。两条通道表现不一致，用户看到的就是
 * 「模型能正常看图、气泡里却是裂图」。</p>
 *
 * <p>两道兜底：① 失败后改用服务端预览（`/api/files/{id}/preview`，带鉴权 + api 层有缓存），
 * 与历史消息走同一条路；② 仍失败就清掉 previewUrl 退回占位图标——宁可显示一个「图还没加载」
 * 的占位，也不要留一个裂图 + alt 文本。</p>
 */
async function onAssetImageError(asset: MessageFileAsset) {
  if (!asset.id || assetPreviewRetried.has(asset.id)) {
    // 已经重试过仍失败：退回占位图标（模板的 v-else 分支），不再留裂图
    asset.previewUrl = undefined
    return
  }
  assetPreviewRetried.add(asset.id)
  try {
    const url = await getFilePreviewBlobUrl(asset.id)
    asset.previewUrl = url
  } catch {
    asset.previewUrl = undefined
  }
}

/** 点击图片：打开灯箱（blob URL 已在发送时或历史回显阶段准备好） */
function previewMessageImage(asset: MessageFileAsset) {
  if (!asset.previewUrl) {
    toast.info('缩略图还未加载完成，请稍后再试')
    return
  }
  openLightbox([{ src: asset.previewUrl, name: assetDisplayName(asset) }])
}

/** 点击文档：走鉴权 blob 下载（旧临时通道没有 file_asset id，只能提示） */
async function downloadMessageAsset(asset: MessageFileAsset) {
  if (!asset.id) {
    toast.info('该附件来自旧版临时通道，已无法下载', { description: asset.filename })
    return
  }
  try {
    await downloadFileAsset(asset.id, assetDisplayName(asset))
  } catch (err) {
    toast.error('下载失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  }
}

/** 是否有思考过程：决定要不要渲染折叠按钮与展开区（只有技能命中时只显示标签行） */
const hasProcess = computed(() => (props.message.process?.length ?? 0) > 0)

/* ---------------- 超长思考的渲染保护 ---------------- */
/**
 * 单条思考默认最多渲染多少字符（6 万）。
 *
 * <p>为什么需要：markdown 解析 + 代码高亮都是同步 CPU 活，一条几十万字的推理
 * 一次性渲染能让主线程卡住数秒；而用户真正想看的往往只是「最近在想什么」。
 * 超过该上限时先渲染尾部，更早的部分由用户点「渲染完整思考」显式加载
 * （一次性、可预期，不会在切会话时被动触发）。</p>
 */
const PROC_RENDER_LIMIT = 60000

/**
 * 流式期间的单次渲染上限（1.5 万字）。
 *
 * <p>流式时思考区每更新一次 html，浏览器都要重建整棵子树；把上限从 6 万降到 1.5 万，
 * 单次重建成本能压到几十毫秒级。收尾（streaming=false）后自动回到 6 万字。
 * 用户仍可点「渲染完整思考」一次性看到全文。</p>
 */
const STREAM_PROC_RENDER_LIMIT = 15000

/** 当前生效的渲染上限：流式更激进，历史/收尾更宽松 */
const procRenderLimit = computed(() =>
  props.message.streaming ? STREAM_PROC_RENDER_LIMIT : PROC_RENDER_LIMIT
)

/** 用户是否已要求渲染完整思考（默认 false：只渲染尾部 procRenderLimit 字） */
const procFullRender = ref(false)

/** 思考总字数：折叠标题与「渲染完整思考」按钮都用它 */
const processCharCount = computed(() =>
  (props.message.process ?? []).reduce((n, p) => n + (p.text?.length ?? 0), 0)
)

/** 当前是否存在被省略的更早内容 */
const procTruncated = computed(
  () => !procFullRender.value && processCharCount.value > procRenderLimit.value
)

/**
 * 实际参与渲染的思考条目（尾部优先）。
 *
 * <p>从最后一条往前累计字符预算：整条放得下就原样渲染；放不下就只取尾巴，
 * 并在开头插一行说明。返回条目会清空预渲染 `html`（那是按原文生成的，截断后不能复用）。</p>
 */
const visibleProcess = computed<ProcessItem[]>(() => {
  const list = props.message.process ?? []
  if (procFullRender.value) return list
  const limit = procRenderLimit.value
  // 未超限时直接返回原数组引用：computed 命中时 Vue 不会重建 v-for 列表，DOM diff 也更轻
  if (processCharCount.value <= limit) return list
  let budget = limit
  const out: ProcessItem[] = []
  for (let i = list.length - 1; i >= 0 && budget > 0; i--) {
    const p = list[i]
    const text = p.text || ''
    if (text.length <= budget) {
      out.unshift(p)
      budget -= text.length
      continue
    }
    const omitted = text.length - budget
    out.unshift({
      ...p,
      text: `（更早的 ${omitted.toLocaleString()} 字已省略，点下方「渲染完整思考」查看）\n\n` + text.slice(-budget),
      html: ''
    })
    budget = 0
  }
  return out
})

/** 用户显式要求渲染完整思考（一次性开销，之后不再截断） */
function renderFullProcess() {
  procFullRender.value = true
}

/* ---------------- 思考区内部滚动：始终贴底，除非用户主动上滑 ---------------- */
/**
 * 思考区是 `max-height: 320px; overflow: auto` 的独立滚动容器，
 * 内容一长就会把「最新思考」顶到看不见的位置。旧项目用
 * `thinkAutoScroll` + `handleThinkScroll` 解决：内容增长时写
 * `scrollTop = scrollHeight`，用户一旦上滑（距底 > 30px）就停止跟随，
 * 并浮出「回到底部」按钮。这里按同一套语义重做。
 */
const procBodyEl = ref<HTMLElement | null>(null)
/** 是否跟随思考区内部滚动（距底 < PROC_STICK_GAP 视为仍在跟随） */
const procAutoScroll = ref(true)
/** 是否显示「回到最新思考」按钮（用户上滑离开底部时为 true） */
const procShowJump = ref(false)

/** 思考区距底阈值（px）：与旧项目 handleThinkScroll 的 30px 对齐 */
const PROC_STICK_GAP = 30

/** 思考区滚动监听：只记录流式消息的滚动意图（历史消息允许从头读，不弹按钮） */
function onProcScroll() {
  if (!props.message.streaming) return
  const el = procBodyEl.value
  if (!el) return
  const gap = el.scrollHeight - el.scrollTop - el.clientHeight
  const atBottom = gap < PROC_STICK_GAP
  procAutoScroll.value = atBottom
  procShowJump.value = !atBottom
}

/**
 * 把思考区滚到最新处（只滚内部容器，不动整个消息流）。
 *
 * <p>思考内容是 markdown 80ms 节流渲染的，`nextTick` 之后高度还会继续涨，
 * 所以补一帧再追平一次，否则会稳定差最后几十像素。</p>
 */
async function procScrollToBottom() {
  procAutoScroll.value = true
  procShowJump.value = false
  await nextTick()
  const el = procBodyEl.value
  if (el) el.scrollTop = el.scrollHeight
  requestAnimationFrame(() => {
    const cur = procBodyEl.value
    if (cur && procAutoScroll.value) cur.scrollTop = cur.scrollHeight
  })
}

/**
 * 思考内容增长 → 思考区内部贴底。
 *
 * <p>三个前置条件缺一不可：已展开（否则容器 display:none，scrollTop 无意义）、
 * 仍在跟随态（用户上滑后不再拽回）、消息仍在流式（历史消息不自动滚，方便从头读）。</p>
 */
watch(
  () => (props.message.process ?? []).reduce((n, p) => n + (p.text?.length ?? 0), 0),
  () => {
    if (!procOpen.value || !procAutoScroll.value) return
    void procScrollToBottom()
  }
)

function toggleProcess() {
  procOpen.value = !procOpen.value
  if (!procOpen.value) return
  // 展开：恢复跟随态；流式消息直接跳到最新思考（历史消息保持从头读）
  procAutoScroll.value = true
  procShowJump.value = false
  if (props.message.streaming) void procScrollToBottom()
  emit('expand', 'process')
}
/** 记录哪些工具卡片处于展开态 */
const openTools = ref<Set<number>>(new Set())

const tools = computed(() => props.message.tools ?? [])

/** 媒体生成工具名（正文区专属卡片：生成中 loading，完成后直接展示图片/播放器） */
const MEDIA_TOOL_NAMES = new Set(['image_generate', 'video_generate'])
const mediaTools = computed(() => tools.value.filter(t => MEDIA_TOOL_NAMES.has(t.name)))

/**
 * 折叠态摘要（每个工具一条）。
 *
 * 为什么不直接在模板里调 `toolHeadline(...)`：模板每次重渲染都会重新调用，
 * 一个会话里工具可能有上百条、流式期间每帧都在重算。这里用 computed 收敛成
 * 一次数组计算（toolHeadline 内部还有 LRU 缓存，流式追加时只有新条目需要解析）。
 */
const headlines = computed(() =>
  tools.value.map(t =>
    toolHeadline(
      t.name,
      t.detail,
      t.action,
      t.meta ?? (t.summary ? { summary: t.summary } : undefined),
      toolSourceOf(t.name)
    )
  )
)

/**
 * 工具区默认折叠（无论几次调用）：
 * 工具调用属过程信息、正文才是结果；几十上百次调用全铺开会把消息流撑爆。
 * 首次出现工具时保持折叠，之后保留用户手动展开的选择，不被流式更新覆盖。
 */
const toolsOpen = ref(false)
watch(
  () => tools.value.length,
  (next, prev) => {
    // 从「无工具」变为「有工具」时重置为折叠（重新生成会复用同一组件实例）
    if (prev === 0 && next > 0) toolsOpen.value = false
  }
)

function toggleTools() {
  toolsOpen.value = !toolsOpen.value
  // 展开工具明细 → 用户在关注最新进展，恢复跟随（否则新增内容不再贴底）
  if (toolsOpen.value) emit('expand', 'tools')
}

/** 思考折叠标题：父级给了字数就用它，否则退回通用文案 */
const processLabel = computed(() => props.message.processLabel || '思考过程')

const toolsLabel = computed(() => {
  const total = tools.value.length
  if (!total) return ''
  // 参数还在生成（大文件写入等长参数）：优先报「准备中」，它是用户正在等的那一步
  const preparing = tools.value.filter(t => t.preparing).length
  if (preparing) return `${total} 个工具调用 · ${preparing} 个准备中`
  // 折叠行只显示「执行中」的进度；失败次数不在这里展示（逐条卡片里已经标了失败）
  const running = tools.value.filter(t => t.state === 'running').length
  return running ? `${total} 个工具调用 · ${running} 个执行中` : `${total} 个工具调用`
})

/** 参数生成进度文案（字符数；上万走「万字符」口径，避免长数字抖动） */
function formatProgress(chars?: number): string {
  const n = chars || 0
  if (n >= 10000) return `${(n / 10000).toFixed(1)} 万字符`
  return `${n} 字符`
}

/**
 * 正文 HTML：优先用父级渲染好的 contentHtml（流式期间由 App.vue 节流更新），
 * 没有则组件内兜底渲染一次，保证任何调用方都能正确显示 markdown。
 */
const renderedContent = computed(() => {
  if (props.message.contentHtml) return props.message.contentHtml
  // 兜底路径同样区分流式：流式期间跳过代码高亮（最贵的一步），避免每次重渲染都跑一遍
  const raw = props.message.content || ''
  return props.message.streaming
    ? renderMarkdownLight(raw, { pages: true })
    : renderMarkdown(raw, { pages: true })
})

/**
 * 思考过程 HTML。
 * 绝大多数情况直接用父级预渲染好的 `p.html`（历史消息一次性渲染 / 流式由 App.vue 节流写入）；
 * 兜底路径（外部直接塞 text 的调用方）才在这里渲染一次，并用 Map 按原文缓存，
 * 避免流式期间每次重渲染都把整段思考重新解析一遍。
 */
const procHtmlCache = new Map<string, string>()

/**
 * 超过这个长度不再跑代码高亮。
 *
 * <p>highlight.js 是**纯同步 CPU 活**：几千行代码块在高亮上是秒级开销，
 * 而主线程在这期间完全无法响应。思考过程又常常是大段代码/JSON 的堆叠，
 * 所以宁可少一层配色，也不能让「点展开」变成几秒到几十秒的白屏。</p>
 */
const PROC_HIGHLIGHT_LIMIT = 20000

function processHtml(p: ProcessItem): string {
  if (p.html) return p.html
  const raw = p.text || ''
  if (!raw) return ''
  const hit = procHtmlCache.get(raw)
  if (hit !== undefined) return hit
  /*
    流式期间 & 超长历史思考都走轻量版（跳过代码高亮）：
    前者是为了降低每帧重建成本，后者是为了避免「展开那一下」把主线程锁死。
  */
  const heavy = !props.message.streaming && raw.length <= PROC_HIGHLIGHT_LIMIT
  const html = heavy ? renderMarkdown(raw) : renderMarkdownLight(raw)
  if (procHtmlCache.size > 20) procHtmlCache.clear()
  procHtmlCache.set(raw, html)
  return html
}

function toggleTool(index: number) {
  const next = new Set(openTools.value)
  if (next.has(index)) next.delete(index)
  else next.add(index)
  openTools.value = next
  // 展开单个工具卡片同样视为「在关注最新进展」
  if (next.has(index)) emit('expand', 'tools')
}

function stateText(state?: ToolCallItem['state']): string {
  if (state === 'failed') return '失败'
  if (state === 'running') return '执行中'
  if (state === 'cancelled') return '已取消'
  if (state === 'unknown') return '未返回'
  return '已完成'
}

/* ============================ 页面嵌入（render_page 产物） ============================ */

/** AI 消息根节点：扫页面占位用 */
const msgRootRef = ref<HTMLElement | null>(null)

/** 已挂载的页面节点 → 释放函数（防重复挂载；卸载/重渲染时统一回收） */
const mountedPages = new Map<HTMLElement, () => void>()

/**
 * 正文里**真正会被渲染**的页面编号：只认 markdown 图片语法 ![标题](cc-page:编号)。
 *
 * <p>不能用 extractPageIds 做全文匹配 —— 否则模型写成 `[标题](cc-page:1)` 或纯文本时
 * 也会被当成「已引用」，既渲染不出来、又被兑底逻辑跳过 → 页面直接消失。</p>
 */
const referencedPageIds = computed(() => {
  const ids = new Set<number>()
  const raw = props.message.content || ''
  const re = /!\[[^\]]*\]\(cc-page:(\d+)\)/g
  let match: RegExpExecArray | null
  while ((match = re.exec(raw)) !== null) {
    const id = Number(match[1])
    if (Number.isFinite(id) && id > 0) ids.add(id)
  }
  return ids
})

/**
 * 未被正文引用的页面（AI 调了 render_page 却没写引用标记）：
 * 从工具输出里取编号，与正文引用做差集。
 */
const loosePages = computed(() => {
  const ids: number[] = []
  for (const tool of tools.value) {
    if (tool.name !== 'render_page') continue
    const text = `${tool.detail || ''}\n${tool.summary || ''}`
    for (const id of extractPageIds(text)) {
      if (!referencedPageIds.value.has(id) && !ids.includes(id)) ids.push(id)
    }
  }
  return ids
})

/**
 * 滚动到附近才挂载（长会话几十条历史消息不能一上来就起几十个 iframe）。
 * 支持 IntersectionObserver 时观察占位节点，进入视口前后 240px 才真正挂。
 */
let pageObserver: IntersectionObserver | null = null
const pendingMounts = new Map<Element, () => void>()

if (typeof IntersectionObserver !== 'undefined') {
  pageObserver = new IntersectionObserver(
    entries => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue
        const node = entry.target
        pageObserver?.unobserve(node)
        const run = pendingMounts.get(node)
        pendingMounts.delete(node)
        run?.()
      }
    },
    { rootMargin: '240px 0px' }
  )
}

/** 挂载一条消息里出现的页面占位（同一节点只挂一次；重渲染生成的新节点会重新挂） */
function mountAllPageEmbeds(): void {
  const root = msgRootRef.value
  if (!root) return
  const nodes = root.querySelectorAll<HTMLElement>('.cc-page-embed[data-cc-page]')
  nodes.forEach(node => {
    // 已挂 / 在等视口：都不重复处理。
    // 用节点引用判定而不用 dataset 标记：模板生成的兑底节点不会被 v-html 重建，
    // 标在 dataset 上会导致重挂载时被跳过（页面消失）。
    if (mountedPages.has(node) || pendingMounts.has(node)) return
    const id = Number(node.dataset.ccPage)
    if (!Number.isFinite(id) || id <= 0) return
    const doMount = () => {
      if (!node.isConnected) return
      pendingMounts.delete(node)
      mountedPages.set(
        node,
        mountPageEmbed(node, {
          pageId: id,
          title: node.dataset.ccPageTitle || ''
        })
      )
    }
    if (pageObserver) {
      pendingMounts.set(node, doMount)
      pageObserver.observe(node)
    } else {
      doMount()
    }
  })
}

function disposePageEmbeds(): void {
  if (pageObserver) {
    for (const node of pendingMounts.keys()) pageObserver.unobserve(node)
  }
  pendingMounts.clear()
  mountedPages.forEach(dispose => {
    try {
      dispose()
    } catch {
      /* 释放失败不影响其它 */
    }
  })
  mountedPages.clear()
}

/**
 * 页面挂载时机（关键）：**流式期间不实例化** —— 正文每 80ms 重建一次，
 * iframe 会被反复销毁重建（页面变幻灯片、主线程被吃满）。
 * 等消息收尾、内容稳定后挂一次；内容再变（重新生成等）先释放旧的再重新扫描
 * （旧节点的 window 监听不能留着）。
 */
watch(
  () => [props.message.streaming, renderedContent.value] as const,
  async () => {
    if (props.message.streaming) return
    await nextTick()
    disposePageEmbeds()
    mountAllPageEmbeds()
  }
)

onMounted(async () => {
  if (props.message.streaming) return
  await nextTick()
  mountAllPageEmbeds()
})

onBeforeUnmount(() => {
  disposePageEmbeds()
  pageObserver?.disconnect()
  pageObserver = null
  /* 用户消息折叠：释放观察器与待执行的那一帧 */
  userTextObserver?.disconnect()
  userTextObserver = null
  if (userTextRaf) {
    cancelAnimationFrame(userTextRaf)
    userTextRaf = 0
  }
})

/* ============================ 用户长消息折叠 ============================ */

/**
 * 折叠阈值（行）。用户贴日志 / 堆栈常常几十上百行，气泡会把整屏挤满，
 * 所以默认只露前 10 行，给一个「展开全部（共 N 行）/ 收起」的开关。
 */
const USER_MSG_COLLAPSE_LINES = 10

const userTextRef = ref<HTMLElement | null>(null)
/** 是否处于折叠态（默认折叠；没超阈值时不会挂 is-collapsed） */
const userTextCollapsed = ref(true)
/** 实测内容是否超过阈值行 —— 只有超过才渲染展开按钮 */
const userTextOverflow = ref(false)
/** 实测总行数（只用于按钮文案） */
const userTextLines = ref(0)

const userTextToggleLabel = computed(() =>
  userTextCollapsed.value ? `展开全部（共 ${userTextLines.value} 行）` : '收起'
)

/**
 * 量一次内容实际占几行。
 *
 * <p>为什么量 DOM 而不是数 content 里的换行符：自动折行的长句（中间没有换行符、
 * 但屏幕上折成十几行）同样该折叠，只有排版结果知道它占几行。折叠态下 max-height
 * 只裁可见区，scrollHeight 仍是完整内容高度，所以展开 / 折叠两种状态量出来一致。</p>
 */
function measureUserText(): void {
  const el = userTextRef.value
  if (!el) return
  const lineHeight = parseFloat(getComputedStyle(el).lineHeight)
  if (!lineHeight) return
  const fullHeight = el.scrollHeight
  userTextLines.value = Math.max(1, Math.round(fullHeight / lineHeight))
  // 容差 1px：正好 10 行不该被亚像素误差判成溢出
  userTextOverflow.value = fullHeight > lineHeight * USER_MSG_COLLAPSE_LINES + 1
}

/** 点按钮：展开 / 收起（高度变化会触发 ResizeObserver 重量，这里不用手动量） */
function toggleUserText(): void {
  userTextCollapsed.value = !userTextCollapsed.value
}

let userTextRaf = 0
let userTextObserver: ResizeObserver | null = null

/** 一帧只量一次（ResizeObserver 会连发多次，窗口缩放也会连发） */
function scheduleMeasureUserText(): void {
  if (userTextRaf) return
  userTextRaf = requestAnimationFrame(() => {
    userTextRaf = 0
    measureUserText()
  })
}

/** 监听元素尺寸：宽度变了（窗口缩放 / 侧栏折叠）折行会变，行数要重量 */
function observeUserText(): void {
  const el = userTextRef.value
  if (!el || typeof ResizeObserver === 'undefined') return
  if (!userTextObserver) {
    userTextObserver = new ResizeObserver(() => scheduleMeasureUserText())
  }
  userTextObserver.disconnect()
  userTextObserver.observe(el)
}

watch(
  () => [props.message.id, props.message.content] as const,
  async () => {
    userTextCollapsed.value = true
    await nextTick()
    observeUserText()
    measureUserText()
  }
)

onMounted(async () => {
  // 用户消息内容不会流式重建，挂载后量一次即可（非 user 消息 ref 为空，内部直接返回）
  await nextTick()
  observeUserText()
  measureUserText()
})

function stateClass(state?: ToolCallItem['state']): string {
  if (state === 'failed') return 'is-failed'
  if (state === 'running') return 'is-running'
  if (state === 'cancelled') return 'is-cancelled'
  if (state === 'unknown') return 'is-unknown'
  return 'is-done'
}
</script>
