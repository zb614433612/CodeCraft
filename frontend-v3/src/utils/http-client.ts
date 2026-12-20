/**
 * 统一 HTTP 请求封装（v3 · 显式登录）
 *
 * <h3>为什么要自己管 token</h3>
 * 后端 {@code TokenAuthenticationFilter}（{@code @Order(1)}）会拦截**所有** {@code /api/} 请求，
 * 缺少 {@code Authorization: Bearer <token>} 时直接返回 401「缺少访问令牌」。
 * 因此「有没有 token」决定了整个应用能不能用。
 *
 * <p>v3 早期版本用的是「隐形登录」（启动时用默认账号静默换 token，用户看不到登录页）。
 * 现在恢复<b>显式登录</b>：由 {@code views/LoginView.vue} 采集账号密码，调用
 * {@link performLogin} 换取 token；本模块只负责「存 token / 带 token / token 失效时通知上层」。</p>
 *
 * <h3>三条关键约束</h3>
 * <ol>
 *   <li><b>token 存在后端内存里</b>：{@code TokenStore} 基于 Caffeine（不是 Redis），
 *       后端一重启 token 全部失效 → 抓到 401 时清 token 并触发未授权回调（跳登录页）；</li>
 *   <li><b>登录是两步</b>：{@code POST /user/random-code} 取 4 位随机码（1 分钟有效），
 *       再 {@code POST /user/login} 提交 {@code MD5(MD5(明文) + 随机码)}；</li>
 *   <li><b>401 不在这里跳路由</b>：http-client 不认识 router（会造成循环依赖），
 *       改为调用 {@link setUnauthorizedHandler} 注册的回调，由 router 负责跳转。</li>
 * </ol>
 */

import { encryptLoginPassword } from './md5'

/** 后端统一响应包装（{@code ApiResponse<T>}） */
export interface ApiResponse<T = unknown> {
  code: number
  message: string
  data: T
  timestamp?: number
}

/** 登录响应（{@code LoginResponse}） */
export interface LoginResult {
  userId: number
  username: string
  nickname: string
  role: string
  token: string
  expire: number
}


/** API 前缀（后端所有 REST 接口均以 /api 开头） */
const API_BASE = '/api'

/** 默认请求超时（毫秒）；长耗时接口可用第三参数覆盖 */
const DEFAULT_TIMEOUT = 15_000

/** 登录相关接口默认超时（随机码 + 登录两步，给足余量） */
const LOGIN_TIMEOUT = 20_000

/** localStorage：token 缓存键 */
const TOKEN_KEY = 'codecraft.token'

/**
 * localStorage：token 已被判废的标记。
 *
 * <p><b>为什么需要这个标记</b>：{@link getStoredToken} 在自身没有 token 时会回退读经典版（v2）
 * 持久化的 `user` 键（见 {@link readLegacyToken}）。两版共用 http://localhost:8084 这个 origin，
 * localStorage 是共享的 —— 只清 `codecraft.token` 的话，下一次 `hasToken()` 立刻又会从经典版
 * 读到同一个已失效的 token，路由守卫就认为「仍然登录」，把用户从 /login 弹回首页。
 * 表现正是：**提示了「登录已过期」，但页面永远退不回登录页**。</p>
 *
 * <p>写 1 表示「当前设备上的 token 已经确定失效，不要再做任何兜底」；
 * 用户重新登录成功时（{@link setAuthToken} 收到非空 token）自动清除。</p>
 */
const TOKEN_REVOKED_KEY = 'codecraft.token.revoked'

/**
 * localStorage：经典版（v2）pinia user store 的持久化键。
 *
 * <p>v2 的 user store 用 `persist: true`，默认键名就是 `user`，state 里躺着 `token`。
 * 这里只读它做兜底，绝不回写——否则会反过来污染经典版的登录态。</p>
 */
const LEGACY_USER_KEY = 'user'


/** 内存 token（优先于 localStorage，减少读写） */
let memoryToken = ''


/**
 * 匿名路径（免 token 前置校验、免 401 重定向）。
 *
 * ⚠️ 只允许放**叶子路径**：严禁放 '/api/onboarding' 这类通用前缀 —— 与后端
 * TokenAuthenticationFilter.EXCLUDE_PATHS 同一套约束（加了前缀会把 /api/onboarding/complete 一并放行）。
 * 匹配规则也与后端一致：精确命中 或 路径段前缀（旧实现是 includes 子串匹配，会把
 * /api/user/login-logs 误判成匿名）。入参必须是 toFullUrl() 之后的完整路径（以 /api 开头）。
 */
