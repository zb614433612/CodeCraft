/**
 * 终端会话池（xterm + PTY 的生命周期与视图解耦）
 * ============================================================================
 * <h3>为什么需要这一层</h3>
 * 原来 TerminalPanel 自己持有 xterm 与 PTY 会话，组件一卸载就 dispose + kill：
 *   · 对话视角切到别的抽屉 tab、或收起抽屉 → 正在跑的 shell 被直接干掉；
 *   · 工作区里切走终端标签 → 同上；
 *   · 而且组件实例本身就是会话，所以全局只可能存在一个终端。
 *
 * 这一层把「会话」从「视图」里剥出来：
 *   · 会话 = Terminal 实例 + 承载它的 host 元素 + PTY 进程，存活在模块级的池子里；
 *   · 视图（TerminalPanel）只负责把 host 挂进自己的容器、把尺寸同步出去；
 *   · 视图卸载 = 把 host 从 DOM 摘下（detach），xterm 与 PTY 原样保留，输出继续写入；
 *   · 只有显式「关闭终端」才 dispose + kill。
 *
 * <h3>为什么保活的是 xterm 实例，而不是把输出存成文本重放</h3>
 * 重放需要把所有 PTY 输出再存一份（长跑命令能到几十 MB），而且重放时 ANSI 状态
 * （颜色、光标位置、清屏、覆盖写）无法还原，看起来就像换了一个终端。
 * xterm 自己就带 4000 行 scrollback，保活实例最省也最准。
 *
 * <h3>三个位置各自一组会话（scope）</h3>
 * drawer（对话视角右侧抽屉）/ ide（代码视角底部）/ workspace（工作区里的终端标签）。
 * 不共享的原因是三处都各不相同：
 *   · 一个 host 元素同一时刻只能挂在一个父节点下，两处同时渲染同一会话会互相抢 DOM；
 *   · 三处的宽度、关闭入口、是否随布局隐藏都不一样，混在一起状态会互相干扰。
 *
 * <h3>PTY 与简易模式</h3>
 * Electron 桌面端走主进程 node-pty（真终端：vim / top / ssh / Ctrl+C / Tab 补全）；
 * 浏览器环境没有 preload，降级成「输入行 + 后端 /project/exec」的行编辑器。
 * 两种模式的状态都挂在会话上，所以切走再切回来不会丢。
 */
import { computed, ref, shallowRef } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { execCommand } from '../api/project'
import { useSettingsStore } from '../store/settings'
import { resolveBase } from '../utils/themes'

/** 会话归属：三处终端界面各自一组，互不串台（原因见文件头） */
export type TerminalScope = 'drawer' | 'ide' | 'workspace'

export interface TerminalSession {
  id: string
  scope: TerminalScope
  /** 标签栏上显示的名字 */
  title: string
  /** 创建时的工作目录；PTY 模式下真实 cwd 由 shell 自己维护，这里只用于简易模式与欢迎语 */
  cwd: string
  /** 当前 Agent 的工作目录：简易模式里 cd / cd ~ 回到它（cwd 会被 cd 改走，所以两者分开存） */
  root: string
  term: Terminal
  fitAddon: FitAddon
  /** 承载 xterm DOM 的宿主节点：保活的关键，组件卸载时只把它摘下来，不销毁 */
  host: HTMLDivElement
  /** xterm 是否已经 open 过（open 只能成功做一次） */
  opened: boolean
  /** host 当前是否真的挂在页面上（决定 fit 有没有意义） */
  attached: boolean
  ptySessionId: string
  ptyMode: boolean
  /** shell 自己 exit 之后置 true：下一次按键用于重连（避免重复注册监听器） */
  ptyExited: boolean
  /** 简易模式：当前输入行 */
  buffer: string
  /** 简易模式：命令执行中（屏蔽键盘，避免输出与输入交错） */
  executing: boolean
  /**
   * 简易模式：命令历史游标（-1 = 不在浏览中）。
   *
   * <p>必须跟着会话走，不能用模块级变量：两个终端同时在开时，
   * 在 A 里翻过历史再切到 B 按↑，就会直接读到 A 留下的游标位置，
   * 表现为「B 一按上键跳到了历史第一条」。</p>
   */
  historyIndex: number
  /** 简易模式：开始浏览历史前暂存的当前输入（游标到底时恢复它） */
  savedInput: string
  createdAt: number
  /** 取消 pty 监听的句柄 */
  offPtyData?: () => void
  offPtyExit?: () => void
  /**
   * 待切换的工作目录（2026-12-08）。
   *
   * <p>工作目录变化时不立刻 kill 正在跑的 shell —— 那会让「只有标签栏的 × 才结束会话」
   * 这条约束出现旁路（切个会话就把用户的构建杀掉）。改为只记在这里，
   * 等 shell 自然退出（exit / 命令跑完退出）后用新目录重开。</p>
   */
  pendingCwd?: string
  /** 正在启动 PTY：await 期间目录又变了要排队，不能并发起两个 shell */
  ptyStarting: boolean
}

