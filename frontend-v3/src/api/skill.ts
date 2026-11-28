import { request } from '@/utils/http-client'

export interface SkillData {
  id?: number
  name: string
  description: string
  toolNames: string
  instructions: string
  triggerWords?: string
  confidence?: number
  usageCount?: number
  successCount?: number
  failCount?: number
  userId: number
  agentType?: string
  agentConfigId?: number
  /**
   * 以下三项是 Agent Skills 开放标准字段（与 SKILL.md 的 frontmatter 一一对应）：
   * license=许可证、compatibility=环境要求、metadata=附加元数据(JSON 字符串)。
   * 它们不影响技能在本机怎么执行，作用是让技能能无损导出成标准 SKILL.md 给别人用。
   */
  license?: string
  compatibility?: string
  metadata?: string
  createdAt?: string
  updatedAt?: string
}

/** 技能附件（scripts / references / assets 下的一个文件） */
export interface SkillAsset {
  /** 类别目录名：scripts / references / assets */
  category: string
  /** 相对技能目录的路径，如 scripts/rotate.py */
  relativePath: string
  sizeBytes: number
  /** 后端格式化好的可读大小，如 "2.3 KB" */
  sizeText: string
  /** 是否超过逐个列举的大小上限 */
  oversized: boolean
}

/** 技能附件清单（后端实时扫盘的结果，不落库） */
export interface SkillAssetListing {
  /** 技能目录绝对路径（正斜杠） */
  dir: string
  /** 是否因文件过多被截断 */
  truncated: boolean
  assets: SkillAsset[]
}

export async function listSkills(userId: number, agentConfigId?: number) {
  const params = new URLSearchParams({ userId: String(userId) })
  if (agentConfigId) params.set('agentConfigId', String(agentConfigId))
  return request<SkillData[]>(`/skills?${params}`)
}

/**
 * 创建技能
 *
 * <p>后端返回 `ApiResponse<Skill>`，`res.data` 即新建的技能实体；
 * 旧版本误写为 `{ success, data, message }`，此处已对齐后端契约。</p>
 */
export async function createSkill(data: Partial<SkillData>) {
  return request<SkillData>('/skills', {
    method: 'POST',
    body: JSON.stringify(data)
  })
}

/** 更新技能（返回更新后的技能实体） */
export async function updateSkill(id: number, data: Partial<SkillData>) {
  return request<SkillData>(`/skills/${id}`, {
    method: 'PUT',
    body: JSON.stringify(data)
  })
}

/** 删除技能（需同时提供 userId，后端校验归属） */
export async function deleteSkillApi(id: number, userId: number) {
  return request<null>(`/skills/${id}?userId=${userId}`, { method: 'DELETE' })
}

/**
 * 查看技能附件目录与文件清单。
 *
 * <p>后端每次实时扫盘、不查库——所以用户用文件管理器往目录里拖文件后，
 * 刷新一下就能看到，不需要走「上传」流程。</p>
 */
export async function getSkillAssets(id: number) {
  return request<SkillAssetListing>(`/skills/${id}/assets`)
}

/** 技能导出结果 */
export interface SkillExportResult {
  /** 最终写出的技能目录（绝对路径，正斜杠） */
  outputDir: string
  /** 复制过去的附件文件数 */
  assetCount: number
  /** 需要告知用户的降级说明（描述被截断、metadata 非法等） */
  warnings: string[]
}

/**
 * 导出技能为标准 Agent Skills 目录（`SKILL.md` + 附件子目录）。
 *
 * <p><b>slug 不是随便起的</b>：它同时是 frontmatter 的 `name` 与目录名，
 * 标准要求两者完全一致，且只允许小写字母 / 数字 / 单个连字符、≤64 字符。
 * 不合规的 slug 后端会直接 400 并说明原因。</p>
 *
 * <p>目标目录已存在时后端会拒绝（不覆盖），以免删掉用户自己放进去的文件。</p>
 */
export async function exportSkill(id: number, userId: number, slug: string, targetDir: string) {
  return request<SkillExportResult>(`/skills/${id}/export`, {
    method: 'POST',
    body: JSON.stringify({ userId, slug, targetDir })
  })
}

/** 技能导入结果 */
export interface SkillImportResult {
  /** 新技能 ID */
  skillId: number
  /** 最终落库的名字（重名时可能带 (2) 后缀） */
  name: string
  description: string
  /** 复制过去的附件数 */
  assetCount: number
  /** 被跳过的附件数（隐藏 / 超大 / 超数量上限） */
  skippedAssets: number
  /** 需要告知用户的说明 */
  warnings: string[]
}

/**
 * 从标准 Agent Skills 目录导入技能（`SKILL.md` + 附件）。
 *
 * <p><b>传绝对路径而不是文件内容</b>：前后端同机运行，后端直接读盘即可，
 * 省掉一整套上传与临时文件清理，也和导出走同一条路径模型。</p>
 *
 * <p>目录里没有 `SKILL.md`、或 frontmatter 不是合法 YAML 时，后端回 400
 * 并给出具体原因（用户换个目录或改文件就能解决）。</p>
 */
export async function importSkill(userId: number, sourceDir: string) {
  return request<SkillImportResult>('/skills/import', {
    method: 'POST',
    body: JSON.stringify({ userId, sourceDir })
  })
}
