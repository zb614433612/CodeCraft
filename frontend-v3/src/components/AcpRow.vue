<script setup lang="ts">
/**
 * 外部 ACP Agent 行卡片（PG-1B，二期 T18）。
 * 可用性矩阵：连接中/断开中禁主操作；已连接时「测试连接」禁用（不打断已有连接）；
 * 正忙时删除需二次确认（由父组件弹）。
 */
import { computed } from 'vue'
import type { AcpAgentVO } from '../api/acp'
import AcpStatusBadge from './AcpStatusBadge.vue'

const props = defineProps<{
  item: AcpAgentVO
  testing?: boolean
  testingId?: number | null
}>()

const emit = defineEmits<{
  (e: 'connect', id: number): void
  (e: 'disconnect', id: number): void
  (e: 'reconnect', id: number): void
  (e: 'test', id: number): void
  (e: 'edit', id: number): void
  (e: 'toggle-enabled', id: number, next: boolean): void
  (e: 'remove', id: number): void
}>()

const st = computed(() => props.item.state)
const busyState = computed(() => st.value === 'CONNECTING' || st.value === 'DISCONNECTING')
const primaryLabel = computed(() => {
  if (st.value === 'CONNECTED') return '断开'
  if (st.value === 'CONNECTING') return '断开'
  if (st.value === 'FAILED') return '重新连接'
  if (st.value === 'DISCONNECTING') return '断开中…'
  return '连接'
})
const canTest = computed(() => st.value !== 'CONNECTED' && st.value !== 'CONNECTING' && !props.item.busy)
const testingThis = computed(() => props.testingId === props.item.id)

function onPrimary() {
  if (st.value === 'CONNECTED' || st.value === 'CONNECTING') {
    emit('disconnect', props.item.id)
  } else if (st.value === 'FAILED') {
    emit('reconnect', props.item.id)
  } else {
    emit('connect', props.item.id)
  }
}
</script>

<template>
  <div class="cc-acp-row-card">
    <div class="cc-acp-row-card__main">
      <div class="cc-acp-row-card__title">
        <span class="cc-input--mono">{{ item.name }}</span>
        <AcpStatusBadge :state="item.state" />
        <span class="cc-tag">{{ item.permissionLevel === 'AUTO' ? '自动' : '手动' }}</span>
        <span v-if="item.busy" class="cc-tag cc-pulse" :title="item.runningCallId || ''">执行中</span>
      </div>
      <div class="cc-acp-row-card__meta">
        <span class="cc-input--mono">{{ item.commandSummary || '—' }}</span>
        <span class="cc-acp-row__hint">{{ item.workDir }}</span>
        <span v-if="item.hasEnv" class="cc-acp-row__hint">
          环境变量 {{ item.envCount }} 项（敏感 {{ item.secretCount }}）
        </span>
      </div>
      <div v-if="item.state === 'FAILED' && item.failureReason" class="cc-notice cc-notice--danger">
        {{ item.failureReason }}
      </div>
    </div>

    <div class="cc-acp-row-card__ops">
      <label class="cc-check">
        <input
          type="checkbox"
          :checked="item.enabled"
          @change="emit('toggle-enabled', item.id, ($event.target as HTMLInputElement).checked)"
        />
        <span>启用</span>
      </label>
      <button type="button" class="cc-btn" :disabled="busyState" @click="onPrimary">{{ primaryLabel }}</button>
      <button
        type="button"
        class="cc-btn cc-btn--ghost"
        :disabled="!canTest || testing"
        :title="item.state === 'CONNECTED' ? '已连接时不能测试连接（不会打断已有连接）' : ''"
        @click="emit('test', item.id)"
      >{{ testingThis ? '测试中…' : '测试连接' }}</button>
      <button type="button" class="cc-btn cc-btn--ghost" @click="emit('edit', item.id)">编辑</button>
      <button type="button" class="cc-btn cc-btn--ghost cc-seg__danger" @click="emit('remove', item.id)">删除</button>
    </div>
  </div>
</template>

<style scoped>
.cc-acp-row-card { display: flex; justify-content: space-between; gap: 12px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; margin-bottom: 8px; }
.cc-acp-row-card__title { display: flex; align-items: center; gap: 8px; }
.cc-acp-row-card__meta { display: flex; gap: 10px; margin-top: 4px; font-size: 12px; }
.cc-acp-row-card__ops { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; justify-content: flex-end; }
</style>
