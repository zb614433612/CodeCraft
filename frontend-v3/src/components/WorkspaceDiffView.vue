<!--
  工作区 · 差异标签（P4 · F02，复用 P3 的 DiffViewer）
  ----------------------------------------------------------------------------
  数据来源：GET /api/git/diff?projectRoot=&file=&staged=

  ★ 2026-11-28：由「只读」升级为可撤销。
  原先的撤销能力只长在 Git 面板的内联 diff 里（那边有完整仓库上下文）。
  但内联 diff 会把变更列表顶下去、文件一长就要来回滚，所以面板改成「点文件名
  开独立标签」。既然入口挪到了这里，撤销也必须跟过来——否则用户会以为
  「换了个位置，功能没了」。

  撤销走的是同一个后端接口 POST /api/git/restore-hunks（后端会补 ---/+++ 头后
  执行 git apply --reverse --unidiff-zero），与 Git 面板内联时完全一致。
-->
<template>
  <div class="cc-wdiff">
    <div v-if="!root" class="cc-wsv__state is-hint">
      <p class="cc-wsv__state-text">当前 Agent 没有设置工作目录，无法读取 Git 差异。</p>
    </div>
    <div v-else-if="loading" class="cc-wsv__state">读取差异中…</div>
    <div v-else-if="error" class="cc-wsv__state is-error">
      <p class="cc-wsv__state-text">{{ error }}</p>
      <button class="cc-btn cc-btn--ghost" @click="load">重试</button>
    </div>
    <div v-else-if="!diff.trim()" class="cc-wsv__state is-hint">
      <p class="cc-wsv__state-text">该文件没有未提交的改动（或为二进制文件，Git 不输出文本差异）。</p>
    </div>
    <DiffViewer
      v-else
      :title="path"
      :unified="diff"
      :restorable="true"
      :busy="busy"
      @restore-hunk="onRestorePatch"
      @restore-line="onRestorePatch"
    />
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import DiffViewer from './DiffViewer.vue'
import { getGitDiff, gitRestoreHunks } from '../api/git'
import { toast } from '../utils/toast'

const props = defineProps<{
  /** 仓库工作目录（当前 Agent 工作目录） */
  root: string
  /** 文件相对路径（git 认的是相对仓库根的路径） */
  path: string
  /** true = 对比暂存区（git diff --cached） */
  staged?: boolean
}>()

const loading = ref(false)
const error = ref('')
const diff = ref('')
/** 撤销进行中：DiffViewer 据此禁用按钮，避免连点重复 apply 同一段 patch */
const busy = ref(false)

async function load() {
  if (!props.root || !props.path) return
  loading.value = true
  error.value = ''
  try {
    const res = await getGitDiff(props.root, props.path, props.staged)
    // 后端约定：success=false 时 diff 为空、error 里是原因（如「不是 git 仓库」）
    if (res.success === false) {
      error.value = res.error || res.diff || '读取差异失败'
      diff.value = ''
      return
    }
    diff.value = res.diff || ''
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取差异失败'
  } finally {
    loading.value = false
  }
}

/**
 * 应用一段 patch（撤销块 / 撤销行统一入口）。
 *
 * <p>失败时把后端 error 原文透出，不吞错——「撤销失败」四个字对用户毫无帮助，
 * 真正有用的信息是「index.lock 存在」或「patch does not apply」。</p>
 */
async function onRestorePatch(patch: string): Promise<void> {
  if (!props.root || !props.path || busy.value || !patch) return
  busy.value = true
  try {
    const res = await gitRestoreHunks(props.root, props.path, patch)
    if (!res.success) {
      toast.error('撤销失败', { description: res.error || res.output || '后端未返回失败原因' })
      return
    }
    toast.success('已撤销', { description: props.path })
    // 撤销后差异变了：重新拉一次，标签里直接看到剩下的改动（全撤销干净会变成空态提示）
    await load()
  } catch (err) {
    toast.error('撤销失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    busy.value = false
  }
}

watch(() => [props.root, props.path, props.staged], load, { immediate: true })
</script>
