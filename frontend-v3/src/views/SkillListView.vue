<!--
  技能管理页（v2）
  ----------------------------------------------------------------------------
  布局：页面头（图标 + 标题 + 新建按钮）→ 统计行（内联）→ 工具栏（搜索/筛选/作用域）→ 技能行列表
  与旧版的差异：
    1) 背景纯色，技能行只保留 1px 描边（hover 只变描边）；
    2) 旧版「统计卡 + 工具栏卡 + 内容卡」三层卡片 → 收敛为「页面头 + 一行统计 + 工具栏 + 列表」；
    3) 置信度用细进度条 + 百分比，低于 0.1（后端不再注入）时进度条置灰；
    4) 操作按钮 hover 才出现，列表首屏更干净；
    5) 新增「已激活 / 已隐藏」筛选与作用域筛选，技能变多后仍可用。
  数据接缝：
    props.skills    -> GET /skills?userId=（后端按 userId 隔离，userId 为必填）
    emit('save')    -> POST /skills（新建）或 PUT /skills/{id}（编辑），已带上 id 便于区分
    emit('delete')  -> DELETE /skills/{id}?userId=（后端校验归属）
    agents / toolGroups -> 传入抽屉（Agent 列表与工具注册表）
-->
<template>
  <div class="cc-page-scroll">
    <div class="cc-page-inner">
      <!-- 页面头 -->
      <div class="cc-page-head">
        <div class="cc-page-head__icon">
          <svg class="cc-i"><use href="#i-skill" /></svg>
        </div>
        <div>
          <h1 class="cc-page-head__title">技能管理</h1>
          <p class="cc-page-head__sub">管理编码助手的技能库：触发词、指令与工具组合</p>
        </div>
        <div class="cc-page-head__actions">
          <button class="cc-btn" @click="onSkillImport">
            <svg class="cc-i cc-i--sm"><use href="#i-cloud-down" /></svg>导入
          </button>
          <button class="cc-btn cc-btn--primary" @click="openCreate">
            <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>新建技能
          </button>
        </div>
      </div>

      <!-- 请求反馈：加载中 / 失败（后端未启通时避免只剩空列表让人误解） -->
      <div v-if="loading" class="cc-stats-inline" style="margin-bottom: var(--sp-4); color: var(--text-3)">
        <span>正在从后端加载技能…</span>
      </div>
      <div
        v-else-if="error"
        style="
          margin-bottom: var(--sp-4);
          padding: var(--sp-2) var(--sp-3);
          border: 1px solid var(--danger);
          background: var(--danger-lt);
          color: var(--danger);
          border-radius: var(--r-sm);
          font-size: var(--fs-sm);
          line-height: 1.5;
        "
      >
        加载失败：{{ error }}
      </div>

      <!-- 统计（内联一行） -->
      <div class="cc-stats-inline" style="margin-bottom: var(--sp-4)">
        <span><b>{{ skillRows.length }}</b> 个技能</span><span class="cc-dot" />
        <span><b>{{ activeCount }}</b> 个已激活</span><span class="cc-dot" />
        <span>平均置信度 <b>{{ avgConfidence }}%</b></span><span class="cc-dot" />
        <span>累计使用 <b>{{ totalUsage }}</b> 次</span>
      </div>

      <!-- 工具栏 -->
      <div class="cc-toolbar">
        <label class="cc-search">
          <svg class="cc-i cc-i--sm"><use href="#i-search" /></svg>
          <input v-model="keyword" placeholder="搜索技能名称、描述或触发词" />
        </label>

        <div class="cc-seg">
          <button
            v-for="opt in filterOptions"
            :key="opt.value"
            :class="{ 'is-active': filter === opt.value }"
            @click="filter = opt.value"
          >
            {{ opt.label }}
          </button>
        </div>

        <select v-model="agentFilter" class="cc-select" style="width: 160px; height: 34px">
          <option :value="null">全部作用域</option>
          <option :value="0">全局</option>
          <option v-for="a in agents" :key="a.id" :value="a.id">{{ a.name }}</option>
        </select>

        <div style="margin-left: auto; font-size: var(--fs-sm); color: var(--text-3)">
          共 <b style="color: var(--text-1)">{{ filteredSkills.length }}</b> 条
        </div>
      </div>

      <!-- 技能列表 -->
      <div v-if="filteredSkills.length" class="cc-skill-list">
        <SkillRow
          v-for="skill in filteredSkills"
          :key="skill.id"
          :skill="skill"
          @edit="openEdit"
          @delete="(skill) => remove(skill.id)"
          @assets="openAssets"
          @export="onSkillExport"
        />
      </div>

      <!-- 空状态 -->
      <div v-else-if="!loading && !error" class="cc-agent-empty">
        <span class="cc-agent-empty__icon">
          <svg class="cc-i cc-i--lg"><use href="#i-skill" /></svg>
        </span>
        <span>{{ keyword || filter !== 'all' ? '没有匹配的技能' : '还没有技能' }}</span>
        <button
          v-if="!keyword && filter === 'all'"
          class="cc-btn cc-btn--primary"
          style="margin-top: var(--sp-2)"
          @click="openCreate"
        >
          <svg class="cc-i cc-i--sm"><use href="#i-plus" /></svg>立即创建
        </button>
      </div>
    </div>

    <!-- 遮罩 + 抽屉 -->
    <div v-if="drawerOpen" class="cc-mask is-open" @click="drawerOpen = false" />
    <SkillEditDrawer
      v-model:open="drawerOpen"
      :skill="editingSkill"
      :agents="agents"
      :tool-groups="toolGroups"
      @save="save({ ...$event, id: editingSkill?.id })"
    />

    <!-- 附件资源抽屉：显示技能目录与 scripts/references/assets 下的文件 -->
    <div v-if="assetsOpen" class="cc-mask is-open" @click="assetsOpen = false" />
    <SkillAssetsDrawer v-model:open="assetsOpen" :skill="assetsSkill" />

    <!-- 导入 / 导出共用的目录选择器（2026-12-05 从 App.vue 下沉：各使用方自挂实例） -->
    <DirectoryPicker v-model:open="skillPickerOpen" :title="skillPickerTitle" @pick="onPickSkillDir" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import SkillRow, { type SkillItem } from '../components/SkillRow.vue'
