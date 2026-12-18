/**
 * 新手引导页控制器（views/OnboardingView.vue 的全部交互逻辑）
 * ----------------------------------------------------------------------------
 * 四步流程：
 *   0 欢迎  —— LOGO → 标题幕布擦开 → 一行小字（逐段渐显）
 *   1 功能  —— 6 个功能直接以大画中画出现、演示完带着倾角归位拼满舞台（定格缩略画面）
 *   2 个性化 —— 先放一段「软件预览」过场（主题 + 字体缓缓浮现、颜色渐变），再揭幕设置页
 *   3 完成  —— 逐项浮现 + 彩带，确认后进入登录 / 主界面
 *
 * <h3>为什么是「DOM 驱动」而不是 Vue 响应式驱动</h3>
 * <p>整套演示节奏由 CSS transition / animation 挂在 class 切换上（慢进快退、定格缩略、
 * 落位柔光都靠临时加 class + 强制重排重播动画）。若交给 Vue 去重建节点，动画会被打断、
 * 「先归零再播」的重排失效。因此模板里只有静态结构与三个空容器（主题 / 字体列表由本文件
 * 用 innerHTML 生成），所有状态变化都直接操作 class / 属性 —— 与桌面静态稿完全同一套代码。</p>
 *
 * <h3>主题与字体</h3>
 * <p>主题、皮肤、字体清单全部来自全站唯一数据源 utils/themes.ts 与 utils/fonts.ts；
 * 用户在引导页里的选择直接写进 settings store（已持久化）并立即写到 &lt;html data-theme /
 * data-skin / data-font&gt;，所以离开引导页后主界面 / 登录页看到的就是刚才选的这套。</p>
 */
import { nextTick, onBeforeUnmount, onMounted, watch, type Ref } from 'vue'
import { useRouter } from 'vue-router'
import { useSettingsStore } from '../store/settings'
import {
  BASIC_THEME_OPTIONS,
  SKIN_GROUPS,
  normalizeTheme,
  resolveBase,
  resolveSkin,
  themeLabel
} from '../utils/themes'
import { FONT_OPTIONS, fontLabel, normalizeFontId } from '../utils/fonts'
import { hasToken } from '../utils/http-client'
import {
  buildSteps,
  completeOnboarding,
  computeLandingStep,
  getInstallState,
  getOnboardingStatus,
  markOnboardingStarted,
  type StepKey
} from '../utils/onboarding'

/** 基础三态主题的图标（与外观设置页同一套 symbol 名） */
const BASIC_ICONS: Record<string, string> = { light: 'i-sun', dark: 'i-moon', auto: 'i-monitor' }

/** 引导页只列 6 套系统字体（开源 7 套随应用内置，页面上用一行小字说明） */
const GUIDE_FONTS = FONT_OPTIONS.filter(f => f.group === 'system')

/** 每一屏底部主按钮的文案（演示播放中 / 过场播放中会被临时替换，见 updatePlayBtn） */
const STEPS = [
  { next: '开始探索' },
  { next: '下一步：个性化' },
  { next: '完成设置' },
  { next: '进入 CodeCraft' }
]

/**
 * 新增步（A1/A1s/A2）专用按钮文案（L-2 / 02 RW-B1）。
 * ⚠️ **不得改写 `STEPS[0..3].next`**（原 4 步文案一个字不改，AC12）。
 */
const EXTRA_NEXT: Record<string, string> = { A1: '创建账号', A1s: '登录', A2: '保存并继续' }

/** 步骤标识 ↔ `data-step` 属性值（DOM 顺序 = 0,1,a1,a1s,a2,2,3；新步不得用数值，02 N-9） */
const STEP_ATTR: Record<StepKey, string> = {
  O1: '0',
  O2: '1',
  A1: 'a1',
  A1s: 'a1s',
  A2: 'a2',
  O3: '2',
  O4: '3'
}

/** 原 4 步在 `STEPS` 里的下标（按标识取，不再用 slides 下标，L-1） */
const BASE_INDEX: Record<string, number> = { O1: 0, O2: 1, O3: 2, O4: 3 }

/**
 * 单步的校验/提交契约（A1 / A1s / A2 由页内组件注册，BUG-08）。
 */
export interface OnboardingStepSpec {
  /** 当前步是否可以前进（同时驱动 `#nextBtn` 的 disabled 视觉，BUG-10） */
  isValid: () => boolean
  /** 点了「下一步」/ 按了 Enter：true = 直接前进；false = 停留（异步提交后由桥 recompute 重新落点） */
  onNext: () => boolean
  /** 进入该步骤时调一次（BUG-15：A2 用它按需重拉模板清单 —— 此时已登录） */
  onEnter?: () => void
}

/** 页内组件（A1/A1s/A2）驱动引导页的桥（重算快照 / 步骤校验与提交） */
export interface OnboardingBridge {
  recompute: () => void
  registerStep: (key: StepKey, spec: OnboardingStepSpec) => void
  unregisterStep: (key: StepKey) => void
  /** 步骤内校验状态变了 → 刷新主按钮 disabled 视觉 */
  notifyValidity: () => void
}
let bridge: OnboardingBridge | null = null

