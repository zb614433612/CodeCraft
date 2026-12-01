<!--
  数据库结构浏览抽屉（v2）
  ----------------------------------------------------------------------------
  管理页的「查看结构」入口：左侧「库 → 表」两级树，右侧选中表的字段明细。

  设计要点：
    1) 两级懒加载：进抽屉只拉「库 + 表」（GET /{id}/schema），点表才拉字段
       （GET /{id}/schema/columns）——业务库动辄上百张表，字段全量拉既慢又没必要；
    2) 系统模式（INFORMATION_SCHEMA / pg_catalog 等）后端已过滤，前端不重复判断；
    3) 默认 schema（PUBLIC / public / dbo）不体现在库名里，避免 codecraft.PUBLIC 这类噪音；
    4) 字段列快速切换表时用「结果表名 == 当前选中表名」校验，防止旧响应覆盖新选中项。

  数据接缝（数据由父组件持有，本组件只负责渲染 + 交互，与 DbExecuteDrawer 一致）：
    props.connection  -> 目标连接（来自 GET /api/db-connections）
    props.groups      -> GET /api/db-connections/{id}/schema 的返回
    props.columns     -> GET /api/db-connections/{id}/schema/columns 的返回
    emit('load')          -> 重新拉结构（刷新按钮）
    emit('load-columns')  -> 选中某张表后按需拉字段
-->
<template>
  <aside class="cc-drawer" :class="{ 'is-open': open }" style="--drawer-w: 880px">
    <DrawerResizer storage-key="db-schema" />

    <div class="cc-drawer__head">
      <div style="font-size: var(--fs-md); font-weight: 700">数据库结构</div>
      <span v-if="connection" class="cc-tag">{{ connection.name }}</span>
      <button
        class="cc-icon-btn"
        style="margin-left: auto"
        :disabled="loading"
        title="重新读取结构"
        @click="$emit('load')"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-refresh" /></svg>
      </button>
      <button class="cc-icon-btn" title="关闭" @click="close">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div class="cc-drawer__body">
      <!-- 目标库：避免与 CodeCraft 自身系统库混淆 -->
      <div class="cc-db-url">{{ targetLabel }}</div>

      <div v-if="error" class="cc-schema__error">读取结构失败：{{ error }}</div>

      <div v-else-if="loading && !groups.length" class="cc-schema-empty">正在读取库与表…</div>

      <div v-else-if="!groups.length" class="cc-schema-empty">
        没有可展示的表（数据库为空，或当前账号无读取权限）
      </div>

      <div v-else class="cc-schema">
        <!-- 左：库 → 表 -->
        <div class="cc-schema__tree">
          <div v-for="group in groups" :key="group.key" class="cc-schema__group">
            <div class="cc-schema__group-head" @click="toggleGroup(group.key)">
              <svg class="cc-i cc-i--sm" :class="{ 'is-collapsed': isCollapsed(group.key) }">
                <use href="#i-chev" />
              </svg>
              <span class="cc-schema__group-name" :title="group.label">{{ group.label }}</span>
              <span class="cc-schema__count">{{ group.tables?.length || 0 }}</span>
            </div>

            <div v-show="!isCollapsed(group.key)">
              <button
                v-for="t in group.tables || []"
                :key="group.key + '::' + t.name"
                class="cc-schema__table"
                :class="{ 'is-on': isSelected(group, t) }"
                :title="t.comment || t.name"
                @click="select(group, t)"
              >
                <span class="cc-schema__table-name">{{ t.name }}</span>
                <span v-if="t.type && t.type !== 'TABLE'" class="cc-tag">{{ t.type }}</span>
              </button>
            </div>
          </div>
        </div>

        <!-- 右：字段明细 -->
        <div class="cc-schema__detail">
          <div v-if="!selected" class="cc-schema-empty">在左侧选择一张表，查看它的字段</div>

          <template v-else>
            <div class="cc-schema__detail-head">
              <span class="cc-schema__table-title">{{ selected.table }}</span>
              <span class="cc-dot" />
              <span>{{ columnsReady ? columns?.columns?.length || 0 : '-' }} 个字段</span>
            </div>

            <div v-if="columnsError" class="cc-schema__error">{{ columnsError }}</div>
            <div v-else-if="columnsLoading || !columnsReady" class="cc-schema-empty">正在读取字段…</div>

            <table v-else class="cc-schema__cols">
              <thead>
                <tr>
                  <th>字段</th>
                  <th>类型</th>
                  <th>可空</th>
                  <th>默认值</th>
                  <th>键</th>
                  <th>注释</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="c in columns?.columns || []" :key="c.name">
                  <td class="cc-schema__col-name" :title="c.name">{{ c.name }}</td>
                  <td :title="typeText(c)">{{ typeText(c) }}</td>
                  <td>{{ c.nullable ? '是' : '否' }}</td>
                  <td class="cc-schema__col-def" :title="String(c.defaultValue ?? '')">
                    {{ c.defaultValue ?? '-' }}
                  </td>
                  <td>
                    <span v-if="c.primaryKey" class="cc-tag cc-tag--accent">PK</span>
                    <span v-if="c.autoIncrement" class="cc-tag">自增</span>
                    <span v-if="!c.primaryKey && !c.autoIncrement" class="cc-schema__col-def">-</span>
                  </td>
                  <td class="cc-schema__col-comment" :title="c.comment || ''">{{ c.comment || '-' }}</td>
                </tr>
              </tbody>
            </table>
          </template>
        </div>
      </div>
    </div>

    <div class="cc-drawer__foot">
      <span style="margin-right: auto; font-size: var(--fs-xs); color: var(--text-4)">
        共 {{ groups.length }} 个库 · {{ totalTables }} 张表 · 字段按表按需加载
      </span>
      <button class="cc-btn" @click="close">关闭</button>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import DrawerResizer from './DrawerResizer.vue'
