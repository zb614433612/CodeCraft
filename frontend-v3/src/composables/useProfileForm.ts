/**
 * 个人信息表单（从 ProfileView.vue 抽出：把 504 行的页面压回 500 行红线内）。
 * ----------------------------------------------------------------------------
 * 数据接缝（页面只负责渲染，父级只接 `changed` 事件做全局同步）：
 *   GET  /api/user/profile   → getProfile()
 *   PUT  /api/user/profile   → updateProfile()  昵称 / 邮箱 / 手机号 / 头像 / **用户名**
 *
 * <h3>改用户名的两条契约</h3>
 * <ol>
 *   <li><b>字段缺席 = 不改名</b>（P-03）：只有用户真的编辑过用户名时才在 payload 里带 `username`；
 *       {userStore.userInfo.username} 只作只读展示，绝不参与构造请求体；</li>
 *   <li>成功后要同步三处：`form.username` / `origin.username`、`userStore.userInfo.username`
 *       （侧栏与 {@code @username}）、`rememberedUsername`（否则下次登录会预填旧名）。</li>
 * </ol>
 */
import { computed, reactive, ref } from 'vue'
import { getProfile, updateProfile, type UpdateProfileParams } from '../api/user-admin'
import { ApiError } from '../utils/http-client'
import { useUserStore } from '../store/user'
import { validateUsername } from '../utils/credentials'
import { toast } from '../utils/toast'

