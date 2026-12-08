<!--
  终端标签组（一个位置里的多个终端）
  ----------------------------------------------------------------------------
  结构：顶部标签栏（每个终端一个标签 + 「新建」）→ 下面若干个 TerminalPanel。

  为什么要标签栏：
    · 之前「一个位置只能有一个终端」—— TerminalPanel 实例本身就是会话，想开第二个
      只能把第一个关掉；现在会话在池子里，标签栏只是它们的视图切换器；
    · 关闭语义集中在标签的 × 上：抽屉切 tab、面板最小化、工作区切标签都只是
      把视图摘下来，会话继续跑（见 composables/terminals.ts 的说明）。

  为什么 v-show 而不是 v-if：
    v-if 会让 TerminalPanel 卸载/重建，虽然会话本身保活，但每次切换都要走一次
    attach + fit，还会多一帧闪烁。v-show 只是 display:none，切回来只剩一次 fit。
    隐藏的终端首次挂载时不会 open（容器尺寸为 0），等真正显示时再由 ResizeObserver 挂上。
-->
<template>
  <div class="cc-termws">
    <div class="cc-termws__tabs" role="tablist" aria-label="终端列表">
      <button
        v-for="item in sessions"
        :key="item.id"
        type="button"
        role="tab"
        class="cc-termws__tab"
        :class="{ 'is-on': item.id === activeId }"
        :aria-selected="item.id === activeId"
        :title="item.cwd || item.title"
        @click="activateTab(item.id)"
      >
        <span class="cc-termws__tab-name">{{ item.title }}</span>
        <span
          class="cc-termws__tab-close"
          role="button"
          :aria-label="`关闭 ${item.title}`"
          :title="`关闭 ${item.title}（结束该会话）`"
          @click.stop="closeTab(item.id)"
        >
          <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
        </span>
      </button>

      <button type="button" class="cc-termws__new" title="新建终端" aria-label="新建终端" @click="createTab">
        <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div class="cc-termws__body">
      <TerminalPanel
        v-for="item in sessions"
        v-show="item.id === activeId"
        :key="item.id"
        :session-id="item.id"
        :scope="scope"
        :root="root"
      />

      <div v-if="!sessions.length" class="cc-termws__empty">
        <!--
          提示其他位置还有终端在跑：三个位置的会话池是隔开的（一个 xterm 实例只能挂在
          一个父节点下，两处同时渲染会互抢 DOM），所以「对话视角开着终端、切到代码视角是空的」
          是预期行为。不写清楚的话，用户会以为终端被关掉了。
        -->
        <p class="cc-termws__empty-text">
          当前视角没有终端{{ otherRunningCount ? `（其他位置还有 ${otherRunningCount} 个在后台运行）` : '' }}
        </p>
        <button type="button" class="cc-btn cc-btn--ghost" @click="createTab">新建终端</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted } from 'vue'
import TerminalPanel from './TerminalPanel.vue'
import {
  acquire,
  activate,
  activeOf,
  close,
  fit,
  focusSession,
  getSession,
  sessionsOf,
  type TerminalScope
} from '../composables/terminals'

const props = withDefaults(
  defineProps<{
    /** 归属位置：三处终端各自一组会话，互不串台 */
    scope: TerminalScope
    /** 新建终端时的默认工作目录 */
    root?: string
  }>(),
  { root: '' }
)

const sessions = computed(() => sessionsOf(props.scope))
const activeId = computed(() => activeOf(props.scope))

/** 全部位置：用于空态提示「你的终端没丢，只是在别的面板里」 */
const ALL_SCOPES: TerminalScope[] = ['drawer', 'ide', 'workspace']

const otherRunningCount = computed(() =>
  ALL_SCOPES.filter(scope => scope !== props.scope)
    .reduce((sum, scope) => sum + sessionsOf(scope).length, 0)
)

/** 第一次挂载：没有会话就建一个，否则用户打开终端看到的是空壳 */
onMounted(() => {
  if (!sessionsOf(props.scope).length) acquire(props.scope, props.root)
})

function createTab() {
  acquire(props.scope, props.root)
}

function activateTab(id: string) {
  activate(id)
  /*
   * 切过去后把焦点交给终端：用户点标签就是为了接着敲命令，还要再点一下屏幕很反直觉。
   * 等一帧：v-show 刚变可见，容器尺寸还没算出来，此时 fit 会算出旧尺寸。
   */
  void nextTick(() => {
    requestAnimationFrame(() => {
      const session = getSession(id)
      if (!session) return
      fit(session)
      focusSession(session)
    })
  })
}

function closeTab(id: string) {
  close(id)
}
</script>

<style scoped>
.cc-termws {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

/* ---------------- 标签栏 ---------------- */
.cc-termws__tabs {
  flex: none;
  display: flex;
  align-items: center;
  gap: 2px;
  height: 28px;
  padding: 0 var(--sp-1);
  border-bottom: 1px solid var(--border);
  overflow-x: auto;
  /* 标签多到放不下时横向滚动，但不显示滚动条：28px 高的条上再挤出滚动条太脏 */
  scrollbar-width: none;
}

.cc-termws__tabs::-webkit-scrollbar {
  display: none;
}

.cc-termws__tab {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  flex: none;
  max-width: 128px;
  height: 22px;
  padding: 0 2px 0 var(--sp-2);
  border: none;
  border-radius: var(--r-xs);
  background: transparent;
  color: var(--text-3);
  font-size: var(--fs-xs);
  cursor: pointer;
  transition: background var(--dur-2), color var(--dur-2);
}

.cc-termws__tab:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-termws__tab.is-on {
  background: var(--accent-lt);
  color: var(--accent);
}

.cc-termws__tab-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-termws__tab-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: 16px;
  height: 16px;
  border-radius: var(--r-xs);
  opacity: 0.55;
  transition: opacity var(--dur-1), background var(--dur-1);
}

.cc-termws__tab-close:hover {
  opacity: 1;
  background: color-mix(in srgb, var(--danger) 14%, transparent);
  color: var(--danger);
}

.cc-termws__tab-close .cc-i {
  width: 10px;
  height: 10px;
}

.cc-termws__new {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: none;
  width: 22px;
  height: 22px;
  border: none;
  border-radius: var(--r-xs);
  background: transparent;
  color: var(--text-3);
  cursor: pointer;
  transition: background var(--dur-2), color var(--dur-2);
}

.cc-termws__new:hover {
  background: var(--card-2);
  color: var(--accent);
}

/* ---------------- 终端区 ---------------- */
.cc-termws__body {
  position: relative;
  flex: 1;
  min-height: 0;
}

.cc-termws__empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--sp-3);
  height: 100%;
  color: var(--text-3);
  font-size: var(--fs-sm);
}
</style>