import type { DbConnectionItem } from './DbConnectionRow.vue'
import type { DbColumnInfo, DbSchemaGroup, DbSchemaTable, DbTableColumns } from '../api/db-connection'

const props = withDefaults(
  defineProps<{
    open: boolean
    /** 目标连接（null 表示未选中） */
    connection?: DbConnectionItem | null
    /** 库 → 表骨架（GET /{id}/schema） */
    groups?: DbSchemaGroup[]
    /** 骨架加载中 */
    loading?: boolean
    /** 骨架加载失败原因 */
    error?: string
    /** 当前表字段（GET /{id}/schema/columns） */
    columns?: DbTableColumns | null
    columnsLoading?: boolean
    columnsError?: string
  }>(),
  {
    connection: null,
    groups: () => [],
    loading: false,
    error: '',
    columns: null,
    columnsLoading: false,
    columnsError: ''
  }
)

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  (e: 'load'): void
  (e: 'load-columns', payload: { catalog?: string | null; schema?: string | null; table: string }): void
}>()

/** 收起的库（true=收起）；默认全部展开，库多时用户自己收 */
const collapsed = ref<Record<string, boolean>>({})

/** 当前选中的表（key 定位到具体库，同名表在不同库不会互相串台） */
const selected = ref<{ key: string; table: string } | null>(null)

function isCollapsed(key: string) {
  return !!collapsed.value[key]
}

function toggleGroup(key: string) {
  collapsed.value[key] = !collapsed.value[key]
}

function select(group: DbSchemaGroup, table: DbSchemaTable) {
  selected.value = { key: group.key, table: table.name }
  emit('load-columns', { catalog: group.catalog, schema: group.schema, table: table.name })
}

function isSelected(group: DbSchemaGroup, table: DbSchemaTable) {
  return selected.value?.key === group.key && selected.value?.table === table.name
}

/** 字段结果是否属于当前选中的表：快速切表时旧响应不能覆盖新选中项 */
const columnsReady = computed(
  () => !!props.columns && !!selected.value && props.columns.table === selected.value.table
)

const totalTables = computed(() => props.groups.reduce((sum, g) => sum + (g.tables?.length || 0), 0))

