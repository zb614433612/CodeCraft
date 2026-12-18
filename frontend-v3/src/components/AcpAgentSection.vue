<script setup lang="ts">
/**
 * PG-1 区块 A（方向 A：CodeCraft 作为 ACP Agent）。
 * 总开关 / 工具白名单三态 / 目录范围 / 权限档位（**只有 manual · readonly 两档，无 auto**）/ 会话记录。
 *
 * <p>权限说明（Q-6 / C-3 收口）：ACP 的权限请求**只提供「允许一次 / 拒绝」**，没有「始终允许」，
 * 也没有「本会话全部同意」——那会打开会话级免检。按钮集合的唯一判定在 utils/acpApproval.ts（默认闭锁）。</p>
 */
import { ref } from 'vue'
import type { AcpServerConfigVO, AcpToolVO } from '../api/acp'
import AcpToolPicker from './AcpToolPicker.vue'
import AcpRecordTable from './AcpRecordTable.vue'

const props = defineProps<{
  config: AcpServerConfigVO | null
  tools: AcpToolVO[]
  draft: {
    whitelistMode: 'READONLY_SET' | 'SPECIFIED' | 'ALL'
    toolWhitelist: string[]
    allowedDirs: string[]
    permissionMode: 'manual' | 'readonly'
  }
  sessions: import('../api/acp').AcpSessionRecordVO[]
  loading: boolean
  saving: boolean
  error: string
  inlineNotice: string
  enabled: boolean
  activeCount: number
  maxActive: number
  readOnly: boolean
}>()

const emit = defineEmits<{
  (e: 'load'): void
  (e: 'toggle-enabled', next: boolean): void
  (e: 'change-mode', mode: 'READONLY_SET' | 'SPECIFIED' | 'ALL'): void
  (e: 'change-permission', mode: 'manual' | 'readonly'): void
  (e: 'save-tools'): void
  (e: 'update:toolWhitelist', value: string[]): void
  (e: 'save-dirs', dirs: string[]): void
  (e: 'clear-sessions'): void
}>()

const newDir = ref('')
const copied = ref(false)

/** 新增一个允许目录：发完整列表给页面保存（后端会做绝对路径 + 存在性校验，失败会回读真实配置） */
function addDir() {
  const v = newDir.value.trim()
  if (!v) return
  const next = Array.from(new Set([...(props.draft.allowedDirs || []), v]))
  newDir.value = ''
  emit('save-dirs', next)
}

async function copyLaunchCommand() {
  const cmd = props.config?.launchCommand
  if (!cmd) return
  try {
    await navigator.clipboard.writeText(cmd)
    copied.value = true
    setTimeout(() => { copied.value = false }, 1500)
  } catch {
    copied.value = false
  }
}
</script>

