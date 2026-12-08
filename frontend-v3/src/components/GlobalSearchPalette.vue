<!--
  全局搜索面板（双击 Shift 唤起）
  ----------------------------------------------------------------------------
  两块结果：
    · 文件  —— 文件名 / 路径命中（复用 /project/search）
    · 文本  —— 文件内容命中（/project/search-text，返回行号与原文行）

  为什么用弹层而不是编辑器内查找：
    Ctrl+F 是「在当前文件里找」，这里要解决的是「我知道有个词，但不知道在哪个文件」。
    两者职责不同，所以入口、键位、结果形态都分开。

  交互（对齐主流编辑器）：
    ↑ / ↓ 选择、Enter 打开、Esc 关闭、点遮罩关闭；
    打开文本命中会带上行号，编辑器滚动并选中该行。
-->
<template>
  <Teleport to="body">
    <div v-if="open" class="cc-gsearch" @click.self="close">
      <div class="cc-gsearch__box" role="dialog" aria-label="全局搜索">
        <div class="cc-gsearch__head">
          <svg class="cc-i cc-gsearch__icon"><use href="#i-search" /></svg>
          <input
            ref="inputRef"
            v-model="keyword"
            class="cc-gsearch__input"
            placeholder="搜索文件与内容（支持中文、忽略大小写）"
            spellcheck="false"
            @keydown.down.prevent="move(1)"
            @keydown.up.prevent="move(-1)"
            @keydown.enter.prevent="confirm"
            @keydown.esc.prevent="close"
          />
          <span v-if="loading" class="cc-gsearch__hint">搜索中…</span>
          <button v-else-if="keyword" class="cc-gsearch__clear" title="清空" @click="keyword = ''">×</button>
        </div>

        <div ref="listRef" class="cc-gsearch__body">
          <div v-if="!trimmed" class="cc-gsearch__empty">输入关键字开始搜索</div>
          <div v-else-if="searchError" class="cc-gsearch__empty is-error">{{ searchError }}</div>
          <div v-else-if="!loading && !fileItems.length && !textItems.length" class="cc-gsearch__empty">
            没有匹配结果
          </div>

          <template v-if="fileItems.length">
            <div class="cc-gsearch__group">
              文件
              <span class="cc-gsearch__group-count">{{ fileItems.length }}</span>
            </div>
            <button
              v-for="(item, i) in fileItems"
              :key="`f-${item.path}`"
              type="button"
              class="cc-gsearch__row"
              :class="{ 'is-on': i === activeIndex }"
              :title="item.path"
              @click="choose(i)"
            >
              <svg class="cc-i cc-gsearch__row-icon"><use href="#i-file" /></svg>
              <span class="cc-gsearch__row-main">{{ item.name }}</span>
              <span class="cc-gsearch__row-path">{{ dirOf(item.path) }}</span>
            </button>
          </template>

          <template v-if="textItems.length">
            <div class="cc-gsearch__group">
              文本匹配
              <span class="cc-gsearch__group-count">{{ textItems.length }}</span>
            </div>
            <button
              v-for="(item, i) in textItems"
              :key="`t-${item.path}-${item.line}-${item.column}`"
              type="button"
              class="cc-gsearch__row is-text"
              :class="{ 'is-on': fileItems.length + i === activeIndex }"
              :title="`${item.path}:${item.line}`"
              @click="choose(fileItems.length + i)"
            >
              <span class="cc-gsearch__row-main">{{ item.text || '（空行）' }}</span>
              <span class="cc-gsearch__row-path">{{ item.path }}:{{ item.line }}</span>
            </button>
          </template>
        </div>

        <div class="cc-gsearch__foot">
          <span>↑↓ 选择</span>
          <span>Enter 打开</span>
          <span>Esc 关闭</span>
          <span v-if="truncated" class="cc-gsearch__foot-warn">结果过多，仅显示前 {{ textItems.length }} 条</span>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { searchProjectFiles, searchProjectText, type TextMatchItem } from '../api/project'

const props = withDefaults(
  defineProps<{
    open: boolean
    /** 搜索范围：当前工作目录 */
    root?: string
  }>(),
  { root: '' }
)

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  /** 打开某个文件（line > 0 表示跳到该行） */
  (e: 'open', payload: { path: string; line: number }): void
}>()

interface FileItem {
  kind: 'file'
  path: string
  name: string
}

interface TextItem extends TextMatchItem {
  kind: 'text'
}

const keyword = ref('')
const loading = ref(false)
/** 请求失败时的提示：不能把它和「真的没搜到」混为一谈 */
const searchError = ref('')
const fileItems = ref<FileItem[]>([])
const textItems = ref<TextItem[]>([])
const activeIndex = ref(0)
const truncated = ref(false)
const inputRef = ref<HTMLInputElement | null>(null)
const listRef = ref<HTMLElement | null>(null)

const trimmed = computed(() => keyword.value.trim())

/** 扁平索引：文件在前、文本在后，键盘上下键在一条线上移动 */
const flatItems = computed<Array<FileItem | TextItem>>(() => [...fileItems.value, ...textItems.value])

const TEXT_LIMIT = 120

let seq = 0
let timer: number | null = null

function dirOf(path: string): string {
  const at = path.lastIndexOf('/')
  return at > 0 ? path.slice(0, at) : ''
}

function close() {
  emit('update:open', false)
}

