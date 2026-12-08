<!--
  对话轮次大纲（快速跳转）
  ----------------------------------------------------------------------------
  聊天页右侧的「轮次导航」，两种形态：
    · 收起 —— 右侧居中的一条刻度轨：每个刻度 = 一轮用户提问，当前轮蓝色加长；
    · 展开 —— 贴刻度轨左侧的浮层卡片：列出各轮提问标题，点击跳到对应消息。

  为什么从圆形按钮改成刻度轨：
    改之前收起态是一个 34px 的圆形按钮，常驻压在正文右侧最舒服的位置上 ——
    长会话里既挡字，又要「先点开、再找、再点」三步才能跳。刻度轨只有 10px 宽，
    每条刻度本身就能直接点，遮挡面积小一个量级；顺带把「本会话有多少轮、
    你现在看到第几轮」变成一眼可见的信息（对应参考稿的右侧目录样式）。

  交互：
    · 悬停刻度轨 140ms → 自动展开卡片；指针离开「轨道 + 卡片」220ms → 自动收起；
    · 轨道顶部图钉按钮可把卡片钉住（触控板拖动、键盘操作等不方便悬停的场合）；
    · Esc 或再次点图钉收起；卡片内点条目跳转后保持展开，方便连续跳几处。

  窗口化（会话轮数很多时）：
    浮层默认只渲染最近 10 轮，列表初始停在最新一条；往上滚到顶（或点
    「上方还有 N 轮」）再往前放 10 轮，并保持当前滚动位置不跳。
    200 轮的会话不会一次往浮层里塞 200 个 DOM 节点。
    刻度轨则固定只取最近 10 轮：轨高恒定，会话再长也不会拖成一条贯穿屏幕的长线。

  定位与遮挡（改动时必须保持）：
    1) 本组件挂在 .cc-stream-wrap 内，它带 position: relative —— 所以这里的
       right 是相对「聊天列」而不是整个 .cc-chat。工作区（.cc-ws）展开时，
       这个浮层不会跑到工作区上面去；
    2) z-index 24：高于「回到最新」按钮（3），低于抽屉遮罩（.cc-mask，60），
       不会被抽屉/弹窗盖住，也不会盖住它们；
    3) 代码视角下聊天列只有约 400px（.cc-chat.is-panel），卡片同步收窄到 232px，
       否则一展开就把正文整块盖掉；
    4) 根容器 pointer-events: none —— 浮层区域之外不拦截正文的点击与选中，
       只有轨道、卡片自身可交互。

  数据来源：父级传入的全量已加载消息，本组件只筛 role=user。
    - 上下文注入块（inject_*）、桌面截图注入（desktop_inject）、补充需求回显
      （supplement_inject）已在 chat-mapper 层过滤，不会出现在这里；
    - 只有附件没有文字的用户消息用占位标题，避免大纲里出现一排空白行。

  跳转动作由父级实现（需要先展开渲染窗口、再滚动、再高亮），本组件只 emit(id)，
  不直接操作聊天区 DOM —— 窗口化与贴底逻辑都在父级，跨组件操作会和它们打架。
