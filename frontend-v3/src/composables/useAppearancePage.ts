import { computed, ref } from 'vue'
import { useSettingsStore } from '../store/settings'
import { deleteBackground, uploadBackground } from '../api/appearance'
import type { ThemeMode } from '../utils/themes'
import { BACKGROUND_URL_PREFIX, isVideoBackground, validateBackgroundFile } from '../utils/appearance'
import { readErrorMessage } from '../utils/api-error'
import { toast } from '../utils/toast'

/**
 * 外观设置页的数据与操作（从 App.vue 拆出，2026-12-05，T4 容器化第五批）。
 *
 * <p><b>本页没有 App.vue 私有状态</b>：所有设置都在 settingsStore（持久化到 localStorage），
 * App.vue 原先只是「双向 computed + 事件转发」的中间层。下沉后页面直接读写 store，
 * AppShell 读同一个 store 应用主题与背景层，所以改完立刻能看到效果。</p>
 *
 * <p><b>数据接缝</b>：POST /api/appearance/background（multipart）→ { url }（图片或 mp4/webm 视频）；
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
  /** 界面字体 id（系统自带 / 开源内置，清单见 utils/fonts.ts）；AppShell 据此写 <html data-font> */
  const fontFamily = computed({
    get: () => settings.getFontFamily(),
    set: (value: string) => settings.setFontFamily(value)
  })

  /** 背景上传中（只锁上传按钮，不阻塞其它设置项） */
  const uploading = ref(false)

  function themeChange(value: ThemeMode) {
    settings.setTheme(value)
  }

  async function uploadBg(file: File) {
    // 类型与体积校验统一在 utils/appearance（图片 ≤10MB、视频 ≤500MB，视频仅 mp4/webm）
    const invalid = validateBackgroundFile(file)
    if (invalid) {
      toast.warning(invalid)
      return
    }
    if (uploading.value) return
    uploading.value = true
    try {
      // 带上旧背景地址：后端在新文件落盘成功后删旧文件，磁盘不会越攒越大
      const res = await uploadBackground(file, settings.bgImageUrl)
      const url = res.data?.url ?? ''
      if (!url) throw new Error('后端未返回背景地址')
      // 后端返回相对路径（/api/appearance/file/xxx.png|.mp4），AppShell 按后缀分流渲染
      settings.bgImageUrl = url
      toast.success(isVideoBackground(url) ? '背景视频已更新' : '背景图已更新')
    } catch (err) {
      toast.error(readErrorMessage(err, '背景上传失败'))
    } finally {
      uploading.value = false
    }
  }

  function removeBg() {
    const url = settings.bgImageUrl
    // 先清本机引用（界面立刻恢复），再通知后端删文件
    settings.bgImageUrl = ''
    toast.success('已移除背景')
    // 只通知后端删本机上传的那些（外链 / 空值不涉及本地文件）
    if (url.startsWith(BACKGROUND_URL_PREFIX)) {
      // best-effort：删除失败不回滚已移除的状态
      void deleteBackground(url).catch(() => {
        /* 文件可能本来就不在，忽略 */
      })
    }
  }

  function resetLook() {
    // 对齐旧前端 resetAppearance()：背景图空 / 不透明度 0.5 / 模糊 0 / 窗口 1
    settings.resetAppearance()
    settings.setTheme('light')
    toast.success('已恢复默认外观')
  }

  return {
    theme,
    fontFamily,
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