async function search() {
  const word = trimmed.value
  if (!props.root || !word) {
    fileItems.value = []
    textItems.value = []
    truncated.value = false
    return
  }
  const current = ++seq
  loading.value = true
  searchError.value = ''
  try {
    // 两个接口并行：文件名匹配快、内容匹配慢，串行会让前者白等后者
    const [files, texts] = await Promise.all([
      searchProjectFiles(props.root, word, 40),
      searchProjectText(props.root, word, TEXT_LIMIT)
    ])
    // 竞态保护：输入很快时后发的请求可能先返回，旧结果不能覆盖新结果
    if (current !== seq) return
    fileItems.value = (files.data ?? []).map(path => ({
      kind: 'file',
      path,
      name: path.split('/').pop() || path
    }))
    const matches = texts.data ?? []
    textItems.value = matches.map(item => ({ ...item, kind: 'text' }))
    truncated.value = matches.length >= TEXT_LIMIT
    activeIndex.value = 0
  } catch {
    if (current === seq) {
      fileItems.value = []
      textItems.value = []
      // 接口失败 / 超时不能显示成「没有匹配结果」，否则用户会以为项目里真没有这个词
      searchError.value = '搜索失败，请稍后重试'
    }
  } finally {
    if (current === seq) loading.value = false
  }
}

function move(delta: number) {
  if (!flatItems.value.length) return
  const next = (activeIndex.value + delta + flatItems.value.length) % flatItems.value.length
  activeIndex.value = next
  void nextTick(() => {
    const box = listRef.value
    if (!box) return
    const el = box.querySelector<HTMLElement>('.cc-gsearch__row.is-on')
    if (!el) return
    const top = el.offsetTop
    const bottom = top + el.offsetHeight
    if (top < box.scrollTop) box.scrollTop = top
    else if (bottom > box.scrollTop + box.clientHeight) box.scrollTop = bottom - box.clientHeight
  })
}

function choose(index: number) {
  const item = flatItems.value[index]
  if (!item) return
  emit('open', { path: item.path, line: item.kind === 'text' ? item.line : 0 })
  close()
}

function confirm() {
  if (!flatItems.value.length) return
  choose(activeIndex.value)
}

/** 打开时清空上次的关键字与结果，并聚焦输入框 */
watch(
  () => props.open,
  value => {
    if (!value) return
    keyword.value = ''
    fileItems.value = []
    textItems.value = []
    activeIndex.value = 0
    truncated.value = false
    void nextTick(() => inputRef.value?.focus())
  }
)

/** 输入防抖 220ms：全局搜索会扫一遍项目，每敲一个字就发一次太浪费 */
watch(keyword, () => {
  if (timer !== null) window.clearTimeout(timer)
  timer = window.setTimeout(() => {
    timer = null
    void search()
  }, 220)
})

/**
 * 卸载清理：防抖定时器要清，否则组件销毁后还会发一次请求；
 * seq 加一让在途请求的结果作废（它们会往已卸载组件的状态里写）。
 */
onBeforeUnmount(() => {
  if (timer !== null) {
    window.clearTimeout(timer)
    timer = null
  }
  seq += 1
})
</script>

<style scoped>
.cc-gsearch {
  position: fixed;
  inset: 0;
  z-index: 80;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding-top: 12vh;
  background: var(--overlay);
  backdrop-filter: blur(2px);
}

.cc-gsearch__box {
  display: flex;
  flex-direction: column;
  width: min(680px, calc(100vw - 48px));
  max-height: 70vh;
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  background: var(--card);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}

.cc-gsearch__head {
  flex: none;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  height: 46px;
  padding: 0 var(--sp-3);
  border-bottom: 1px solid var(--border);
}

.cc-gsearch__icon {
  flex: none;
  width: 16px;
  height: 16px;
  color: var(--text-3);
}

.cc-gsearch__input {
  flex: 1;
  min-width: 0;
  height: 100%;
  border: none;
  background: transparent;
  color: var(--text-1);
  font-size: var(--fs-md);
  outline: none;
}

.cc-gsearch__input::placeholder {
  color: var(--text-4);
}

.cc-gsearch__hint {
  flex: none;
  color: var(--text-3);
  font-size: var(--fs-xs);
}

.cc-gsearch__clear {
  flex: none;
  width: 20px;
  height: 20px;
  border: none;
  border-radius: var(--r-xs);
  background: transparent;
  color: var(--text-3);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}

.cc-gsearch__clear:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-gsearch__body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--sp-2);
  overscroll-behavior: contain;
}

.cc-gsearch__empty {
  padding: var(--sp-6) var(--sp-3);
  color: var(--text-3);
  font-size: var(--fs-sm);
  text-align: center;
}

.cc-gsearch__empty.is-error {
  color: var(--danger);
}

.cc-gsearch__group {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px 2px;
  color: var(--text-3);
  font-size: var(--fs-xs);
  font-weight: 600;
}

.cc-gsearch__group-count {
  color: var(--text-4);
  font-weight: 400;
}

.cc-gsearch__row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  width: 100%;
  padding: 6px 8px;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-2);
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
}

.cc-gsearch__row:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-gsearch__row.is-on {
  background: var(--accent-lt);
  color: var(--accent);
}

.cc-gsearch__row-icon {
  flex: none;
  width: 13px;
  height: 13px;
  color: var(--text-4);
}

.cc-gsearch__row-main {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-gsearch__row.is-text .cc-gsearch__row-main {
  font-family: var(--mono);
  font-size: var(--fs-xs);
}

.cc-gsearch__row-path {
  flex: none;
  max-width: 46%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text-4);
  font-size: var(--fs-xs);
}

.cc-gsearch__foot {
  flex: none;
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding: 6px var(--sp-3);
  border-top: 1px solid var(--border);
  background: var(--card-2);
  color: var(--text-4);
  font-size: var(--fs-xs);
}

.cc-gsearch__foot-warn {
  margin-left: auto;
  color: var(--warn);
}
</style>