-->
<template>
  <div
    v-if="turns.length"
    class="cc-outline"
    :class="{ 'is-open': open, 'is-pinned': pinned }"
    @mouseenter="onEnter"
    @mouseleave="onLeave"
    @keydown.esc="pinned = false"
  >
    <!-- 展开态：轮次列表卡片（在刻度轨左侧，不覆盖刻度轨本身） -->
    <Transition name="cc-outline-pop">
      <div v-if="open" class="cc-outline__panel">
        <div ref="listRef" class="cc-outline__list" @scroll.passive="onListScroll">
          <button
            v-if="earlierCount > 0"
            type="button"
            class="cc-outline__more"
            :title="`上方还有 ${earlierCount} 轮更早的提问，点击或继续上滑加载`"
            @click="loadEarlier"
          >
            上方还有 {{ earlierCount }} 轮
          </button>
          <button
            v-for="turn in visibleTurns"
            :key="turn.id"
            type="button"
            class="cc-outline__item"
            :class="{ 'is-active': turn.id === activeId }"
            :title="`第 ${turn.no} 轮 · ${turn.full}`"
            @click="emit('jump', turn.id)"
          >
            {{ turn.label }}
          </button>
        </div>
        <!--
          底部进度线：当前浏览位置在整段会话里的比例（对齐参考稿的底部蓝线）。
          列表本身没几行、根本滚不动时不画 —— 满宽的一条蓝线只会被当成装饰或下边框。
        -->
        <div v-show="scrollable" class="cc-outline__progress" aria-hidden="true">
          <span :style="{ width: `${progressWidth}%` }" />
        </div>
      </div>
    </Transition>

    <!-- 收起态：右侧刻度轨（顶部图钉 = 显式展开入口） -->
    <div class="cc-outline__rail" role="navigation" aria-label="对话轮次导航">
      <button
        type="button"
        class="cc-outline__pin"
        :title="pinned ? '收起对话大纲' : '展开对话大纲（悬停刻度亦可）'"
        :aria-label="pinned ? '收起对话大纲' : '展开对话大纲'"
        :aria-expanded="open"
        @click="pinned = !pinned"
      >
        <svg
          class="cc-outline__pin-icon"
          :style="{ transform: pinned ? 'rotate(180deg)' : 'none' }"
          viewBox="0 0 16 16"
          aria-hidden="true"
        >
          <path
            d="M10 4l-4 4 4 4"
            fill="none"
            stroke="currentColor"
            stroke-width="1.6"
            stroke-linecap="round"
            stroke-linejoin="round"
          />
        </svg>
      </button>
      <button
        v-for="turn in railTurns"
        :key="`rail-${turn.id}`"
        type="button"
        class="cc-outline__tick"
        :class="{ 'is-active': turn.id === activeId }"
        :title="`第 ${turn.no} 轮 · ${turn.full}`"
        :aria-label="`跳到第 ${turn.no} 轮：${turn.full}`"
        :aria-current="turn.id === activeId ? 'true' : undefined"
        @click="emit('jump', turn.id)"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import type { ChatMessageModel } from './ChatMessage.vue'

const props = defineProps<{
  /** 全量已加载消息（父级的 props.messages） */
  messages: ChatMessageModel[]
  /** 当前视口对应的消息 id：用于高亮「你正在看哪一轮」 */
  activeId?: string | null
}>()

const emit = defineEmits<{ jump: [id: string] }>()

/** 刻度轨固定展示最近多少轮：轨高恒定，会话再长也不会拖成一条长线 */
const RAIL_MAX = 10
/** 浮层一次加载多少轮（首屏与「再往前一屏」用的是同一个步长） */
const PAGE = 10
/** 悬停展开延迟：给「鼠标只是划过右边缘」留出反悔时间（180ms 左右才展开，误触率明显低于 140ms） */
const HOVER_DELAY = 180
/** 离开后收起延迟：指针从轨道移到卡片时会短暂离开轨道，太快收起会闪 */
const LEAVE_DELAY = 220

/** 钉住展开（显式点击图钉）；悬停展开是临时的，两者任一成立即可见 */
const pinned = ref(false)
const hovered = ref(false)
const open = computed(() => pinned.value || hovered.value)

const listRef = ref<HTMLElement | null>(null)
/** 浮层窗口大小（渲染最近多少轮），见文件头「窗口化」 */
const limit = ref(PAGE)
/** 列表滚动比例 0~100，驱动底部进度线 */
const progress = ref(100)
/** 列表是否真的能滚（内容比视口高）：滚不动就没必要显示进度线 */
const scrollable = ref(false)

interface TurnItem {
  id: string
  /** 轮次序号（从 1 开始，只数用户消息） */
  no: number
  /** 列表内展示的短标题 */
  label: string
  /** 悬停显示的原标题（未截断） */
  full: string
}

