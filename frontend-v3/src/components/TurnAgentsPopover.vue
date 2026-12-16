<!--
  本轮协作清单（2026-12-08）

  落点：聊天消息里「🤖 子Agent：xxx / ⇄ 委托：xxx」标签点击后弹出。
  为什么先弹清单再进详情：一轮里可能派了多个子 Agent 与多个委托，
  直接跳第一个会让用户以为「只有一个」；清单同时给出状态与文件变更数。

  数据源：App.vue 按 turnId 分组后的 CollaborationRef（fork + invoke 统一模型）。
  组件自身不发请求，点击项直接路由跳详情页。
-->
<template>
  <Teleport to="body">
    <div class="cc-collabpop__mask" @click.self="$emit('close')">
      <div class="cc-collabpop" role="dialog" aria-label="本轮协作">
        <div class="cc-collabpop__head">
          <span class="cc-collabpop__title">本轮协作</span>
          <span class="cc-collabpop__count">{{ items.length }} 项</span>
          <button class="cc-icon-btn cc-icon-btn--sm" title="关闭" @click="$emit('close')">
            <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
          </button>
        </div>

        <div v-if="!items.length" class="cc-collabpop__empty">
          本轮没有子 Agent 或委托记录
        </div>

        <div v-else class="cc-collabpop__body">
          <button
            v-for="item in items"
            :key="`${item.kind}-${item.id}`"
            type="button"
            class="cc-collabpop__item"
            @click="goDetail(item)"
          >
            <span class="cc-collabpop__icon">{{ item.kind === 'fork' ? '🤖' : '⇄' }}</span>
            <span class="cc-collabpop__main">
              <span class="cc-collabpop__name">{{ item.name }}</span>
              <span class="cc-collabpop__meta">
                {{ item.kind === 'fork' ? '子Agent（fork）' : '委托（agent_invoke）' }}
                <template v-if="statusLabel(item)"> · {{ statusLabel(item) }}</template>
                <template v-if="item.fileCount"> · {{ item.fileCount }} 个文件变更</template>
              </span>
            </span>
            <span class="cc-collabpop__go">查看</span>
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'
import type { CollaborationRef } from '../utils/collaboration'

defineProps<{ items: CollaborationRef[] }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const router = useRouter()

/** 状态文案（与面板、消息标签保持同一口径） */
function statusLabel(item: CollaborationRef): string {
  switch (item.status) {
    case 'running': return '运行中'
    case 'completed': return '已完成'
    case 'failed': return '失败'
    case 'timeout': return '超时'
    case 'cancelled': return '已取消'
    default: return ''
  }
}

/** 进入详情页（路由已在 CollaborationRef 里算好，组件不拼字符串） */
function goDetail(item: CollaborationRef) {
  emit('close')
  void router.push(item.route)
}
</script>

<style scoped>
.cc-collabpop__mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.32);
}

.cc-collabpop {
  width: min(520px, calc(100vw - 40px));
  max-height: min(560px, calc(100vh - 80px));
  display: flex;
  flex-direction: column;
  background: var(--card);
  border: 1px solid var(--border);
  border-radius: 12px;
  box-shadow: 0 18px 48px rgba(0, 0, 0, 0.18);
  overflow: hidden;
}

.cc-collabpop__head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid var(--border);
}

.cc-collabpop__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1, #111827);
}

.cc-collabpop__count {
  font-size: 11.5px;
  color: var(--text-2);
}

.cc-collabpop__head .cc-icon-btn {
  margin-left: auto;
}

.cc-collabpop__empty {
  padding: 28px 16px;
  text-align: center;
  font-size: 12.5px;
  color: var(--text-2);
}

.cc-collabpop__body {
  padding: 8px;
  overflow: auto;
}

.cc-collabpop__item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.cc-collabpop__item:hover {
  background: var(--bg-sub);
}

.cc-collabpop__icon {
  flex: none;
  width: 22px;
  text-align: center;
}

.cc-collabpop__main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.cc-collabpop__name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text-1, #111827);
  /* 名称允许折行（原来是单行省略）：子Agent / 委托名常带中文长描述，
     弹层只有一列宽，截断后看不出派的是哪个，用户反馈过「名字显示不全」。
     折行后仍受父级 min-width: 0 约束，不会把「查看」按钮挤出去。 */
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
  line-height: 1.45;
}

.cc-collabpop__meta {
  font-size: 11.5px;
  color: var(--text-2);
}

.cc-collabpop__go {
  flex: none;
  font-size: 11.5px;
  color: var(--accent, #2563eb);
}
</style>