/* ============================ 主题 ============================ */

const DARK_THEME = {
  background: '#14131B',
  foreground: '#D7D4E6',
  cursor: '#A99BFF',
  selectionBackground: '#3B3556',
  black: '#14131B',
  red: '#FCA5A5',
  green: '#6EE7B7',
  yellow: '#FCD34D',
  blue: '#93C5FD',
  magenta: '#C4B5FD',
  cyan: '#67E8F9',
  white: '#D7D4E6',
  brightBlack: '#6B6880',
  brightRed: '#FCA5A5',
  brightGreen: '#6EE7B7',
  brightYellow: '#FDE68A',
  brightBlue: '#BFDBFE',
  brightMagenta: '#DDD6FE',
  brightCyan: '#A5F3FC',
  brightWhite: '#FFFFFF'
}

const LIGHT_THEME = {
  background: '#FAFAFB',
  foreground: '#2A2833',
  cursor: '#6D5BD0',
  selectionBackground: '#DCD5F5',
  black: '#2A2833',
  red: '#C0392B',
  green: '#1E8449',
  yellow: '#B7791F',
  blue: '#1F5FBF',
  magenta: '#7D3C98',
  cyan: '#0E7490',
  white: '#FAFAFB',
  brightBlack: '#8A8798',
  brightRed: '#E74C3C',
  brightGreen: '#27AE60',
  brightYellow: '#D4AC0D',
  brightBlue: '#3B82F6',
  brightMagenta: '#9B59B6',
  brightCyan: '#22B8CF',
  brightWhite: '#111111'
}

/** 系统暗色偏好（模块级只订阅一次，多个终端共用） */
const prefersDark = ref(window.matchMedia('(prefers-color-scheme: dark)').matches)
window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', event => {
  prefersDark.value = event.matches
})

/**
 * 设置 store 惰性获取：模块被 import 时 pinia 可能还没装好，
 * 顶层直接 useSettingsStore() 会抛「no active pinia」。
 */
let settingsCache: ReturnType<typeof useSettingsStore> | null = null
function settings() {
  if (!settingsCache) settingsCache = useSettingsStore()
  return settingsCache
}

/**
 * 当前解析后的终端明暗基底（auto 交给系统偏好；皮肤取自带基底），组件侧 watch 它来实时换色。
 * xterm 只有亮 / 暗两套色板，所以这里只解析明暗、不区分皮肤（解析统一走 utils/themes）。
 */
export const terminalTheme = computed<'light' | 'dark'>(() =>
  resolveBase(settings().getTheme(), prefersDark.value)
)

/* ============================ PTY 桥接 ============================ */

interface ElectronPtyApi {
  isAvailable: () => Promise<{ available: boolean; error?: string; defaultShell?: string }>
  create: (options: { cwd?: string; cols?: number; rows?: number; shell?: string }) => Promise<{
    sessionId: string
    pid: number
    shell: string
    cwd: string
  }>
  write: (sessionId: string, data: string) => Promise<boolean>
  resize: (sessionId: string, cols: number, rows: number) => Promise<boolean>
  kill: (sessionId: string) => Promise<boolean>
  onData: (callback: (payload: { sessionId: string; data: string }) => void) => () => void
  onExit: (callback: (payload: { sessionId: string; exitCode: number; signal?: number }) => void) => () => void
}

