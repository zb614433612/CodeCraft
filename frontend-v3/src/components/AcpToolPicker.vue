<script setup lang="ts">
/**
 * 工具多选区（PG-1 区块 A · 白名单「指定工具」模式）。
 * 数据源：GET /api/acp/tools（后端 ToolRegistry + 权限元数据）。
 */
import { computed, ref } from 'vue'
import type { AcpToolVO } from '../api/acp'

const props = defineProps<{
  tools: AcpToolVO[]
  modelValue: string[]
  disabled?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: string[]): void
}>()

const keyword = ref('')

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return props.tools
  return props.tools.filter(t =>
    t.name.toLowerCase().includes(kw) || (t.title || '').toLowerCase().includes(kw))
})

const selected = computed(() => new Set(props.modelValue || []))

function toggle(name: string) {
  if (props.disabled) return
  const next = new Set(selected.value)
  if (next.has(name)) next.delete(name)
  else next.add(name)
  emit('update:modelValue', Array.from(next))
}

function remove(name: string) {
  const next = new Set(selected.value)
  next.delete(name)
  emit('update:modelValue', Array.from(next))
}
</script>

<template>
  <div class="cc-acp-picker">
    <input
      v-model="keyword"
      class="cc-input cc-input--mono"
      type="text"
      placeholder="搜索工具名…"
      :disabled="disabled"
    />
    <div class="cc-acp-picker__list">
      <label v-for="t in filtered" :key="t.name" class="cc-check cc-acp-picker__item">
        <input
          type="checkbox"
          :checked="selected.has(t.name)"
          :disabled="disabled"
          @change="toggle(t.name)"
        />
        <span class="cc-input--mono">{{ t.name }}</span>
        <span v-if="t.readOnly" class="cc-tag cc-tag--ok">只读</span>
        <span v-if="t.highRisk" class="cc-tag cc-tag--danger">高危</span>
        <span v-else-if="t.modifiesFiles" class="cc-tag cc-tag--warn">改数据</span>
      </label>
      <div v-if="filtered.length === 0" class="cc-acp-picker__empty">没有匹配的工具</div>
    </div>
    <div class="cc-acp-picker__selected">
      <span class="cc-form__group-title">已选（{{ (modelValue || []).length }}）</span>
      <span v-for="name in modelValue" :key="name" class="cc-acp-picker__chip">
        {{ name }}
        <button type="button" class="cc-acp-picker__x" :disabled="disabled" @click="remove(name)">×</button>
      </span>
      <span v-if="(modelValue || []).length === 0" class="cc-acp-picker__hint">尚未选择任何工具</span>
    </div>
  </div>
</template>

<style scoped>
.cc-acp-picker__list { max-height: 220px; overflow: auto; margin-top: 8px; }
.cc-acp-picker__item { display: flex; align-items: center; gap: 6px; padding: 3px 0; }
.cc-acp-picker__selected { margin-top: 8px; display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.cc-acp-picker__chip { display: inline-flex; align-items: center; gap: 4px; padding: 1px 6px; border-radius: 10px; background: var(--bg-2, #f2f2f2); font-size: 12px; }
.cc-acp-picker__x { border: none; background: transparent; cursor: pointer; }
.cc-acp-picker__empty, .cc-acp-picker__hint { font-size: 12px; color: var(--text-3, #888); }
</style>