const ANON_PATHS = [
  '/api/user/login',
  '/api/user/random-code',
  '/api/onboarding/status',
  '/api/onboarding/bootstrap-account'
]

/** 登录 / 引导匿名接口：不参与 401 自动重登，也不做「未登录先拦」*/ 
function isAnonymousPath(fullUrl: string): boolean {
  const path = fullUrl.split('?')[0]
  return ANON_PATHS.some(p => path === p || path.startsWith(p + '/'))
}

/** 拼接完整地址（允许调用方传入已带 /api 的地址） */
function toFullUrl(url: string): string {
  if (/^https?:\/\//i.test(url)) return url
  return url.startsWith('/api/') || url === '/api' ? url : `${API_BASE}${url}`
}

// ==================== token 管理 ====================

/**
 * 内存中的「token 已判废」标记（与 localStorage 标记同步，避免每次读盘）。
 *
 * <p>一旦为 true，{@link getStoredToken} 会直接返回空串，连经典版兜底也不读 ——
 * 否则清完 token 的下一次调用又会把旧 token 读回来，路由守卫随即把人从登录页弹走。</p>
 */
let revokedToken = false

/** 读取本地判废标记（localStorage 不可用时按未判废处理） */
export function readRevokedFlag(): boolean {
  try {
    return localStorage.getItem(TOKEN_REVOKED_KEY) === '1'
  } catch {
    return false
  }
}

/**
 * 当前设备上的 token 是否已被判定失效（401 / 主动退出后为 true）。
 *
 * <p>登录成功会清除该标记；调用方一般不需要关心，路由守卫与 http-client 内部已消费。</p>
 */
export function isTokenRevoked(): boolean {
  if (!revokedToken) revokedToken = readRevokedFlag()
  return revokedToken
}

/**
 * 读取经典版（v2）持久化的 token。
 *
 * <p>仅作兜底：拆 JSON 失败、字段缺失、类型不对一律返回空串，
 * 不能让一段脏数据把整个应用的启动流程卡死。</p>
 *
 * <p>token 已被判废时直接返回空串：经典版那份同样属于「后端已不认」的旧 token，
 * 继续读它只会让 401 → 清 token → 守卫又看到 token → 回首页 的死循环成立。</p>
 */
function readLegacyTokenRaw(): string {
  try {
    const raw = localStorage.getItem(LEGACY_USER_KEY)
    if (!raw) return ''
    const parsed = JSON.parse(raw) as { token?: unknown } | null
    return typeof parsed?.token === 'string' ? parsed.token : ''
  } catch {
    return ''
  }
}

/** 读经典版（v2）token（带判废闸门 —— 与改前行为一字不变） */
function readLegacyToken(): string {
  if (isTokenRevoked()) return ''
  return readLegacyTokenRaw()
}

/**
 * 读当前登录 token：**与 {@link getStoredToken} 同一口径、但不走模块内存缓存**。
 *
 * <p>REQ-20261220-002（PC-1）：口径 = `codecraft.token` → 经典版 `user` 键兜底 → `codecraft.token.revoked` 判废。
 * 只跳过两处内存缓存（`memoryToken` / `revokedToken`）—— 桌宠窗是另一个渲染进程，它自己的
 * `revokedToken` 一旦缓存 true 就不再回落；主窗的 `memoryToken` 也拿不到别处的改写。</p>
 *
 * <p>**渲染层只允许这一处第二读法（`getStoredToken` 之外），别处不得再直接读 localStorage 取 token。**</p>
 *
 * <p>localStorage 不可用（隐私模式 / file://）：退回带 `memoryToken` 的既有口径，
 * <b>不返回空串</b>（否则主窗会把主进程里可用的 token 冲掉）。</p>
 */
export function readStoredTokenFresh(): string {
  let revoked = false
  let token = ''
  try {
    revoked = localStorage.getItem(TOKEN_REVOKED_KEY) === '1'
    token = revoked ? '' : (localStorage.getItem(TOKEN_KEY) || '')
  } catch {
    return getStoredToken()
  }
  if (revoked) return ''
  return token || readLegacyTokenRaw()
}

/**
 * 读取已缓存 token（内存优先，回退 localStorage）。
 *
 * <p><b>跨版本登录态</b>：新版把 token 存在 `codecraft.token`，经典版存在
 * pinia `user` 键里，两者天然不通用。为满足「经典版 ↔ 新版来回切不掉登录」，
 * 新版在自身没有 token 时回退读经典版那一份（只读）。首次带着旧 token
 * 请求成功后就等同已登录；若该 token 已过期，401 会正常把人带到登录页。</p>
 */
export function getStoredToken(): string {
  // 已判废：无论哪里还留着旧 token 都不能再用（否则守卫会把用户从登录页弹回去）
  if (isTokenRevoked()) {
    memoryToken = ''
    return ''
  }
  if (memoryToken) return memoryToken
  try {
    memoryToken = localStorage.getItem(TOKEN_KEY) || ''
  } catch {
    memoryToken = ''
  }
  if (!memoryToken) {
    memoryToken = readLegacyToken()
  }
  return memoryToken
}

/** 写入 token */
export function setAuthToken(token: string): void {
  const next = token || ''
  /**
   * 「新登录」判定：拿到<b>非空且与当前不同</b>的 token。
   *
   * <p>只判非空是不够的 —— `userStore.setToken()` 与登录页可能对同一个 token 重复写入，
   * 每次都通知会把所有页面的缓存标记成「刚登录」。</p>
   */
  const isNewLogin = !!next && next !== memoryToken
  memoryToken = next
  // 拿到新 token = 重新登录成功：解除判废标记，恢复经典版兜底能力
  if (next) revokedToken = false
  try {
    if (next) {
      localStorage.setItem(TOKEN_KEY, next)
      localStorage.removeItem(TOKEN_REVOKED_KEY)
    } else {
      localStorage.removeItem(TOKEN_KEY)
    }
  } catch {
    // localStorage 不可用（隐私模式 / file://）时仅保留内存 token
  }
  if (isNewLogin) {
    /*
      会话切换：上一轮的 401 去重窗口必须清零。
      否则「登出 → 立刻重新登录 → 新 token 又被后端判废」时，那次 401 会落在 800ms 窗口内被
      静默丢弃 —— 用户看到请求失败，却既不提示也不跳登录页。
     */
    resetUnauthorizedDedupe()
    fireLoginSuccess()
  }
}

// ==================== 登录成功（会话切换）通知 ====================

/**
 * 登录成功订阅者集合。
 *
 * <p><b>为什么需要这个信号</b>：所有页面的数据加载闸门都是「列表为空 && 没有 error 才请求」
 * （见 App.vue 的 PAGE_BINDINGS）。一次 401 会在 `xxxError` 里留下
 * 「未登录，请先登录」/「登录已过期，请重新登录」，而重新登录成功后<b>没有任何人清它</b> ——
 * 于是用户登录回来，该页仍然显示「未登录」，只有手点页面上的「刷新」才恢复。</p>
 *
 * <p>最典型的现场：后端重启 → 启动时的并发请求全部 401 → 跳登录页 → 用户重新登录 →
 * 进入「LLM 提供商」页，列表处一直写着「加载失败：未登录，请先登录」。</p>
 */
const loginHandlers = new Set<() => void>()

/**
 * 订阅「登录成功（拿到新 token）」事件。
 *
 * @param handler 回调（每次登录成功触发一次）
 * @returns 取消订阅函数
 */
export function onLoginSuccess(handler: () => void): () => void {
  loginHandlers.add(handler)
  return () => loginHandlers.delete(handler)
}

/** 通知所有订阅者：会话已切换（登录成功） */
function fireLoginSuccess(): void {
  for (const handler of [...loginHandlers]) {
    try {
      handler()
    } catch {
      // 单个订阅方异常不能影响登录主流程
    }
  }
}

// ==================== 登录态已清空（登出 / 401 判废）通知 ====================

/**
 * 「登录态已清空」订阅者集合（REQ-20261220-002 · PC-3）。
 *
 * <p><b>为什么不复用 {@link onLoginSuccess}</b>：它的订阅方是各页的数据加载闸门
 * （被触发即清 `xxxError` 并重拉数据）—— 登出瞬间触发会导致全页重载 + 无 token 请求 = 401 浪涌。
 * 本集合<b>只在 {@link clearAuthToken} 里触发</b>，订阅方只做「把空 token 推给桌宠主进程」这类轻活。</p>
 */
const authClearedHandlers = new Set<() => void>()

/** 订阅「登录态已清空」（登出 / 401 判废）。返回取消订阅函数 */
export function onAuthCleared(handler: () => void): () => void {
  authClearedHandlers.add(handler)
  return () => authClearedHandlers.delete(handler)
}

/** 通知所有订阅者：token 已被清空 / 判废（在 revoked 标记写入**之后**触发，订阅方读到的一致状态） */
function fireAuthCleared(): void {
  for (const handler of [...authClearedHandlers]) {
    try {
      handler()
    } catch {
      // 单个订阅方异常不能影响清 token 主流程
    }
  }
}

/**
 * 清除 token，并把当前设备标记为「token 已判废」。
 *
 * <p>标记不是「顺手加的」：只清 `codecraft.token` 时，{@link getStoredToken} 会立刻
 * 从经典版 `user` 键把旧 token 兜底读回来 —— 于是「清 token → 守卫看到 token →
 * 弹回首页 → 请求又 401 → 再清」可以无限循环，用户永远停在业务页。</p>
 */
export function clearAuthToken(): void {
  setAuthToken('')
  revokedToken = true
  try {
    localStorage.setItem(TOKEN_REVOKED_KEY, '1')
  } catch {
    // 存储不可用时仅内存标记生效
  }
  // ★ REQ-20261220-002：通知必须在 revoked 标记写入**之后**（订阅方读到的一致状态）
  fireAuthCleared()
}



// ==================== 底层 fetch ====================

/**
 * 底层请求：只负责拼地址、注入认证头与超时，**不处理 401 重试**。
 *
 * <p>登录本身也走这里——若它内部再触发自动登录就会死循环。</p>
 */
async function rawFetch(
  fullUrl: string,
  init: RequestInit = {},
  timeout: number = DEFAULT_TIMEOUT
): Promise<Response> {
  const controller = new AbortController()
  /*
    ⚠️ 保持原有语义：无论调用方是否传 signal，都安装超时定时器（2026-11-16 修复误归因时
    刻意不改这一点）。原实现是 `signal: init.signal ?? controller.signal` —— 一旦调用方
    传了自己的 signal，内建超时就形同虚设；这是既有行为，2026-12-06 已改为合并信号（见下方 mergedSignal）。
  */
  const timer = setTimeout(() => controller.abort(), timeout)
  const externalSignal = init.signal ?? null
  /*
    超时必须真正生效（2026-12-06 修复）：把「调用方取消」与「内建超时」两个信号合并，谁先触发都算数。
    老环境（无 AbortSignal.any）降级为「只用外部信号」——与旧行为一致，不会更差。
   */
  const mergedSignal: AbortSignal = externalSignal
    ? (typeof AbortSignal !== 'undefined' && typeof AbortSignal.any === 'function'
        ? AbortSignal.any([externalSignal, controller.signal])
        : externalSignal)
    : controller.signal

  // FormData 必须让浏览器自动带 boundary，不能手写 Content-Type
  const isFormData = typeof FormData !== 'undefined' && init.body instanceof FormData
  const headers: Record<string, string> = { ...(init.headers as Record<string, string> | undefined) }
  if (!isFormData && !headers['Content-Type']) {
    headers['Content-Type'] = 'application/json'
  }
  const token = getStoredToken()
  if (token && !headers['Authorization']) {
    headers['Authorization'] = `Bearer ${token}`
  }

  try {
    return await fetch(fullUrl, { ...init, headers, signal: mergedSignal })
  } catch (error) {
    /*
      标记「这次 AbortError 是调用方取消的」（2026-11-16 修复误归因）。

      判据用「外部 signal 是否已 aborted」，而不是给 error 打标记 —— fetch 抛出的
      DOMException 实例在不同宿主下不保证同一引用，但 signal.aborted 一定反映真实原因。
      只有「调用了传外部 signal」且「它确实被 abort」时才标记：
        · 外部 signal 存在 → fetch 用的是它（见上面 signal 取值），取消必由它触发；
        · 外部 signal 不存在 → 只可能是本模块的 timeout controller，走「请求超时」文案。
      这样不需要改超时安装逻辑，风险最小。
     */
    if (isAbortError(error) && externalSignal?.aborted) {
      EXT_SIGNAL_ABORTS.add(error as object)
    }
    throw error
  } finally {
    clearTimeout(timer)
  }
}

/** 从响应文本提取后端错误消息 */
async function extractErrorMessage(response: Response): Promise<string> {
  let text = ''
  try {
    text = await response.text()
  } catch {
    return `请求失败（HTTP ${response.status}）`
  }
  try {
    const parsed = JSON.parse(text) as {
      message?: string
      status?: number
      error?: string
      path?: string
    }
    // 业务包装（ApiResponse）：优先用后端给的 message
    if (parsed?.message) return parsed.message
    // Spring 默认错误页：后端没有全局异常处理器，Controller 里抛 RuntimeException
    // （典型如 checkAdmin 抛「权限不足」）时会返回 {timestamp,status,error,path}。
    // 原样展示会把一大段 JSON 甩进 Toast，这里压成一句人话。
    if (typeof parsed?.status === 'number' && parsed?.error) {
      const where = parsed.path ? `（${parsed.path}）` : ''
      return `服务异常 HTTP ${parsed.status} ${parsed.error}${where}`
    }
  } catch {
    // 非 JSON 响应，直接回落原文
  }
  return text?.trim() || `请求失败（HTTP ${response.status}）`
}

// ==================== 登录 / 登出 ====================

// ==================== 引导期接管（ONBOARDING_GUARD） ====================

/** 业务错误（携带后端 body.code）：40901/40902/40001/40002/40301 靠它分支 */
export class ApiError extends Error {
  constructor(public code: number, message: string) {
    super(message)
    this.name = 'ApiError'
  }
}

/** 引导期被接管的请求：调用方**必须**把它当作没成功（不得走成功分支） */
export class OnboardingBlockedError extends Error {
  code = 401
  constructor() {
    super('引导期会话失效，已交引导页接管')
    this.name = 'OnboardingBlockedError'
  }
}

/** 引导页接管开关（唯一归属本文件；引导页 setup 顶层注册、onBeforeUnmount 置 null） */
let onboardingGuard: (() => void) | null = null

export function registerOnboardingGuard(handler: (() => void) | null): void {
  onboardingGuard = handler
}

/** 当前是否由引导页接管（40301 等分支据此决定能否就地阻塞） */
export function hasOnboardingGuard(): boolean {
  return onboardingGuard !== null
}

/** 接管：登记被阻塞动作 + 让本次请求 reject（绝不得 resolve 成成功） */
function handleOnboardingBlocked(): never {
  onboardingGuard!()
  throw new OnboardingBlockedError()
}

/** 未授权回调（由 router 注册，负责跳转登录页） */
let unauthorizedHandler: ((reason: string) => void) | null = null

/**
 * 注册「未授权」回调。
 *
 * <p>http-client 不能直接 import router（router → session → http-client 会成环），
 * 因此把「跳登录页」这个动作交给上层注入。传 null 可注销（测试用）。</p>
 */
export function setUnauthorizedHandler(handler: ((reason: string) => void) | null): void {
  unauthorizedHandler = handler
}

/** 是否已持有 token（同步读取，不发请求；路由守卫用它做第一道判断） */
export function hasToken(): boolean {
  return !!getStoredToken()
}

/** 上一次真正触发未授权跳转的时间戳（用于 401 风暴去重） */
let lastUnauthorizedAt = 0

/** 并发 401 去重窗口（毫秒） */
const UNAUTHORIZED_DEDUPE_MS = 800

/**
 * 重置 401 去重窗口。
 *
 * <p>登录成功（会话切换）后必须清零：新 token 的首次 401 是一次**全新**的失效事件，
 * 若仍落在上一轮的 800ms 窗口里会被静默丢弃，用户会看到「请求失败但既不提示也不退出」。</p>
 */
function resetUnauthorizedDedupe(): void {
  lastUnauthorizedAt = 0
}

/**
 * 触发未授权回调；回调内部异常不应影响调用方原本的错误处理。
 *
 * <p>一次切页 / 一轮刷新往往会并发打出 5~10 个接口，token 失效时它们会同时 401。
 * 全部转成 `router.replace` 会互相打断（后一次导航取消前一次），日志里满是
 * NavigationFailure。这里做 800ms 去重：只让第一次真正跳转，其余直接丢弃 ——
 * token 已经清掉，后续请求本来也过不去。</p>
 */
function fireUnauthorized(reason: string): void {
  /*
    兜底：handler 未注册时（HMR 热更、单测、或 router 模块尚未求值的极端时序）**不能直接 return**。
    旧实现这里就是 `if (!unauthorizedHandler) return`，于是 request 的 401 分支静默失效 ——
    用户停在业务页，观感正是「提示登录过期，但没退出」。这里与 notifyUnauthorized 对齐：直接改 hash。
  */
  if (!unauthorizedHandler) {
    try {
      if (!window.location.hash.startsWith('#/login')) window.location.hash = '#/login'
    } catch {
      // 非浏览器环境（SSR / 单测）忽略
    }
    return
  }
  const now = Date.now()
  if (now - lastUnauthorizedAt < UNAUTHORIZED_DEDUPE_MS) return
  lastUnauthorizedAt = now
  try {
    unauthorizedHandler(reason)
  } catch {
    // 忽略：跳转失败不应盖住真正的业务错误
  }
}

/**
 * 供**非 request / authFetch 通道**（SSE、原生 fetch）主动上报「未授权」。
 *
 * <p>SSE 必须直连 fetch 才能拿到 ReadableStream，绕过了 request 里的统一 401 处理；
 * 由调用方在拿到 401 后调用本函数，行为与 request 内部保持一致：
 * 清 token → 触发 router 注册的回调 → 跳登录页。</p>
 *
 * <p>历史坑：v3 早期没有 /login 路由，SSE 401 只清了 token 就结束，
 * 于是「页面开着、后端重启导致 token 失效」时，用户发消息只会看到一句
 * 「SSE请求失败，状态码: 401」，既不退出也不提示重新登录。</p>
 */
export function notifyUnauthorized(reason = '登录已过期'): void {
  clearAuthToken()
  /*
    极端兜底：router 的回调理论上在 main.ts 里 `app.use(router)` 之前就注册了
    （router/index.ts 模块顶层），但 HMR、单测、或某些懒加载时序下可能还没注册。
    这时如果什么都不做，用户会看到「登录已过期」却停在原地 —— 这正是本次要修的观感。
    直接改 hash 是唯一不依赖 router 实例的跳转方式，hash 路由下与 router.push 等价。
  */
  if (!unauthorizedHandler) {
    try {
      if (!window.location.hash.startsWith('#/login')) window.location.hash = '#/login'
    } catch {
      // 非浏览器环境（SSR / 单测）忽略
    }
    return
  }
  fireUnauthorized(reason)
}

/**
 * 裸 fetch 通道的 401 统一出口（与 {@link request} / {@link authFetch} 内部行为一致）。
 *
 * <p>上传附件（FormData）、文件预览、项目原文件读取（二进制流）这类场景必须用原生 fetch，
 * 绕过了 request 的自动 401 处理。历史坑：token 过期时这些接口只会报
 * 「上传失败」/「文件加载失败（401）」，既不提示重新登录也不跳登录页 ——
 * 用户会以为是文件坏了，实际只需要重新登录。</p>
 *
 * <p>用法：{@code const res = reportUnauthorizedOn401(await fetch(url, init))}</p>
 */
export function reportUnauthorizedOn401(response: Response): Response {
  if (response.status === 401) notifyUnauthorized('登录已过期')
  return response
}

/**
 * 显式登录：随机码 → {@code MD5(MD5(明文) + 随机码)} → 换取 token。
 *
 * <p>成功后 token 已写入 localStorage；返回完整登录响应（含 userId / nickname / role）。</p>
 *
 * @param username 用户名
 * @param password 明文密码（本函数内部完成二次加密，调用方不要预先 MD5）
 */
export async function performLogin(username: string, password: string): Promise<LoginResult> {
  if (!username || !password) throw new Error('请输入用户名和密码')

  // 第 1 步：取随机码（1 分钟有效，存于后端 TokenStore）
  const codeResponse = await rawFetch(
    `${API_BASE}/user/random-code`,
    { method: 'POST', body: JSON.stringify({ username }) },
    LOGIN_TIMEOUT
  )
  if (!codeResponse.ok) {
    throw new Error(await extractErrorMessage(codeResponse))
  }
  const codeBody = (await codeResponse.json()) as ApiResponse<string>
  if (codeBody.code !== 200 || !codeBody.data) {
    throw new Error(codeBody.message || '获取随机码失败')
  }

  // 第 2 步：提交 MD5(MD5(明文) + 随机码)
  const loginResponse = await rawFetch(
    `${API_BASE}/user/login`,
    {
      method: 'POST',
      body: JSON.stringify({
        username,
        password: encryptLoginPassword(password, codeBody.data)
      })
    },
    LOGIN_TIMEOUT
  )
  if (!loginResponse.ok) {
    throw new Error(await extractErrorMessage(loginResponse))
  }
  const loginBody = (await loginResponse.json()) as ApiResponse<LoginResult>
  if (loginBody.code !== 200 || !loginBody.data?.token) {
    throw new Error(loginBody.message || '登录失败：未返回 token')
  }

  setAuthToken(loginBody.data.token)
  return loginBody.data
}




/** 是否为网络/中断类错误（用于给出更友好的提示） */
function isAbortError(error: unknown): boolean {
  return error instanceof DOMException ? error.name === 'AbortError' : false
}

/**
 * 统一把异常转成可读 Error。
 *
 * <p><b>⚠️ AbortError 不能一律当成「超时」（2026-11-16 修复）</b>：</p>
 * <p>{@code AbortError} 有两种来源，语义完全不同：</p>
 * <ol>
 *   <li><b>本函数所在请求自己的超时定时器触发</b>（{@code rawFetch} 里的
 *       {@code setTimeout(() => controller.abort(), timeout)}）→ 此刻说「请求超时」是对的；</li>
 *   <li><b>调用方自己的 AbortController</b>（组件卸载、用户点取消、被新请求抢占等）→
 *       此时提示「请求超时，请检查后端服务是否正常」是误归因，会把用户
 *       引向排查后端（实际上后端好好的，是自己取消的）。</li>
 * </ol>
 * <p>区分方式：{@code rawFetch} 在使用调用方传入的 signal 时，会把它标记到
 * {@code EXT_SIGNAL_ABORT} 上（见 rawFetch 的实现）。这里据此判断：外部取消
 * 返回原文案「请求已取消」，只有自家超时才报「请求超时」。</p>
 */
function normalizeError(error: unknown, timeout: number): Error {
  if (isAbortError(error)) {
    if (isExternalAbort(error)) {
      return new Error('请求已取消')
    }
    return new Error(`请求超时（${Math.round(timeout / 1000)} 秒），请检查后端服务是否正常`)
  }
  if (error instanceof TypeError && /fetch|network/i.test(error.message)) {
    return new Error('网络连接失败，请确认后端服务已启动')
  }
  return error instanceof Error ? error : new Error(String(error))
}

/**
 * 判断该 AbortError 是否来自「调用方自己的 signal」而非本模块的超时定时器。
 *
 * <p>为什么用 WeakSet 而不是给 Error 打属性：DOMException 实例在部分宿主环境
 * （旧 Safari / 某些 polyfill）上是冻结的，直接挂自定义属性会静默失败或抛错；
 * WeakSet 只持弱引用，不会阻止这些短命对象被回收，也没有内存增长风险。</p>
 */
const EXT_SIGNAL_ABORTS = new WeakSet<object>()

/** 该 AbortError 是否由调用方传入的 signal 触发（而非本模块的超时定时器） */
function isExternalAbort(error: unknown): boolean {
  return typeof error === 'object' && error !== null && EXT_SIGNAL_ABORTS.has(error)
}

// ==================== 对外请求方法 ====================

/**
 * 通用请求：自动拼 {@code /api} 前缀、注入 token；未登录 / token 失效时
 * 触发未授权回调（由 router 跳登录页）并抛出可读错误。
 *
 * @param url     接口路径（如 {@code /llm-providers}，无需带 /api）
 * @param options fetch 配置
 * @param timeout 超时毫秒数，默认 15 秒；执行 SQL 等长耗时可放大
 * @returns 后端 {@code ApiResponse<T>}（已校验 code === 200）
 */
export async function request<T>(
  url: string,
  options: RequestInit = {},
  timeout: number = DEFAULT_TIMEOUT
): Promise<ApiResponse<T>> {
  const fullUrl = toFullUrl(url)
  const isAnonymous = isAnonymousPath(fullUrl)

  try {
    // 未登录：直接判定，不再打出这次必然 401 的请求
    if (!isAnonymous && !getStoredToken()) {
      // 引导页内不跳登录页：交引导页就地接管（ST-9），本次请求 reject
      if (onboardingGuard) handleOnboardingBlocked()
      fireUnauthorized('未登录')
      throw new Error('未登录，请先登录')
    }

    const response = await rawFetch(fullUrl, options, timeout)

    // 401：token 失效（多因后端重启：TokenStore 是内存缓存，不是 Redis）
    if (response.status === 401 && !isAnonymous) {
      if (onboardingGuard) handleOnboardingBlocked()
      clearAuthToken()
      fireUnauthorized('登录已过期')
      throw new Error('登录已过期，请重新登录')
    }

    if (!response.ok) {
      throw new Error(await extractErrorMessage(response))
    }

    /*
      响应不是 JSON 时给可读错误（2026-12-06 修复）。

      后端返回 HTML（SPA 回退页、代理错误页、反向代理截断）时，`response.json()` 抛 SyntaxError，
      会把 `Unexpected token '<'` 原样透给用户 —— 那是给开发者看的，用户完全不知道发生了什么。
     */
    const rawText = await response.text()
    let body: ApiResponse<T>
    try {
      body = JSON.parse(rawText) as ApiResponse<T>
    } catch {
      const preview = rawText.trim().slice(0, 120)
      throw new Error('服务器返回了非预期内容（可能后端未就绪，或代理返回了错误页）：'
        + (preview || '（空响应）'))
    }
    /*
      解析成功不等于结构正确（2026-12-06）：后端若返回 `null` 或一个数组字面量，
      JSON.parse 不会报错，但下面读 body.code 会抛 TypeError，用户看到的又变成
      「Cannot read properties of null」—— 恰好是这里要消除的那类技术黑话。
     */
    if (body === null || typeof body !== 'object' || Array.isArray(body)) {
      const preview = rawText.trim().slice(0, 120)
      throw new Error('服务器返回了非预期的响应结构（不是标准的接口返回体）：' + (preview || '（空响应）'))
    }

    // 业务码 401：HTTP 200 但 code=401（部分 Controller 内部自行校验登录态）
    if (body.code === 401 && !isAnonymous) {
      if (onboardingGuard) handleOnboardingBlocked()
      clearAuthToken()
      fireUnauthorized(body.message || '登录已过期')
      throw new Error(body.message || '登录已过期，请重新登录')
    }

    if (body.code !== 200) {
      // 抛 ApiError（带 code）—— 前端靠 code 分支（40901 重算快照 / 40902 就地改用户名）
      throw new ApiError(body.code, body.message || '请求失败')
    }

    return body
  } catch (error) {
    throw normalizeError(error, timeout)
  }
}

/**
 * 获取原始 {@link Response}：用于下载文件、SSE、`<img>` blob 等场景。
 *
 * <p>与 {@link request} 的差异：不解析 JSON、不校验业务码，401 时同样只清 token +
 * 触发未授权回调（不抛错），把最终响应交回调用方判断。</p>
 */
export async function authFetch(
  url: string,
  options: RequestInit = {},
  timeout: number = DEFAULT_TIMEOUT
): Promise<Response> {
  const fullUrl = toFullUrl(url)
  const isAnonymous = isAnonymousPath(fullUrl)

  if (!isAnonymous && !getStoredToken()) {
    if (onboardingGuard) handleOnboardingBlocked()
    fireUnauthorized('未登录')
    throw new Error('未登录，请先登录')
  }

  const response = await rawFetch(fullUrl, options, timeout)
  if (response.status === 401 && !isAnonymous) {
    if (onboardingGuard) handleOnboardingBlocked()
    clearAuthToken()
    fireUnauthorized('登录已过期')
  }
  return response
}

/**
 * 认证请求头（兼容旧 api 模块的调用习惯；新代码建议直接用 request/authFetch）
 */
export function getAuthHeaders(): Record<string, string> {
  const token = getStoredToken()
  return token ? { Authorization: `Bearer ${token}` } : {}
}

/** 便捷方法：GET */
export function get<T>(url: string, timeout?: number): Promise<ApiResponse<T>> {
  return request<T>(url, { method: 'GET' }, timeout)
}

/** 便捷方法：POST（自动 JSON 序列化） */
export function post<T>(url: string, body?: unknown, timeout?: number): Promise<ApiResponse<T>> {
  return request<T>(
    url,
    { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) },
    timeout
  )
}

/** 便捷方法：PUT（自动 JSON 序列化） */
export function put<T>(url: string, body?: unknown, timeout?: number): Promise<ApiResponse<T>> {
  return request<T>(
    url,
    { method: 'PUT', body: body === undefined ? undefined : JSON.stringify(body) },
    timeout
  )
}

/** 便捷方法：DELETE */
export function del<T>(url: string, timeout?: number): Promise<ApiResponse<T>> {
  return request<T>(url, { method: 'DELETE' }, timeout)
}

/** 便捷方法：上传（multipart/form-data） */
export function upload<T>(
  url: string,
  formData: FormData,
  timeout: number = 60_000
): Promise<ApiResponse<T>> {
  return request<T>(url, { method: 'POST', body: formData }, timeout)
}
