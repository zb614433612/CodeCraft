<!--
  桌宠右键菜单（7 项 4 组）—— 纯展示，无状态
  ----------------------------------------------------------------------------
  · 定位与宽度由父层的 `:style="menuStyle"` 传入（组件自身不接 top/left/visible）
  · 是否渲染由父层 `v-if="menuVisible"` 决定；退场动画用 `leaving` 类
  · 顺序定稿（02 §6.7 / UI-AC46，现 8 项 4 组；「开始值守」为 2026-12-21 新增入口）：形象（换一个形象（下一个）/ 选择形象…）｜ 桌宠（跟我说话… / 结束值守）｜ 显示（隐藏（本次运行） / 关闭桌宠）｜ 主界面（打开主界面）
  · 「关闭桌宠」是危险项（--pw-danger）
  · 不 import 任何 CSS（样式在 assets/pet-window.css）
-->
<script setup lang="ts">
import { computed } from 'vue'

interface MenuItem {
  key: string
  label: string
  danger?: boolean
  /** 第二版：禁用态（跟我说话…/结束值守） */
  disabled?: boolean
  /** 14×14 线性图标路径（stroke: currentColor） */
  path: string
}

const props = defineProps<{
  leaving?: boolean
  llmEnabled?: boolean
  watching?: boolean
  /** 「开始值守」第二级：非空时菜单内容切为「值守目标」清单（点哪个盯哪个，2026-12-21） */
  scopes?: Array<{ id: number; title: string }>
}>()
const emit = defineEmits<{ (e: 'pick', key: string): void }>()

/* 第二版：**7 项 4 组**（02 §6.7）：「桌宠」组插在「形象」与「显示」之间。
 * 禁用态：跟我说话…（petLlmEnabled=false）/ 结束值守（非值守时）。
 * ★ REQ-20261220-001：两项的禁用依据必须由父层**显式传 props**（Vue 对缺失的 Boolean prop 取 false，
 *   正是 D-1「两项恒灰」的成因）→ 严格判定 `!(x === true)`，禁止 `!== false` / 隐式真值。 */
const GROUPS = computed<Array<{ title: string; items: MenuItem[] }>>(() => {
  // 2026-12-21：值守简化 —— 「开始值守」点下去把菜单内容换成「值守目标」清单（同一个覆盖层里直接选），
  // 不再弹值守卡片/确认卡；选完就是一个 watchPick:<id> 的 key。
  const scopes = props.scopes || []
  if (scopes.length) {
    return [
      {
        title: '值守目标',
        items: scopes.map(s => ({ key: 'watchPick:' + s.id, label: s.title, path: 'M3.5 8.5l3 3 6-7' }))
      }
    ]
  }
  return [
  {
    title: '形象',
    items: [
      { key: 'next', label: '换一个形象（下一个）', path: 'M4 8h9M10 4.5 13.5 8 10 11.5' },
      { key: 'choose', label: '选择形象…', path: 'M3 5.5h10v7H3zM5 9.5h6' }
    ]
  },
  {
    title: '桌宠',
    items: [
      { key: 'talk', label: '跟我说话…', disabled: !(props.llmEnabled === true), path: 'M3 4.5h10v6H6l-3 2.5v-8.5z' },
      { key: 'watchStart', label: '开始值守', disabled: props.watching === true, path: 'M8 3.5v9M3.5 8h9' },
      { key: 'watchStop', label: '结束值守', disabled: !(props.watching === true), path: 'M4 4l8 8M12 4l-8 8' }
    ]
  },
  {
    title: '显示',
    items: [
      { key: 'hide', label: '隐藏（本次运行）', path: 'M2.5 8s2.2-3.5 5.5-3.5S13.5 8 13.5 8s-2.2 3.5-5.5 3.5S2.5 8 2.5 8zM8 9.8a1.8 1.8 0 1 0 0-3.6 1.8 1.8 0 0 0 0 3.6z' },
      { key: 'close', label: '关闭桌宠', danger: true, path: 'M3.5 3.5l9 9M12.5 3.5l-9 9' }
    ]
  },
  {
    title: '主界面',
    items: [
      { key: 'main', label: '打开主界面', path: 'M3 4.5h10v8H3zM5.5 8h5' }
    ]
  }
  ]
})

function onPick (key: string) {
  emit('pick', key)
}
</script>

<template>
  <!-- ⚠ BUG-11：菜单内的 pointerdown / mousedown 不得冒泡到 .pw-root（那里的 onPointerDown
       会把菜单当成「点宠物」直接关掉 → 按钮在 click 之前被移除 → 菜单项全失效）。 -->
  <div
    class="pw-menu"
    :class="{ 'is-leaving': leaving }"
    role="menu"
    @pointerdown.stop
    @mousedown.stop
    @contextmenu.stop.prevent
  >
    <template v-for="(group, gi) in GROUPS" :key="group.title">
      <div v-if="gi > 0" class="pw-menu__sep" role="separator" />
      <div class="pw-menu__group">{{ group.title }}</div>
      <button
        v-for="item in group.items"
        :key="item.key"
        class="pw-menu__item"
        :class="{ 'is-danger': item.danger, 'is-disabled': item.disabled }"
        :disabled="item.disabled"
        role="menuitem"
        type="button"
        @click.stop="onPick(item.key)"
      >
        <svg class="pw-menu__icon" viewBox="0 0 16 16" fill="none" stroke="currentColor"
             stroke-width="1.3" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path :d="item.path" />
        </svg>
        <span>{{ item.label }}</span>
      </button>
    </template>
  </div>
</template>
