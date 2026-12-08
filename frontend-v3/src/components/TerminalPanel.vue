<!--
  终端视图（xterm 容器）
  ----------------------------------------------------------------------------
  这一层只做三件事：把会话的 host 挂进自己的容器、把容器尺寸变化同步给 xterm、
  挂载 / 卸载时 attach / detach。

  会话本身（xterm 实例 + PTY 进程 + 输出缓冲）活在 composables/terminals.ts 的池子里，
  组件卸载不会结束终端 —— 所以「收起抽屉 / 切走标签 / 最小化面板」都不再杀掉 shell，
  只有终端标签栏上的 × 才是真正的关闭。

  ★ 为什么不在这里 new Terminal：那样组件就是会话，卸载即销毁（改造前的行为）。
  ★ v-show 隐藏时容器尺寸为 0，此时不能 open（xterm 会把行列算成 1×1，切回来变一条缝），
    所以首次挂载要等 ResizeObserver 报出真实尺寸。
-->
<template>
  <div class="cc-xterm">
    <div ref="hostRef" class="cc-xterm__screen" />
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  acquire,
  applyTheme,
  attach,
  close as closeSession,
  detach,
  fit,
  focusSession,
  restartForRoot,
  terminalTheme,
  type TerminalScope,
  type TerminalSession
} from '../composables/terminals'
/* 工作区终端标签被关掉时，由 store 回调通知这里结束对应会话（见 workspace.ts 的注册表注释） */
import { registerTerminalTabCloser } from '../store/workspace'

const props = withDefaults(
  defineProps<{
    /** 会话 id：池子里同 id 唯一（工作区标签直接拿标签 id 当会话 id） */
    sessionId: string
    /** 归属位置：三处终端各自一组会话 */
    scope?: TerminalScope
    /** 工作目录（仅新建会话时使用，已存在则忽略） */
    root?: string
  }>(),
  { scope: 'drawer', root: '' }
)

const hostRef = ref<HTMLElement | null>(null)
let session: TerminalSession | null = null
let observer: ResizeObserver | null = null
/** 注销「终端标签被关掉」回调的句柄 */
let offTabCloser: (() => void) | null = null
/** 只在第一次真正挂上时抢焦点：之后切回来再抢会把用户正在打的字顶掉 */
let focusedOnce = false

function tryAttach() {
  const el = hostRef.value
  if (!el || !session) return
  if (!el.clientWidth || !el.clientHeight) return
  attach(session, el)
  fit(session)
  if (!focusedOnce) {
    focusedOnce = true
    focusSession(session)
  }
}

onMounted(() => {
  session = acquire(props.scope, props.root, { id: props.sessionId })
  applyTheme(session)
  tryAttach()

  /*
   * 工作区里关终端标签走的是 store 的 closeTab：它只负责挪标签，不知道怎么结束 shell。
   * 这里登记一个回调，把「标签没了」转成「会话关掉」；没打开过终端的会话不存在，也就没人需要通知。
   */
  offTabCloser = registerTerminalTabCloser(tabId => {
    if (!session || tabId !== props.sessionId) return
    closeSession(tabId)
  })

  if (hostRef.value) {
    // 容器从 display:none 变可见（切标签、展开面板）时尺寸从 0 变化 → 这里补一次挂载与 fit
    observer = new ResizeObserver(() => {
      tryAttach()
      if (session) fit(session)
    })
    observer.observe(hostRef.value)
  }
})

onBeforeUnmount(() => {
  observer?.disconnect()
  observer = null
  offTabCloser?.()
  offTabCloser = null
  // 只摘下 host，会话与 PTY 继续活着
  if (session) detach(session)
  session = null
})

/** 外观设置里的 light / dark / auto 切换实时生效 */
watch(terminalTheme, () => {
  if (session) applyTheme(session)
})

/** 切换 Agent（工作目录变化）才重置，用户在终端里 cd 到别处不受影响 */
watch(
  () => props.root,
  value => {
    if (session) restartForRoot(session, value)
  }
)
</script>
