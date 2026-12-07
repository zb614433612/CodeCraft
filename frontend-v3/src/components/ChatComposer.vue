<!--
  聊天输入区（v2 Composer）
  ----------------------------------------------------------------------------
  设计目标：只保留 4 个常驻控件 —— 附件（+）/ 输入框 / 模型 / 发送（生成中变停止）。
  低频信息（上下文 / 余额 / 消耗 ¥x · N tokens / 缓存命中率）降级为底部 11.5px 极浅小字，
  按「上下文 → 余额 → 消耗 → 缓存」固定顺序排列，不占控件位。
  数据接缝：
    v-model            -> 输入文本
    model / models     -> 模型选择（来自 Provider 接口）
    attachments        -> 已上传附件（来自文件上传接口）
    running            -> 是否有任务在跑（true 时显示停止按钮并禁用输入）
    contextTokens / balance -> 来自会话统计与余额接口
-->
<template>
  <div
    class="cc-composer-wrap"
    :class="{ 'is-drag-over': dragOver }"
    @dragenter.prevent="onDragEnter"
    @dragover="onDragOver"
    @dragleave="onDragLeave"
    @drop.prevent="onDrop"
  >
    <!--
      拖拽文件时的放置提示。
      pointer-events:none 是必须的：遮罩若接收指针事件，会吃掉紧随其后的 drop，
      表现为「松手后什么都没发生」——这是拖拽实现里最常见的一个坑。
    -->
    <div v-if="dragOver" class="cc-composer-drop">
      <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>
      <span>松开即可加为附件</span>
    </div>
    <div class="cc-composer">
      <!-- 附件 chips：图片显示缩略图（可点开大图），文档保留图标 + 文件名 -->
      <div v-if="attachments.length" class="cc-attachments">
        <span
          v-for="att in attachments"
          :key="att.id"
          class="cc-attach"
          :class="{ 'is-image': att.isImage && att.previewUrl }"
        >
          <button
            v-if="att.isImage && att.previewUrl"
            class="cc-attach__thumb"
            :title="`查看大图：${att.name}`"
            @click="previewAttachment(att)"
          >
            <img :src="att.previewUrl" :alt="att.name" />
          </button>
          <template v-else>
            <span>{{ att.icon || '📎' }}</span>
            <span class="cc-attach__name">{{ att.name }}</span>
            <span v-if="att.size" class="cc-attach__size">{{ att.size }}</span>
          </template>
          <button class="cc-attach__remove" title="移除" @click="$emit('remove-attachment', att.id)">×</button>
        </span>
      </div>

      <!-- 优化状态条：优化是同步等 LLM 返回（3~10 秒，最长 30 秒兜底），
           不给反馈的话用户只会觉得「点了没反应」，于是连点好几次打爆接口。
           优化中显示旋转图标 + 已耗时；完成后同一位置变成「撤销」入口。 -->
      <div v-if="optimizing || undoAvailable" class="cc-opt-bar" :class="{ 'is-done': !optimizing }">
        <template v-if="optimizing">
          <span class="cc-opt-spinner" aria-hidden="true" />
          <span class="cc-opt-bar__text">
            AI 正在优化提示词<template v-if="optimizeElapsed > 0"> · 已等待 {{ optimizeElapsed }}s</template>
          </span>
          <span class="cc-opt-bar__tip">通常 3–10 秒</span>
        </template>
        <template v-else>
          <span class="cc-opt-bar__text">✨ 提示词已优化</span>
          <button
            type="button"
            class="cc-opt-bar__undo"
            title="还原为优化前的提示词"
            @click="$emit('undo-optimize')"
          >撤销</button>
        </template>
      </div>

      <!-- 上下文压缩状态条：守卫压缩（SSE 事件）与异步压缩（轮询）共用同一位置。
           只展示「最新状态」（elapsed 是后端给的绝对值），新状态直接顶掉旧状态，绝不累加；
           running 时整框禁用，压缩结束自动解锁。 -->
      <div v-if="compactionRunning" class="cc-opt-bar cc-compact-bar">
        <span class="cc-opt-spinner" aria-hidden="true" />
        <span class="cc-opt-bar__text">
          🧹 正在整理历史上下文<template v-if="compactionBatch > 0 && compactionTotal > 0"> · 第 {{ compactionBatch }}/{{ compactionTotal }} 批</template><template v-if="compactionElapsed > 0"> · 已用 {{ compactionElapsed }}s</template>
        </span>
        <span class="cc-opt-bar__tip">完成后自动解锁</span>
      </div>

      <!-- 输入框：任务运行中整框禁用（与旧版 hasRunningTask 行为一致）。
           只禁发送不禁输入会让用户白打一段字，最后发现发不出去；要追加需求走上方「💡 补充需求」。 -->
      <div class="cc-composer__box">
        <textarea
          ref="textareaRef"
          :value="modelValue"
          :rows="rows"
          :placeholder="effectivePlaceholder"
          :disabled="disabled || running || compactionRunning"
          :readonly="optimizing"
          @input="onInput"
          @keydown.enter.exact.prevent="onEnter"
          @paste="$emit('paste', $event)"
        />
        <div class="cc-composer__bar">
          <!-- 附件入口：点开两项菜单（上传新文件 / 用历史文件）。
               历史文件与「粘贴」共用文件资产通道（fileAssetId），不重复上传 -->
          <div ref="attachEntry" class="cc-attach-entry">
            <button
              class="cc-round-btn"
              title="添加附件"
              :disabled="disabled || running || compactionRunning"
              @click.stop="attachMenuOpen = !attachMenuOpen"
            >
              <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>
            </button>
            <div class="cc-attach-menu" :class="{ 'is-open': attachMenuOpen }">
              <button type="button" class="cc-attach-menu__item" @click="onMenuPick('upload')">
                <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>
                上传新文件
              </button>
              <button type="button" class="cc-attach-menu__item" @click="onMenuPick('history')">
                <svg class="cc-i cc-i--sm"><use href="#i-file" /></svg>
                用历史文件
              </button>
            </div>
          </div>
          <button
            class="cc-round-btn cc-round-btn--opt"
            :class="{ 'is-loading': optimizing }"
            :title="optimizing ? 'AI 正在优化提示词，请稍候…' : 'AI 优化提示词'"
            :aria-label="optimizing ? 'AI 正在优化提示词' : 'AI 优化提示词'"
            :aria-busy="optimizing ? 'true' : 'false'"
            :disabled="disabled || running || optimizing || compactionRunning"
            @click="$emit('optimize')"
          >
            <span v-if="optimizing" class="cc-opt-spinner" aria-hidden="true" />
            <template v-else>✨</template>
          </button>

          <div class="cc-composer__right">
            <button class="cc-model-btn" @click="$emit('select-model')">
              {{ model }}<span class="cc-model-btn__ver">▾</span>
            </button>

            <!-- 生成中显示停止，否则显示发送
                 图标用 currentColor 而不是写死 #fff：暗色主题下按钮是深灰块 + 浅色图标，
                 写死白色会在深色底上发亮、与按钮文字色脱节（配色见 app.css .cc-stop-btn） -->
            <button v-if="running" class="cc-stop-btn" title="停止生成" @click="$emit('stop')">
              <svg class="cc-i cc-i--sm" style="stroke: currentColor"><use href="#i-stop" /></svg>
            </button>
            <button v-else class="cc-send-btn" title="发送" :disabled="!canSend" @click="onSend">
              <svg class="cc-i cc-i--sm" style="stroke: #fff"><use href="#i-send" /></svg>
            </button>
          </div>
        </div>
      </div>

      <!-- 状态小字：上下文 / 余额 / 消耗 ¥x · N tokens / 缓存命中率（顺序固定，与经典版对齐） -->
      <div class="cc-composer__foot">
        <!-- 口径：已加载消息的正文 + 思考过程 + 工具返回，前端字符估算（后端未透传真实 usage）。
             精简模式下口径会变（历史轮次不计思考、工具只算摘要），故加一枚徽章说明当前口径。 -->
        <!-- 「上下文」可点击：点开面板看用量百分比 / 距自动压缩还差多少 / 压缩失败原因。
             自动压缩异常（连续失败或熔断）时文字变红 + 感叹号，提示「这里有异常」。 -->
        <div ref="contextEntry" class="cc-ctx-entry">
          <button
            v-if="contextTokens"
            type="button"
            class="cc-ctx-link"
            :class="{ 'is-alert': contextAlert }"
            :title="contextTitle"
            @click.stop="toggleContextPanel"
          >上下文 <b>{{ contextTokens }}</b><span v-if="contextAlert" class="cc-ctx-link__flag">!</span></button>

          <div v-if="contextPanelOpen" class="cc-ctx-panel">
            <div class="cc-ctx-panel__head">
              <span>上下文用量</span>
              <button type="button" class="cc-ctx-panel__close" title="关闭" @click="contextPanelOpen = false">×</button>
            </div>

            <div v-if="!contextDetail" class="cc-ctx-panel__muted">
              {{ contextDetailLoading ? '正在读取压缩配置…' : '暂无压缩详情（后端未返回）' }}
            </div>
            <template v-else>
              <div class="cc-ctx-panel__stat">
                <b>{{ contextPercentLabel }}</b>
                <span class="cc-ctx-panel__muted">{{ contextUsedLabel }} / {{ formatTokenCount(contextDetail.maxTokens) }}</span>
              </div>
              <div class="cc-ctx-bar">
                <div class="cc-ctx-bar__fill" :class="contextBarClass" :style="{ width: contextBarWidth }" />
              </div>
              <div class="cc-ctx-panel__row">{{ nextCompactLabel }}</div>

              <div v-if="contextAlert" class="cc-ctx-panel__alert">
                <div class="cc-ctx-panel__alert-title">⚠️ 自动压缩异常</div>
                <div v-if="contextDetail.circuitOpen">
                  已暂停自动压缩 · 约 {{ contextDetail.circuitRemainingSec }}s 后重试
                </div>
                <div v-else>连续失败 {{ contextDetail.consecutiveFailures }} 次</div>
                <div v-if="contextDetail.lastFailureReason" class="cc-ctx-panel__muted">
                  最近失败：{{ contextDetail.lastFailureReason }}
                  <template v-if="contextDetail.lastFailureAt">（{{ formatFailureTime(contextDetail.lastFailureAt) }}）</template>
                </div>
              </div>

              <div class="cc-ctx-panel__foot">
                <button
                  type="button"
                  class="cc-btn cc-btn--primary cc-ctx-panel__btn"
                  :disabled="contextDetail.compacting || compactionRunning"
                  @click="$emit('compact-now')"
                >{{ contextDetail.compacting || compactionRunning ? '正在整理…' : '立即整理上下文' }}</button>
                <span class="cc-ctx-panel__muted">
                  {{ contextDetail.compacting
                    ? (contextDetail.totalBatches > 0
                        ? `第 ${contextDetail.batch}/${contextDetail.totalBatches} 批 · 已用 ${contextDetail.elapsedSec}s`
                        : `已用 ${contextDetail.elapsedSec}s`)
                    : '手动触发会忽略阈值与冷却，立即压一次' }}
                </span>
              </div>
            </template>
          </div>
        </div>
        <span v-if="compactMode" class="cc-ctx-badge" :title="compactTip">⚡ 精简</span>
        <!-- 余额排在用量之前：它是「还能花多少」，属于前提；用量是「已经花了多少」。 -->
        <span v-if="(contextTokens || compactMode) && balance" class="cc-dot" />
        <span v-if="balance">余额 <b>{{ balance }}</b></span>
        <!--
          整会话真实用量：与「上下文」是两个口径，必须能分辨 —
          上下文的单位是「当前这一屏要送多少 token」，这里的单位是「这个会话历史累计烧了多少」。
          金额与 token 合成一段（消耗 ¥x · N tokens），缓存命中率单独放最后。
        -->
        <span v-if="hasUsage && (contextTokens || compactMode || balance)" class="cc-dot" />
        <span v-if="hasUsage" class="cc-composer__usage" :title="usageTitle">
          <!-- 金额段按需渲染：模型未配单价时后端拿不到 cost，宁可不显示也不能显示 ¥0 -->
          <template v-if="sessionCost">
            消耗 <b>{{ sessionCost }}</b>
            <span class="cc-usage-sep">·</span>
          </template>
          <b>{{ sessionTokens }}</b> tokens
        </span>
        <span v-if="hasUsage" class="cc-dot" />
        <span v-if="hasUsage" :title="usageTitle">缓存 <b>{{ sessionHitRate }}</b></span>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { openLightbox } from '../utils/lightbox'
