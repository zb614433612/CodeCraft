/**
 * 桌宠右键菜单（覆盖层模式）—— 状态与动作
 * ----------------------------------------------------------------------------
 * 所有权（05 §2.8）：菜单开关 / 几何 / 定位 / C1~C4 全在这里；窗口侧（手势、状态机、命中）
 * 在 usePetWindow。**两个 composable 不互相 import**：本文件只接 `getStatus` / `getAvatarId`
 * 两个读值函数；`geo`（menuOpen 回包）则反向暴露给 usePetWindow 用来把宠物摆回原位。
 *
 * 关闭时序（IMP-R2-2，04 §6.3）：**先 M 后 R** ——
 *   先 await menuClose()（主进程 setBounds(savedStage) 恢复窗口 bounds），
 *   再清 menuVisible（撤销 overlay 布局）。反过来的话，bounds 还是整块 workArea 时
 *   petStyle 会立刻回到 {stageX, stageY} = 覆盖层窗口的 (0,100) → 宠物被画到显示器左上 1 帧。
 */
import { ref, computed, watch, onBeforeUnmount } from 'vue'
import { getPetApi, PET_MENU_W, PET_MENU_H, PET_MENU_GAP, PET_EDGE_PAD, PET_MENU_ALIVE_MS } from '../utils/pet'
import type { PetMenuGeometry, PetRect, PetStatus } from '../utils/pet'
import { nextAvatarId } from '../utils/pet-avatars'
import type { PetAvatarId } from '../utils/pet-avatars/types'

export interface PetMenuDeps {
  /** 读当前状态（C4：宠物离开 visible 时自动关菜单） */
  getStatus: () => PetStatus
  /** 读当前形象（「换一个形象（下一个）」按它循环） */
  getAvatarId: () => PetAvatarId
}

function wait (ms: number): Promise<void> {
  return new Promise(resolve => setTimeout(resolve, ms))
}

/** 等一次 rAF：主进程 setBounds 之后渲染进程的重排是异步的，立刻算会拿到旧视口（04 IMP-5） */
function nextFrame (): Promise<void> {
  return new Promise(resolve => {
    if (typeof requestAnimationFrame === 'function') requestAnimationFrame(() => resolve())
    else setTimeout(resolve, 16)
  })
}

