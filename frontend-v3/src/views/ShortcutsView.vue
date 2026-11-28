<!--
  快捷键说明页
  ----------------------------------------------------------------------------
  数据全部来自 utils/shortcuts.ts（单一真相源），本组件只负责渲染。
  这样将来加/改键位时只改数据文件，页面自动跟上——快捷键文档最常见的失败
  就是「代码改了文档没改」，用户按了没反应还不知道为什么。

  结构沿用项目现有页面骨架（cc-page-scroll / cc-page-inner / cc-page-head），
  与设置页、关于页保持一致的视觉节奏。
-->
<template>
  <div class="cc-page-scroll cc-keys">
    <div class="cc-page-inner">
      <div class="cc-page-head">
        <div class="cc-page-head__icon">
          <svg class="cc-i"><use href="#i-keyboard" /></svg>
        </div>
        <div>
          <h1 class="cc-page-head__title">快捷键</h1>
          <p class="cc-page-head__sub">
            全部快捷键速查。按使用场景分组，标注了各自在哪个上下文生效。
          </p>
        </div>
      </div>

      <!-- 统计 -->
      <div class="cc-stats-inline" style="margin-bottom: var(--sp-4)">
        <span>分组 <b>{{ groups.length }}</b></span><span class="cc-dot" />
        <span>快捷键 <b>{{ totalCount }}</b></span>
      </div>

      <!-- 分组 -->
      <section v-for="group in groups" :key="group.title" class="cc-keys__group">
        <header class="cc-keys__head">
          <span class="cc-keys__icon">
            <svg class="cc-i cc-i--sm"><use :href="'#' + group.icon" /></svg>
          </span>
          <div class="cc-keys__titles">
            <h2 class="cc-keys__title">{{ group.title }}</h2>
            <p class="cc-keys__scope">{{ group.scope }}</p>
          </div>
        </header>

        <div class="cc-keys__list">
          <div v-for="item in group.items" :key="item.label" class="cc-keys__row">
            <div class="cc-keys__combo">
              <template v-for="(key, i) in item.keys" :key="key">
                <kbd class="cc-keys__kbd">{{ key }}</kbd>
                <span v-if="i < item.keys.length - 1" class="cc-keys__plus">+</span>
              </template>
            </div>
            <div class="cc-keys__desc">
              <span class="cc-keys__label">{{ item.label }}</span>
              <span v-if="item.note" class="cc-keys__note">{{ item.note }}</span>
            </div>
          </div>
        </div>
      </section>

      <p class="cc-keys__footer">{{ platformNote }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { PLATFORM_NOTE, SHORTCUT_GROUPS } from '../utils/shortcuts'

const groups = SHORTCUT_GROUPS
const platformNote = PLATFORM_NOTE

const totalCount = computed(() => groups.reduce((sum, g) => sum + g.items.length, 0))
</script>