import SkillEditDrawer from '../components/SkillEditDrawer.vue'
import SkillAssetsDrawer from '../components/SkillAssetsDrawer.vue'
import DirectoryPicker from '../components/DirectoryPicker.vue'
/* 2026-12-05 容器化：列表/加载/保存/删除下沉到页面 composable */
import { useSkillsPage } from '../composables/useSkillsPage'
import { exportSkill, importSkill } from '../api/skill'
import { prompt } from '../utils/prompt'
import { toast } from '../utils/toast'
import { readErrorMessage } from '../utils/api-error'

type FilterValue = 'all' | 'active' | 'hidden'

const props = withDefaults(
  defineProps<{
    /** Agent 列表（用于作用域筛选与抽屉下拉） */
    agents?: Array<{ id: number; name: string }>
    /** 工具注册表（按分类） */
    toolGroups?: Array<{ label: string; tools: Array<{ name: string; description?: string; risk?: boolean }> }>
    /** 按需加载 Agent 列表（全局状态由 App.vue 持有，页面只负责触发） */
    loadAgents?: () => void
    /** 当前用户 id（全局身份，技能接口必填；App.vue 持有） */
    userId?: number | null
  }>(),
  {
    agents: () => [],
    toolGroups: () => [],
    loadAgents: undefined,
    userId: null
  }
)