/* 真实用量展示：与消息底部共用同一套格式化口径（金额 / 命中率 / token 缩写） */
import { costUnavailableReason, formatCost, formatHitRate, formatUsageTokens, isCostAvailable } from '../utils/tokenCalculator'
/* 压缩详情：面板里展示阈值 / 窗口上限 / 熔断与失败原因（父级拉取后传入） */
import type { CompactionDetail } from '../api/chat'

export interface Attachment {
  id: string
  name: string
  size?: string
  /** 图标（emoji 或后续替换为文件类型图标） */
  icon?: string
  /** 是否图片（图片附件渲染 48×48 缩略图并可点开大图，F14） */
  isImage?: boolean
  /** 图片缩略图地址（blob: / data: / http(s): 均可） */
  previewUrl?: string
}

/**
 * 整个会话的真实用量（来自后端 {@code llm_token_usage} 表，非前端估算）。
 *
 * <p>只声明展示用得到的字段：这里刻意不直接复用 api 层的完整 VO 类型，
 * 组件不该因为统计接口加字段而被动改动。</p>
 */
export interface SessionUsage {
  /** 有 usage 的请求次数（未返回 usage 的请求不计入） */
  requestCount?: number
  promptTokens?: number
  completionTokens?: number
  totalTokens: number
  cacheHitTokens?: number
  cacheMissTokens?: number
  reasoningTokens?: number
  /** 估算费用（元）；模型未配置单价时为 0，需配合 pricedRequestCount 判断是否显示 */
  costEstimate: number
  /**
   * 「有单价、可估算成本」的请求条数。
   * <p>为 0 表示会话里所有模型都没配单价 → 不显示金额，只显示 token 与缓存命中率。</p>
   */
  pricedRequestCount?: number
  /** 缓存命中率（0~1）；-1 表示 Provider 未返回缓存字段 */
  cacheHitRate: number
  /**
   * 计费模式：TOKEN / QUOTA（套餐次数制，如火山 Coding Plan）/ FREE（本地免费）。
   * <p>金额不可用时用它区分原因，避免把「套餐制本来就没有 token 单价」
   * 说成「未配置单价」而误导用户。</p>
   */
  pricingMode?: 'TOKEN' | 'QUOTA' | 'FREE'
}

