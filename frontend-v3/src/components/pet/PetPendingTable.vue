<!--
  /pet 区块 ⑦「待处理授权」（第二版，只读）
  · 每 2 秒刷新，**仅当表格在视口内**（IntersectionObserver → 不可见即停，避免无谓请求）
  · 只读：批准 / 拒绝请到会话页（EX2-98）；「打开会话」复用既有 ?focus=<会话id> 机制（D5-02）
-->
<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { getPetApi, isPetSupported } from '../../utils/pet'
import type { PetPendingApproval } from '../../utils/pet'

const router = useRouter()
const supported = isPetSupported()
const rows = ref<PetPendingApproval[]>([])
const serverTime = ref(Date.now())
const loading = ref(false)
const root = ref<HTMLElement | null>(null)
let timer: number | null = null
let observer: IntersectionObserver | null = null
let visible = true

async function load () {
  const api = getPetApi()
  if (!api || !visible) return
  loading.value = true
  try {
    const r = await api.getPendingApprovals()
    if (r.ok) {
      rows.value = r.pending || []
      serverTime.value = r.serverTime || Date.now()
    }
  } finally {
    loading.value = false
  }
}

/** 打开会话：复用 App.vue:1250 的 watch(route.query.focus) → onSelectConversation（不改 App.vue） */
function openConversation (id: number) {
  void router.push({ path: '/chat', query: { focus: String(id) } })
}

onMounted(() => {
  if (!supported) return
  void load()
  timer = window.setInterval(() => { void load() }, 2000)
  if (typeof IntersectionObserver === 'function' && root.value) {
    observer = new IntersectionObserver((entries) => {
      visible = entries.some(e => e.isIntersecting)
      if (visible) void load()
    }, { threshold: 0.01 })
    observer.observe(root.value)
  }
})
onUnmounted(() => {
  if (timer !== null) window.clearInterval(timer)
  if (observer) observer.disconnect()
})
void serverTime
</script>

<template>
  <section ref="root" class="cc-look-card cc-pet-look">
    <header class="cc-look-card__head">
      <div>
        <div class="cc-look-card__title">待处理授权</div>
        <div class="cc-look-card__desc">每 2 秒刷新 · 只读（批准 / 拒绝请到会话页）</div>
      </div>
      <span class="cc-look-card__hint">{{ loading ? '刷新中…' : `${rows.length} 条待处理` }}</span>
    </header>

    <div v-if="!supported" class="cc-pet-pending__empty">仅桌面端可用</div>
    <div v-else-if="!rows.length" class="cc-pet-pending__empty">现在没有在等授权的任务</div>
    <table v-else class="cc-pet-pending__table">
      <thead>
        <tr><th>会话</th><th>工具</th><th>摘要</th><th>已等待</th><th>操作</th></tr>
      </thead>
      <tbody>
        <tr v-for="r in rows" :key="r.uuid">
          <td>{{ r.conversationTitle }}</td>
          <td>{{ r.toolName || '—' }}</td>
          <td>{{ r.summary }}</td>
          <td class="cc-pet-pending__wait">{{ r.waitedSeconds }} 秒</td>
          <td>
            <button class="cc-btn" @click="openConversation(r.conversationId)">打开会话</button>
          </td>
        </tr>
      </tbody>
    </table>
  </section>
</template>
