<!--
  S1 · 欢迎（LOGO → 标题 → 一行小字）
  ----------------------------------------------------------------------------
  S2 功能速览已拆到 `OnboardingFeatureStep.vue`（6 张卡片的演示结构见那个文件）。
  本步没有表单、没有字段校验 —— 唯一主按钮在页脚（`#nextBtn`），由 OnboardingView 负责。
-->
<template>
  <div class="ob-slide__in">
    <div class="ob-oobe">
      <div class="ob-oobe__logo">
        <span class="ob-ring"></span>
        <span class="ob-ring"></span>
        <span class="ob-oobe__mark">C</span>
      </div>
      <h1 class="ob-oobe__title ob-oobe__title--welcome">欢迎使用 CodeCraft</h1>
      <p class="ob-oobe__sub">本地运行的 AI 编程工作台</p>
    </div>
  </div>
</template>

<script setup lang="ts">
// 纯展示组件：入场动画由 onboarding.css 驱动，无需任何逻辑。
</script>
