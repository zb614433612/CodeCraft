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
 * 解析"不完整文件路径"（LLM 常输出省略前缀的短路径，如 api/appearance.ts）：
 * 后端在项目内按"路径后缀"匹配真实文件，返回候选的相对路径列表（精确匹配在前，最多 50 个）
 */
export async function resolveProjectFilePath(root: string, path: string): Promise<ApiResponse<string[]>> {
  const params = new URLSearchParams()
  if (root) params.set('root', root)
  params.set('path', path)
  return request<string[]>(`/project/resolve?${params}`)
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