const ptyApi: ElectronPtyApi | undefined = (window as any).electronAPI?.pty

/* ============================ 会话池 ============================ */

/**
 * 会话列表。
 *
 * <p>用 shallowRef：数组本身要响应式（tab 栏据此增删），但元素里的 Terminal / DOM
 * 绝不能被 Vue 深度代理 —— 代理 xterm 实例会让它内部大量属性读写穿过 Proxy，
 * 渲染直接卡死。</p>
 */
const sessions = shallowRef<TerminalSession[]>([])

/** 每个位置当前激活的会话 id */
const activeByScope = ref<Record<TerminalScope, string>>({ drawer: '', ide: '', workspace: '' })

/** id 自增序号：同一毫秒内连开多个也不会撞 */
let seq = 0

export function sessionsOf(scope: TerminalScope): TerminalSession[] {
  return sessions.value.filter(item => item.scope === scope)
}

export function getSession(id: string): TerminalSession | undefined {
  return sessions.value.find(item => item.id === id)
}

export function activeOf(scope: TerminalScope): string {
  return activeByScope.value[scope]
}

export function activate(id: string) {
  const session = getSession(id)
  if (!session) return
  activeByScope.value = { ...activeByScope.value, [session.scope]: id }
}

export function setActive(scope: TerminalScope, id: string) {
  activeByScope.value = { ...activeByScope.value, [scope]: id }
}

/* ============================ 命令历史 ============================ */

const HISTORY_KEY = 'codecraft.terminal.history'
const HISTORY_MAX = 300
/** 命令历史跨终端共享：用户敲过的命令对所有终端都有参考价值，分开记反而找不到 */
let history: string[] = loadHistory()

function loadHistory(): string[] {
  try {
    const raw = localStorage.getItem(HISTORY_KEY)
    if (!raw) return []
    const parsed = JSON.parse(raw)
    return Array.isArray(parsed)
      ? parsed.filter((item): item is string => typeof item === 'string').slice(-HISTORY_MAX)
      : []
  } catch {
    return []
  }
}

function saveHistory() {
  try {
    localStorage.setItem(HISTORY_KEY, JSON.stringify(history.slice(-HISTORY_MAX)))
  } catch {
    /* 隐私模式写入失败可忽略 */
  }
}

function pushHistory(session: TerminalSession, command: string) {
  if (!command) return
  if (history[history.length - 1] !== command) history.push(command)
  if (history.length > HISTORY_MAX) history.shift()
  saveHistory()
  session.historyIndex = -1
  session.savedInput = ''
}

/* ============================ 创建会话 ============================ */

/**
 * 取得（不存在则创建）一个会话。
 *
 * @param scope 归属位置
 * @param root  新建时的默认工作目录
 * @param opts.id 指定 id：工作区标签用它把「标签」与「会话」绑定成同一个标识，
 *                刷新页面后标签恢复时又按同一个 id 重建会话
 */
export function acquire(
  scope: TerminalScope,
  root: string,
  opts: { id?: string; title?: string } = {}
): TerminalSession {
  const id = opts.id || `term-${Date.now().toString(36)}-${seq++}`
  const exist = getSession(id)
  if (exist) return exist

  const term = new Terminal({
    cursorBlink: true,
    fontSize: 12,
    fontFamily: "'JetBrains Mono','SF Mono','Consolas','Fira Code',monospace",
    lineHeight: 1.4,
    scrollback: 4000,
    convertEol: false,
    theme: terminalTheme.value === 'dark' ? DARK_THEME : LIGHT_THEME
  })
  const fitAddon = new FitAddon()
  term.loadAddon(fitAddon)

  // host 由会话自己持有：它在哪、什么时候从 DOM 摘下，都由 attach / detach 决定，
  // 与组件生命周期无关。宽高 100% 是内联的 —— 这节点是运行时创建的，
  // 组件的 scoped 样式够不到它。
  const host = document.createElement('div')
  host.style.width = '100%'
  host.style.height = '100%'

  const session: TerminalSession = {
    id,
    scope,
    title: opts.title || nextTitle(scope),
    cwd: root,
    root,
    term,
    fitAddon,
    host,
    opened: false,
    attached: false,
    ptySessionId: '',
    ptyMode: false,
    ptyExited: false,
    ptyStarting: false,
    buffer: '',
    executing: false,
    historyIndex: -1,
    savedInput: '',
    createdAt: Date.now()
  }

  // 键盘输入绑在会话上（不是绑在组件上）：视图重建不会重复注册，也不会丢输入
  term.onData(data => handleInput(session, data))

  sessions.value = [...sessions.value, session]
  activeByScope.value = { ...activeByScope.value, [scope]: id }

  printBanner(session)
  void startPty(session).then(ok => {
    if (ok) return
    term.writeln('\x1b[2m简易模式：输入命令后回车执行（↑↓ 翻历史，Ctrl+L 清屏，cd 可切目录）\x1b[0m')
    writePrompt(session, false)
  })

  return session
}

