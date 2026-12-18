<!--
  个人信息页（v3）
  ----------------------------------------------------------------------------
  布局：页面头 → 内联统计 → 两列卡片（账号资料 / 修改密码）
  数据接缝（全部自包含，父级只接 changed 事件做全局同步）：
    GET  /api/user/profile        -> getProfile()      读取当前登录用户资料
    PUT  /api/user/profile        -> updateProfile()   昵称 / 邮箱 / 手机号 / 头像
    POST /api/avatar              -> AvatarUploader 内部上传，拿回 /api/avatar/file/<uuid>.<ext>
    PUT  /api/user/password       -> changePassword()  旧密码 + 新密码
    POST /user/random-code|login  -> performLogin()    改密后自动重登（见下）
  两个容易踩的后端语义：
    1) 改密码接口直接拿数据库里的 MD5 与传入值比较（不做加密），
       所以 oldPassword / newPassword 都必须传 MD5(明文)，而不是明文；
    2) 改密成功后后端会 invalidateUserTokens(userId)，当前 token 立刻失效 ——
       必须马上用新密码重新登录，否则下一次请求就会 401 把用户踢到登录页。
  头像「上传即保存」：上传完立即 PUT profile，避免用户以为改了但其实没保存；
  昵称/邮箱/手机号则走「保存信息」按钮（可一次性撤销）。
