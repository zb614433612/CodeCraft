/**
 * 用户名 / 密码规则（**与后端 `OnboardingCredentials` 同一套**，双保险）。
 *
 * <p>引导页 S3 建号与「个人信息」改用户名共用本文件，不要在组件里另写一份正则。</p>
 * <p>约定：返回空串 = 通过；非空 = 可直接展示给用户的错误文案。</p>
 */
const USERNAME_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_-]{2,31}$/

/** 校验用户名（3~32 位、仅字母数字下划线连字符、首字符字母或数字） */
export function validateUsername(raw: string): string {
  const value = (raw || '').trim()
  if (!value) return '用户名不能为空'
  if (value.length < 3 || value.length > 32) return '用户名长度需为 3~32 位'
  if (!USERNAME_PATTERN.test(value)) {
    return '用户名只能包含字母、数字、下划线和连字符，且首字符需为字母或数字'
  }
  return ''
}

/** 校验密码（8~64 位、字母+数字、不含空格、不等于用户名） */
export function validatePassword(raw: string, username: string): string {
  if (!raw) return '密码不能为空'
  if (raw.length < 8 || raw.length > 64) return '密码长度需为 8~64 位'
  if (/\s/.test(raw)) return '密码不能包含空格'
  if (!/[A-Za-z]/.test(raw) || !/\d/.test(raw)) return '密码需同时包含字母和数字'
  if (username && raw === username.trim()) return '密码不能与用户名相同'
  return ''
}