/**
 * 默认标题：取同位置已有标题里的最大编号 +1。
 *
 * <p>不用「当前数量 +1」：关掉中间的终端后数量会回退，新建的会和现存的撞名，
 * 用户在标签栏上就分不清哪个是哪个了。</p>
 */
function nextTitle(scope: TerminalScope): string {
  let max = 0
  for (const item of sessionsOf(scope)) {
    const matched = item.title.match(/(\d+)/)
    if (matched) max = Math.max(max, Number(matched[1]))
  }
  return `终端 ${max + 1}`
}

function printBanner(session: TerminalSession) {
  const { term } = session
  term.writeln('\x1b[38;5;141mCodeCraft Terminal\x1b[0m')
  if (session.cwd) {
    term.writeln(`\x1b[2m工作目录：${session.cwd}\x1b[0m`)
  } else {
    term.writeln('\x1b[33m当前智能体没有设置工作目录，可用 cd 切换后再执行命令\x1b[0m')
  }
}

/**
 * 启动真 PTY 会话。
 * @returns true = 已进入真终端模式；false = 降级到简易模式（浏览器环境或 node-pty 不可用）
 */
async function startPty(session: TerminalSession): Promise<boolean> {
  if (!ptyApi?.isAvailable) return false
  /*
    启动标记（2026-12-08）：目录变化要等这次启动落定再排，
    否则两次 root 变化会并发起两个 shell，前一个的 ptySessionId 被覆盖后永远杀不掉。
   */
  session.ptyStarting = true
  try {
    const info = await ptyApi.isAvailable()
    if (!info?.available) {
      session.term.writeln(
        `\x1b[33m[真终端不可用：${info?.error || '未知原因'}，已降级为简易模式（不支持交互式程序）]\x1b[0m`
      )
      return false
    }
    // spawn 前一刻合并待切换目录：cwd 在 spawn 时固定，晚到的变更只能等下次
    if (session.pendingCwd !== undefined) {
      session.cwd = session.pendingCwd
      session.root = session.pendingCwd
      session.pendingCwd = undefined
    }
    const created = await ptyApi.create({
      cwd: session.cwd || undefined,
      cols: session.term.cols || 80,
      rows: session.term.rows || 24
    })
    session.ptySessionId = created.sessionId
    session.ptyMode = true
    session.ptyExited = false

    // 输出直接写进 xterm：shell 已经处理好提示符 / 着色 / 换行，前端不再自行拼接
    session.offPtyData = ptyApi.onData(payload => {
      if (!payload || payload.sessionId !== session.ptySessionId) return
      session.term.write(payload.data)
    })

    // 退出只标记状态，等下一次按键重连（在这里再注册 onData 会导致监听器叠加）
    session.offPtyExit = ptyApi.onExit(payload => {
      if (!payload || payload.sessionId !== session.ptySessionId) return
      session.ptySessionId = ''
      session.ptyMode = false
      session.ptyExited = true
      session.offPtyData?.()
      session.offPtyData = undefined
      session.offPtyExit?.()
      session.offPtyExit = undefined
      /*
        有挂起的目录切换（2026-12-08）：shell 是自然退出的，此时用新目录重开是安全的
        —— 不是被我们中途杀的，符合「只有标签栏的 × 才结束会话」。
       */
      if (session.pendingCwd !== undefined) {
        const next = session.pendingCwd
        session.pendingCwd = undefined
        session.cwd = next
        session.root = next
        session.term.write(`\r\n\x1b[2m[正在以新目录 ${next || '（未设置）'} 重新打开终端]\x1b[0m\r\n`)
        void startPty(session)
        return
      }
      session.term.write(
        `\r\n\x1b[33m[会话已结束 exitCode=${payload.exitCode}；按任意键重新连接]\x1b[0m\r\n`
      )
    })

    // 真终端不打印自绘提示符：shell 会输出自己的
    return true
  } catch (error: any) {
    session.term.writeln(
      `\x1b[33m[真终端启动失败：${error?.message || '未知错误'}，已降级为简易模式]\x1b[0m`
    )
    return false
  } finally {
    session.ptyStarting = false
  }
}