const props = withDefaults(
  defineProps<{
    modelValue?: string
    model?: string
    attachments?: Attachment[]
    /** 任务运行中：显示停止按钮并禁用输入 */
    running?: boolean
    disabled?: boolean
    /**
     * 上下文压缩进行中（守卫压缩的 SSE 状态 / 异步压缩的轮询结果）。
     *
     * <p>为 true 时输入区展示「正在整理历史上下文…」状态条并锁定发送，
     * 直到压缩结束（避免用户在压缩中途继续发任务、和压缩并发改写同一段前缀）。</p>
     */
    compactionRunning?: boolean
    /** 压缩已耗时（秒）：后端/轮询给的绝对值，直接展示——不做前端累加 */
    compactionElapsed?: number
    /** 当前第几批（分批进度；0 = 无批次信息） */
    compactionBatch?: number
    /** 总批数（分批进度；0 = 无批次信息） */
    compactionTotal?: number
    /**
     * 提示词优化进行中：✨ 按钮换成旋转图标、整框 readonly、
     * 输入框上方出现「AI 正在优化…」状态条（含已等待秒数）。
     */
    optimizing?: boolean
    /** 优化已完成且草稿仍是优化结果：状态条右侧给「撤销」入口 */
    undoAvailable?: boolean
    contextTokens?: string
    /** 当前上下文 token 数值（面板里算百分比用；contextTokens 是格式化后的展示串） */
    contextTokensRaw?: number
    /** 后端压缩详情（阈值 / 熔断 / 最近失败原因），由父级拉取后传入 */
    contextDetail?: CompactionDetail | null
    /** 压缩详情加载中（面板里显示占位文案） */
    contextDetailLoading?: boolean
    balance?: string
    /** 上下文模式：full / compact（compact 时底部加「⚡ 精简」徽章并说明口径） */
    contextMode?: string
    /**
     * 整个会话的真实用量（成本 / 缓存命中率 / token）。
     *
     * <p>与 contextTokens 的区别：contextTokens 是「当前这一屏上下文有多大」
     * （2026-11-25 起由后端透传真实 prompt_tokens，压缩完成后会立刻变小），
     * 而本字段来自 {@code llm_token_usage} 表，是「这个会话一路聊下来一共烧了多少」的累计记账，
     * 含全部历史轮次与工具循环 —— 一个是「当前水位」，一个是「累计消耗」。</p>
     */
    usage?: SessionUsage
    placeholder?: string
    /** textarea 初始行数（空状态用 3，会话中默认 2） */
    rows?: number
  }>(),
  {
    modelValue: '',
    model: 'deepseek-v4-pro',
    attachments: () => [],
    running: false,
    disabled: false,
    compactionRunning: false,
    compactionElapsed: 0,
    compactionBatch: 0,
    compactionTotal: 0,
    optimizing: false,
    undoAvailable: false,
    contextTokens: '',
    contextTokensRaw: 0,
    contextDetail: null,
    contextDetailLoading: false,
    balance: '',
    contextMode: 'full',
    usage: undefined,
    placeholder: '描述你的需求，Enter 发送 / Shift+Enter 换行',
    rows: 2
  }
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string): void
  (e: 'send'): void
  (e: 'stop'): void
  (e: 'optimize'): void
  /** 还原为优化前的草稿（状态条上的「撤销」） */
  (e: 'undo-optimize'): void
  /** 上传新文件（打开系统文件选择框） */
  (e: 'attach'): void
  /** 从文件库挑已有文件（引用历史文件，不重复上传） */
  (e: 'attach-history'): void
  (e: 'select-model'): void
  (e: 'remove-attachment', id: string): void
  (e: 'paste', ev: ClipboardEvent): void
  /** 文件被拖进输入框：由父级决定上传策略（图片走资产通道、文档走 attachment 通道） */
  (e: 'drop-files', files: File[]): void
  /** 点开「上下文」面板：父级拉一次最新压缩详情 */
  (e: 'open-context-panel'): void
  /** 面板里的「立即整理上下文」：父级调用手动压缩接口 */
  (e: 'compact-now'): void
}>()

