<!--
  对话轮次大纲（快速跳转）
  ----------------------------------------------------------------------------
  聊天页右侧浮动导航：按顺序列出本会话的每一条用户提问，点击跳到对应消息。

  为什么需要：
    长会话（几十上百轮）回看某一轮只能狂滚；而消息列表做了尾部窗口化
    （默认只渲染最近 60 条，更早的要逐段展开，见 utils/virtual-list），
    越往后翻找成本越高。

  数据来源：父级传入的全量已加载消息，本组件只筛 role=user。
    - 上下文注入块（inject_*）、桌面截图注入（desktop_inject）、补充需求回显
      （supplement_inject）已在 chat-mapper 层过滤，不会出现在这里；
    - 只有附件没有文字的用户消息用占位标题，避免大纲里出现一排空白行。

  跳转动作由父级实现（需要先展开渲染窗口、再滚动、再高亮），本组件只 emit(id)，
  不直接操作聊天区 DOM —— 窗口化与贴底逻辑都在父级，跨组件操作会和它们打架。
-->
<template>
  <div class="cc-outline" :class="{ 'is-open': open }">
    <button
      class="cc-outline__toggle"
      :title="open ? '收起对话大纲' : `对话大纲（${turns.length} 轮）`"
      :aria-label="open ? '收起对话大纲' : '展开对话大纲'"
      :aria-expanded="open"
      @click="open = !open"
    >
      <svg v-if="!open" class="cc-outline__icon" viewBox="0 0 16 16" aria-hidden="true">
        <path
          d="M3 4h10M3 8h10M3 12h10"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linecap="round"
        />
      </svg>
      <svg v-else class="cc-outline__icon" viewBox="0 0 16 16" aria-hidden="true">
        <path
          d="M4 4l8 8M12 4l-8 8"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linecap="round"
        />
      </svg>
      <span v-if="!open && turns.length" class="cc-outline__badge">{{ turns.length }}</span>
    </button>

    <div v-if="open" class="cc-outline__panel">
      <div class="cc-outline__head">
        <span class="cc-outline__title">对话轮次 · {{ turns.length }}</span>
      </div>
      <div v-if="!turns.length" class="cc-outline__empty">本会话还没有提问</div>
      <div v-else ref="listRef" class="cc-outline__list">
        <button
          v-for="turn in turns"
          :key="turn.id"
          class="cc-outline__item"
          :class="{ 'is-active': turn.id === activeId }"
          :title="turn.full"
          @click="emit('jump', turn.id)"
        >
          <span class="cc-outline__idx">{{ turn.no }}</span>
          <span class="cc-outline__text">{{ turn.label }}</span>
        </button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import type { ChatMessageModel } from './ChatMessage.vue'

const props = defineProps<{
  /** 全量已加载消息（父级的 props.messages） */
  messages: ChatMessageModel[]
  /** 当前视口对应的消息 id：用于高亮「你正在看哪一轮」 */
  activeId?: string | null
}>()

const emit = defineEmits<{ jump: [id: string] }>()

/** 折叠态默认收起：常驻展开会长期遮挡正文右侧 */
const open = ref(false)
const listRef = ref<HTMLElement | null>(null)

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

/**
 * 展开或切换会话后，把「当前正在看的那一轮」滚进列表视野。
 *
 * <p>用 offsetTop 手算而不是 scrollIntoView：后者会滚动所有可滚动祖先，
 * 把聊天区本身也带走，导致刚跳过去的位置又被这段逻辑拉开。</p>
 */
watch(
  () => [open.value, props.activeId] as const,
  async () => {
    if (!open.value || !props.activeId) return
    await nextTick()
    const box = listRef.value
    if (!box) return
    const el = box.querySelector<HTMLElement>('.cc-outline__item.is-active')
    if (!el) return
    const top = el.offsetTop
    const bottom = top + el.offsetHeight
    if (top < box.scrollTop) {
      box.scrollTop = top
    } else if (bottom > box.scrollTop + box.clientHeight) {
      box.scrollTop = bottom - box.clientHeight
    }
  },
  { immediate: true }
)
</script>

<style scoped>
.cc-outline {
  position: absolute;
  top: 64px;
  right: 12px;
  z-index: 24;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 8px;
  /* 外层不拦截正文点击：只有按钮与面板本身可交互 */
  pointer-events: none;
}

.cc-outline > * {
  pointer-events: auto;
}

.cc-outline__toggle {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  border: 1px solid var(--border);
  border-radius: 50%;
  background: var(--card);
  color: var(--text-2);
  cursor: pointer;
  box-shadow: var(--shadow-sm);
  transition: color 0.15s, border-color 0.15s;
}

.cc-outline__toggle:hover {
  color: var(--text-1);
  border-color: var(--accent);
}

.cc-outline__icon {
  width: 16px;
  height: 16px;
}

.cc-outline__badge {
  position: absolute;
  top: -4px;
  right: -4px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 8px;
  background: var(--accent);
  color: #fff;
  font-size: 10px;
  line-height: 16px;
  text-align: center;
}

.cc-outline__panel {
  display: flex;
  flex-direction: column;
  width: 240px;
  max-height: 56vh;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--card);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}

.cc-outline__head {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border);
  color: var(--text-2);
  font-size: 12px;
}

.cc-outline__list {
  overflow-y: auto;
  padding: 4px;
}

.cc-outline__item {
  display: flex;
  gap: 8px;
  width: 100%;
  padding: 6px 8px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--text-2);
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}

.cc-outline__item:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-outline__item.is-active {
  background: var(--accent-lt);
  color: var(--accent);
}

.cc-outline__idx {
  flex: none;
  width: 20px;
  color: var(--text-4);
  font-variant-numeric: tabular-nums;
}

.cc-outline__item.is-active .cc-outline__idx {
  color: var(--accent);
}

.cc-outline__text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-outline__empty {
  padding: 16px;
  color: var(--text-3);
  font-size: 12px;
  text-align: center;
}

/* 窄屏下收起：面板会压住正文与输入区，收益低于干扰 */
@media (max-width: 900px) {
  .cc-outline {
    display: none;
  }
}
</style>
