<script setup lang="ts">
/**
 * 最近 ACP 会话记录表（PG-1 区块 A · 6 列：时间 / 客户端 / 目录 / 结果 / 条数 / 工具数）。
 * 空态文案要说明「每次会话都会记在这里」且「ACP 会话不进入对话历史」（EX-09）。
 */
import type { AcpSessionRecordVO } from '../api/acp'

defineProps<{
  rows: AcpSessionRecordVO[]
  loading?: boolean
}>()

const emit = defineEmits<{
  (e: 'clear'): void
}>()

const STATUS_TEXT: Record<string, string> = {
  RUNNING: '进行中',
  COMPLETED: '已完成',
  DISCONNECTED: '客户端已断开',
  FAILED: '失败',
  CANCELLED: '已取消'
}

function statusText(s: string): string {
  return STATUS_TEXT[s] || s || '—'
}

function statusClass(s: string): string {
  if (s === 'COMPLETED') return 'cc-status--info'
  if (s === 'RUNNING') return 'cc-status--busy'
  return 'cc-status--idle'
}
</script>

<template>
  <div class="cc-acp-table-wrap">
    <div class="cc-acp-sec__title">
      最近 ACP 会话记录
      <button
        type="button"
        class="cc-btn cc-btn--ghost"
        :disabled="loading || rows.length === 0"
        @click="emit('clear')"
      >清空记录</button>
    </div>

    <table v-if="rows.length > 0" class="cc-acp-table">
      <thead>
        <tr>
          <th>时间</th>
          <th>客户端</th>
          <th>目录</th>
          <th>结果</th>
          <th>条数</th>
          <th>工具数</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="r in rows" :key="r.sessionKey">
          <td class="cc-input--mono">{{ r.startedAt }}</td>
          <td>{{ r.clientName || '—' }}<span v-if="r.clientVersion" class="cc-acp-table__sub"> {{ r.clientVersion }}</span></td>
          <td class="cc-input--mono" :title="r.workDir">{{ r.workDir || '—' }}</td>
          <td>
            <span class="cc-acp-table__status" :class="statusClass(r.resultStatus)" :title="r.resultReason || ''">
              {{ statusText(r.resultStatus) }}
            </span>
            <div v-if="r.resultReason" class="cc-acp-table__reason">{{ r.resultReason }}</div>
          </td>
          <td>{{ r.messageCount }}</td>
          <td>{{ r.toolCallCount }}</td>
        </tr>
      </tbody>
    </table>

    <div v-else class="cc-acp-table__empty">
      还没有会话记录 —— 外部客户端每次接入都会记在这里；ACP 会话不进入对话历史。
    </div>
  </div>
</template>

<style scoped>
.cc-acp-table-wrap { margin-top: 12px; }
.cc-acp-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.cc-acp-table th, .cc-acp-table td { text-align: left; padding: 6px 8px; border-bottom: 1px solid var(--border, #eee); }
.cc-acp-table__sub { color: var(--text-3, #999); }
.cc-acp-table__reason { color: var(--text-3, #999); font-size: 11px; margin-top: 2px; }
.cc-acp-table__empty { padding: 18px 4px; color: var(--text-3, #888); font-size: 12px; }
</style>
