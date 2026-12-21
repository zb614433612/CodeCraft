<!--
  /pet 区块 ⑥「授权值守」（第二版）
  · 范围来自 pet:getWatchScopes（运行中会话；它同时是 scope 的归属白名单）
  · 有效期 15/30/60/120；开始/结束/暂停-恢复/汇报 四个动作全走 IPC（零 HTTP）
  · 值守记录 = pet:getWatchAudit 的 watches（≤5）+ records（≤50）
-->
<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { getPetApi, isPetSupported } from '../../utils/pet'
import type { PetSettings, PetWatchScope, PetWatchSnapshot } from '../../utils/pet'
import { usePetWatch } from '../../composables/usePetWatch'

const props = defineProps<{ settings: PetSettings; patch: (p: Partial<PetSettings>) => Promise<void> }>()

const supported = isPetSupported()
const w = usePetWatch()
const scopes = ref<PetWatchScope[]>([])
const picked = ref<number[]>([])
const audit = ref<{ watches: Array<Record<string, unknown>>; records: Array<Record<string, unknown>> }>({ watches: [], records: [] })
const err = ref('')
const durations = [15, 30, 60, 120]

const active = computed(() => !!w.watch.value?.active)
const paused = computed(() => !!w.watch.value?.paused)
const badgeText = computed(() => {
  if (!w.watch.value) return '未值守'
  if (active.value) return paused.value ? '已暂停' : '值守中'
  return w.watch.value.endedBy ? '已结束' : '未值守'
})

async function loadScopes () {
  const api = getPetApi()
  if (!api) return
  const r = await api.getWatchScopes()
  scopes.value = r.ok && r.scopes ? r.scopes : []
  // 范围是「当前运行中的会话」：已经结束的从已选里剔掉，否则开始时会 SCOPE_INVALID
  const ids = new Set(scopes.value.map(s => s.conversationId))
  picked.value = picked.value.filter(id => ids.has(id))
  if (!picked.value.length && scopes.value.length) picked.value = [scopes.value[0].conversationId]
}

async function loadAudit () {
  const api = getPetApi()
  if (!api) return
  const r = await api.getWatchAudit()
  audit.value = {
    watches: (r.watches || []) as Array<Record<string, unknown>>,
    records: (r.records || []) as Array<Record<string, unknown>>
  }
}

async function start () {
  err.value = ''
  if (!picked.value.length) { err.value = '至少选一个会话'; return }
  const titles = scopes.value.filter(s => picked.value.includes(s.conversationId)).map(s => s.title)
  const r = await w.requestStart(picked.value, titles, props.settings.watchDefaultDurationMin)
  if (!r.ok) err.value = r.error === 'SCOPE_INVALID' ? '范围已失效，请重新选择' : (r.error || '开始失败')
  await loadAudit()
}

async function stop () {
  err.value = ''
  const r = await w.stop()
  if (!r.ok) err.value = '结束值守失败，请稍后再试'
  await loadAudit()
}
async function pause () {
  err.value = ''
  const r = await w.pause()
  if (!r.ok) err.value = '暂停失败，请稍后再试'
}
async function resume () {
  err.value = ''
  const r = await w.resume()
  if (!r.ok) err.value = '恢复失败，请稍后再试'
}
async function report () {
  err.value = ''
  const r = await w.report()
  if (!r.ok) err.value = '获取汇报失败，请稍后再试'
  await loadAudit()
}

function toggle (id: number) {
  picked.value = picked.value.includes(id) ? picked.value.filter(x => x !== id) : [...picked.value, id]
}

function fmt (v: unknown): string {
  const s = String(v ?? '')
  return s.replace('T', ' ').slice(0, 19)
}

let scopesTimer: number | null = null

onMounted(() => {
  w.bind()
  if (!supported) return
  void loadScopes()
  void loadAudit()
  /*
   * ★ 范围要定时刷新：以前只在 onMounted 拉一次 —— 打开本页的那一刻没有运行中任务的话，
   *   scopes 永远是空 → 「开始值守」按钮一直灰着（只能退出重进），看起来就是「没办法值守」。
   *   页面不可见时不拉（省请求）。
   */
  scopesTimer = window.setInterval(() => {
    if (!document.hidden) void loadScopes()
  }, 5000)
})
onUnmounted(() => {
  if (scopesTimer !== null) { window.clearInterval(scopesTimer); scopesTimer = null }
})
void durations
</script>

<template>
  <section class="cc-look-card cc-pet-look">
    <header class="cc-look-card__head">
      <div>
        <div class="cc-look-card__title">授权值守</div>
        <div class="cc-look-card__desc">值守期间，范围内会话的待授权会被自动批准（每次都在桌宠气泡里可见）</div>
      </div>
      <span class="cc-pet-watch__badge" :class="{ 'is-active': active && !paused, 'is-paused': paused }">
        {{ badgeText }}
      </span>
    </header>

    <div v-if="active && w.watch.value" class="cc-pet-watch__state">
      <span>范围：{{ (w.watch.value.scopeTitles || []).join('、') || '—' }}</span>
      <span>到期：{{ fmt(new Date(w.watch.value.expiresAt).toISOString()) }}</span>
      <span>已自动批准 {{ w.watch.value.autoApprovedCount }} 次</span>
      <span v-if="paused">已暂停（{{ w.watch.value.pausedBy === 'fullscreen' ? '全屏让位' : '手动' }}）</span>
      <span v-if="w.showRemaining.value">还有 {{ w.remainingMin.value }} 分钟到期</span>
    </div>

    <div class="cc-pet-watch__controls">
      <select
        class="cc-pet-chat__input"
        style="max-width: 260px"
        :disabled="!supported || !scopes.length"
        @change="(e) => { picked = [(e.target as HTMLSelectElement).value ? Number((e.target as HTMLSelectElement).value) : 0].filter(Boolean) }"
      >
        <option value="">最近活跃：{{ scopes[0]?.title || '（没有运行中的会话）' }}</option>
        <option v-for="s in scopes" :key="s.conversationId" :value="s.conversationId">{{ s.title }}</option>
      </select>

      <select
        class="cc-pet-chat__input"
        style="max-width: 130px"
        :value="settings.watchDefaultDurationMin"
        :disabled="!supported"
        @change="(e) => patch({ watchDefaultDurationMin: Number((e.target as HTMLSelectElement).value) as 15 | 30 | 60 | 120 })"
      >
        <option :value="15">15 分钟</option>
        <option :value="30">30 分钟</option>
        <option :value="60">60 分钟</option>
        <option :value="120">120 分钟</option>
      </select>

      <button class="cc-btn cc-btn--primary" :disabled="!supported || active || !scopes.length" @click="start">开始值守</button>
      <button class="cc-btn" :disabled="!supported || !active" @click="stop">结束值守</button>
      <button v-if="!paused" class="cc-btn" :disabled="!supported || !active" @click="pause">暂停自动批准</button>
      <button v-else class="cc-btn" :disabled="!supported" @click="resume">恢复自动批准</button>
      <button class="cc-btn" :disabled="!supported" @click="report">汇报</button>
    </div>

    <div v-if="err" class="cc-pet-watch__tip" style="color: var(--danger)">{{ err }}</div>
    <div class="cc-pet-watch__tip">值守期间仍可在会话页手动拒绝；桌宠已提交的批准不可撤回</div>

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