-->
<template>
  <div class="cc-page-scroll cc-profile">
    <div class="cc-page-inner">
      <!-- 页面头 -->
      <div class="cc-page-head">
        <div class="cc-page-head__icon">
          <svg class="cc-i"><use href="#i-users" /></svg>
        </div>
        <div>
          <h1 class="cc-page-head__title">个人信息</h1>
          <p class="cc-page-head__sub">
            账号资料与登录密码；昵称与头像会同步到侧栏和聊天气泡
          </p>
        </div>
        <div class="cc-page-head__actions">
          <button class="cc-btn" :disabled="loading" @click="load">
            <svg class="cc-i cc-i--sm"><use href="#i-refresh" /></svg>刷新
          </button>
        </div>
      </div>

      <!-- 统计 -->
      <div class="cc-stats-inline" style="margin-bottom: var(--sp-4)">
        <span>账号 <b>{{ form.username || '—' }}</b></span><span class="cc-dot" />
        <span>角色 <b>{{ roleLabel }}</b></span><span class="cc-dot" />
        <span>邮箱 <b>{{ form.email ? '已绑定' : '未绑定' }}</b></span><span class="cc-dot" />
        <span>手机 <b>{{ form.phone ? '已绑定' : '未绑定' }}</b></span>
      </div>

      <div v-if="error" class="cc-profile-error" role="alert">
        <svg class="cc-i cc-i--sm"><use href="#i-alert" /></svg>
        <span>{{ error }}</span>
      </div>

      <div class="cc-profile-grid">
        <!-- ========== 账号资料 ========== -->
        <section class="cc-profile-card">
          <div class="cc-profile-card__head">
            <div class="cc-profile-card__icon">
              <svg class="cc-i cc-i--sm"><use href="#i-users" /></svg>
            </div>
            <div>
              <div class="cc-profile-card__title">账号资料</div>
              <div class="cc-profile-card__desc">用户名可修改（改名后原有数据不受影响），昵称也可随时调整</div>
            </div>
          </div>

          <!-- 头像 + 身份摘要 -->
          <div class="cc-profile-avatar">
            <AvatarUploader
              v-model="form.avatar"
              :name="form.nickname || form.username"
              :size="76"
              :disabled="saving"
              @uploading="avatarUploading = $event"
              @uploaded="onAvatarUploaded"
            />
            <div class="cc-profile-avatar__meta">
              <div class="cc-profile-avatar__name">{{ form.nickname || form.username || '未登录' }}</div>
              <div class="cc-profile-avatar__account">@{{ form.username || '—' }}</div>
              <div class="cc-profile-avatar__tags">
                <span class="cc-tag" :class="form.role === 'admin' ? 'cc-tag--accent' : ''">
                  {{ roleLabel }}
                </span>
                <span v-if="form.createTime" class="cc-profile-avatar__since">
                  创建于 {{ form.createTime }}
                </span>
              </div>
            </div>
          </div>

          <div class="cc-form">
            <div class="cc-field">
              <span class="cc-field__label">用户名</span>
              <input
                v-model="form.username"
                class="cc-input"
                type="text"
                maxlength="32"
                placeholder="3~32 位字母/数字/下划线/连字符"
                :disabled="saving"
              />
              <div class="cc-field__hint">登录账号，可修改；改名后原有数据不受影响</div>
              <div v-if="usernameError" class="cc-field__error">{{ usernameError }}</div>
            </div>

            <div class="cc-field">
              <span class="cc-field__label">昵称</span>
              <input
                v-model="form.nickname"
                class="cc-input"
                type="text"
                maxlength="50"
                placeholder="显示在侧栏与聊天气泡"
                :disabled="saving"
              />
            </div>

            <div class="cc-field-row">
              <div class="cc-field">
                <span class="cc-field__label">邮箱</span>
                <input
                  v-model="form.email"
                  class="cc-input"
                  type="email"
                  maxlength="100"
                  placeholder="name@example.com"
                  :disabled="saving"
                />
              </div>
              <div class="cc-field">
                <span class="cc-field__label">手机号</span>
                <input
                  v-model="form.phone"
                  class="cc-input"
                  type="tel"
                  maxlength="20"
                  placeholder="选填"
                  :disabled="saving"
                />
              </div>
            </div>
          </div>

          <div class="cc-profile-actions">
            <button
              class="cc-btn cc-btn--primary"
              :disabled="saving || avatarUploading || !dirty"
              @click="onSaveProfile"
            >
              <svg v-if="saving" class="cc-i cc-i--sm cc-login__spin"><use href="#i-refresh" /></svg>
              {{ saving ? '保存中…' : '保存信息' }}
            </button>
            <button class="cc-btn" :disabled="saving || !dirty" @click="resetForm">还原</button>
            <span class="cc-profile-actions__hint">头像上传后立即生效，其余改动需点「保存信息」</span>
          </div>
        </section>

        <!-- ========== 修改密码 ========== -->
        <section class="cc-profile-card">
          <div class="cc-profile-card__head">
            <div class="cc-profile-card__icon">
              <svg class="cc-i cc-i--sm"><use href="#i-lock" /></svg>
            </div>
            <div>
              <div class="cc-profile-card__title">修改密码</div>
              <div class="cc-profile-card__desc">修改成功后会自动用新密码登录</div>
            </div>
          </div>

          <div class="cc-form">
            <div class="cc-field">
              <span class="cc-field__label">当前密码<em>*</em></span>
              <div class="cc-profile-pwd">
                <input
                  v-model="pwd.oldPassword"
                  class="cc-input"
                  :type="showOld ? 'text' : 'password'"
                  autocomplete="current-password"
                  placeholder="请输入当前密码"
                  :disabled="passwordSaving"
                />
                <button
                  type="button"
                  class="cc-profile-eye"
                  :title="showOld ? '隐藏密码' : '显示密码'"
                  tabindex="-1"
                  @click="showOld = !showOld"
                >
                  <svg class="cc-i cc-i--sm"><use :href="showOld ? '#i-eye-off' : '#i-eye'" /></svg>
                </button>
              </div>
            </div>

            <div class="cc-field">
              <span class="cc-field__label">新密码<em>*</em></span>
              <div class="cc-profile-pwd">
                <input
                  v-model="pwd.newPassword"
                  class="cc-input"
                  :type="showNew ? 'text' : 'password'"
                  autocomplete="new-password"
                  placeholder="至少 6 位"
                  :disabled="passwordSaving"
                />
                <button
                  type="button"
                  class="cc-profile-eye"
                  :title="showNew ? '隐藏密码' : '显示密码'"
                  tabindex="-1"
                  @click="showNew = !showNew"
                >
                  <svg class="cc-i cc-i--sm"><use :href="showNew ? '#i-eye-off' : '#i-eye'" /></svg>
                </button>
              </div>
            </div>

            <div class="cc-field">
              <span class="cc-field__label">确认新密码<em>*</em></span>
              <div class="cc-profile-pwd">
                <input
                  v-model="pwd.confirmPassword"
                  class="cc-input"
                  :type="showNew ? 'text' : 'password'"
                  autocomplete="new-password"
                  placeholder="再次输入新密码"
                  :disabled="passwordSaving"
                />
              </div>
              <div v-if="pwdHint" class="cc-field__hint" :class="{ 'is-warn': pwdWarn }">{{ pwdHint }}</div>
            </div>
          </div>

          <div class="cc-profile-note">
            密码以 MD5 二次加密后传输；修改成功会作废当前登录令牌，本页会自动用新密码重新登录。
          </div>

          <div class="cc-profile-actions">
            <button
              class="cc-btn cc-btn--primary"
              :disabled="passwordSaving || !passwordReady"
              @click="onChangePassword"
            >
              <svg v-if="passwordSaving" class="cc-i cc-i--sm cc-login__spin"><use href="#i-refresh" /></svg>
              {{ passwordSaving ? '处理中…' : '修改密码' }}
            </button>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import AvatarUploader from '../components/AvatarUploader.vue'
