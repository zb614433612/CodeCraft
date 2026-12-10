import type { ApiResponse } from '@/store/user'
import { authFetch as authFetchWithRedirect, getAuthHeaders, reportUnauthorizedOn401 } from '@/utils/http-client'

export interface ProjectTreeNode {
  name: string
  path: string
  directory: boolean
  children?: ProjectTreeNode[]
}

export interface DirectoryEntry {
  name: string
  path: string
  directory: boolean
}

async function request<T>(url: string, options: RequestInit = {}): Promise<ApiResponse<T>> {
  const response = await authFetchWithRedirect(`/api${url}`, {
    headers: { 'Content-Type': 'application/json', ...options.headers },
    ...options
  })
  return response.json()
}

export async function getProjectTree(root = '', depth = 4): Promise<ApiResponse<ProjectTreeNode>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  params.set('depth', String(depth))
  return request<ProjectTreeNode>(`/project/tree?${params}`)
}

export async function getDrives(): Promise<ApiResponse<DirectoryEntry[]>> {
  return request<DirectoryEntry[]>('/project/drives')
}

export async function getDirChildren(path: string, includeFiles = false): Promise<ApiResponse<DirectoryEntry[]>> {
  const params = new URLSearchParams()
  params.set('path', path)
  params.set('includeFiles', String(includeFiles))
  return request<DirectoryEntry[]>(`/project/children?${params}`)
}

export async function readProjectFile(path: string): Promise<ApiResponse<string>> {
  const params = new URLSearchParams()
  params.set('path', path)
  return request<string>(`/project/read?${params}`)
}

/**
 * 文件能不能按文本打开的判定结果（编辑器二进制守卫）。
 *
 * <p>为什么要在读取前单独问一次：按文本读接口会把整份字节按猜出来的编码转成字符串，
 * 二进制文件（xlsx / docx / 压缩包 / 可执行）转出来就是一屏乱码。先问一次就能
 * 换成「占位卡片 + 用默认程序打开」，而不是把乱码塞进编辑器。</p>
 */
export interface ProjectFileInspect {
  /** 文件是否存在 */
  exists: boolean
  /** 字节数 */
  size: number
  /** 能否按文本打开（false 时不要进编辑器） */
  textOpenable: boolean
  /** 类别：text / office / pdf / image / archive / executable / media / binary / too-large / missing */
  kind: string
  /** 不能按文本打开的原因与替代做法（可直接展示给用户；能打开时为空串） */
  hint: string
}

/** 读取前先问一次「这个文件能不能按文本打开」（二进制 / 超大文件返回 textOpenable=false） */
export async function inspectProjectFile(path: string): Promise<ApiResponse<ProjectFileInspect>> {
  const params = new URLSearchParams()
  params.set('path', path)
  return request<ProjectFileInspect>(`/project/inspect?${params}`)
}

/**
 * 解析"不完整文件路径"（LLM 常输出省略前缀的短路径，如 api/appearance.ts）：
 * 后端在项目内按"路径后缀"匹配真实文件，返回候选的相对路径列表（精确匹配在前，最多 50 个）
 */
export async function resolveProjectFilePath(root: string, path: string): Promise<ApiResponse<string[]>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  params.set('path', path)
  return request<string[]>(`/project/resolve?${params}`)
}

/* ============================ 代码符号定位（Ctrl + 左键跳转） ============================ */

/** 一条定义位置候选 */
export interface ProjectDefinition {
  /** 绝对路径（/ 分隔，可直接传给 readProjectFile / openTab） */
  path: string
  /** 相对项目根的路径（展示用） */
  relativePath: string
  /** 行号（1 起） */
  line: number
  /** class / interface / enum / record / annotation / method */
  kind: string
  /** 命中的那一行（已 trim，供预览） */
  signature: string
  /** 所属类名 / XML 文件名 */
  container: string
  /** 匹配得分：越大越可能是用户想要的目标 */
  score: number
}

/**
 * 代码符号定位（编辑器里 Ctrl / ⌘ + 左键点符号时调用）。
 *
 * 后端按文本级匹配返回候选，已按 score 降序排好（同文件 > 同目录 > 类型定义 >
 * 方法定义 > 接口实现 > Mapper XML），前端取第一条直接跳即可。
 *
 * @param line 点击所在行号（1 起，0 表示未知）。方法名跳转靠它从
 *             `receiver.method(` 反推接收者类型 —— 不传也能跳，但要退化成扫全项目，明显更慢。
 */