export function usePetMenu (deps: PetMenuDeps) {
  const menuVisible = ref(false)
  const menuPreparing = ref(false)
  const menuLeaving = ref(false)
  const menuRect = ref<PetRect>({ x: 0, y: 0, w: PET_MENU_W, h: PET_MENU_H })
  /** menuOpen 的原始回包（wa / stage / pet）—— 暴露给 usePetWindow 在 overlay 期定位宠物 */
  const geo = ref<PetMenuGeometry | null>(null)
  let closing = false

  /**
   * 菜单覆盖层心跳（BUG-05）：菜单可见期间每 2s 给主进程发一次 `pet:menuAlive`，把主进程的 5s
   * 租约续上。这样「用户还在看菜单」不会被 5s 强制关；只有渲染进程真的卡死（发不出心跳）才兑底关掉。
   */
  let aliveTimer: number | null = null
  function startAlive () {
    stopAlive()
    aliveTimer = window.setInterval(() => { getPetApi()?.menuAlive() }, PET_MENU_ALIVE_MS)
  }
  function stopAlive () {
    if (aliveTimer) { clearInterval(aliveTimer); aliveTimer = null }
  }
  /* 菜单一可见就起心跳；关闭（含 C1~C4 / 选项 / C4 状态变化）立即停 */
  watch(menuVisible, (v) => { if (v) startAlive(); else stopAlive() })
  onBeforeUnmount(stopAlive)

  async function open (): Promise<void> {
    const api = getPetApi()
    if (!api || menuVisible.value || menuPreparing.value || closing) return
    menuPreparing.value = true                       // 先藏宠物（.pw-pre-overlay），避免闪现
    let g: PetMenuGeometry | null = null
    try {
      g = await api.menuOpen()
    } catch {
      g = null
    }
    if (!g) { menuPreparing.value = false; return }
    geo.value = g
    await nextFrame()                                 // 04 IMP-5：至少等一次 rAF 再布局
    // **pet = 本体包围盒**（主进程已把命中矩形向内收 ±HIT_PAD）→ EX-20 的「间隔 6px」成立
    const { wa, stage, pet } = g
    /* 防御（BUG-06）：两边口径都是 PetRect {x,y,w,h}（主进程用 toPetRect() 规范化）。
     * 若将来又有字段名对不上（如 wa.w 变 undefined），夹紧会算出 NaN → 菜单掉到屏幕最左。
     * 宁可本次不弹菜单（并把覆盖层回滚掉，不吞点击），也不要把菜单画错位置。 */
    if (![wa.x, wa.y, wa.w, wa.h, stage.x, stage.y, pet.x, pet.y, pet.w, pet.h].every(Number.isFinite)) {
      console.warn('[pet] menuOpen 回包几何非法，放弃本次菜单', g)
      try { await api.menuClose() } catch { /* 回滚失败也不阻后续 */ }
      geo.value = null
      menuPreparing.value = false
      return
    }
    const petX = stage.x + pet.x
    const petY = stage.y + pet.y
    let top = petY - PET_MENU_GAP - PET_MENU_H        // 默认弹在本体上方 6px
    if (top < wa.y + PET_EDGE_PAD) top = petY + pet.h + PET_MENU_GAP   // 上方不足 4px → 翻到下方
    if (top + PET_MENU_H > wa.y + wa.h) top = wa.y + wa.h - PET_MENU_H // 下方也放不下 → 夹到 workArea 底
    let left = petX + pet.w / 2 - PET_MENU_W / 2
    left = Math.min(Math.max(left, wa.x + PET_EDGE_PAD), wa.x + wa.w - PET_MENU_W - PET_EDGE_PAD)
    menuRect.value = { x: left - wa.x, y: top - wa.y, w: PET_MENU_W, h: PET_MENU_H } // 覆盖层原点 = wa 原点
    menuVisible.value = true
    menuPreparing.value = false                      // ← 此刻 usePetWindow 的 petStyle 自动切到 overlay 坐标
    api.setHitRects({ rects: [], mode: 'overlay' })  // 覆盖层：全窗可点（主进程也会 ignore=false）
    void api.reportActivity({ type: 'interaction' }) // ⑤-a 菜单打开（PS-3；选中另报，两处各 1 次）
  }

  /**
   * 关闭。`immediate = true` 时不播退场动画（菜单项动作要「先关再执行、同帧生效」：立即关闭、不播 80ms 退场动画；原注释里的 EX-37 是代码内编号、上游未收录，以文字为准）。
   * 顺序：先主进程恢复 bounds → 再清状态（撤销 overlay 布局）。
   */
  async function close (immediate = false): Promise<void> {
    if (closing) return
    if (!menuVisible.value && !menuPreparing.value) return
    closing = true
    try {
      if (menuVisible.value && !immediate) {
        menuLeaving.value = true
        await wait(80)                               // E-11 菜单退场 80ms
        menuLeaving.value = false
      }
      await getPetApi()?.menuClose()                 // ① 主进程同 tick 恢复 bounds + 重算穿透
      menuVisible.value = false                      // ② 再撤销 overlay 布局（petStyle 回 stage 坐标）
      menuPreparing.value = false
      geo.value = null
    } finally {
      closing = false
    }
  }

  /**
   * C1：覆盖层内点击菜单矩形之外（含桌面 / 别的窗口 / 宠物本体）→ 关。
   * 覆盖层窗口原点就是 wa 原点，所以直接拿菜单的 overlay 坐标 menuRect 做包含判定。
   */
  function onOverlayClick (e: MouseEvent): void {
    if (!menuVisible.value) return
    const r = menuRect.value
    const inside = e.clientX >= r.x && e.clientX <= r.x + r.w && e.clientY >= r.y && e.clientY <= r.y + r.h
    if (!inside) void close()                        // 那一次点击被消费（不穿透到下层）
  }

  /** 菜单项动作（先关菜单再执行：immediate 关闭以免动作被退场动画推迟；
   *  talk / watchStop 两项由 PetWindowApp.onMenuPick 分流到 openInput / watch.stop()，不在这里处理） */
  async function onPick (key: string): Promise<void> {
    await close(true)
    const api = getPetApi()
    if (!api) return
    try {
      if (key === 'next') await api.setSettings({ avatarId: nextAvatarId(deps.getAvatarId()) })
      else if (key === 'choose') await api.openMain('/pet')
      else if (key === 'hide') await api.hideForSession()
      else if (key === 'close') await api.closePet()
      else if (key === 'main') await api.openMain()
    } catch { /* 主进程已把失败变成返回值；这里只兜 IPC 异常 */ }
  }

  /** C4：宠物进入非显示态（隐藏 / 关闭 / 全屏让位）→ 立即关菜单 */
  watch(() => deps.getStatus(), (s) => {
    if (s !== 'visible' && (menuVisible.value || menuPreparing.value)) void close(true)
  })

  const menuStyle = computed(() => ({
    left: `${menuRect.value.x}px`,
    top: `${menuRect.value.y}px`,
    width: `${PET_MENU_W}px`
  }))

  return {
    menuVisible,
    menuPreparing,
    menuLeaving,
    menuRect,
    geo,
    menuStyle,
    open,
    close,
    onPick,
    onOverlayClick
  }
}

export type PetMenuApi = ReturnType<typeof usePetMenu>
