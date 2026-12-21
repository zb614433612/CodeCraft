<!--
  `/pet` 页（桌宠设置）
  ----------------------------------------------------------------------------
  7 个区块（02 §3.1）：页头 / 状态条 / 形象 / 显示设置 / 互动说明 / toast / 页脚声明。
  本组件**只做布局与绑定**：状态与动作全在 usePetPage（页面不推导 status —— 红线 1）。
  颜色全部 var(--…)，tokens.css 零改动；新样式只在 app.css 的 §58 一节里。
-->
<script setup lang="ts">
import { computed } from 'vue'
import PetStatusBar from '../components/pet/PetStatusBar.vue'
import PetAvatarCard from '../components/pet/PetAvatarCard.vue'
import PetChatPanel from '../components/pet/PetChatPanel.vue'
import PetWatchPanel from '../components/pet/PetWatchPanel.vue'
import PetPendingTable from '../components/pet/PetPendingTable.vue'
import { usePetPage } from '../composables/usePetPage'
import { AVATARS, allCredits } from '../utils/pet-avatars'
import type { PetSettings } from '../utils/pet'

const {
  snapshot, supported, paused, uiStatus, settings, btnLabel, controlsDisabled,
  selectedAvatarId, headerAction, selectAvatar, setScale, previewOpacity, commitOpacity,
  toggleEnabled, toggleAlwaysOnTop, toggleHideOnFullscreen, resetPosition, patchSettings
} = usePetPage()

/** 三个新区块写设置的口子（失败时 usePetPage 已弹 toast，这里只保证 Promise 不挂） */
async function patch (p: Partial<PetSettings>) {
  await patchSettings(p)
}

const credits = allCredits()
const cards = computed(() => AVATARS)
const empty = computed(() => AVATARS.length === 0)
const SCALES: Array<{ key: PetSettings['scale']; label: string }> = [
  { key: 'sm', label: '小 120' },
  { key: 'md', label: '中 160' },
  { key: 'lg', label: '大 200' }
]

function onRangeInput (e: Event) {
  previewOpacity(Number((e.target as HTMLInputElement).value))
}
function onRangeChange (e: Event) {
  commitOpacity(Number((e.target as HTMLInputElement).value))
}
</script>

