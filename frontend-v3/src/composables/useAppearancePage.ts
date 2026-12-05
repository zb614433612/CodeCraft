import { computed, ref } from 'vue'
import { useSettingsStore } from '../store/settings'
import { uploadBackground } from '../api/appearance'
import type { ThemeMode } from '../views/AppearanceView.vue'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 外观设置页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第五批）。
 *
 * <p><b>本页没有 App.vue 私有状态</b>：所有设置都在 settingsStore（持久化到 localStorage），
 * App.vue 原先只是「双向 computed + 事件转发」的中间层。下沉后页面直接读写 store，
 * AppShell 读同一个 store 应用主题与背景层，所以改完立刻能看到效果。</p>
 *
 * <p><b>数据接缝</b>：POST /api/appearance/background（multipart）→ { url }；
 * 其余设置（theme / bgOpacity / bgBlur / windowOpacity）不入库。</p>
 */
export function useAppearancePage() {
  const settings = useSettingsStore()

  const theme = computed<ThemeMode>({
    get: () => settings.theme,
    set: value => settings.setTheme(value)
  })
  const bgImageUrl = computed({
    get: () => settings.bgImageUrl,
    set: (value: string) => {
      settings.bgImageUrl = value
    }
  })
  const bgOpacity = computed({
    get: () => settings.bgOpacity,
    set: (value: number) => {
      settings.bgOpacity = value
    }
  })
  const bgBlur = computed({
    get: () => settings.bgBlur,
    set: (value: number) => {
      settings.bgBlur = value
    }
  })
  const windowOpacity = computed({
    get: () => settings.windowOpacity,
    set: (value: number) => {
      settings.windowOpacity = value
    }
  })

  /** P4：右侧面板形态（工作区 / 抽屉） */
  const workspaceMode = computed({
    get: () => settings.workspaceMode,
    set: (value: boolean) => settings.setWorkspaceMode(value)
  })
  /** 界面密度：store 是唯一真相源，AppShell 据此写 <html data-density> */
  const uiDensity = computed({
    get: () => settings.uiDensity,
    set: (value: string) => {
      settings.uiDensity = value === 'compact' ? 'compact' : 'comfortable'
    }
  })
  /** P5：聊天页工作台形态（对话视角 / 代码视角） */
  const layoutMode = computed({
    get: () => settings.layoutMode,
    set: (value: string) => settings.setLayoutMode(value === 'code' ? 'code' : 'chat')
  })

  /** 背景图上传中（只锁上传按钮，不阻塞其它设置项） */
  const uploading = ref(false)

  /** 背景图大小上限：与后端 AppearanceController 校验一致（10MB） */
  const MAX_BG_BYTES = 10 * 1024 * 1024

  function themeChange(value: ThemeMode) {
    settings.setTheme(value)
  }

  async function uploadBg(file: File) {
    if (!file.type.startsWith('image/')) {
      toast.warning('请选择图片文件（png / jpg / webp / gif / bmp）')
      return
    }
    if (file.size > MAX_BG_BYTES) {
      toast.warning('背景图不能超过 10MB')
      return
    }
    if (uploading.value) return
    uploading.value = true
    try {
      const res = await uploadBackground(file)
      const url = res.data?.url ?? ''
      if (!url) throw new Error('后端未返回背景图地址')
      // 后端返回相对路径（/api/appearance/file/xxx.png），可直接作为 background-image
      settings.bgImageUrl = url
      toast.success('背景图已更新')
    } catch (err) {
      toast.error(readErrorMessage(err, '背景图上传失败'))
    } finally {
      uploading.value = false
    }
  }

  function removeBg() {
    // 只清本机引用；后端文件保留（后端无删除接口，重新上传会生成新文件）
    settings.bgImageUrl = ''
    toast.success('已移除背景图')
  }

  function resetLook() {
    // 对齐旧前端 resetAppearance()：背景图空 / 不透明度 0.5 / 模糊 0 / 窗口 1
    settings.resetAppearance()
    settings.setTheme('light')
    toast.success('已恢复默认外观')
  }

  return {
    theme,
    bgImageUrl,
    bgOpacity,
    bgBlur,
    windowOpacity,
    workspaceMode,
    uiDensity,
    layoutMode,
    uploading,
    themeChange,
    uploadBg,
    removeBg,
    resetLook
  }
}
