<script setup lang="ts">
/**
 * 外部 ACP Agent 六态徽标（PG-1B，二期 T18）。state 取值与后端 AcpConnectionState 同名。
 */
import { computed } from 'vue'
import type { AcpConnectionState } from '../api/acp'

const props = defineProps<{ state: AcpConnectionState | string }>()

const TEXT: Record<string, string> = {
  DISABLED: '已停用',
  IDLE: '未连接',
  CONNECTING: '连接中',
  CONNECTED: '已连接',
  FAILED: '连接失败',
  DISCONNECTING: '断开中'
}

const label = computed(() => TEXT[props.state] || props.state || '未知')
const cls = computed(() => {
  if (props.state === 'CONNECTED') return 'cc-status--info'
  if (props.state === 'CONNECTING' || props.state === 'DISCONNECTING') return 'cc-status--busy'
  return 'cc-status--idle'
})
</script>

<template>
  <span class="cc-acp-badge" :class="cls" aria-live="polite">{{ label }}</span>
</template>

<style scoped>
.cc-acp-badge { font-size: 12px; font-weight: 600; }
</style>