const textareaRef = ref<HTMLTextAreaElement | null>(null)
const attachEntry = ref<HTMLElement | null>(null)
const attachMenuOpen = ref(false)

/**
 * 拖拽文件进输入框 → 交给父级上传为附件（与「上传新文件」走同一条通道）。
 *
 * <p><b>为什么用「进入次数」而不是布尔值</b>：鼠标从一个子元素移到另一个子元素时，
 * 浏览器会先发 dragleave 再发 dragenter。只用布尔值的话遮罩会疯狂闪烁。</p>
 */
const dragOver = ref(false)
let dragDepth = 0

/** 只接管「文件」拖拽，其余（选中一段文字、页面内元素）一律放行 */
function isFileDrag(ev: DragEvent): boolean {
  const types = ev.dataTransfer?.types
  if (!types) return false
  return Array.from(types).includes('Files')
}

function onDragEnter(ev: DragEvent) {
  if (!isFileDrag(ev)) return
  dragDepth += 1
  dragOver.value = true
}

function onDragOver(ev: DragEvent) {
  if (!isFileDrag(ev)) return
  // 必须持续 preventDefault：否则浏览器不把这里当成有效放置区，drop 事件根本不会来
  ev.preventDefault()
  if (ev.dataTransfer) ev.dataTransfer.dropEffect = 'copy'
}

