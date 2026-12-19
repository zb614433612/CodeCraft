<!--
  桌宠悬浮窗根组件：只做胶水与布局绑定
  ----------------------------------------------------------------------------
  · 几何/手势/状态机/命中上报在 usePetWindow；菜单在 usePetMenu（两者互不 import）
  · 层级：.pw-root ─┬ .pw-pet（opacity 只作用这里；**不设 overflow:hidden**）
                    ├ .pw-bubble（在 .pw-pet 作用域外 → 恒 100% 不透明）
                    └ PetMenu（同样在外 → 恒 100%）
  · 菜单打开期（.pw-overlay）由 petStyle 把舞台换到 overlay 坐标 → 宠物「原地不动」
-->
<script setup lang="ts">
import { onMounted } from 'vue'
import PetAvatar from './PetAvatar.vue'
import PetMenu from './PetMenu.vue'
import { usePetWindow } from '../../composables/usePetWindow'
import { usePetMenu } from '../../composables/usePetMenu'

const win = usePetWindow()
const menu = usePetMenu({
  getStatus: () => win.snap.value.status,
  getAvatarId: () => win.avatarId.value
})
win.bindMenu(menu)

const {
  snap, isVisible, avatarId, animState, activeTap, tapSeq, avatarSize, petStyle,
  bubbleVisible, bubbleLeaving, bubbleStyle,
  stageRef, onPointerDown, onPointerMove, onPointerUp, onContextMenu, onBubbleAction
} = win
const { menuVisible, menuPreparing, menuLeaving, menuStyle, onPick, onOverlayClick } = menu

onMounted(() => {
  // 仅 DEV_MODE 下主进程会开 DevTools；这里把命中区调试口挂出去给 06 量值（不是正式 API）
  const w = window as unknown as { __petDebug?: unknown }
  w.__petDebug = win.__debug
  void snap
})
</script>

<template>
  <div
    class="pw-root"
    :class="{ 'pw-paused': !isVisible, 'pw-pre-overlay': menuPreparing, 'pw-overlay': menuVisible }"
    @mousedown="onOverlayClick"
    @pointermove="onPointerMove"
    @pointerdown="onPointerDown"
    @pointerup="onPointerUp"
    @pointercancel="onPointerUp"
    @contextmenu="onContextMenu"
  >
    <div ref="stageRef" class="pw-pet" :style="petStyle">
      <PetAvatar
        :avatar-id="avatarId"
        :state="animState"
        :tap="activeTap"
        :seq="tapSeq"
        :size="avatarSize"
        :paused="!isVisible"
        ctx="window"
      />
    </div>

    <div
      v-if="bubbleVisible"
      class="pw-bubble"
      :class="{ 'is-leaving': bubbleLeaving }"
      :style="bubbleStyle"
      @mousedown.stop="onBubbleAction"
    >
      点我互动 · 右键更多
    </div>

    <PetMenu v-if="menuVisible" :leaving="menuLeaving" :style="menuStyle" @pick="onPick" />
  </div>
</template>