/** 供引导页内的步骤组件调用（未挂载时返回 null） */
export function getOnboardingBridge(): OnboardingBridge | null {
  return bridge
}

/**
 * 子组件注册时**必须**拿到桥。
 *
 * <p>BUG-08 根因：桥原本写在父组件 `onMounted` 末尾，而 Vue **子组件 `onMounted` 先执行** →
 * 注册时 `bridge` 还是 null，`?.` 静默跳过 → 闸门全没注上。现在桥在 `setup` 期（子组件创建之前）
 * 就绪，拿不到直接抛错（不允许静默放行）。</p>
 */
export function requireOnboardingBridge(): OnboardingBridge {
  if (!bridge) {
    throw new Error('[onboarding] 引导桥未就绪：useOnboardingGuide 必须在子组件挂载前完成 setup')
  }
  return bridge
}

/** 第 2 步舞台：6 个格子的宽高百分比（必须与 onboarding.css 的 nth-child 规则一致） */
const TILE_W = [46, 26, 25, 26, 46, 25]
const TILE_H = [56, 41, 56, 56.5, 41.5, 41.5]

/**
 * 第 3 步过场：6 个反差大的主题，每个配一句诗 + 一种字体，慢慢浮现 → 停留 → 换下一个。
 * 第一个（id 为空）停在用户**当前**的配色上，避免一进页面就跳色。
 */
const REEL_THEMES: Array<{ id: string | null; font: string; poem: string; ms?: number }> = [
  { id: null, font: 'system', poem: '先从你现在的样子开始。', ms: 2600 },
  { id: 'paper', font: 'kai', poem: '翻到旧书那页，墨香还是温的。' },
  { id: 'sakura', font: 'youyuan', poem: '风一吹，桌面落了几片花瓣。' },
  { id: 'orange', font: 'song', poem: '阳光晒进屏幕，连代码都暖了。' },
  { id: 'aurora', font: 'fangsong', poem: '青绿色的光漫过夜，像世界在呼吸。' },
  { id: 'cyber', font: 'lishu', poem: '霓虹划开深夜，未来开始闪烁。' },
  { id: 'gold', font: 'kai', poem: '夜色如墨，只留一线鎏金。' }
]
/** 每个主题停留时长：诗句幕布擦开 2.4s + 停留 */
const REEL_THEME_MS = 3600