/*
  数据与操作下沉（2026-12-05 页面容器化）：
  列表 / 加载 / 保存 / 删除 / 导入 / 导出全部由页面自持，App.vue 只传全局依赖。
*/
const { skills: skillRows, loading, error, load, save, remove } = useSkillsPage({
  userId: () => props.userId ?? null,
  agents: () => props.agents,
  loadAgents: () => props.loadAgents?.()
})

/* ---------------- 导入 / 导出（2026-12-05 从 App.vue 下沉：DirectoryPicker 页面自挂） ---------------- */
const skillPickerOpen = ref(false)
const pickerMode = ref<'export' | 'import'>('export')
const exportTarget = ref<{ id: number | string; name: string } | null>(null)
const exportSlug = ref('')

const skillPickerTitle = computed(() =>
  pickerMode.value === 'import' ? '选择包含 SKILL.md 的技能目录' : '选择导出到哪个目录'
)

async function onSkillExport(skill: { id: number | string; name: string }) {
  if (!props.userId) {
    toast.warning('未获取到当前用户身份，无法导出技能')
    return
  }
  // 第一步：填目录名（= frontmatter 的 name）
  const slug = await prompt({
    title: `导出「${skill.name}」`,
    label: '目录名 / SKILL.md 的 name（小写字母、数字、单个连字符）',
    value: `skill-${skill.id}`,
    validate: v => {
      const text = (v || '').trim()
      if (!text) return '不能为空'
      if (text.length > 64) return '不能超过 64 个字符'
      // 与后端 SkillExportService 的校验逐条对齐，避免「填完点了确定才被后端拒绝」
      if (!/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(text)) {
        return '只能用小写字母、数字和单个连字符（不能以连字符开头或结尾）'
      }
      return ''
    }
  })
  if (!slug) return // 用户取消

  exportSlug.value = slug.trim()
  exportTarget.value = skill
  pickerMode.value = 'export'
  // 第二步：选父目录（Electron 原生对话框由 DirectoryPicker 统一处理）
  skillPickerOpen.value = true
}

/** 导入：直接选目录，不用先填任何东西 */
function onSkillImport() {
  if (!props.userId) {
    toast.warning('未获取到当前用户身份，无法导入技能')
    return
  }
  pickerMode.value = 'import'
  skillPickerOpen.value = true
}

/** 目录选定后按模式分流 */
async function onPickSkillDir(dir: string) {
  skillPickerOpen.value = false
  if (!dir) return
  if (pickerMode.value === 'import') {
    await doImport(dir)
  } else {
    await doExport(dir)
  }
}

/** 导出：调接口并把路径/警告写进 toast */
async function doExport(dir: string) {
  const skill = exportTarget.value
  const uid = props.userId
  if (!skill || !uid) return
  try {
    const res: any = await exportSkill(Number(skill.id), uid, exportSlug.value, dir)
    const data = res?.data ?? res
    const warnings: string[] = Array.isArray(data?.warnings) ? data.warnings : []
    toast.success('已导出', {
      description: warnings.length ? warnings.join('；') : `目录：${data?.outputDir ?? dir}`
    })
  } catch (err) {
    toast.error('导出失败', { description: readErrorMessage(err, '请稍后重试') })
  } finally {
    exportTarget.value = null
    exportSlug.value = ''
  }
}

/** 导入：调接口 + 立刻刷新列表 */
async function doImport(dir: string) {
  const uid = props.userId
  if (!uid) return
  try {
    const res: any = await importSkill(uid, dir)
    const data = res?.data ?? res
    const warnings: string[] = Array.isArray(data?.warnings) ? data.warnings : []
    // 跳过数量单独提一句：用户看到「附件 3 个」时不该以为 10 个文件全进来了。
    // warnings 里是「哪个文件过大 / 哪个子目录没复制 / 描述被截断」这类必须让用户知道的细节，
    // 与导出保持一致的展示方式 —— 只报个数字等于把原因藏起来了。
    const skipped = data?.skippedAssets ? `，跳过 ${data.skippedAssets} 个` : ''
    const summary = `附件 ${data?.assetCount ?? 0} 个${skipped}`
    toast.success(`已导入「${data?.name ?? '技能'}」`, {
      description: warnings.length ? `${summary}；${warnings.join('；')}` : summary
    })
    // 新技能要立刻出现在列表里，否则用户会以为没导进去
    await load()
  } catch (err) {
    // 目录里没有 SKILL.md / YAML 坏了 —— 后端 400 的文案已经是给用户看的，直接透出
    toast.error('导入失败', { description: readErrorMessage(err, '请确认目录里有 SKILL.md') })
  }
}

