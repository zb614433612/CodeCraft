<!--
  S5 · 个性化（主题 + 皮肤 + 字体 + 背景图）
  ----------------------------------------------------------------------------
  · 主题三档 + **皮肤分组**：清单只从 `utils/themes.ts` 读（`BASIC_THEME_OPTIONS` / `SKIN_GROUPS`），
    **不在这里另写一份**（皮肤是 tokens.css 里一段变量覆盖，切了即时生效）；
  · 字体：只从 `utils/fonts.ts` 的 `FONT_GROUPS` 读（系统自带 + 内置开源两组）；
  · 背景图：`OnboardingBgPanel`（唯一需要会话的区块，上传走现有 /api/appearance/background）；
  · 全部选择即时写入 settings store（与「外观设置」页同一套持久化）。
  · 按 PM 偏差裁定 D8：偏差 5 已恢复为「主题 + 全部皮肤 + 完整字体清单 + 背景图」。
-->
<template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>个性化</h2>
      <p class="ob-lead">挑一套喜欢的观感，随时可在「外观设置」里改。</p>
    </header>

    <div class="ob-prefs">
      <!-- 主题 + 皮肤 -->
      <section class="ob-panel ob-panel--theme">
        <div class="ob-panel__head">
          <div class="ob-panel__t">
            <span class="ob-ico-tile"><svg class="ob-icon"><use href="#obi-brush" /></svg></span>
            <div>
              <h3>主题</h3>
              <small>当前：<b>{{ themeText }}</b></small>
            </div>
          </div>
          <div class="ob-basic">
            <button
              v-for="opt in BASIC_THEME_OPTIONS"
              :key="opt.value"
              class="ob-chip"
              type="button"
              :class="{ 'is-on': settings.theme === opt.value }"
              @click="settings.setTheme(opt.value)"
            >
              {{ opt.label }}
            </button>
          </div>
        </div>

        <div class="ob-skins">
          <div v-for="group in SKIN_GROUPS" :key="group.key" class="ob-skingroup">
            <p class="ob-panel__note">{{ group.title }}（{{ group.skins.length }} 套）</p>
            <div class="ob-basic">
              <button
                v-for="skin in group.skins"
                :key="skin.id"
                class="ob-chip"
                type="button"
                :title="skin.label"
                :class="{ 'is-on': settings.theme === skin.id }"
                @click="settings.setTheme(skin.id)"
              >
                {{ skin.label }}
              </button>
            </div>
          </div>
        </div>
      </section>

      <!-- 字体 -->
      <section class="ob-panel ob-panel--font">
        <div class="ob-panel__head">
          <div class="ob-panel__t">
            <span class="ob-ico-tile"><svg class="ob-icon"><use href="#obi-type" /></svg></span>
            <div>
              <h3>字体</h3>
              <small>当前：<b>{{ fontText }}</b></small>
            </div>
          </div>
        </div>

        <div v-for="group in FONT_GROUPS" :key="group.key" class="ob-fontgroup">
          <p class="ob-panel__note">{{ group.title }} · {{ group.hint }}</p>
          <div class="ob-basic">
            <button
              v-for="font in group.options"
              :key="font.id"
              class="ob-chip"
              type="button"
              :class="{ 'is-on': settings.fontFamily === font.id }"
              @click="settings.setFontFamily(font.id)"
            >
              {{ font.label }}
            </button>
          </div>
        </div>

        <div class="ob-preview">
          <span class="ob-preview__tag">实时预览</span>
          <p class="ob-preview__text">把想法敲成现实。<br />The quick brown fox · 0123456789</p>
        </div>
      </section>
    </div>

    <OnboardingBgPanel />
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import OnboardingBgPanel from './OnboardingBgPanel.vue'
import { useSettingsStore } from '../../store/settings'
import {
  BASIC_THEME_OPTIONS,
  SKIN_GROUPS,
  themeLabel
} from '../../utils/themes'
import { FONT_GROUPS, fontLabel } from '../../utils/fonts'

const settings = useSettingsStore()

const themeText = computed(() => themeLabel(settings.theme))
const fontText = computed(() => fontLabel(settings.fontFamily))
</script>
