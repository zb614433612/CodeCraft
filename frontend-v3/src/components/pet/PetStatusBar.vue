<!--
  桌宠状态条（五态徽标 + 总开关 + hint + 状态说明句）
  ----------------------------------------------------------------------------
  · 徽标 = 圆点（语义色）+ 文案，不靠颜色单独传达状态（UX-AC20 / 02 §10.1）
  · 五态文案逐字取自 03 §7.2-B（含全角括号），不得改写
  · 状态说明句（EX-53）按五态切换；显示中为空
  · 浏览器端（unsupported）整个容器禁用 + opacity .55（UI-AC6）
-->
<script setup lang="ts">
import { computed } from 'vue'
import type { PetUiStatus } from '../../utils/pet'

const props = defineProps<{
  status: PetUiStatus
  enabled: boolean
  disabled?: boolean
}>()
const emit = defineEmits<{ (e: 'toggle', next: boolean): void }>()

const BADGE: Record<PetUiStatus, string> = {
  visible: '显示中',
  hiddenSession: '已隐藏（本次运行）',
  hiddenFullscreen: '已隐藏（全屏应用占用中）',
  closed: '已关闭',
  unsupported: '仅桌面端可用'
}

const DESC: Record<PetUiStatus, string> = {
  visible: '',
  hiddenSession: '本次运行内不再显示；点上方「显示桌宠」可立刻回来（形象、位置、尺寸都不变）。',
  hiddenFullscreen: '检测到全屏应用，桌宠已临时让位；退出全屏后自动回来。若想让它在全屏时也显示，点「显示桌宠」，本次全屏会话内不再自动隐藏（也可在下方关掉「全屏应用时自动隐藏」）。',
  closed: '总开关已关闭，重启应用也不会出现；打开开关即可按上次的形象与位置回来。',
  unsupported: '当前是浏览器访问；桌宠只在桌面端（Electron 客户端）创建，浏览器端不显示、也不报错。'
}

const badgeClass: Record<PetUiStatus, string> = {
  visible: 'is-visible',
  hiddenSession: 'is-hidden-sess',
  hiddenFullscreen: 'is-hidden-fs',
  closed: 'is-closed',
  unsupported: 'is-unsupported'
}

const badgeText = computed(() => BADGE[props.status])
const badgeCls = computed(() => badgeClass[props.status])
const desc = computed(() => DESC[props.status])

function onToggle () {
  if (props.disabled) return
  emit('toggle', !props.enabled)
}
</script>

<template>
  <section class="cc-pet-status-wrap">
    <div class="cc-pet-status" :class="{ 'is-disabled': disabled }">
      <span class="cc-pet-badge" :class="badgeCls">
        <span class="cc-pet-badge__dot" aria-hidden="true" />
        {{ badgeText }}
      </span>
      <span class="cc-sep-v" aria-hidden="true" />
      <span class="cc-pet-status__label">桌宠总开关</span>
      <button
        class="cc-switch"
        :class="{ 'is-on': enabled, 'is-readonly': disabled }"
        type="button"
        role="switch"
        :aria-checked="enabled"
        aria-label="桌宠总开关"
        :disabled="disabled"
        @click="onToggle"
      />
      <span class="cc-pet-status__hint">关闭后重启应用也不会出现</span>
    </div>
    <p v-if="desc" class="cc-pet-status__desc">{{ desc }}</p>
  </section>
</template>