const turns = computed<TurnItem[]>(() => {
  const list = props.messages ?? []
  const result: TurnItem[] = []
  let no = 0
  for (const msg of list) {
    if (msg.role !== 'user') continue
    no += 1
    const summary = summarize(msg)
    result.push({ id: msg.id, no, label: summary.label, full: summary.full })
  }
  return result
})

/** 浮层里渲染的那一段（尾部窗口 + 上滑扩容） */
const visibleTurns = computed(() => {
  const all = turns.value
  return all.slice(Math.max(0, all.length - limit.value))
})

/** 刻度轨：固定最近 RAIL_MAX 轮，不随窗口扩容增长 */
const railTurns = computed(() => turns.value.slice(-RAIL_MAX))

/** 还有多少轮比当前窗口更早（决定是否显示「上方还有 N 轮」） */
const earlierCount = computed(() => Math.max(0, turns.value.length - visibleTurns.value.length))

/**
 * 底部进度线宽度：留 8% 起步，避免退到「只剩一个小点」时看不见。
 * 列表不可滚动（内容比视口短）时进度恒为 100，线是满的 —— 表示「已经到底」。
 */
const progressWidth = computed(() => 8 + (progress.value / 100) * 92)

/**
 * 从用户消息里提取「可读标题」。
 *
 * <p>用户消息是纯文本（含换行与 markdown 标记），直接截断会带出一堆 `#`、`**`、
 * 代码块围栏与链接地址。先去掉这些结构再压成单行，标题才像标题。</p>
 */