/* ============================ 简易模式：行编辑 ============================ */

/** 提示符：把反斜杠统一成正斜杠，视觉上更像 Unix 终端 */
function promptText(session: TerminalSession): string {
  const dir = (session.cwd || '.').replace(/\\/g, '/')
  return `${dir} $ `
}

function writePrompt(session: TerminalSession, withNewline = true) {
  if (withNewline) session.term.write('\r\n')
  session.term.write(`\x1b[38;5;141m${promptText(session)}\x1b[0m`)
  session.buffer = ''
}

/** 重绘当前输入行（先回到行首、清掉整行，再写提示符 + 缓冲） */
function redraw(session: TerminalSession) {
  session.term.write(`\r\x1b[0K\x1b[38;5;141m${promptText(session)}\x1b[0m${session.buffer}`)
}

/** 后端输出转成 xterm 可渲染的行尾（\n → \r\n） */
function toTerminalText(text: string): string {
  return text.replace(/\r\n/g, '\n').replace(/\r/g, '\n').replace(/\n/g, '\r\n')
}

function joinPath(base: string, target: string): string {
  const normalizedBase = base.replace(/\\/g, '/').replace(/\/+$/, '')
  const normalizedTarget = target.replace(/\\/g, '/').replace(/^\/+/, '').replace(/\/+$/, '')
  return `${normalizedBase}/${normalizedTarget}`
}

function changeDir(session: TerminalSession, target: string) {
  const current = (session.cwd || '').replace(/\\/g, '/')
  const arg = target.trim()

  if (!arg || arg === '~') {
    session.cwd = session.root
    return
  }
  if (arg === '.') return
  if (arg === '..') {
    const trimmed = current.replace(/\/+$/, '')
    // 保留 Windows 盘符根（C:/）与 Unix 根（/）
    const parent = trimmed.replace(/\/[^/]+$/, '')
    session.cwd = parent || trimmed
    return
  }
  // 绝对路径：C:/xxx、C:\xxx、/xxx、\\server\share
  if (/^[a-zA-Z]:/.test(arg) || arg.startsWith('/') || arg.startsWith('\\\\')) {
    session.cwd = arg.replace(/\\/g, '/').replace(/\/+$/, '')
    return
  }
  session.cwd = joinPath(current, arg)
}

async function runCommand(session: TerminalSession, command: string) {
  const lower = command.toLowerCase()
  if (lower === 'clear' || lower === 'cls') {
    session.term.clear()
    writePrompt(session, false)
    return
  }
  if (lower === 'cd' || lower.startsWith('cd ')) {
    changeDir(session, command.slice(2))
    writePrompt(session)
    return
  }

  const workDir = session.cwd
  if (!workDir) {
    session.term.write('\r\n\x1b[33m[未设置工作目录] 先在智能体里配置工作目录，或在终端执行 cd 切换\x1b[0m')
    writePrompt(session)
    return
  }

  session.executing = true
  try {
    // 不传 timeout：后端默认 30s；超时单位是毫秒，误传小数会被立刻判超时
    const res = await execCommand(command, workDir)
    const output = (res.output || '').replace(/\s+$/, '')
    if (output) session.term.write('\r\n' + toTerminalText(output))
    if (res.timedOut) {
      session.term.write('\r\n\x1b[33m[命令超时（默认 30 秒）已被终止]\x1b[0m')
    } else if (!res.success && !output) {
      session.term.write(`\r\n\x1b[33m[命令执行失败，退出码 ${res.exitCode}]\x1b[0m`)
    } else if (!res.success) {
      session.term.write(`\r\n\x1b[33m[退出码 ${res.exitCode}]\x1b[0m`)
    }
  } catch (error) {
    const message = error instanceof Error ? error.message : '命令执行失败'
    session.term.write(`\r\n\x1b[31m[错误] ${message}\x1b[0m`)
  } finally {
    session.executing = false
    writePrompt(session)
  }
}

