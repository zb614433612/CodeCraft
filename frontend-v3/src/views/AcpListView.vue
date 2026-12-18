<script setup lang="ts">
/**
 * ACP 管理页（PG-1，需求 REQ-20261217-001）。
 *
 * <p><b>一期</b> = 区块 A（方向 A：CodeCraft 作为 ACP Agent）；
 * <b>二期（2026-12-17）</b>= 区块 B（方向 B：外部 ACP Agent 配置 / 连接 / 试连接）。</p>
 */
import { onMounted } from 'vue'
import { useAcpPage } from '../composables/useAcpPage'
import AcpAgentSection from '../components/AcpAgentSection.vue'
import AcpClientSection from '../components/AcpClientSection.vue'

const page = useAcpPage()

onMounted(() => {
  page.load()
})

function onUpdateToolWhitelist(value: string[]) {
  page.draft.value.toolWhitelist = value
}

function onSaveDirs(dirs: string[]) {
  page.save({ allowedDirs: dirs })
}
</script>

<template>
  <div class="cc-page-scroll">
    <div class="cc-page-inner">
      <div class="cc-page-head">
        <h2>ACP 管理</h2>
        <span class="cc-acp-row__hint">
          让外部编辑器（等 ACP 兼容客户端）以本机身份使用 CodeCraft 的能力；默认关闭。
        </span>
      </div>

      <div v-if="page.loading.value && !page.config.value" class="cc-skel-row">加载中…</div>

      <AcpAgentSection
        v-else
        :config="page.config.value"
        :tools="page.tools.value"
        :draft="page.draft.value"
        :sessions="page.sessions.value"
        :loading="page.loading.value"
        :saving="page.saving.value"
        :error="page.error.value"
        :inline-notice="page.inlineNotice.value"
        :enabled="page.enabled.value"
        :active-count="page.activeCount.value"
        :max-active="page.maxActive.value"
        :read-only="page.readOnly.value"
        @load="page.load()"
        @toggle-enabled="page.toggleEnabled($event)"
        @change-mode="page.changeWhitelistMode($event)"
        @change-permission="page.changePermissionMode($event)"
        @save-tools="page.saveToolWhitelist()"
        @update:tool-whitelist="onUpdateToolWhitelist"
        @save-dirs="onSaveDirs"
        @clear-sessions="page.removeAllSessions()"
      />

      <!-- 区块 B（方向 B）：外部 ACP Agent 配置 / 连接 / 试连接（二期） -->
      <div class="cc-sep-h"></div>
      <AcpClientSection />
    </div>
  </div>
</template>