function summarize(msg: ChatMessageModel): { label: string; full: string } {
  const raw = (msg.content || '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/`([^`]*)`/g, '$1')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/[#>*_~\-]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()

  if (raw) {
    return {
      label: raw.length > 32 ? `${raw.slice(0, 32)}…` : raw,
      full: raw
    }
  }

  const assets = msg.fileAssets ?? []
  if (assets.some(asset => asset.kind === 'image')) {
    return { label: '[图片]', full: '[图片]' }
  }
  if (assets.length) {
    return {
      label: '[文件]',
      full: assets.map(asset => asset.displayName || asset.filename).join('、')
    }
  }
  return { label: '（空消息）', full: '（空消息）' }
}

/** 悬停 / 离开的定时器（组件卸载时要清，否则定时器会在已销毁的组件上改状态） */
let enterTimer: ReturnType<typeof setTimeout> | null = null
let leaveTimer: ReturnType<typeof setTimeout> | null = null

function clearEnter() {
  if (enterTimer) {
    clearTimeout(enterTimer)
    enterTimer = null
  }
}

function clearLeave() {
  if (leaveTimer) {
    clearTimeout(leaveTimer)
    leaveTimer = null
  }
}

function onEnter() {
  clearLeave()
  if (open.value) return
  enterTimer = setTimeout(() => {
    hovered.value = true
    enterTimer = null
  }, HOVER_DELAY)
}

function onLeave() {
  clearEnter()
  if (pinned.value) return
  leaveTimer = setTimeout(() => {
    hovered.value = false
    leaveTimer = null
  }, LEAVE_DELAY)
}

onBeforeUnmount(() => {
  clearEnter()
  clearLeave()
})

/** 同步底部进度线（列表不可滚动时直接满格） */
function syncProgress() {
  const box = listRef.value
  if (!box) return
  const max = box.scrollHeight - box.clientHeight
  scrollable.value = max > 0
  progress.value = max <= 0 ? 100 : Math.round((box.scrollTop / max) * 100)
}

/** 加载更早的一屏，并把滚动位置钉在用户正在看的那一条上（否则会瞬间跳到新内容中间） */
async function loadEarlier() {
  if (earlierCount.value <= 0) return
  const box = listRef.value
  const prevHeight = box?.scrollHeight ?? 0
  const prevTop = box?.scrollTop ?? 0
  limit.value += PAGE
  await nextTick()
  if (box) box.scrollTop = prevTop + (box.scrollHeight - prevHeight)
  syncProgress()
}

function onListScroll() {
  syncProgress()
  const box = listRef.value
  if (!box) return
  // 滚到顶就继续往前放一屏；loadEarlier 内部会把滚动位置顶住，不会来回抖
  if (box.scrollTop <= 2 && earlierCount.value > 0) void loadEarlier()
}

/**
 * 把「当前正在看的那一轮」滚进列表视野；没有命中时停在最新一条。
 *
 * <p>用 offsetTop 手算而不是 scrollIntoView：后者会滚动所有可滚动祖先，
 * 把聊天区本身也带走，导致刚跳过去的位置又被这段逻辑拉开。</p>
 */
async function revealActive() {
  await nextTick()
  const box = listRef.value
  if (!box) return
  const el = box.querySelector<HTMLElement>('.cc-outline__item.is-active')
  if (!el) {
    box.scrollTop = box.scrollHeight
    syncProgress()
    return
  }
  const top = el.offsetTop
  const bottom = top + el.offsetHeight
  if (top < box.scrollTop) {
    box.scrollTop = top
  } else if (bottom > box.scrollTop + box.clientHeight) {
    box.scrollTop = bottom - box.clientHeight
  }
  syncProgress()
}

/** 展开或切换会话后，把当前那一轮露出来 */
watch(
  () => [open.value, props.activeId] as const,
  async () => {
    if (!open.value) return
    await revealActive()
  },
  { immediate: true }
)

/**
 * 当前看的那一轮可能比窗口更早（例如点了轨道最上面那条，或从消息流滚回历史）：
 * 把窗口扩到能包住它，否则列表里根本没有这一条，高亮也就无从谈起。
 */
watch(
  () => props.activeId,
  id => {
    if (!id) return
    const all = turns.value
    const idx = all.findIndex(turn => turn.id === id)
    if (idx < 0) return
    if (idx < all.length - limit.value) limit.value = all.length - idx
  }
)

/** 会话内容回缩（切到更短的会话）：窗口复位，避免沿用上个会话的展开深度 */
watch(
  () => turns.value.length,
  total => {
    if (total < limit.value) limit.value = PAGE
  }
)
</script>

<style scoped>
/*
 * 定位基准是 .cc-stream-wrap（父级，position: relative）：
 * right 相对「聊天列」右边缘，工作区展开时不会压到工作区上。
 */
.cc-outline {
  position: absolute;
  top: 50%;
  right: 10px;
  z-index: 24;
  display: flex;
  align-items: center;
  gap: 8px;
  max-width: calc(100% - 20px);
  transform: translateY(-50%);
  /* 外层不拦截正文：只有轨道与卡片自身可交互 */
  pointer-events: none;
}

.cc-outline > * {
  pointer-events: auto;
}

/* ---------------- 刻度轨（收起态） ---------------- */
.cc-outline__rail {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 5px;
  padding: 6px 5px;
  border-radius: var(--r-full);
  transition: background var(--dur-2) var(--ease-out), box-shadow var(--dur-2) var(--ease-out);
}

/* 悬停/钉住时给轨道垫一层极淡的底色，告诉用户「这一列是一个整体控件」 */
.cc-outline:hover .cc-outline__rail,
.cc-outline.is-pinned .cc-outline__rail {
  background: color-mix(in srgb, var(--card) 76%, transparent);
  box-shadow: var(--shadow-sm);
}

.cc-outline__tick {
  position: relative;
  width: 9px;
  height: 2px;
  padding: 0;
  border: none;
  border-radius: var(--r-full);
  background: var(--text-4);
  opacity: 0.55;
  cursor: pointer;
  transition: width var(--dur-2) var(--ease-out), background var(--dur-1),
    opacity var(--dur-2) var(--ease-out);
}

/*
 * 刻度只有 9×2，点击热区必须靠伪元素撑开，否则几乎点不中。
 * 横向只扩 6px：再往左就把正文右边缘的选词区域盖住了（在 400px 的代码视角聊天列里
 * 那点宽度很宝贵），右侧贴着滚动条，扩不出问题。
 */
.cc-outline__tick::after {
  content: '';
  position: absolute;
  inset: -4px -6px;
}

.cc-outline__tick:hover {
  width: 14px;
  background: var(--text-2);
  opacity: 1;
}

.cc-outline__tick.is-active {
  width: 17px;
  background: var(--accent);
  opacity: 1;
}

.cc-outline__pin {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 18px;
  height: 18px;
  margin-bottom: 1px;
  padding: 0;
  border: none;
  border-radius: var(--r-xs);
  background: transparent;
  color: var(--text-4);
  /*
   * 静止态完全隐藏：参考稿的收起态只有一列刻度线，多一个图标就不再是那条线了。
   * 用户悬停轨道时本就会自动展开卡片，图钉只负责「钉住」，跟着 hover 出现即可；
   * :focus-within 保证键盘 Tab 到刻度时也能看见它。
   */
  opacity: 0;
  cursor: pointer;
  transition: opacity var(--dur-2) var(--ease-out), color var(--dur-1),
    background var(--dur-2);
}

.cc-outline:hover .cc-outline__pin,
.cc-outline:focus-within .cc-outline__pin,
.cc-outline.is-pinned .cc-outline__pin {
  opacity: 0.9;
}

.cc-outline__pin:hover {
  color: var(--accent);
  background: var(--accent-lt);
}

.cc-outline__pin svg {
  width: 12px;
  height: 12px;
  transition: transform var(--dur-2) var(--ease-out);
}

/* ---------------- 浮层卡片（展开态） ---------------- */
.cc-outline__panel {
  flex: 0 1 288px;
  display: flex;
  flex-direction: column;
  width: 288px;
  min-width: 0;
  max-width: 100%;
  max-height: min(58vh, 380px);
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  background: var(--card);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}

.cc-outline__list {
  display: flex;
  flex-direction: column;
  gap: 1px;
  overflow-y: auto;
  /* 滚到边界时不再把滚动接力给聊天区（否则列表到底会连带正文一起跳） */
  overscroll-behavior: contain;
  padding: 6px;
  scrollbar-width: thin;
}

.cc-outline__item {
  width: 100%;
  padding: 6px 10px;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-2);
  font-size: var(--fs-sm);
  line-height: 1.4;
  /* 参考稿里条目文字右对齐：标题贴着右侧刻度轨，与正文形成明显分栏 */
  text-align: right;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
  transition: background var(--dur-2), color var(--dur-2);
}