function onDragLeave() {
  // 注意：这里不能再判断 isFileDrag —— dragleave 触发时 dataTransfer.types 可能已被清空，
  // 判断会得到 false 导致计数永不归零、遮罩卡住不消失
  dragDepth = Math.max(0, dragDepth - 1)
  if (dragDepth === 0) dragOver.value = false
}

function onDrop(ev: DragEvent) {
  dragDepth = 0
  dragOver.value = false
  const files = Array.from(ev.dataTransfer?.files ?? [])
  if (files.length) emit('drop-files', files)
}

/** 附件菜单两项分发：收起菜单再抛给父级（父级负责开文件框 / 开历史文件弹窗） */
function onMenuPick(kind: 'upload' | 'history') {
  attachMenuOpen.value = false
  if (kind === 'upload') emit('attach')
  else emit('attach-history')
}

/**
 * 点开图片附件的缩略图 → 全站灯箱（F14）。
 *
 * 只把**图片类**附件收进灯箱列表，这样在聊天里附了 2 张图 + 1 个 PDF 时，
 * 左右切换不会切到没有缩略图的文档上。
 */
function previewAttachment(att: Attachment) {
  const images = props.attachments
    .filter(a => a.isImage && a.previewUrl)
    .map(a => ({ src: a.previewUrl as string, name: a.name }))
  const start = props.attachments.filter(a => a.isImage && a.previewUrl).findIndex(a => a.id === att.id)
  openLightbox(images, start < 0 ? 0 : start)
}