export async function searchProjectDefinition(
  root: string,
  file: string,
  symbol: string,
  line = 0,
  limit = 10
): Promise<ApiResponse<ProjectDefinition[]>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  if (file) params.set('file', file)
  params.set('symbol', symbol)
  if (line > 0) params.set('line', String(line))
  params.set('limit', String(limit))
  return request<ProjectDefinition[]>(`/project/definition?${params}`)
}

/**
 * 项目内可跳转符号清单（类型名 + 方法名）。
 *
 * 编辑器按住 Ctrl 时用它过滤下划线：不在清单里的词（JDK / 第三方库类型）跳不过去，不该画线。
 * 「声明处不画线」由前端按语法位置判断，不在这里按名字剔除 —— 否则会误伤别处的同名调用。
 */
export async function fetchProjectSymbols(
  root: string
): Promise<ApiResponse<{ types: string[]; methods: string[] }>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  return request<{ types: string[]; methods: string[] }>(`/project/symbols?${params}`)
}

/* ============================ 代码格式化 ============================ */

/** 后端格式化结果（目前只有 Java 走后端，其他语言由前端 Prettier 处理） */
export interface CodeFormatResult {
  /** 后端是否接管了这个文件类型 */
  supported: boolean
  /** 格式化后的全文（supported=true 且无 error 时存在） */
  content?: string
  /** 格式化前后是否有差异 */
  changed?: boolean
  /** 语法错误等「文件本身有问题」的说明 */
  error?: string
}

/**
 * 格式化 Java 源码（后端 palantir-java-format，4 空格 AOSP 风格）。
 *
 * 只做文本转换、不落盘 —— 前端拿到结果替换编辑器内容，用户可撤销、对比后再保存。
 */
export async function formatJavaCode(path: string, content: string): Promise<ApiResponse<CodeFormatResult>> {
  return request<CodeFormatResult>('/project/format', {
    method: 'POST',
    body: JSON.stringify({ path, content })
  })
}

/**
 * 按关键字搜索项目文件（文件树搜索框、聊天里路径解析失败时的兜底）。
 *
 * <p>后端忽略大小写匹配「文件名」或「相对路径」，排序为
 * 文件名全等 → 文件名前缀 → 文件名包含 → 仅路径包含；
 * 自动跳过 .git / node_modules / target 等目录，避免把构建产物刷满结果。</p>
 *
 * @param root    项目根目录（绝对路径）
 * @param keyword 关键字（空串后端直接返回空列表）
 * @param limit   返回条数上限（默认 100，后端最多 300）
 */
export async function searchProjectFiles(
  root: string,
  keyword: string,
  limit = 100
): Promise<ApiResponse<string[]>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  params.set('keyword', keyword)
  params.set('limit', String(limit))
  return request<string[]>(`/project/search?${params}`)
}

/** 全文搜索命中的一行（路径 / 行号 / 列号 / 原文） */
export interface TextMatchItem {
  path: string
  line: number
  column: number
  text: string
}

/**
 * 全项目文本搜索（全局搜索面板用）。
 *
 * <p>后端逐文件逐行匹配、忽略大小写，跳过构建产物 / 依赖目录与二进制文件，
 * 单文件超过 2MB 也会跳过 —— 否则搜一个带 jar 的仓库要几十秒。</p>
 */
export async function searchProjectText(
  root: string,
  keyword: string,
  limit = 200
): Promise<ApiResponse<TextMatchItem[]>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  params.set('keyword', keyword)
  params.set('limit', String(limit))
  return request<TextMatchItem[]>(`/project/search-text?${params}`)
}

/** 文件磁盘状态：大小 + 最后修改时间（编辑器轮询判断「是否被外部改过」） */
export interface ProjectFileStat {
  exists: boolean
  size: number
  lastModified: number
}

/**
 * 读取文件磁盘状态（只做一次 stat，不读内容）。
 */
export async function statProjectFile(path: string): Promise<ApiResponse<ProjectFileStat>> {
  const params = new URLSearchParams({ path })
  return request<ProjectFileStat>(`/project/stat?${params}`)
}

/**
 * 读取项目/本地文件原始字节并转为 blob URL（图片、PDF 等二进制预览用）
 * 说明：<img src> 无法携带鉴权头，故用 fetch 带 Authorization 拉取 blob 再转 objectURL
 * 调用方需在合适时机对返回的 URL 调用 URL.revokeObjectURL 释放
 */
