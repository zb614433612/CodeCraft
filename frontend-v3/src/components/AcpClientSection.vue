<script setup lang="ts">
/**
 * PG-1 区块 B（方向 B：外部 ACP Agent），二期 T18。
 * 统计行 + 工具栏（搜索 / 状态筛选 / 计数）+ 列表 + 空态 + 内联错误条 + 新建/编辑抽屉。
 */
import { onMounted } from 'vue'
import { useAcpClientSection } from '../composables/useAcpClientSection'
import AcpRow from './AcpRow.vue'
import AcpEditDrawer from './AcpEditDrawer.vue'

const page = useAcpClientSection()

onMounted(() => {
  page.load()
})

const STATE_OPTIONS: Array<{ value: ''; label: string } | { value: string; label: string }> = [
  { value: '', label: '全部' },
  { value: 'CONNECTED', label: '已连接' },
  { value: 'CONNECTING', label: '连接中' },
  { value: 'IDLE', label: '未连接' },
  { value: 'FAILED', label: '连接失败' },
  { value: 'DISABLED', label: '已停用' }
]
</script>

<template>
  <section class="cc-acp-card">
    <div class="cc-acp-sec__title">
      外部 ACP Agent（把任务委托给它们执行）
      <button type="button" class="cc-btn" @click="page.openCreate()">+ 新增 Agent</button>
    </div>

    <div class="cc-acp-row__hint">
      可选增强，不影响其他功能；外部 Agent 的每次动手（写文件 / 终端）都要你逐次确认。
    </div>

    <div v-if="page.error.value" class="cc-notice cc-notice--danger">{{ page.error.value }}</div>

    <div class="cc-acp-toolbar">
      <input v-model="page.keyword.value" class="cc-input" placeholder="搜索名称 / 命令…" />
      <div class="cc-seg">
        <button
          v-for="opt in STATE_OPTIONS"
          :key="opt.value"
          type="button"
          :class="{ 'is-active': page.stateFilter.value === opt.value }"
          @click="page.stateFilter.value = opt.value as never"
        >{{ opt.label }}</button>
      </div>
      <span class="cc-acp-row__hint">共 {{ page.filtered.value.length }} 个</span>
      <button type="button" class="cc-btn cc-btn--ghost" :disabled="page.loading.value" @click="page.load()">刷新</button>
    </div>

    <div v-if="page.loading.value && page.agents.value.length === 0" class="cc-skel-row">加载中…</div>

    <template v-else-if="page.agents.value.length === 0">
      <div class="cc-acp-table__empty">
        还没有配置外部 ACP Agent —— 配置后可在会话里把任务委托给它们执行（可选增强，不影响其他功能）。
      </div>
    </template>

    <template v-else>
      <AcpRow
        v-for="a in page.filtered.value"
        :key="a.id"
        :item="a"
        :testing="page.testingId.value != null"
        :testing-id="page.testingId.value"
        @connect="page.connect"
        @disconnect="page.disconnect"
        @reconnect="page.reconnect"
        @test="page.test"
        @edit="page.openEdit"
        @toggle-enabled="page.toggleEnabled"
        @remove="page.remove"
      />
      <div v-if="page.filtered.value.length === 0" class="cc-acp-table__empty">没有匹配的配置</div>
    </template>

    <AcpEditDrawer
      :visible="page.drawerVisible.value"
      :agent-id="page.editingId.value"
      @close="page.closeDrawer"
      @submit="page.submit"
    />
  </section>
</template>

<style scoped>
.cc-acp-toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 8px 0 12px; }
.cc-acp-toolbar input { max-width: 260px; }
</style>