/** 点面板外部 / 按 ESC 收起附件菜单 */
function onDocClick(ev: MouseEvent) {
  const target = ev.target as Node | null
  if (attachMenuOpen.value) {
    if (!(attachEntry.value && target && attachEntry.value.contains(target))) {
      attachMenuOpen.value = false
    }
  }
  if (contextPanelOpen.value) {
    if (!(contextEntry.value && target && contextEntry.value.contains(target))) {
      contextPanelOpen.value = false
    }
  }
}
function onDocKeydown(ev: KeyboardEvent) {
  if (ev.key === 'Escape') {
    attachMenuOpen.value = false
    contextPanelOpen.value = false
  }
}
onMounted(() => {
  document.addEventListener('click', onDocClick)
  document.addEventListener('keydown', onDocKeydown)
})
onBeforeUnmount(() => {
  document.removeEventListener('click', onDocClick)
  document.removeEventListener('keydown', onDocKeydown)
  stopOptimizeTimer()
})

const canSend = computed(() => {
  if (props.running || props.disabled || props.compactionRunning) return false
  // 优化中禁止发送：此刻草稿马上会被回填，发出去的就是将被替换的旧文案
  if (props.optimizing) return false
  return props.modelValue.trim().length > 0 || props.attachments.length > 0
})

/**
 * 优化已等待秒数。
 *
 * <p>优化是一次同步等待 LLM 返回（后端 15s 超时、前端 30s 兜底），
 * 只转个圈用户没法判断「在跑」还是「卡死」。这里每秒 +1 打出量化进度，
 * 一般 3~10 秒就会出结果。</p>
 */
const optimizeElapsed = ref(0)
let optimizeTimer: ReturnType<typeof setInterval> | undefined

function stopOptimizeTimer() {
  if (optimizeTimer !== undefined) {
    clearInterval(optimizeTimer)
    optimizeTimer = undefined
  }
}

watch(
  () => props.optimizing,
  active => {
    stopOptimizeTimer()
    optimizeElapsed.value = 0
    if (!active) return
    optimizeTimer = setInterval(() => {
      // 到 60s 停止累加：此时前端兜底超时早已触发，继续跳数字只会让人以为彻底卡住
      if (optimizeElapsed.value >= 60) {
        stopOptimizeTimer()
        return
      }
      optimizeElapsed.value += 1
    }, 1000)
  },
  { immediate: true }
)

const compactMode = computed(() => props.contextMode === 'compact')

const contextTitle = computed(() =>
  compactMode.value
    ? '当前上下文大小（后端口径）：system + 压缩摘要 + 水位线之后的全部消息 + tools 定义，与模型窗口上限同口径；精简模式下历史轮次的思考不参与计算。带 ~ 前缀表示压缩后尚未发新请求的即时估算'
    : '当前上下文大小（后端口径）：最近一次请求的真实 prompt_tokens（含 tools 定义），与模型窗口上限同口径，压缩完成后会立刻变小。带 ~ 前缀表示压缩后尚未发新请求的即时估算'
)