function submit(session: TerminalSession) {
  const command = session.buffer.trim()
  session.buffer = ''
  session.term.write('\r\n')
  if (!command) {
    writePrompt(session, false)
    return
  }
  pushHistory(session, command)
  void runCommand(session, command)
}

function historyPrev(session: TerminalSession) {
  if (!history.length) return
  if (session.historyIndex === -1) {
    session.savedInput = session.buffer
    session.historyIndex = history.length - 1
  } else if (session.historyIndex > 0) {
    session.historyIndex -= 1
  }
  session.buffer = history[session.historyIndex] ?? ''
  redraw(session)
}

function historyNext(session: TerminalSession) {
  if (session.historyIndex === -1) return
  if (session.historyIndex < history.length - 1) {
    session.historyIndex += 1
    session.buffer = history[session.historyIndex] ?? ''
  } else {
    session.historyIndex = -1
    session.buffer = session.savedInput
    session.savedInput = ''
  }
  redraw(session)
}

/* ============================ 键盘输入分发 ============================ */

function handleInput(session: TerminalSession, data: string) {
  // 会话刚结束：任意键重连真 PTY
  if (session.ptyExited) {
    session.ptyExited = false
    void startPty(session)
    return
  }
  // 真终端：所有按键（含 Ctrl+C / Tab / 方向键 / 输入法合成）原样转发给 shell
  if (session.ptyMode) {
    if (session.ptySessionId) void ptyApi?.write(session.ptySessionId, data)
    return
  }

  if (session.executing) return

  if (data === '\r') {
    submit(session)
    return
  }
  if (data === '\x7f') {
    if (session.buffer.length) {
      session.buffer = session.buffer.slice(0, -1)
      redraw(session)
    }
    return
  }
  if (data === '\x03') {
    // Ctrl+C：丢弃当前输入行
    session.term.write('^C')
    writePrompt(session)
    return
  }
  if (data === '\x0c') {
    // Ctrl+L：清屏并重画提示符
    session.term.clear()
    writePrompt(session, false)
    return
  }
  if (data === '\x1b[A') {
    historyPrev(session)
    return
  }
  if (data === '\x1b[B') {
    historyNext(session)
    return
  }
  if (data === '\x1b[C' || data === '\x1b[D') return

  // 普通字符 / 输入法合成结果 / 粘贴：过滤控制字符与换行
  const text = data.replace(/[\x00-\x1f\x7f]/g, '')
  if (!text) return
  session.buffer += text
  redraw(session)
}

/* ============================ 挂载 / 卸载 / 尺寸 ============================ */

/**
 * 把会话挂到容器上。
 *
 * <p>幂等：容器已经是对的就只做 fit。首次调用才真正 term.open —— xterm 在
 * 0 尺寸容器里 open 会把行列算成 1×1，所以调用方要保证容器此刻是可见的。</p>
 */
export function attach(session: TerminalSession, container: HTMLElement) {
  if (!container) return
  if (session.host.parentElement !== container) container.appendChild(session.host)
  if (!session.opened) {
    try {
      session.term.open(session.host)
      session.opened = true
    } catch {
      return
    }
  }
  session.attached = true
  // 刚插入 DOM 时布局还没算出来，等一帧再 fit
  requestAnimationFrame(() => fit(session))
}

/** 视图卸载：只把 host 从 DOM 摘下，会话与 PTY 原样保留 */
export function detach(session: TerminalSession) {
  session.attached = false
  session.host.remove()
}

