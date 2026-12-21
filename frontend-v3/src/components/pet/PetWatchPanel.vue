<!--
  /pet 区块 ⑥「值守记录」（只读）
  ----------------------------------------------------------------------------
  · 2026-12-21（用户要求：管理页不需要值守功能，只看记录）：
    去掉范围/时长/开始值守/结束值守/暂停/恢复/汇报 和值守状态徽标 —— 值守只在桌宠右键菜单里
    开始（选目标）与结束；这里只看值守记录表（pet:getWatchAudit 的 records，≤50 条）。
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { getPetApi, isPetSupported } from '../../utils/pet'
import type { PetSettings } from '../../utils/pet'

defineProps<{ settings: PetSettings; patch: (p: Partial<PetSettings>) => Promise<void> }>()

const supported = isPetSupported()
const audit = ref<{ records: Array<Record<string, unknown>> }>({ records: [] })
let timer: number | null = null

async function loadAudit () {
  const api = getPetApi()
  if (!api) return
  const r = await api.getWatchAudit()
  audit.value = { records: (r.records || []) as Array<Record<string, unknown>> }
}

function fmt (v: unknown): string {
  const s = String(v ?? '')
  return s.replace('T', ' ').slice(0, 19)
}

onMounted(() => {
  if (!supported) return
  void loadAudit()
  // 只读记录：定时刷新一次就够（页面不可见时不拉）
  timer = window.setInterval(() => { if (!document.hidden) void loadAudit() }, 4000)
})
onUnmounted(() => {
  if (timer !== null) { window.clearInterval(timer); timer = null }
})
</script>

<template>
  <section class="cc-look-card cc-pet-look">
    <header class="cc-look-card__head">
      <div>
        <div class="cc-look-card__title">值守记录</div>
        <div class="cc-look-card__desc">值守在桌宠右键菜单里开始 / 结束；这里只看已自动处理的授权记录</div>
      </div>
    </header>

    <table class="cc-pet-watch__table">
      <thead>
        <tr><th>时间</th><th>工具</th><th>会话</th><th>摘要</th><th>结果</th></tr>
      </thead>
      <tbody>
        <tr v-for="(r, i) in audit.records.slice(0, 50)" :key="i">
          <td>{{ fmt(r.at) }}</td>
          <td>{{ r.toolName || '—' }}</td>
          <td>{{ r.conversationTitle || '—' }}</td>
          <td>{{ r.summary || '—' }}</td>
          <td :class="`cc-pet-watch__result--${String(r.result)}`">
            {{ r.result === 'approved' ? '已批准' : (r.result === 'failed' ? '失败' : '已拒绝') }}
          </td>
        </tr>
        <tr v-if="!audit.records.length">
          <td colspan="5" style="color: var(--text-4)">还没有值守记录</td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