/** 目标库描述：与 DbExecuteDrawer 保持一致的呈现口径 */
const targetLabel = computed(() => {
  const c = props.connection
  if (!c) return ''
  const type = (c.dbType || 'mysql').toLowerCase()
  const target =
    type === 'h2'
      ? c.databaseName || ''
      : `${c.host || ''}:${c.port || ''}/${c.databaseName || ''}`
  return `${type}@${target}`
})

/** 类型展示：VARCHAR(20) / DECIMAL(10,2) / BIGINT（无长度信息时只给类型名） */
function typeText(c: DbColumnInfo) {
  const base = c.dataType || '-'
  if (!c.size) return base
  const scale = c.scale && c.scale > 0 ? `,${c.scale}` : ''
  return `${base}(${c.size}${scale})`
}

function close() {
  emit('update:open', false)
}
</script>

<style scoped>
.cc-schema {
  display: grid;
  grid-template-columns: 264px minmax(0, 1fr);
  gap: var(--sp-3);
  margin-top: var(--sp-3);
  align-items: start;
}

.cc-schema__tree {
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card);
  max-height: 56vh;
  overflow: auto;
  padding: var(--sp-2);
}

.cc-schema__group + .cc-schema__group {
  margin-top: var(--sp-2);
}

.cc-schema__group-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: 6px var(--sp-2);
  border-radius: var(--r-xs);
  cursor: pointer;
  color: var(--text-2);
  font-size: var(--fs-sm);
  font-weight: 600;
  user-select: none;
}

.cc-schema__group-head:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-schema__group-head .cc-i {
  flex: none;
  transform: rotate(90deg);
  transition: transform 0.15s ease;
}

.cc-schema__group-head .cc-i.is-collapsed {
  transform: rotate(0deg);
}

.cc-schema__group-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-schema__count {
  margin-left: auto;
  font-size: var(--fs-xs);
  color: var(--text-4);
  font-weight: 400;
}

.cc-schema__table {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  width: 100%;
  padding: 6px var(--sp-2) 6px 24px;
  border-radius: var(--r-xs);
  font-size: var(--fs-sm);
  color: var(--text-2);
  text-align: left;
}

.cc-schema__table:hover {
  background: var(--card-2);
  color: var(--text-1);
}

.cc-schema__table.is-on {
  background: var(--accent-lt);
  color: var(--accent);
  font-weight: 600;
}

.cc-schema__table-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cc-schema__detail {
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--card);
  max-height: 56vh;
  overflow: auto;
  min-height: 180px;
}

.cc-schema__detail-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-sm);
  color: var(--text-3);
  position: sticky;
  top: 0;
  background: var(--card);
  z-index: 1;
}

.cc-schema__table-title {
  font-weight: 700;
  color: var(--text-1);
}

.cc-schema__cols {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-sm);
}

.cc-schema__cols th {
  text-align: left;
  font-weight: 600;
  color: var(--text-3);
  font-size: var(--fs-xs);
  padding: var(--sp-2) var(--sp-3);
  border-bottom: 1px solid var(--border);
  white-space: nowrap;
  background: var(--card-2);
  position: sticky;
  top: 40px;
}

.cc-schema__cols td {
  padding: var(--sp-2) var(--sp-3);
  border-bottom: 1px solid var(--border);
  color: var(--text-2);
  white-space: nowrap;
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.cc-schema__cols tr:last-child td {
  border-bottom: none;
}

.cc-schema__col-name {
  color: var(--text-1);
  font-weight: 500;
}

.cc-schema__col-def,
.cc-schema__col-comment {
  color: var(--text-3);
}

.cc-schema-empty {
  padding: var(--sp-6) var(--sp-4);
  text-align: center;
  color: var(--text-4);
  font-size: var(--fs-sm);
}

.cc-schema__error {
  margin-top: var(--sp-3);
  padding: var(--sp-2) var(--sp-3);
  border: 1px solid var(--danger);
  background: var(--danger-lt);
  color: var(--danger);
  border-radius: var(--r-sm);
  font-size: var(--fs-sm);
  line-height: 1.5;
}
</style>