const compactTip = '精简模式：历史轮次的思考过程已移除、工具调用只保留摘要，节省上下文'

/* ============================ 上下文用量面板 ============================ */

const contextEntry = ref<HTMLElement | null>(null)
const contextPanelOpen = ref(false)

/** 打开/收起面板；每次打开都向父级要一次最新详情（阈值与失败状态可能已变） */
function toggleContextPanel() {
  contextPanelOpen.value = !contextPanelOpen.value
  if (contextPanelOpen.value) emit('open-context-panel')
}

/** 自动压缩异常：连续失败 > 0 或熔断中 → 「上下文」变红 + 面板告警 */
const contextAlert = computed(() => {
  const d = props.contextDetail
  return !!d && (d.circuitOpen || d.consecutiveFailures > 0)
})

const contextPercent = computed(() => {
  const max = props.contextDetail?.maxTokens || 0
  const used = props.contextTokensRaw || 0
  if (max <= 0 || used <= 0) return 0
  return Math.min(100, (used / max) * 100)
})
const contextPercentLabel = computed(() => `${contextPercent.value.toFixed(1)}%`)
const contextUsedLabel = computed(() => formatTokenCount(props.contextTokensRaw || 0))
const contextBarWidth = computed(() => `${Math.max(2, contextPercent.value)}%`)
const contextBarClass = computed(() => {
  const d = props.contextDetail
  if (!d) return ''
  const ratio = contextPercent.value / 100
  if (ratio >= d.dropThreshold) return 'is-danger'
  if (ratio >= d.compactThreshold) return 'is-warn'
  return ''
})

const nextCompactLabel = computed(() => {
  const d = props.contextDetail
  const used = props.contextTokensRaw || 0
  if (!d || d.maxTokens <= 0) return '—'
  const triggerAt = Math.floor(d.maxTokens * d.compactThreshold)
  if (used >= triggerAt) {
    return `已越过自动压缩阈值（${formatTokenCount(triggerAt)}），下次请求会触发整理`
  }
  return `距自动压缩还差 ${formatTokenCount(triggerAt - used)}（阈值 ${Math.round(d.compactThreshold * 100)}% = ${formatTokenCount(triggerAt)}）`
})

/** token 数缩写（与 App.vue 的 formatTokens 同口径） */
function formatTokenCount(count: number): string {
  if (count >= 1_000_000) return `${(count / 1_000_000).toFixed(1)}M`
  if (count >= 1000) return `${(count / 1000).toFixed(1)}K`
  return String(count)
}

function formatFailureTime(ts: number): string {
  try {
    return new Date(ts).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
  } catch {
    return ''
  }
}

/* ============================ 整会话真实用量 ============================ */

/** 有数据才显示（0 token 时不渲染「¥0 · 缓存 — · 0 tokens」这种噪音） */
const hasUsage = computed(() => !!props.usage && (props.usage.totalTokens > 0 || props.usage.costEstimate > 0))

/**
 * 会话金额是否可用。
 *
 * <p>与消息级判定同源：后端只为配过单价的模型算钱，没配时 cost 是 NULL。
 * 此时不渲染金额段（只留 token 与缓存命中率），避免「¥0」被读成「免费」。</p>
 */
const sessionCostAvailable = computed(() => {
  const u = props.usage
  if (!u) return false
  return isCostAvailable(u.pricedRequestCount, u.costEstimate)
})
const sessionCost = computed(() =>
  sessionCostAvailable.value ? formatCost(props.usage?.costEstimate) : ''
)
const sessionHitRate = computed(() => formatHitRate(props.usage?.cacheHitRate))
const sessionTokens = computed(() => formatUsageTokens(props.usage?.totalTokens))

/*
  金额不可用时的原因说明统一走 utils/tokenCalculator 的 costUnavailableReason：
  套餐制 / 本地免费 / 未配单价是三种不同原因，文案只保留一份，避免各页面各说一套。
 */