/** 尺寸同步：xterm 算出的行列数必须回写给 PTY，否则长命令换行错位、vim/top 界面错乱 */
export function fit(session: TerminalSession) {
  if (!session.opened || !session.attached) return
  try {
    session.fitAddon.fit()
  } catch {
    return
  }
  if (session.ptyMode && session.ptySessionId) {
    void ptyApi?.resize(session.ptySessionId, session.term.cols, session.term.rows)
  }
}

export function focusSession(session: TerminalSession) {
  session.term.focus()
}

/** 主题切换实时生效 */
export function applyTheme(session: TerminalSession) {
  session.term.options.theme = terminalTheme.value === 'dark' ? DARK_THEME : LIGHT_THEME
}

/**
 * 智能体工作目录变化：记录新目录，**不 kill 正在跑的 shell**。
 *
 * <p>真终端的 cwd 在 spawn 时就固定了，要让提示符跟到新目录只能重开 shell。
 * 但「重开」不等于「中途 kill」—— 那会让切换会话直接杀掉用户正在跑的构建，
 * 与「只有标签栏的 × 才结束会话」的约束冲突。所以分三种情况：</p>
 * <list>
 *   <li>有活着的 shell（或正在启动）：只记待切换目录并提示，等用户 exit 后自动重开；</li>
 *   <li>shell 已退出（按键重连态）：更新目录，下一次按键即在新目录重开；</li>
 *   <li>简易模式：直接更新目录并重绘提示符（简易模式没有固定 cwd 的问题）。</li>
 * </list>
 */
export function restartForRoot(session: TerminalSession, root: string) {
  const next = root || ''
  if (next === (session.root || '')) return

  // ① 有活着的 shell 或正在启动：不 kill，只排队
  if (session.ptySessionId || session.ptyStarting) {
    session.pendingCwd = next
    session.term.write(
      `\r\n\x1b[2m[工作目录已变更为 ${next || '（未设置）'}：当前 shell 仍在原目录运行，`
      + '退出（exit）后自动在新目录重开]\x1b[0m\r\n'
    )
    return
  }

  session.cwd = next
  session.root = next
  session.pendingCwd = undefined

  // ② shell 已退出但还留着真终端标记：下一次按键走重连分支，按新目录打开
  if (session.ptyMode) {
    session.ptyMode = false
    session.ptyExited = true
    session.term.clear()
    session.term.writeln('\x1b[38;5;141mCodeCraft Terminal\x1b[0m — 工作目录已切换')
    session.term.writeln(`\x1b[2m${next || '（未设置）'}\x1b[0m`)
    session.term.writeln('\x1b[2m（按任意键在新目录重新打开终端）\x1b[0m')
    return
  }

  // ③ 简易模式：没有固定 cwd，直接换目录重绘
  session.term.clear()
  session.term.writeln('\x1b[38;5;141mCodeCraft Terminal\x1b[0m — 工作目录已切换')
  session.term.writeln(`\x1b[2m${next || '（未设置）'}\x1b[0m`)
  writePrompt(session, false)
}

/* ============================ 关闭 ============================ */

/** 关闭单个会话：dispose xterm + kill PTY + 从池子里移除 */
export function close(id: string) {
  const session = getSession(id)
  if (!session) return

  session.offPtyData?.()
  session.offPtyData = undefined
  session.offPtyExit?.()
  session.offPtyExit = undefined
  if (session.ptySessionId) {
    void ptyApi?.kill(session.ptySessionId)
    session.ptySessionId = ''
  }
  session.term.dispose()
  session.host.remove()

  sessions.value = sessions.value.filter(item => item.id !== id)

  if (activeByScope.value[session.scope] === id) {
    const rest = sessionsOf(session.scope)
    activeByScope.value = {
      ...activeByScope.value,
      [session.scope]: rest.length ? rest[rest.length - 1].id : ''
    }
  }
}

/** 关闭某个位置的全部会话（代码视角的「关闭终端」按钮、工作区清空） */
export function closeScope(scope: TerminalScope) {
  for (const session of sessionsOf(scope)) close(session.id)
}