<template>
  <section class="cc-acp-card">
    <div class="cc-acp-sec__title">对外提供 ACP 接入（作为 ACP Agent）</div>

    <div v-if="error" class="cc-notice cc-notice--danger">{{ error }}</div>
    <div v-if="inlineNotice" class="cc-acp-toast-inline">{{ inlineNotice }}</div>

    <!-- 总开关 -->
    <div class="cc-acp-row">
      <label class="cc-check">
        <input
          type="checkbox"
          :checked="enabled"
          :disabled="saving || loading"
          @change="emit('toggle-enabled', ($event.target as HTMLInputElement).checked)"
        />
        <span>对外提供（外部客户端可接入）</span>
      </label>
      <span class="cc-acp-row__hint">
        {{ enabled ? `已开启 · 活跃会话 ${activeCount} / ${maxActive}` : '未开启：外部客户端接入会被拒绝' }}
      </span>
    </div>

    <!-- 工具白名单三态 -->
    <div class="cc-form__group-title">暴露范围</div>
    <div class="cc-seg">
      <button
        type="button"
        class="cc-seg__item"
        :class="{ 'is-active': draft.whitelistMode === 'READONLY_SET' }"
        :disabled="saving"
        @click="emit('change-mode', 'READONLY_SET')"
      >只读工具</button>
      <button
        type="button"
        class="cc-seg__item"
        :class="{ 'is-active': draft.whitelistMode === 'SPECIFIED' }"
        :disabled="saving"
        @click="emit('change-mode', 'SPECIFIED')"
      >指定工具</button>
      <button
        type="button"
        class="cc-seg__item cc-seg__danger"
        :class="{ 'is-active': draft.whitelistMode === 'ALL' }"
        :disabled="saving"
        @click="emit('change-mode', 'ALL')"
      >全部开放</button>
    </div>

    <div v-if="draft.whitelistMode === 'SPECIFIED'" class="cc-acp-block">
      <AcpToolPicker
        :tools="tools"
        :model-value="draft.toolWhitelist"
        :disabled="saving"
        @update:model-value="emit('update:toolWhitelist', $event)"
      />
      <button type="button" class="cc-btn" :disabled="saving || draft.toolWhitelist.length === 0" @click="emit('save-tools')">
        保存已选工具（{{ draft.toolWhitelist.length }}）
      </button>
      <span v-if="draft.toolWhitelist.length === 0" class="cc-field__error">至少选择一个工具</span>
    </div>

    <!-- 目录范围 -->
    <div class="cc-form__group-title">允许访问的目录（留空 = 以会话 cwd 为限）</div>
    <div class="cc-acp-dirs">
      <span v-for="d in draft.allowedDirs" :key="d" class="cc-acp-dirs__item cc-input--mono">{{ d }}</span>
      <span v-if="draft.allowedDirs.length === 0" class="cc-acp-row__hint">未额外配置</span>
    </div>
    <div class="cc-kv-row">
      <input v-model="newDir" class="cc-input cc-input--mono" type="text" placeholder="绝对路径，如 D:\\work\\project" :disabled="saving" />
      <button type="button" class="cc-btn cc-btn--ghost" :disabled="saving || !newDir.trim()" @click="addDir">添加目录</button>
    </div>

    <!-- 权限档位（两档） -->
    <div class="cc-form__group-title">权限档位</div>
    <div class="cc-seg">
      <button
        type="button"
        class="cc-seg__item"
        :class="{ 'is-active': draft.permissionMode === 'manual' }"
        :disabled="saving"
        @click="emit('change-permission', 'manual')"
      >手动（默认）</button>
      <button
        type="button"
        class="cc-seg__item"
        :class="{ 'is-active': draft.permissionMode === 'readonly' }"
        :disabled="saving"
        @click="emit('change-permission', 'readonly')"
      >只读</button>
    </div>
    <p class="cc-acp-row__hint">
      {{ readOnly
        ? '只读档：会改数据 / 高危的工具一律拒绝；越界路径的只读工具仍会要求确认。'
        : '手动档：改数据与越界路径的工具在本轮执行前逐次确认。' }}
      ACP 侧权限请求只提供「允许一次 / 拒绝」，没有「始终允许」或「本会话全部同意」。
    </p>

    <!-- 启动命令（可选，后端已提供；取不到时为 null） -->
    <div v-if="config?.launchCommand" class="cc-acp-block">
      <div class="cc-form__group-title">外部客户端启动命令</div>
      <div class="cc-kv-row">
        <input class="cc-input cc-input--mono" type="text" readonly :value="config.launchCommand" />
        <button type="button" class="cc-btn cc-btn--ghost" @click="copyLaunchCommand">
          {{ copied ? '已复制' : '复制' }}
        </button>
      </div>
    </div>

    <AcpRecordTable :rows="sessions" :loading="loading" @clear="emit('clear-sessions')" />
  </section>
</template>

<style scoped>
.cc-acp-card { padding: 14px; border: 1px solid var(--border, #eee); border-radius: 10px; }
.cc-acp-row { display: flex; align-items: center; gap: 10px; margin: 8px 0; }
.cc-acp-row__hint { font-size: 12px; color: var(--text-3, #888); }
.cc-acp-block { margin: 10px 0; display: flex; flex-direction: column; gap: 8px; }
.cc-acp-dirs { display: flex; flex-wrap: wrap; gap: 6px; margin: 6px 0; }
.cc-acp-dirs__item { padding: 2px 6px; border-radius: 6px; background: var(--bg-2, #f5f5f5); font-size: 12px; }
</style>
