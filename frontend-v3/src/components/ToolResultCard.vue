<!--
  工具结果卡片（策略化，2026-12-07）
  ----------------------------------------------------------------------------
  旧实现的问题：一套通用水管 + 一堆首行正则猜「在干什么、成没成功」。
  现在「哪个动作 / 成败」由后端 tool_result 事件给出，本组件只做一件事：
  把策略 parse 出来的 ToolModel 按 `kind` 渲染成对应的卡片形态。

  ★ 模板不直接对 computed 的联合类型做 narrowing（vue-tsc 支持不稳定），
  统一在 script 里摊平成非空数组 / 可空对象，模板只读扁平字段。
-->
<template>
  <div class="cc-tr" :class="[`is-${model.kind}`, { 'is-failed': model.failed }]">
    <!-- 头部：类型 + 目标 + 徽章 -->
    <div class="cc-tr__head">
      <span class="cc-tr__kind">{{ model.label }}</span>
      <span v-if="model.target" class="cc-tr__target" :title="model.target">{{ model.target }}</span>
      <span v-if="model.badge" class="cc-tr__badge" :class="`is-${model.tone || 'muted'}`">{{ model.badge }}</span>
    </div>

    <!-- 元信息（编码 / 行数 / 大小 / 耗时 …） -->
    <div v-if="model.meta.length" class="cc-tr__meta">
      <span v-for="(line, i) in model.meta" :key="i">{{ line }}</span>
    </div>

    <!-- 失败 -->
    <div v-if="model.kind === 'error'" class="cc-tr__err">
      <div class="cc-tr__errtitle">{{ errorInfo?.title || '执行失败' }}</div>
      <pre v-if="errorInfo?.message" class="cc-tr__errmsg">{{ errorInfo.message }}</pre>
      <div v-if="errorInfo?.hint" class="cc-tr__errhint">{{ errorInfo.hint }}</div>
    </div>

    <!-- diff -->
    <pre v-else-if="model.kind === 'diff' && diffLines.length" class="cc-tr__diff"><span
      v-for="(line, i) in diffLines"
      :key="i"
      class="cc-tr__diffline"
      :class="diffClass(line)"
    >{{ line }}