/* ---------------- 统计 ---------------- */
/** 与后端一致：confidence >= 0.1 才会被注入系统提示 */
const activeCount = computed(() => skillRows.value.filter(s => (s.confidence ?? 0.5) >= 0.1).length)
const avgConfidence = computed(() => {
  if (!skillRows.value.length) return 0
  const sum = skillRows.value.reduce((acc, s) => acc + (s.confidence ?? 0.5), 0)
  return Math.round((sum / skillRows.value.length) * 100)
})
const totalUsage = computed(() => skillRows.value.reduce((acc, s) => acc + (s.usageCount || 0), 0))

/* ---------------- 筛选 ---------------- */
const filter = ref<FilterValue>('all')
const keyword = ref('')
/** null=全部 / 0=全局 / 其他=Agent id */
const agentFilter = ref<number | null>(null)

const filterOptions: Array<{ label: string; value: FilterValue }> = [
  { label: '全部', value: 'all' },
  { label: '已激活', value: 'active' },
  { label: '已隐藏', value: 'hidden' }
]

/** 触发词统一转数组（兼容 JSON 字符串） */
function toTriggerArray(raw: SkillItem['triggerWords']): string[] {
  if (!raw) return []
  if (Array.isArray(raw)) return raw
  try {
    const parsed = JSON.parse(raw)
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return String(raw).split(/[,，]/).map(s => s.trim()).filter(Boolean)
  }
}

const filteredSkills = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return skillRows.value.filter(s => {
    const confidence = s.confidence ?? 0.5
    if (filter.value === 'active' && confidence < 0.1) return false
    if (filter.value === 'hidden' && confidence >= 0.1) return false

    if (agentFilter.value !== null) {
      if (agentFilter.value === 0 && s.agentConfigId) return false
      if (agentFilter.value !== 0 && s.agentConfigId !== agentFilter.value) return false
    }

    if (!kw) return true
    const haystack = [
      s.name,
      s.description || '',
      ...toTriggerArray(s.triggerWords)
    ].join(' ').toLowerCase()
    return haystack.includes(kw)
  })
})

/* ---------------- 抽屉 ---------------- */
const drawerOpen = ref(false)
const editingSkill = ref<(SkillItem & { instructions?: string; tools?: string[] }) | null>(null)

function openCreate() {
  editingSkill.value = null
  drawerOpen.value = true
}

function openEdit(skill: SkillItem) {
  editingSkill.value = skill as (SkillItem & { instructions?: string; tools?: string[] })
  drawerOpen.value = true
}

/* ---------------- 附件抽屉 ---------------- */
/*
  与编辑抽屉分开：附件面板只在技能已保存（有 id）时有意义——
  新建流程里还没有 ID，后端也就没有对应的技能目录可查。
*/
const assetsOpen = ref(false)
const assetsSkill = ref<{ id: number | string; name: string } | null>(null)

function openAssets(skill: SkillItem) {
  if (!skill.id) return
  assetsSkill.value = { id: skill.id, name: skill.name }
  assetsOpen.value = true
}

/**
 * 「进入页面才拉数据」的触发点。
 * 2026-12-05 容器化后页面自己负责加载：onMounted 直接调内部 load；
 * Agent 列表是全局状态，按需请父级补一次（作用域名与筛选依赖它）。
 */
onMounted(() => {
  props.loadAgents?.()
  void load()
})
</script>