import { changePassword } from '../api/user-admin'
import { useProfileForm } from '../composables/useProfileForm'
import { performLogin } from '../utils/http-client'
import { md5 } from '../utils/md5'
import { useUserStore } from '../store/user'
import { toast } from '../utils/toast'

const emit = defineEmits<{
  /** 资料或头像已变更：父级据此 refreshProfile()，让侧栏 / 聊天气泡同步 */
  (e: 'changed'): void
}>()

const router = useRouter()
const userStore = useUserStore()

// 账号资料的加载 / 校验 / 保存 / 头像上传全部收在 composable（把本文件压回 500 行红线内）
const {
  form,
  loading,
  saving,
  avatarUploading,
  error,
  dirty,
  roleLabel,
  usernameError,
  readError,
  load,
  resetForm,
  onSaveProfile,
  onAvatarUploaded
} = useProfileForm(() => emit('changed'))

const passwordSaving = ref(false)

/** 密码表单 */
const pwd = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
const showOld = ref(false)
const showNew = ref(false)

/** 新密码与确认密码的一致性提示（满足条件时才真正提交） */
const pwdWarn = computed(() => {
  if (!pwd.newPassword && !pwd.confirmPassword) return false
  if (pwd.newPassword && pwd.newPassword.length < 6) return true
  if (pwd.confirmPassword && pwd.newPassword !== pwd.confirmPassword) return true
  return false
})

const pwdHint = computed(() => {
  if (!pwd.newPassword && !pwd.confirmPassword) return ''
  if (pwd.newPassword && pwd.newPassword.length < 6) return '新密码至少 6 位'
  if (pwd.confirmPassword && pwd.newPassword !== pwd.confirmPassword) return '两次输入的新密码不一致'
  return ''
})

const passwordReady = computed(
  () =>
    !!pwd.oldPassword &&
    !!pwd.newPassword &&
    pwd.newPassword.length >= 6 &&
    pwd.newPassword === pwd.confirmPassword &&
    pwd.newPassword !== pwd.oldPassword
)

/**
 * 修改密码。
 *
 * <p>关键点（后端实现决定）：</p>
 * <ol>
 *   <li>{@code UserServiceImpl.changePassword} 直接拿库里的 MD5 与传入值比较，
 *       <b>不做加密</b>，所以这里必须传 {@code md5(明文)}；</li>
 *   <li>改完会 {@code invalidateUserTokens(userId)}，当前 token 立刻失效 ——
 *       紧接着用新密码重新登录，否则下一次请求就 401 被踢到登录页。</li>
 * </ol>
 */
async function onChangePassword() {
  if (passwordSaving.value) return
  if (!passwordReady.value) {
    toast.warning(pwdHint.value || '请完整填写密码')
    return
  }

  passwordSaving.value = true
  const newPlain = pwd.newPassword
  const username = form.username

  try {
    await changePassword({
      oldPassword: md5(pwd.oldPassword),
      newPassword: md5(newPlain)
    })
  } catch (err) {
    passwordSaving.value = false
    toast.error(readError(err, '密码修改失败'))
    return
  }

  // 后端已作废所有 token：清空输入并立刻重新登录
  pwd.oldPassword = ''
  pwd.newPassword = ''
  pwd.confirmPassword = ''

  try {
    const result = await performLogin(username, newPlain)
    userStore.saveLoginResponse({ code: 200, data: { ...result } })
    emit('changed')
    toast.success('密码已修改，已自动重新登录')
  } catch (err) {
    toast.warning('密码已修改，请使用新密码重新登录', {
      description: readError(err, '自动登录失败')
    })
    await router.replace({ path: '/login', query: { redirect: '/profile' } })
  } finally {
    passwordSaving.value = false
  }
}

onMounted(() => {
  void load()
})
</script>