</span></pre>

    <!-- 列表（搜索结果 / 元素清单 / console / 提交列表） -->
    <ul v-else-if="model.kind === 'list' && listItems.length" class="cc-tr__hits">
      <li v-for="(item, i) in listItems" :key="i" class="cc-tr__hit" :class="item.tone ? `is-${item.tone}` : ''">
        <span v-if="item.title" class="cc-tr__hitfile" :title="item.title">{{ item.title }}</span>
        <span v-if="item.subtitle" class="cc-tr__hitline">{{ item.subtitle }}</span>
        <span v-if="item.text" class="cc-tr__hittext">{{ item.text }}</span>
      </li>
    </ul>

    <!-- 表格（SQL 结果 / 服务列表） -->
    <div v-else-if="model.kind === 'table' && table" class="cc-tr__tablewrap">
      <div v-if="tableCaption" class="cc-tr__tablecap">{{ tableCaption }}</div>
      <table class="cc-tr__table">
        <thead>
          <tr>
            <th v-for="(col, i) in tableColumns" :key="i">{{ col }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, ri) in tableRows" :key="ri">
            <td v-for="(cell, ci) in row" :key="ci">{{ cell }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <!-- 任务清单 -->
    <ul v-else-if="model.kind === 'task' && taskRows.length" class="cc-tr__tasks">
      <li
        v-for="t in taskRows"
        :key="t.id"
        class="cc-tr__task"
        :class="{ 'is-done': isTaskDone(t.status) }"
      >
        <span class="cc-tr__taskbox">{{ isTaskDone(t.status) ? '✓' : '' }}</span>
        <span class="cc-tr__taskid">{{ t.id }}</span>
        <span class="cc-tr__tasktitle">{{ t.title }}</span>
        <span v-if="t.priority" class="cc-tr__taskprio" :class="`is-${(t.priority || '').toLowerCase()}`">{{ t.priority }}</span>
      </li>
    </ul>

    <!-- JSON -->
    <pre v-else-if="model.kind === 'json'" class="cc-tr__pre is-code">{{ jsonText }}</pre>

    <!-- 图片（点击可打开全站灯箱看原图，支持放大/缩小/拖拽） -->
    <img
      v-else-if="model.kind === 'image' && imageSrc"
      class="cc-tr__image"
      :src="imageSrc"
      :alt="image?.alt || ''"
      title="点击查看原图"
      @click="openImageLightbox"
      @error="onImageElementError"
    />

    <!-- 视频 -->
    <video
      v-else-if="model.kind === 'video' && videoSrc"
      class="cc-tr__video"
      :src="videoSrc"
      controls
      playsinline
      preload="metadata"
      @error="onVideoElementError"
    ></video>

    <!-- 媒体资源不可用（文件被删除 / 被清理 / 无法访问） -->
    <div v-else-if="model.kind === 'image' && imageError" class="cc-tr__missing">
      <span class="cc-tr__missingIcon" aria-hidden="true">🖼️</span>
      <div class="cc-tr__missingBody">
        <span class="cc-tr__missingTitle">图片资源不可用</span>
        <span class="cc-tr__missingText">{{ imageError }}</span>
      </div>
    </div>
    <div v-else-if="model.kind === 'video' && videoError" class="cc-tr__missing">
      <span class="cc-tr__missingIcon" aria-hidden="true">🎬</span>
      <div class="cc-tr__missingBody">
        <span class="cc-tr__missingTitle">视频资源不可用</span>
        <span class="cc-tr__missingText">{{ videoError }}</span>
      </div>
    </div>

    <!-- 等宽正文（code / term / tree / text / raw） -->
    <pre v-else-if="bodyText" class="cc-tr__pre" :class="`is-${model.kind}`">{{ bodyText }}</pre>

    <div v-else class="cc-tr__empty">{{ emptyText }}</div>

    <!-- 原始输出（非纯文本才有，排查用） -->
    <details v-if="model.kind !== 'text' && detail" class="cc-tr__raw">
      <summary>查看原始输出</summary>
      <pre class="cc-tr__pre is-code">{{ detail }}</pre>
    </details>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { renderToolModel, type ToolModel } from '../utils/tool-render'
import { getFilePreviewBlobUrl } from '../api/file-asset'
import { getProjectFileBlobUrl } from '../api/project'
import { createMediaStreamUrl } from '../api/media'
import { openLightbox } from '../utils/lightbox'

const props = withDefaults(
  defineProps<{
    /** 工具名（`file_writer` / `command` / `mcp_xxx` …） */
    name: string
    /** 工具输出原文（chat-mapper 已截断到 4000 字符） */
    detail?: string
    /** 归一动作（后端 tool_result.action；历史数据为空，由策略推断） */
    action?: string
    /** 后端下发的展示元数据（action / target / method …） */
    meta?: Record<string, unknown>
    /** 已确定的状态：failed 时强制渲染错误卡，cancelled 时不显示成失败 */
    state?: 'done' | 'running' | 'failed' | 'cancelled' | 'unknown'
    /** 工具来源（注册表给的 builtin / mcp）；MCP 工具名无统一前缀，靠它选专属策略 */
    source?: string
  }>(),
  { detail: '' }
)

/** 策略解析：失败降级由 renderToolModel 内部兜底，不会抛异常 */
const model = computed<ToolModel>(() =>
  renderToolModel(props.name, props.detail, props.action, props.meta, props.state, props.source)
)

/* ---- 模板消费的扁平字段（避免在模板里对联合类型 narrowing） ---- */
const listItems = computed(() => model.value.list ?? [])
const diffLines = computed(() => model.value.diff ?? [])
const taskRows = computed(() => model.value.tasks ?? [])
const errorInfo = computed(() => model.value.error)
const image = computed(() => model.value.image)
const bodyText = computed(() => model.value.text ?? '')
const table = computed(() => model.value.table ?? null)
const tableColumns = computed(() => table.value?.columns ?? [])
const tableRows = computed(() => table.value?.rows ?? [])
const tableCaption = computed(() => table.value?.caption)

const jsonText = computed(() => {
  try {
    return JSON.stringify(model.value.json, null, 2)
  } catch {
    return String(model.value.json)
  }
})

/** 媒体类空态：地址还在异步加载时不说「没有内容」 */
const emptyText = computed(() => {
  if (model.value.kind === 'list') return '没有匹配结果'
  if (model.value.kind === 'image' || model.value.kind === 'video') return '正在加载媒体…'
  return '没有可展示的内容'
})

/* ---- 图片 / 视频预览地址：图片需鉴权拉 blob；视频走短时票据流式播放（支持 Range 拖动） ---- */
const imageSrc = ref('')
const videoSrc = ref('')
const imageError = ref('')
const videoError = ref('')
let objectUrl = ''
let loadSeq = 0

function revokeObjectUrl(): void {
  if (objectUrl) {
    URL.revokeObjectURL(objectUrl)
    objectUrl = ''
  }
}

/** 把加载异常转成用户能看懂的提示（区分「文件被删/被清理」与其它失败） */
function describeMediaError(err: unknown, kind: '图片' | '视频'): string {
  const raw = err instanceof Error ? err.message : ''
  if (/不存在|已删除|清理|404/i.test(raw)) {
    return `${kind}文件不存在或已被删除（可能已被清理，生成记录仍保留）`
  }
  return raw ? `${kind}加载失败：${raw}` : `${kind}加载失败（文件可能已被删除或无法访问）`
}

function onImageElementError(): void {
  imageSrc.value = ''
  imageError.value = '图片文件不存在或已被删除（可能已被清理）'
}

/** 点击图片打开全站灯箱：支持放大/缩小、滚轮缩放、拖拽、下载与 ESC 关闭 */
function openImageLightbox(): void {
  if (!imageSrc.value) return
  openLightbox([
    {
      src: imageSrc.value,
      name: image.value?.alt || model.value.target || '图片预览'
    }
  ])
}

function onVideoElementError(): void {
  videoSrc.value = ''
  videoError.value = '视频文件不存在或已被删除（可能已被清理），或文件已损坏无法播放'
}

watch(
  [() => model.value.kind, () => model.value.image, () => model.value.video],
  async () => {
    const seq = ++loadSeq
    revokeObjectUrl()
    imageSrc.value = ''
    videoSrc.value = ''
    imageError.value = ''
    videoError.value = ''

    const img = model.value.image
    if (model.value.kind === 'image' && img) {
      let lastError: unknown = null
      // ① 优先文件资产预览（带鉴权）；失败则回退到生成工具输出的绝对路径（资产记录没了但文件还在时仍可显示）
      if (img.assetId) {
        try {
          const url = await getFilePreviewBlobUrl(img.assetId)
          if (seq === loadSeq) imageSrc.value = url
        } catch (err) {
          lastError = err
        }
      }
      if (seq === loadSeq && !imageSrc.value && img.path) {
        try {
          const url = await getProjectFileBlobUrl(img.path)
          if (seq !== loadSeq) {
            URL.revokeObjectURL(url)
            return
          }
          objectUrl = url
          imageSrc.value = url
        } catch (err) {
          lastError = err
        }
      }
      if (seq !== loadSeq) return
      if (!imageSrc.value) {
        if (img.src) {
          imageSrc.value = img.src
        } else if (lastError !== null) {
          imageError.value = describeMediaError(lastError, '图片')
        }
      }
    }

    const vid = model.value.video
    if (model.value.kind === 'video' && vid) {
      try {
        if (vid.path) {
          // 视频不走整段 blob：后端签发短时票据，video 标签直接按 Range 分段流式加载
          const url = await createMediaStreamUrl(vid.path)
          if (seq === loadSeq) videoSrc.value = url
        } else if (vid.src) {
          videoSrc.value = vid.src
        }
      } catch (err) {
        if (seq === loadSeq) {
          videoSrc.value = ''
          videoError.value = describeMediaError(err, '视频')
        }
      }
    }
  },
  { immediate: true }
)

onBeforeUnmount(revokeObjectUrl)

function isTaskDone(status: string): boolean {
  return status === 'completed' || status === 'done'
}

/** diff 行着色：`-|` / `-` 删除，`+|` / `+` 新增，其余上下文 */
function diffClass(line: string): string {
  if (/^-\|/.test(line) || /^-/.test(line)) return 'is-del'
  if (/^\+\|/.test(line) || /^\+/.test(line)) return 'is-add'
  return 'is-ctx'
}
</script>
