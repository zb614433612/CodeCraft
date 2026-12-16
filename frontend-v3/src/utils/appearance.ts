/**
 * 外观媒体（窗口背景）工具（v3）
 * ----------------------------------------------------------------------------
 * 窗口背景支持「图片（含 gif / 动图 webp）」与「视频（mp4 / webm）」两类媒体：
 *   · 后端（ops.support.BackgroundStore）按扩展名分类型限制体积，URL 统一为
 *     /api/appearance/file/<uuid>.<ext>；
 *   · 渲染层跟着 URL 后缀分流：视频用 `<video autoplay muted loop playsinline>`，
 *     图片继续用样式铺图（动图会自然播放）。
 *
 * 判定规则只保留一份：上传校验（useAppearancePage）、全局背景层（AppShell）、
 * 设置页预览（AppearanceView）共用，避免三处各写一遍正则。
 */

/** 背景媒体 URL 前缀（前端据此判定是否为上传媒体） */
export const BACKGROUND_URL_PREFIX = '/api/appearance/file/'

/** 文件选择框可用类型：图片 + 视频 */
export const BG_IMAGE_ACCEPT = 'image/png,image/jpeg,image/jpg,image/gif,image/webp,image/bmp'
export const BG_VIDEO_ACCEPT = 'video/mp4,video/webm'
export const BG_ACCEPT = `${BG_IMAGE_ACCEPT},${BG_VIDEO_ACCEPT}`

/** 体积上限：与后端 BackgroundStore 校验一致（图片 10MB / 视频 500MB；全局上传上限也是 500MB） */
export const MAX_BG_IMAGE_BYTES = 10 * 1024 * 1024
export const MAX_BG_VIDEO_BYTES = 500 * 1024 * 1024

/** 视频扩展名（mp4(H.264) 与 webm(VP9) 在 Electron 与主流浏览器都可直接播放） */
const VIDEO_EXT_RE = /\.(mp4|webm)(?:[?#].*)?$/i

/**
 * 图片扩展名 / MIME 白名单。
 *
 * <p>必须与后端 BackgroundStore 的白名单（png/jpg/jpeg/gif/webp/bmp）保持一致（改一处必须同步另一处）——
 * 仅用「type 以 image/ 开头」会放行 svg / avif / tiff 等后端不认的格式，
 * 白白上传一次后被后端拒绝，用户看到的是技术报错而不是可读提示。</p>
 */
const IMAGE_EXT_RE = /\.(png|jpg|jpeg|gif|webp|bmp)(?:[?#].*)?$/i
const IMAGE_MIME_RE = /^image\/(png|jpeg|jpg|gif|webp|bmp)$/i

/** 背景 URL 是否为视频：渲染层据此选 video 元素还是样式铺图 */
export function isVideoBackground(url: string): boolean {
  return VIDEO_EXT_RE.test(url || '')
}

/**
 * 上传前校验（类型 + 体积），通过返回 null，不通过返回提示文案。
 *
 * <p>视频只放行 mp4 / webm：mov / avi / mkv 浏览器放不了，传上去只是一块黑底，
 * 与其让用户上传后才发现不播，不如在选择时直接拒绝。</p>
 */
export function validateBackgroundFile(file: File): string | null {
  const type = file.type || ''
  const isVideo = type.startsWith('video/') || (!type.startsWith('image/') && isVideoBackground(file.name))
  if (!type.startsWith('image/') && !isVideo) {
    return '请选择图片（png / jpg / gif / webp / bmp）或视频（mp4 / webm）'
  }
  if (isVideo) {
    const allowedVideo = VIDEO_EXT_RE.test(file.name) || /^video\/(mp4|webm)$/i.test(type)
    if (!allowedVideo) {
      return '背景视频仅支持 mp4 / webm 格式'
    }
    if (file.size > MAX_BG_VIDEO_BYTES) {
      return '背景视频不能超过 500MB'
    }
    return null
  }
  // 图片同样按白名单核对（与后端 BackgroundStore 同步）：
  // 只看「type 以 image/ 开头」会放行 svg / avif 等，后端会直接拒绝
  if (!IMAGE_EXT_RE.test(file.name) && !IMAGE_MIME_RE.test(type)) {
    return '背景图片仅支持 png / jpg / jpeg / gif / webp / bmp 格式'
  }
  if (file.size > MAX_BG_IMAGE_BYTES) {
    return '背景图片不能超过 10MB'
  }
  return null
}