/** 悬停说明：把「会话累计」的构成讲清楚，并声明是估算而非账单 */
const usageTitle = computed(() => {
  const u = props.usage
  if (!u) return ''
  const parts = [
    sessionCostAvailable.value
      ? `本会话累计估算费用 ${formatCost(u.costEstimate)}（按单价表估算，非账单）`
      : `本会话费用未估算：${costUnavailableReason(u.pricingMode, '所用模型')}`,
    `输入 ${formatUsageTokens(u.promptTokens || 0)} tokens（缓存命中 ${formatUsageTokens(u.cacheHitTokens || 0)} / 未命中 ${formatUsageTokens(u.cacheMissTokens || 0)}）`,
    `输出 ${formatUsageTokens(u.completionTokens || 0)} tokens（含思考链 ${formatUsageTokens(u.reasoningTokens || 0)}）`,
    `缓存命中率 ${formatHitRate(u.cacheHitRate)}`
  ]
  if (u.requestCount) {
    parts.push(`共 ${u.requestCount} 次模型请求计入成本统计（未返回 usage 的请求不计入）`)
  }
  parts.push('完整明细见「成本看板」页面')
  return parts.join('\n')
})

/**
 * 运行中给出明确原因，避免用户以为输入框坏了。
 * 要追加要求走运行状态栏里的「💡 补充需求」（走后端 /deepseek/supplement 注入下一轮迭代）。
 */
const effectivePlaceholder = computed(() => {
  if (props.running) return '当前会话正在执行任务：如需追加要求点上方「💡 补充需求」，或先停止生成'
  if (props.compactionRunning) return '正在整理历史上下文，完成后自动解锁…'
  if (props.disabled) return '当前不可输入'
  if (props.optimizing) return 'AI 正在优化提示词，完成后会自动回填…'
  return props.placeholder
})

function onInput(e: Event) {
  emit('update:modelValue', (e.target as HTMLTextAreaElement).value)
  autoResize()
}

/** Enter 发送；Shift+Enter 换行由 textarea 默认行为处理 */
function onEnter() {
  if (!canSend.value) return
  onSend()
}

function onSend() {
  if (!canSend.value) return
  emit('send')
}

/**
 * 高度自适应（上限 200px，min-height 由 CSS 控制）。
 *
 * <p>必须先置 auto 再读 scrollHeight：否则读到的还是上一次写死的高度，
 * 内容变短时永远降不下来。</p>
 */
function autoResize() {
  const el = textareaRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, 200)}px`
}

/*
  ⚠️ 必须在 DOM 更新后重算，不能用默认的 flush: 'pre'（2026-11-16 修复「输入框异常变高」）。

  <p><b>症状</b>：发送消息后输入框一直停在最高（200px），要再敲一个字才恢复正常。</p>
  <p><b>根因</b>：`watch(() => props.modelValue)` 默认 flush='pre'，回调在 <b>DOM 更新之前</b>
  执行。发送时 ChatView 先 `emit('send')` 再 `draft.value = ''`，watch 立刻跑 autoResize，
  此刻 textarea 的 DOM value 还是刚才那段长文本（可能十几行），于是
  `el.style.height = min(scrollHeight, 200) = 200px` 被写死。紧接着 DOM 被清空，
  但 autoResize 已经跑完了，没人再纠正 → 输入框保持 200px 高，直到下一次 @input。</p>
  <p>改用 flush:'post'（DOM 更新后执行），此时 scrollHeight 反映的是新内容高度。
  nextTick 之外的额外保险：即便 post 时机下 DOM 仍未落定，读到的也是清空后的值。</p>
 */
watch(
  () => props.modelValue,
  () => {
    // flush:'post' 已保证 DOM 更新完毕；这里再套 nextTick 兜住「同一 tick 内多次改值」的极端情况
    void nextTick(autoResize)
  },
  { flush: 'post' }
)

/* 初始挂载时也按真实内容算一次：组件可能在有初始草稿的情况下被创建（如切回带草稿的会话） */
onMounted(() => autoResize())

/*
  rows 变化时重算：空态用 rows=3、会话中用 rows=2，两处是不同组件实例，
  但切换会话导致 props.rows 变化时（如空态↔非空态复用实例）高度也要跟着调整。
 */
watch(() => props.rows, () => void nextTick(autoResize))


defineExpose({ focus: () => textareaRef.value?.focus() })
</script>