export async function getProjectFileBlobUrl(path: string): Promise<string> {
  const authHeader = await getAuthHeaders()
  const res = reportUnauthorizedOn401(
    await fetch(`/api/project/raw?path=${encodeURIComponent(path)}`, { headers: authHeader })
  )
  if (!res.ok) {
    throw new Error(res.status === 404 ? '文件不存在或无法访问' : `文件加载失败（${res.status}）`)
  }
  const blob = await res.blob()
  return URL.createObjectURL(blob)
}

export async function writeProjectFile(path: string, content: string): Promise<ApiResponse<null>> {
  return request<null>('/project/write', {
    method: 'POST',
    body: JSON.stringify({ path, content })
  })
}

// ===== 文件 / 目录写操作（复制、移动、删除、重命名、新建目录） =====

/** 后端支持的动作，与 ProjectFsController 的端点一一对应 */
export type FsAction = 'copy' | 'move' | 'delete' | 'rename' | 'mkdir' | 'touch' | 'restore'

export interface FsPayload {
  /** 工作目录（安全边界）：所有路径必须落在它之内，后端会校验 */
  root: string
  /** 源路径（copy / move / delete / rename） */
  source?: string
  /** 目标目录（copy / move / mkdir 的父目录） */
  targetDir?: string
  /** 新名字（rename / mkdir） */
  newName?: string
  /** 目标已存在时是否覆盖（仅 copy） */
  overwrite?: boolean
  /** 回收站条目 id（仅 restore）：由 delete 的返回值给出 */
  trashId?: string
}

/**
 * 调用文件系统写操作。
 *
 * <p>后端对每个路径做 {@code normalize + 前缀校验}，越界（如 {@code ../../etc}）直接拒绝；
 * 同时拒绝删除 / 移动工作目录本身。前端不需要自己再算一遍边界。</p>
 */
export async function fsOperation(
  action: FsAction,
  payload: FsPayload
): Promise<ApiResponse<Record<string, string> | null>> {
  return request<Record<string, string> | null>(`/project/fs/${action}`, {
    method: 'POST',
    body: JSON.stringify(payload)
  })
}

// ===== 编译/运行/停止 =====

export interface BuildResult {
  success: boolean
  output: string
  exitCode: number
  duration: number
}

export interface RunResult {
  success: boolean
  message: string
  pid?: number
}

export interface StopResult {
  success: boolean
  message: string
}

export interface StatusResult {
  running: boolean
  pid?: number
  elapsed: number
}

export interface OutputResult {
  success: boolean
  lines: string[]
  running: boolean
}

async function authFetch(url: string, options: RequestInit = {}): Promise<any> {
  const response = await authFetchWithRedirect(`/api${url}`, {
    headers: { 'Content-Type': 'application/json', ...options.headers },
    ...options
  })
  return response.json()
}

/** 编译项目 */
export async function buildProject(projectRoot: string): Promise<BuildResult> {
  return authFetch('/project/build', {
    method: 'POST',
    body: JSON.stringify({ projectRoot })
  })
}

/** 运行项目（后台进程） */
export async function runProject(projectRoot: string): Promise<RunResult> {
  return authFetch('/project/run', {
    method: 'POST',
    body: JSON.stringify({ projectRoot })
  })
}

/** 停止运行中的项目 */
export async function stopProject(): Promise<StopResult> {
  return authFetch('/project/stop', {
    method: 'POST'
  })
}

/** 获取运行状态 */
export async function getRunStatus(): Promise<StatusResult> {
  return authFetch('/project/run/status')
}

export interface ExecResult {
  success: boolean
  output: string
  exitCode: number
  timedOut: boolean
}

/**
 * 执行自定义命令（终端用）
 *
 * <p><b>timeout 单位是毫秒</b>（后端 `ProjectBuildController.exec` 原样透传给 service 的超时判断），
 * 不传时默认 30s。曾误传 `60` 导致命令 60ms 就被判超时（返回 timedOut=true / exitCode=1 / 空输出），
 * 排查时极易误判成「命令不支持」。</p>
 */
export async function execCommand(command: string, workingDirectory?: string, timeout?: number): Promise<ExecResult> {
  return authFetch('/project/exec', {
    method: 'POST',
    body: JSON.stringify({ command, workingDirectory, timeout })
  })
}

/** 获取控制台输出 */
export async function getRunOutput(tail?: number): Promise<OutputResult> {
  const params = tail !== undefined ? `?tail=${tail}` : ''
  return authFetch(`/project/run/output${params}`)
}