<template>
  <div class="cc-page-scroll cc-pet">
    <div class="cc-page-inner">
      <!-- ① 页头 -->
      <div class="cc-page-head">
        <div class="cc-page-head__icon">
          <svg class="cc-i"><use href="#i-pet" /></svg>
        </div>
        <div>
          <h1 class="cc-page-head__title">桌宠</h1>
          <p class="cc-page-head__sub">桌面上常驻的 Q 版 AI 形象；设置仅保存在本机</p>
        </div>
        <div class="cc-page-head__actions">
          <button class="cc-btn cc-btn--primary" type="button" :disabled="controlsDisabled" @click="headerAction">
            {{ btnLabel }}
          </button>
        </div>
      </div>

      <!-- 提示条：浏览器端 / 读取失败（两者可同时存在） -->
      <div v-if="!supported" class="cc-pet-alert cc-pet-alert--info">
        桌宠仅在桌面端（Electron 客户端）可用，当前为浏览器访问，无法创建桌面宠物窗口
      </div>
      <div v-if="supported && snapshot.readFailed" class="cc-pet-alert cc-pet-alert--warn">
        本机设置读取失败，已使用默认值
      </div>

      <!-- ② 状态条 -->
      <PetStatusBar
        :status="uiStatus"
        :enabled="settings.enabled"
        :disabled="controlsDisabled"
        @toggle="toggleEnabled"
      />

      <!-- ③ 形象 -->
      <section class="cc-look-card cc-pet-look">
        <header class="cc-look-card__head">
          <span class="cc-look-card__icon">
            <svg class="cc-i cc-i--sm"><use href="#i-agent" /></svg>
          </span>
          <div>
            <div class="cc-look-card__title">形象</div>
            <div class="cc-look-card__desc">点一张卡就换；每张卡都在循环播待机动效，鼠标悬停会播一次点击互动</div>
          </div>
          <span class="cc-look-card__hint">5 套 · 全部内置离线</span>
        </header>

        <div v-if="empty" class="cc-pet-empty">暂无内置形象</div>
        <div v-else class="cc-pet-grid">
          <PetAvatarCard
            v-for="a in cards"
            :key="a.id"
            :avatar="a"
            :selected="a.id === selectedAvatarId"
            :disabled="!supported"
            :paused="paused"
            @select="selectAvatar"
          />
        </div>
      </section>

      <!-- ④ 显示设置 -->
      <section class="cc-look-card cc-pet-look">
        <header class="cc-look-card__head">
          <span class="cc-look-card__icon">
            <svg class="cc-i cc-i--sm"><use href="#i-cog" /></svg>
          </span>
          <div>
            <div class="cc-look-card__title">显示设置</div>
            <div class="cc-look-card__desc">改动立刻生效（≤1 秒）；设置仅保存在本机</div>
          </div>
        </header>

        <div class="cc-pet-settings" :class="{ 'is-disabled': controlsDisabled }">
          <div class="cc-pet-settings__col">
            <div class="cc-pet-row">
              <span class="cc-pet-row__label">尺寸</span>
              <div class="cc-seg">
                <button
                  v-for="s in SCALES"
                  :key="s.key"
                  type="button"
                  :class="{ 'is-active': settings.scale === s.key }"
                  :disabled="controlsDisabled"
                  @click="setScale(s.key)"
                >
                  {{ s.label }}
                </button>
              </div>
              <span class="cc-pet-row__hint">改尺寸保持中心点不变</span>
            </div>

            <div class="cc-look-range">
              <span class="cc-look-range__label">不透明度</span>
              <input
                type="range"
                min="40"
                max="100"
                step="10"
                :value="settings.opacity"
                :disabled="controlsDisabled"
                aria-label="不透明度"
                @input="onRangeInput"
                @change="onRangeChange"
              />
              <span class="cc-look-range__val">{{ settings.opacity }}%</span>
            </div>

            <div class="cc-pet-row">
              <span class="cc-pet-row__label">位置</span>
              <button class="cc-btn" type="button" :disabled="controlsDisabled" @click="resetPosition">
                重置位置
              </button>
              <span class="cc-pet-row__hint">回到主显示器右下角（右 16 / 底 16）</span>
            </div>
          </div>

          <div class="cc-pet-settings__sep" aria-hidden="true" />

          <div class="cc-pet-settings__col">
            <div class="cc-switch-row">
              <div class="cc-switch-row__text">
                <div class="cc-switch-row__title">置顶</div>
                <div class="cc-switch-row__desc">关掉后会被其它窗口正常遮挡（仍可点、仍穿透）</div>
              </div>
              <button
                class="cc-switch"
                :class="{ 'is-on': settings.alwaysOnTop, 'is-readonly': controlsDisabled }"
                type="button"
                role="switch"
                :aria-checked="settings.alwaysOnTop"
                aria-label="置顶"
                :disabled="controlsDisabled"
                @click="toggleAlwaysOnTop(!settings.alwaysOnTop)"
              />
            </div>
            <div class="cc-switch-row">
              <div class="cc-switch-row__text">
                <div class="cc-switch-row__title">全屏应用时自动隐藏</div>
                <div class="cc-switch-row__desc">前台出现全屏应用时自动让位，退出全屏自动回来</div>
              </div>
              <button
                class="cc-switch"
                :class="{ 'is-on': settings.hideOnFullscreen, 'is-readonly': controlsDisabled }"
                type="button"
                role="switch"
                :aria-checked="settings.hideOnFullscreen"
                aria-label="全屏应用时自动隐藏"
                :disabled="controlsDisabled"
                @click="toggleHideOnFullscreen(!settings.hideOnFullscreen)"
              />
            </div>
          </div>
        </div>

        <p class="cc-pet-note">不透明度只作用于宠物本体；右键菜单与提示气泡恒为 100% 不透明</p>
      </section>

      <!-- ⑤ 跟我说话（只看记录 + 开关 / 模型选择） -->
      <PetChatPanel :settings="settings" :patch="patch" />

      <!-- ⑥ 值守记录（只看记录；值守在桌宠右键菜单里开始 / 结束） -->
      <PetWatchPanel :settings="settings" :patch="patch" />

      <!-- ⑦ 待处理授权（第二版） -->
      <PetPendingTable />

      <!-- ⑧ 互动说明 -->
      <section class="cc-look-card cc-pet-look">
        <header class="cc-look-card__head">
          <span class="cc-look-card__icon">
            <svg class="cc-i cc-i--sm"><use href="#i-target" /></svg>
          </span>
          <div>
            <div class="cc-look-card__title">怎么跟它互动</div>
          </div>
        </header>
        <ul class="cc-pet-helps">
          <li>左键点我 = 互动</li>
          <li>右键点我 = 菜单（换形象 / 隐藏 / 关闭…）</li>
          <li>按住拖我 = 移动位置</li>
        </ul>
      </section>

      <!-- ⑦ 页脚声明：第 1 行固定句（逐字），第 2 行起由素材清单的 credit 渲染 -->
      <footer class="cc-pet-foot">
        <p>本页形象为原创 Q 版二次创作，与各 AI 品牌官方无关，非官方形象，仅供个人使用。</p>
        <p v-for="c in credits" :key="c.name">形象素材：{{ c.text }}</p>
      </footer>
    </div>
  </div>
</template>