export function useProfileForm(onChanged: () => void) {
  /** 页面数据（角色 / 创建时间只读，其余可编辑） */
  const form = reactive({
    id: 0,
    username: '',
    nickname: '',
    role: '',
    email: '',
    phone: '',
    avatar: '',
    createTime: ''
  })

  /** 上一次保存成功的快照：用于「有无改动」判断与「还原」 */
  const origin = reactive({ username: '', nickname: '', email: '', phone: '', avatar: '' })

  const loading = ref(false)
  const saving = ref(false)
  const avatarUploading = ref(false)
  const error = ref('')
  /** 用户名字段错误（40902 被占用 / 40001 格式不合规则） */
  const usernameError = ref('')

  const roleLabel = computed(() => {
    if (form.role === 'admin') return '管理员'
    if (form.role === 'user') return '普通用户'
    return form.role || '—'
  })

  /** 是否有未保存的资料改动（用户名改过也算） */
  const dirty = computed(
    () =>
      form.username !== origin.username ||
      form.nickname !== origin.nickname ||
      form.email !== origin.email ||
      form.phone !== origin.phone ||
      form.avatar !== origin.avatar
  )

  function readError(err: unknown, fallback: string): string {
    const msg = err instanceof Error ? err.message : String(err || '')
    return msg.trim() || fallback
  }

  /** 后端 LocalDateTime 序列化成 ISO 串，压成 `YYYY-MM-DD HH:mm` 便于阅读 */
  function formatTime(value?: string | null): string {
    if (!value) return ''
    const text = String(value).replace(/-/g, '/').replace('T', ' ')
    const date = new Date(text)
    if (Number.isNaN(date.getTime())) return String(value).slice(0, 16).replace('T', ' ')
    const pad = (n: number) => String(n).padStart(2, '0')
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
  }

  /** 拉取当前登录用户资料 */
  async function load() {
    if (loading.value) return
    loading.value = true
    error.value = ''
    usernameError.value = ''
    try {
      const res = await getProfile()
      const data = res.data
      if (!data) {
        error.value = '未获取到用户资料'
        return
      }
      form.id = data.id ?? 0
      form.username = data.username || ''
      form.nickname = data.nickname || ''
      form.role = data.role || ''
      form.email = data.email || ''
      form.phone = data.phone || ''
      form.avatar = data.avatar || ''
      form.createTime = formatTime(data.createTime)
      Object.assign(origin, {
        username: form.username,
        nickname: form.nickname,
        email: form.email,
        phone: form.phone,
        avatar: form.avatar
      })
    } catch (err) {
      error.value = readError(err, '加载个人信息失败，请确认后端服务已启动')
    } finally {
      loading.value = false
    }
  }

  /** 还原到上次保存的状态 */
  function resetForm() {
    form.username = origin.username
    form.nickname = origin.nickname
    form.email = origin.email
    form.phone = origin.phone
    form.avatar = origin.avatar
    usernameError.value = ''
  }

  function validateProfile(): string {
    const nameError = validateUsername(form.username)
    if (nameError) {
      usernameError.value = nameError
      return nameError
    }
    if (form.nickname.trim().length > 50) return '昵称最多 50 个字符'
    const email = form.email.trim()
    if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return '邮箱格式不正确'
    const phone = form.phone.trim()
    if (phone && !/^[\d+\-\s()]{5,20}$/.test(phone)) return '手机号格式不正确'
    return ''
  }

  /** 保存昵称 / 邮箱 / 手机号 / 头像 / 用户名（用户名只在真的改过时才带） */
  async function onSaveProfile() {
    if (saving.value) return
    usernameError.value = ''
    const invalid = validateProfile()
    if (invalid) {
      toast.warning(invalid)
      return
    }

    const nextUsername = form.username.trim()
    const renaming = nextUsername !== origin.username
    const payload: UpdateProfileParams = {
      nickname: form.nickname.trim(),
      email: form.email.trim(),
      phone: form.phone.trim(),
      avatar: form.avatar
    }
    if (renaming) payload.username = nextUsername

    saving.value = true
    try {
      await updateProfile(payload)

      if (renaming) {
        const oldName = origin.username
        origin.username = nextUsername
        form.username = nextUsername
        const user = useUserStore()
        if (user.userInfo) {
          user.userInfo = { ...user.userInfo, username: nextUsername }
        }
        // 记住用户名：原值是空或旧名时一并换成新名，否则下次登录会预填旧名
        if (!user.rememberedUsername || user.rememberedUsername === oldName) {
          user.setRememberedUsername(nextUsername)
        }
      }

      Object.assign(origin, {
        nickname: form.nickname.trim(),
        email: form.email.trim(),
        phone: form.phone.trim(),
        avatar: form.avatar
      })
      // 本地回写 + 通知父级刷新身份快照，侧栏名字/头像立即变化
      form.nickname = origin.nickname
      form.email = origin.email
      form.phone = origin.phone
      onChanged()
      toast.success('个人信息已更新')
    } catch (err) {
      if (err instanceof ApiError && err.code === 40902) {
        usernameError.value = '该用户名已被占用'
        toast.warning('该用户名已被占用')
      } else if (err instanceof ApiError && err.code === 40001) {
        usernameError.value = err.message
        toast.warning(err.message)
      } else {
        toast.error(readError(err, '保存失败'))
      }
    } finally {
      saving.value = false
    }
  }

  /**
   * 头像上传完成：立即写库。
   *
   * <p>AvatarUploader 只负责拿到 URL，不写库；但头像这种「所见即所得」的字段
   * 若还要再点一次保存，用户很容易漏点后以为没生效，所以这里直接落库。</p>
   */
  async function onAvatarUploaded(url: string) {
    try {
      await updateProfile({ avatar: url })
      origin.avatar = url
      form.avatar = url
      onChanged()
      toast.success('头像已更新')
    } catch (err) {
      // 写库失败就把本地值退回旧头像，避免界面显示成功但服务端没变
      form.avatar = origin.avatar
      toast.error(readError(err, '头像保存失败'))
    }
  }

  return {
    form,
    origin,
    loading,
    saving,
    avatarUploading,
    error,
    usernameError,
    roleLabel,
    dirty,
    readError,
    load,
    resetForm,
    validateProfile,
    onSaveProfile,
    onAvatarUploaded
  }
}