export function useOnboardingGuide(rootRef: Ref<HTMLElement | null>) {
  const router = useRouter()
  const settings = useSettingsStore()
  const docRoot = document.documentElement
  const mq = window.matchMedia('(prefers-color-scheme: dark)')

  /** 当前步骤（非响应式：模板不依赖它，界面全靠 class 切换） */
  const state = { step: 0 }
  let root: HTMLElement | null = null
  let slides: HTMLElement[] = []
  let stepBtns: HTMLElement[] = []
  /** 快照内的可见步骤（按显示顺序；由 buildSteps 算出） */
  let order: StepKey[] = ['O1', 'O2', 'O3', 'O4']
  /** 步骤标识 → 元素（L-1：一律按标识取，禁止 slides[2] 这类下标假设） */
  let keyEls: Partial<Record<StepKey, HTMLElement>> = {}
  /** 当前步的校验/提交契约（A1/A1s/A2 注册，BUG-08） */
  const stepSpecs: Partial<Record<StepKey, OnboardingStepSpec>> = {}
  /** 必须由页内组件接管校验的步骤：**没注册 = 不许放行**（不静默） */
  const GUARDED_STEPS: StepKey[] = ['A1', 'A1s', 'A2']
  /** 当前步标识 */
  const curKey = (): StepKey => order[state.step] ?? order[0] ?? 'O1'
  /** 主按钮文案：原 4 步走 `STEPS[].next`（不改），新增步走 `EXTRA_NEXT` */
  function nextLabelOf(key: StepKey): string {
    if (EXTRA_NEXT[key]) return EXTRA_NEXT[key]
    return STEPS[BASE_INDEX[key] ?? 0].next
  }

  /** 当前步能不能前进（无 spec 的步骤默认可进；GUARDED 步骤没注册则直接拦住） */
  function canAdvance(key: StepKey): boolean {
    const spec = stepSpecs[key]
    if (!spec) return !GUARDED_STEPS.includes(key)
    return spec.isValid()
  }

  /** 主按钮 disabled 视觉（BUG-10）：`#nextBtn` 本身就带 `.ob-btn` 类，`onboarding-v2.css` 的 `.ob-btn:disabled` 能命中 */
  function refreshNextBtn(): void {
    const btn = $('#nextBtn') as HTMLButtonElement | null
    if (!btn) return
    btn.disabled = !canAdvance(curKey())
  }

  /**
   * 「跳过引导」的就绪判定（BUG-14 二次修订）：**只有 `accountReady && modelReady` 时才真的结束引导**；
   * 否则点击「跳过引导」= **跳到阻塞点**（未建号 → A1；已建号未配模型 → A2）。
   *
   * <p>口径：账号设置（A1）与模型配置（A2）都是**强制步骤** —— 空库时允许跳过会直接跳登录页，
   * 但库里根本没有账号可登（用户原话：没账号的情况不允许跳过）。</p>
   */
  function skipReadiness(): { ok: boolean; reason: string; target: StepKey } {
    const st = getOnboardingStatus()
    const accountReady = !!st?.accountReady
    const modelReady = !!st?.modelReady
    if (!accountReady) {
      return { ok: false, reason: '账号未就绪：请先完成账号设置', target: 'A1' }
    }
    if (!modelReady) {
      return { ok: false, reason: '模型未就绪：请先完成模型配置', target: 'A2' }
    }
    return { ok: true, reason: '', target: 'O1' }
  }

  /**
   * `#skipBtn` 的提示（BUG-14 二次修订 · 用户反馈 1/2）：
   * 按钮**始终可点、外观保持原样**（不禁用、不禁用视觉、**不显示任何可见提示文字**）；
   * 这里只维护不可见的 `title`（无障碍提示）。未就绪时点击 = 跳到阻塞点，见 `onClick`。
   */
  function refreshSkipBtn(): void {
    const btn = $('#skipBtn') as HTMLButtonElement | null
    if (!btn) return
    const r = skipReadiness()
    // 上一版写过的 disabled / aria-disabled 全部复位（不再禁用按钮）
    btn.disabled = false
    btn.removeAttribute('aria-disabled')
    btn.title = r.ok ? '结束本次安装引导（账号与模型已就绪）' : r.reason
  }

  const $ = (sel: string): HTMLElement | null => (root ? (root.querySelector(sel) as HTMLElement | null) : null)
  const $$ = (sel: string): HTMLElement[] => (root ? (Array.from(root.querySelectorAll(sel)) as HTMLElement[]) : [])
  function setText(sel: string, text: string) {
    const el = $(sel)
    if (el) el.textContent = text
  }

  /* ================================================================
   * 主题 / 字体：全部走 settings store（真实保存），再写到 <html>
   * ================================================================ */

  /** Electron 原生窗口按钮只认明暗基底（与 AppShell 的 syncTheme 同一件事） */
  function syncNativeTheme() {
    const api = (window as unknown as { electronAPI?: { setTheme?: (mode: string) => void } }).electronAPI
    api?.setTheme?.(resolveBase(settings.theme, mq.matches))
  }

  let fadeTimer = 0
  /**
   * 把 settings 里的主题 / 字体应用到 &lt;html&gt; 并把当前值显示到界面。
   *
   * @param fade true=用户点选（补一段 .45s 兜底过渡）；false=直接落定（过场结束 / 恢复原选择）
   */
  function applyTheme(fade: boolean) {
    if (fade) {
      docRoot.classList.add('ob-theme-fade')
      window.clearTimeout(fadeTimer)
      fadeTimer = window.setTimeout(() => docRoot.classList.remove('ob-theme-fade'), 520)
    }
    docRoot.setAttribute('data-theme', resolveBase(settings.theme, mq.matches))
    const skin = resolveSkin(settings.theme)
    if (skin) docRoot.setAttribute('data-skin', skin)
    else docRoot.removeAttribute('data-skin')
    docRoot.setAttribute('data-font', normalizeFontId(settings.fontFamily))
    syncNativeTheme()

    setText('#themeCur', themeLabel(settings.theme))
    setText('#fontCur', fontLabel(settings.fontFamily))
    setText('#doneTheme', themeLabel(settings.theme))
    setText('#doneFont', fontLabel(settings.fontFamily))

    $$('[data-theme-id]').forEach(el =>
      el.classList.toggle('is-on', el.getAttribute('data-theme-id') === settings.theme)
    )
    $$('[data-font-id]').forEach(el =>
      el.classList.toggle('is-on', el.getAttribute('data-font-id') === settings.fontFamily)
    )
  }

  /** 渲染「浅色 / 深色 / 跟随系统」+ 19 套皮肤的分组按钮（数据来自 utils/themes.ts） */
  function buildThemeControls() {
    const basic = $('#basicThemes')
    if (basic) {
      basic.innerHTML = BASIC_THEME_OPTIONS.map(
        b =>
          `<button class="ob-basic__btn" type="button" data-theme-id="${b.value}">
             <svg class="ob-icon"><use href="#${BASIC_ICONS[b.value] ?? 'i-brush'}"></use></svg>${b.label}
           </button>`
      ).join('')
    }

    const skins = $('#skinGroups')
    if (skins) {
      skins.innerHTML = SKIN_GROUPS.map(
        (g, gi) => `
        <section class="ob-anim" style="--i:${2 + gi}">
          <h4 class="ob-skin-group__title">${g.title}</h4>
          <div class="ob-skin-grid">
            ${g.skins
              .map(
                s => `
              <button class="ob-skin" type="button" data-theme-id="${s.id}" title="${s.desc}">
                <span class="ob-skin__sw" style="background: linear-gradient(120deg, ${s.swatch.bg} 0%, ${s.swatch.bg} 40%, ${s.swatch.card} 40%, ${s.swatch.card} 58%, ${s.swatch.accent} 58%, ${s.swatch.accent} 100%)"></span>
                <span class="ob-skin__name">${s.label}</span>
              </button>`
              )
              .join('')}
          </div>
        </section>`
      ).join('')
    }
  }

  /** 渲染 6 套系统字体按钮（按钮本身就用该字体渲染名字） */
  function buildFontControls() {
    const list = $('#fontList')
    if (!list) return
    list.innerHTML = GUIDE_FONTS.map(
      f =>
        `<button class="ob-font" type="button" data-font-id="${f.id}" title="${f.desc}" style='font-family: ${f.stack}'>${f.label}</button>`
    ).join('')
  }

  /* ================================================================
   * 步骤切换
   * ================================================================ */

  function go(step: number) {
    state.step = Math.max(0, Math.min(order.length - 1, step))
    slides.forEach((el, i) => el.classList.toggle('is-active', i === state.step))
    stepBtns.forEach((el, i) => {
      el.classList.toggle('is-on', i === state.step)
      el.classList.toggle('is-done', i < state.step)
    })
    const progress = $('#progress')
    if (progress) progress.style.width = ((state.step + 1) / order.length) * 100 + '%'
    const prevBtn = $('#prevBtn')
    if (prevBtn) prevBtn.style.visibility = state.step === 0 ? 'hidden' : 'visible'
    if (slides[state.step]) slides[state.step].scrollTop = 0
    if (curKey() === 'O4') applyTheme(false)

    // 渐进式播放器：O1 播欢迎动画，O2 播功能演示，O3 先过场预览（全按标识判，L-1）
    stopSeq()
    if (reelActive) {
      clearReel()
      applyTheme(false)
    }
    slides.forEach(s => s.classList.remove('is-reeling'))
    if (curKey() === 'O1') startWelcome()
    else if (curKey() === 'O2') startFeatureShow()
    else if (curKey() === 'O3') startPrefsShowreel()
    updatePlayBtn()
    refreshNextBtn()
    refreshSkipBtn()
    // BUG-15：进入某一步时通知该步组件（A2 用它重拉模板清单 —— 只在进入 A2 时才发请求，
    // 而那时已登录：建号自动登录 / A1s 登录后 recompute → applySnapshot → go(A2)）
    stepSpecs[curKey()]?.onEnter?.()
  }

  function next() {
    if (curKey() === 'O2' && playing) {
      finishSlide()
      return
    }
    if (curKey() === 'O3' && reelActive) {
      finishReel()
      return
    }
    // L-4 / BUG-08：当前步校验未通过 → 不得前进；需要组件接管的步骤没注册 spec 时**直接拦住**
    const key = curKey()
    if (!canAdvance(key)) {
      refreshNextBtn()
      return
    }
    const spec = stepSpecs[key]
    if (spec && !spec.onNext()) {
      refreshNextBtn()
      return
    }
    if (state.step >= order.length - 1) {
      launch()
      return
    }
    go(state.step + 1)
  }

  function prev() {
    if (state.step > 0) go(state.step - 1)
  }

  /* ================================================================
   * 交互（事件委托在 .ob-root 上，键盘监听在 window）
   * ================================================================ */

  function onClick(e: MouseEvent) {
    const t = e.target instanceof Element ? e.target : null
    if (!t) return

    if (reelActive && t.closest('.ob-reel')) {
      finishReel()
      return
    }
    const themeBtn = t.closest('[data-theme-id]')
    if (themeBtn) {
      if (reelActive) clearReel()
      settings.setTheme(normalizeTheme(themeBtn.getAttribute('data-theme-id')))
      applyTheme(true)
      return
    }
    const fontBtn = t.closest('[data-font-id]')
    if (fontBtn) {
      if (reelActive) clearReel()
      settings.setFontFamily(normalizeFontId(fontBtn.getAttribute('data-font-id')))
      applyTheme(false)
      return
    }
    if (t.closest('#nextBtn')) {
      next()
      return
    }
    if (t.closest('#prevBtn')) {
      prev()
      return
    }
    if (t.closest('#skipBtn')) {
      const r = skipReadiness()
      if (!r.ok) {
        // BUG-14 二次修订（用户反馈 1）：**按钮始终可点**；未就绪时点击 = 跳到阻塞点
        //（未建号 → A1 账号设置；已建号未配模型 → A2 模型配置），不写 installCompleted、不跳 /login
        const idx = order.indexOf(r.target)
        if (idx >= 0) go(idx)
        else refreshSkipBtn()
        return
      }
      finishGuide()
      return
    }
    if (t.closest('#launchBtn')) {
      launch()
      return
    }
    const goBtn = t.closest('[data-go]')
    if (goBtn) {
      // L-3：`data-go` 按**步骤标识**解析（它写的是 data-step 值，如 "2" = O3）
      const raw = goBtn.getAttribute('data-go') || ''
      const key = (Object.keys(STEP_ATTR) as StepKey[]).find(k => STEP_ATTR[k] === raw)
      if (key) {
        const idx = order.indexOf(key)
        if (idx >= 0) go(idx)
      }
    }
  }

  function onKeydown(e: KeyboardEvent) {
    const t = e.target instanceof Element ? e.target : null
    // L-4：焦点在输入控件里时，方向键交给输入框自己（不切步）
    const inField = !!t && !!t.closest('input,select,textarea')
    if (e.key === 'ArrowRight') {
      if (inField) return
      e.preventDefault()
      next()
      return
    }
    if (e.key === 'ArrowLeft') {
      if (inField) return
      e.preventDefault()
      prev()
      return
    }
    if (e.key === 'Enter') {
      // 输入框里的 Enter 交给表单自己（隐式提交）；按钮上的 Enter 由按钮自己处理
      if (inField) return
      if (!t || !t.closest('button')) {
        e.preventDefault()
        next()
      }
    } else if (e.code === 'Space' || e.key === ' ') {
      if (t && t.closest('button')) return
      e.preventDefault()
      togglePlay()
    }
  }

  /** 系统明暗切换时，「跟随系统」要跟着变（与 AppShell 的监听一致） */
  function onSystemThemeChange() {
    if (settings.theme === 'auto') applyTheme(true)
  }

  /* ================================================================
   * 完成页彩带
   * ================================================================ */
  let confettiRaf = 0

  function sizeCanvas() {
    const canvas = $('#confetti') as HTMLCanvasElement | null
    if (!canvas) return
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    const dpr = Math.min(window.devicePixelRatio || 1, 2)
    canvas.width = Math.floor(window.innerWidth * dpr)
    canvas.height = Math.floor(window.innerHeight * dpr)
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  }

  function fireConfetti() {
    const canvas = $('#confetti') as HTMLCanvasElement | null
    const ctx = canvas?.getContext('2d')
    if (!canvas || !ctx) return
    cancelAnimationFrame(confettiRaf)
    const cs = getComputedStyle(docRoot)
    const accent = cs.getPropertyValue('--accent').trim() || '#7C5CFC'
    const accentDk = cs.getPropertyValue('--accent-dk').trim() || accent
    const colors = [accent, accentDk, '#FFD166', '#FFFFFF']
    const cx = window.innerWidth / 2
    const cy = window.innerHeight * 0.46
    const pieces: Array<{
      x: number
      y: number
      vx: number
      vy: number
      w: number
      h: number
      rot: number
      vr: number
      color: string
    }> = []
    for (let i = 0; i < 150; i++) {
      const angle = Math.random() * Math.PI * 2
      const speed = 3.5 + Math.random() * 9.5
      pieces.push({
        x: cx,
        y: cy,
        vx: Math.cos(angle) * speed,
        vy: Math.sin(angle) * speed - 3.2,
        w: 4 + Math.random() * 5,
        h: 5 + Math.random() * 6,
        rot: Math.random() * Math.PI,
        vr: (Math.random() - 0.5) * 0.35,
        color: colors[Math.floor(Math.random() * colors.length)]
      })
    }
    const dur = 2400
    const start = performance.now()
    const frame = (now: number) => {
      const life = Math.max(0, 1 - (now - start) / dur)
      ctx.clearRect(0, 0, window.innerWidth, window.innerHeight)
      if (life <= 0) {
        confettiRaf = 0
        return
      }
      for (const p of pieces) {
        p.vy += 0.17
        p.vx *= 0.992
        p.x += p.vx
        p.y += p.vy
        p.rot += p.vr
        ctx.save()
        ctx.globalAlpha = life
        ctx.translate(p.x, p.y)
        ctx.rotate(p.rot)
        ctx.fillStyle = p.color
        ctx.fillRect(-p.w / 2, -p.h / 2, p.w, p.h)
        ctx.restore()
      }
      confettiRaf = requestAnimationFrame(frame)
    }
    confettiRaf = requestAnimationFrame(frame)
  }

  /* ================================================================
   * 结束引导 → 去登录页 / 主界面
   * ================================================================ */

  let leaving = false

  /** 收尾：停掉所有定时器、恢复用户选择的主题、销掉「待引导」标记、跳走 */
  async function finishGuide() {
    if (leaving) return
    // 双保险（BUG-14）：未就绪时绝不销本机标记、不跳走 —— 带到缺失的强制步
    const ready = skipReadiness()
    if (!ready.ok) {
      refreshSkipBtn()
      const idx = order.indexOf(ready.target)
      if (idx >= 0) go(idx)
      return
    }
    leaving = true
    stopSeq()
    clearReel()
    applyTheme(false)
    // ⚠️（2026-12-18 修复）必须 await：completeOnboarding 在 Electron 里要等自己的 IPC 回来
    //   才把 installCompletedCache 置 true；不 await 就直接 router.replace，路由守卫读到的
    //   还是「待引导」（isOnboardingPending），会把 /chat 又弹回 /welcome。
    //   表现：桌面端点「进入 CodeCraft」没反应，且 leaving 已置 true 后再点也没用。
    //   （浏览器端写 localStorage 是同步的，所以当时没暴露。）
    const ok = await completeOnboarding()
    // 复位：写入失败（如存储被禁用）时留在 O4 允许重试；成功则马上跳走
    leaving = false
    if (!ok) return
    void router.replace(hasToken() ? '/chat' : '/login')
  }

  /** 最后一个按钮：放一次彩带再走，别把动画掐掉 */
  function launch() {
    if (leaving) return
    fireConfetti()
    window.setTimeout(finishGuide, 700)
  }

  /* ================================================================
   * 渐进式演示播放器（像视频一样逐步展开；可暂停 / 跳过）
   * ================================================================ */
  let seqToken = 0
  let playing = false
  let paused = false
  let seqTimer = 0
  let pending: { fn: () => void; remaining: number; startedAt: number; token: number } | null = null
  let currentStages: Array<{ delay: number; fn: () => void }> | null = null
  let currentIndex = 0

  function updatePlayBtn() {
    const label = $('#nextLabel')
    if (!label) return
    if (curKey() === 'O2' && playing) label.textContent = '跳过演示'
    else if (curKey() === 'O3' && reelActive) label.textContent = '停止过场'
    else label.textContent = nextLabelOf(curKey())
  }

  function stopSeq() {
    seqToken++
    window.clearTimeout(seqTimer)
    pending = null
    playing = false
    paused = false
    currentStages = null
    currentIndex = 0
    slides.forEach(s => s.classList.remove('ob-paused'))
  }

  function schedule(fn: () => void, delay: number) {
    const token = seqToken
    pending = { fn, remaining: delay, startedAt: performance.now(), token }
    seqTimer = window.setTimeout(() => {
      if (token !== seqToken) return
      pending = null
      fn()
    }, delay)
  }

  function runStages(stages: Array<{ delay: number; fn: () => void }>) {
    currentStages = stages
    currentIndex = 0
    playing = true
    paused = false
    updatePlayBtn()

    const tick = () => {
      if (!playing) return
      if (!currentStages || currentIndex >= currentStages.length) {
        playing = false
        updatePlayBtn()
        return
      }
      const stage = currentStages[currentIndex++]
      schedule(() => {
        stage.fn()
        tick()
      }, stage.delay)
    }
    tick()
  }

  /** 跳过演示：把剩下所有阶段一次性补完（净结果是「已显示 + 已收起」） */
  function finishSlide() {
    if (!playing) return
    window.clearTimeout(seqTimer)
    const from = pending ? Math.max(0, currentIndex - 1) : currentIndex
    playing = false
    paused = false
    pending = null
    slides.forEach(s => s.classList.remove('ob-paused'))
    if (currentStages) {
      for (let i = from; i < currentStages.length; i++) currentStages[i].fn()
    }
    updatePlayBtn()
  }

  function setPaused(nextPaused: boolean) {
    if (!playing || paused === nextPaused) return
    paused = nextPaused
    if (slides[state.step]) slides[state.step].classList.toggle('ob-paused', paused)
    if (paused) {
      if (pending) {
        window.clearTimeout(seqTimer)
        pending.remaining = Math.max(60, pending.remaining - (performance.now() - pending.startedAt))
      }
    } else if (pending) {
      const p = pending
      p.startedAt = performance.now()
      seqTimer = window.setTimeout(() => {
        if (p.token !== seqToken) return
        pending = null
        p.fn()
      }, p.remaining)
    }
    updatePlayBtn()
  }

  function togglePlay() {
    if (curKey() !== 'O1' && curKey() !== 'O2') return
    if (playing) {
      setPaused(!paused)
      return
    }
    go(state.step) // 重播当前步
  }

  /** 瞬间归零：关掉过渡/动画，清完状态再重新开——避免「先看到全部再收起来」 */
  function hardReset(target: HTMLElement, fn: () => void) {
    target.classList.add('ob-no-anim')
    fn()
    void target.offsetWidth
    target.classList.remove('ob-no-anim')
  }

  /* ---------- 第 1 步：欢迎（LOGO → 标题幕布擦开 → 小字） ---------- */
  function startWelcome() {
    const target = slides[0]
    if (!target) return
    hardReset(target, () =>
      target.querySelectorAll('[data-st]').forEach(el => el.classList.remove('is-on'))
    )
    const list = [
      { sel: '[data-st="0"]', delay: 120 },
      { sel: '[data-st="1"]', delay: 600 },
      { sel: '[data-st="2"]', delay: 1900 }
    ]
    runStages(
      list.map(it => ({
        delay: it.delay,
        fn: () => {
          const el = target.querySelector(it.sel)
          if (el) el.classList.add('is-on')
        }
      }))
    )
  }

  /* ---------- 第 2 步：直接以大画中画出现 → 带着倾角归位拼满舞台 ---------- */

  /** 定格缩略图按格子的实际宽高用 zoom 铺满（格子大小不一，zoom 得逐个算） */
  function fitSnaps() {
    const flow = $('#flow')
    if (!flow) return
    const fw = flow.clientWidth
    const fh = flow.clientHeight
    if (!fw || !fh) return
    Array.from(flow.querySelectorAll('.ob-item')).forEach((item, i) => {
      const el = item as HTMLElement
      const snapIn = el.querySelector('.ob-item__snap-in') as HTMLElement | null
      if (!snapIn) return
      const head = el.querySelector('.ob-item__head') as HTMLElement | null
      const headH = head ? head.offsetHeight : 30
      const tw = (fw * (TILE_W[i] || 30)) / 100
      const th = Math.max(20, (fh * (TILE_H[i] || 40)) / 100 - headH)
      const z = Math.max(tw / 560, th / 196)
      snapIn.style.setProperty('zoom', z.toFixed(3))
    })
  }

  function startFeatureShow() {
    const target = slides[1]
    if (!target) return
    const items = Array.from(target.querySelectorAll('.ob-item')) as HTMLElement[]
    const doneEl = target.querySelector('.ob-flow__done') as HTMLElement | null

    // 给每条补上「定格画面」容器，并克隆演示内容当缩略图
    items.forEach(item => {
      const demoIn = item.querySelector('.ob-item__demo-in')
      let snap = item.querySelector('.ob-item__snap') as HTMLElement | null
      if (!snap) {
        snap = document.createElement('div')
        snap.className = 'ob-item__snap'
        snap.innerHTML = '<div class="ob-item__snap-in"></div>'
        item.appendChild(snap)
      }
      const snapIn = snap.querySelector('.ob-item__snap-in') as HTMLElement | null
      if (snapIn && demoIn && !snapIn.dataset.built) {
        snapIn.innerHTML = demoIn.innerHTML // 最后一帧的定格缩略
        snapIn.dataset.built = '1'
      }
    })

    // 瞬间归零，再重新播
    hardReset(target, () => {
      items.forEach(it => it.classList.remove('is-shown', 'is-open', 'is-landing'))
      if (doneEl) doneEl.classList.remove('is-on')
    })
    fitSnaps()

    const stages: Array<{ delay: number; fn: () => void }> = []
    const HOLD = 2600 // 演示停留
    const REST = 300 // 缩到格子后的停顿
    items.forEach((item, i) => {
      stages.push({
        delay: i === 0 ? 420 : REST,
        fn: () => {
          // 直接出现在大画中画的位置（跳过小窗→放大），再缓慢淡入
          item.classList.remove('is-shown', 'is-landing')
          item.classList.add('ob-no-anim', 'is-open')
          void item.offsetWidth
          item.classList.remove('ob-no-anim')
          item.classList.add('is-shown')
        }
      })
      stages.push({
        delay: HOLD,
        fn: () => {
          item.classList.remove('is-open')
          item.classList.add('is-landing') // 归位落定的一圈柔光
        }
      })
    })
    stages.push({
      delay: 420,
      fn: () => {
        if (doneEl) doneEl.classList.add('is-on')
      }
    })
    runStages(stages)
  }

  /* ---------- 第 3 步：先放一段「软件预览」慢速过场，再揭幕设置页 ---------- */
  let reelTimers: number[] = []
  let reelActive = false
  let reelToken = 0

  function setReelText(themeTxt: string | null, fontTxt: string | null) {
    if (themeTxt != null) setText('#reelThemeTxt', themeTxt)
    if (fontTxt != null) setText('#reelFontTxt', fontTxt)
  }

  /** 过场里的主题预览：只改 &lt;html&gt; 属性，不动 settings（用户自己的选择要留到最后恢复） */
  function previewTheme(id: string) {
    docRoot.setAttribute('data-theme', resolveBase(id, mq.matches))
    const skin = resolveSkin(id)
    if (skin) docRoot.setAttribute('data-skin', skin)
    else docRoot.removeAttribute('data-skin')
  }

  function clearReel() {
    reelToken++
    reelTimers.forEach(t => window.clearTimeout(t))
    reelTimers = []
    reelActive = false
  }

  function setPoem(text: string, show: boolean) {
    const el = $('#reelPoem')
    if (!el) return
    el.classList.remove('is-on')
    el.textContent = text || ''
    if (show) {
      void el.offsetWidth // 重排一次，保证幕布擦开从头开始
      el.classList.add('is-on')
    }
  }

  function finishReel() {
    clearReel()
    applyTheme(false) // 回到用户自己当前的选择
    const slide = keyEls.O3
    if (slide) {
      slide.classList.remove('is-reeling')
      slide.classList.add('is-revealed') // 过场结束，设置页慢慢浮现
    }
    updatePlayBtn() // 按钮从「停止过场」变回「完成设置」
  }

  function startPrefsShowreel() {
    clearReel()
    reelActive = true
    const slide = keyEls.O3
    if (!slide) return
    const token = reelToken

    slide.classList.remove('is-revealed')
    slide.classList.add('is-reeling')
    setReelText(themeLabel(settings.theme), fontLabel(settings.fontFamily))
    setPoem('', false)

    const run = () => {
      let t = 0
      REEL_THEMES.forEach(th => {
        reelTimers.push(
          window.setTimeout(() => {
            if (token !== reelToken) return
            if (th.id) {
              previewTheme(th.id)
              setReelText(themeLabel(th.id), null)
            }
            if (th.font) docRoot.setAttribute('data-font', th.font)
            setReelText(null, th.font ? fontLabel(th.font) : null)
            setPoem(th.poem, true) // 诗句像欢迎页一样幕布擦开
          }, t)
        )
        t += th.ms || REEL_THEME_MS
      })
      reelTimers.push(
        window.setTimeout(() => {
          if (token !== reelToken) return
          finishReel()
        }, t + 500)
      )
    }

    reelTimers.push(
      window.setTimeout(() => {
        if (token === reelToken) run()
      }, 500)
    )
  }

  /* ================================================================
   * 生命周期
   * ================================================================ */
  const onResize = () => {
    sizeCanvas()
    fitSnaps()
  }

  /** 按快照重建 order/可见 slides，并落到算出的落点（ST-3） */
  function applySnapshot(started: boolean) {
    const st = getOnboardingStatus()
    const s = {
      accountReady: !!st?.accountReady,
      modelReady: !!st?.modelReady,
      adminSession: !!st?.adminSession
    }
    // BUG-12：先清掉**所有** slide 的 is-active —— 重建快照后，新快照里已经去掉的步骤
    // （如建号后的 A1）必须立即从「可见/可交互集」里消失；否则它上轮留下的 is-active
    // 会让它继续 opacity:1 + pointer-events:auto 压在新步骤上（标题重叠 + 表单仍可点）
    $$('.ob-slide').forEach(el => el.classList.remove('is-active'))
    order = buildSteps(s)
    keyEls = {}
    order.forEach(k => {
      const el = $('.ob-slide[data-step="' + STEP_ATTR[k] + '"]')
      if (el) keyEls[k] = el
    })
    slides = order.map(k => keyEls[k]).filter((el): el is HTMLElement => !!el)
    const landing = computeLandingStep(order, s, started)
    state.step = -1
    go(Math.max(0, order.indexOf(landing)))
  }

  // ⚠️ 桥在 **setup 期**（子组件创建之前）就绪：子组件的 onMounted 先于父组件 onMounted 执行（BUG-08）
  bridge = {
    recompute: () => applySnapshot(true),
    registerStep: (key: StepKey, spec: OnboardingStepSpec) => {
      stepSpecs[key] = spec
      refreshNextBtn()
      refreshSkipBtn()
    },
    unregisterStep: (key: StepKey) => {
      delete stepSpecs[key]
    },
    notifyValidity: () => {
      refreshNextBtn()
      refreshSkipBtn()
    }
  }

  onMounted(() => {
    root = rootRef.value
    if (!root) return
    stepBtns = $$('.ob-step')

    docRoot.classList.add('ob-onboarding')
    buildThemeControls()
    buildFontControls()
    applyTheme(false)

    root.addEventListener('click', onClick)
    window.addEventListener('keydown', onKeydown)
    window.addEventListener('resize', onResize)
    mq.addEventListener('change', onSystemThemeChange)
    sizeCanvas()

    // 落点（ST-3）→ 首帧渲染 → nextTick 之后才置 started（ST-1 注，不得提前）
    applySnapshot(getInstallState().started)
    void nextTick().then(() => markOnboardingStarted())
  })

  // 引导页里用户改了主题 / 字体（设置页里点按钮只走上面的 applyTheme，这里是兜底）：
  // 万一 store 被别处改了，DOM 也要跟上
  watch(
    () => [settings.theme, settings.fontFamily],
    () => {
      if (root) applyTheme(false)
    }
  )

  onBeforeUnmount(() => {
    bridge = null
    stopSeq()
    clearReel()
    cancelAnimationFrame(confettiRaf)
    window.clearTimeout(fadeTimer)
    if (root) root.removeEventListener('click', onClick)
    window.removeEventListener('keydown', onKeydown)
    window.removeEventListener('resize', onResize)
    mq.removeEventListener('change', onSystemThemeChange)
    docRoot.classList.remove('ob-onboarding', 'ob-theme-fade')
    // 离开时把主题 / 字体落到用户自己的选择上（引导页可能停在某个预览主题）
    applyTheme(false)
  })
}