.cc-outline__item:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-outline__item.is-active {
  background: var(--accent-lt);
  color: var(--accent);
}

.cc-outline__more {
  width: 100%;
  padding: 5px 10px;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-4);
  font-size: var(--fs-xs);
  text-align: center;
  cursor: pointer;
  transition: background var(--dur-2), color var(--dur-2);
}

.cc-outline__more:hover {
  background: var(--card-2);
  color: var(--text-2);
}

.cc-outline__progress {
  flex: none;
  height: 2px;
  background: transparent;
}

.cc-outline__progress > span {
  display: block;
  height: 100%;
  border-radius: var(--r-full);
  background: var(--accent);
  transition: width var(--dur-3) var(--ease-out);
}

/* 卡片从右侧滑入 8px：方向与「从刻度轨展开」的空间关系一致 */
.cc-outline-pop-enter-active,
.cc-outline-pop-leave-active {
  transition: opacity var(--dur-2) var(--ease-out), transform var(--dur-2) var(--ease-out);
}

.cc-outline-pop-enter-from,
.cc-outline-pop-leave-to {
  opacity: 0;
  transform: translateX(8px);
}

/* ---------------- 代码视角适配 ---------------- */
/*
 * .cc-chat.is-panel 下聊天列只有约 400px（--ide-chat-w 默认 400，可拖到更窄），
 * 288px 的卡片会把正文整块盖掉：同步收窄到 232px，并贴住右边缘。
 */
:global(.cc-chat.is-panel) .cc-outline {
  right: 6px;
}

:global(.cc-chat.is-panel) .cc-outline__panel {
  flex-basis: 232px;
  width: 232px;
}

/* 窄屏下收起：面板会压住正文与输入区，收益低于干扰 */
@media (max-width: 900px) {
  .cc-outline {
    display: none;
  }
}
</style>
