<!--
  技能附件面板（v2）
  ----------------------------------------------------------------------------
  技能不只有「文字说明」。Agent Skills 规范里技能是一个目录，可以带三类资源：
    scripts/    可执行脚本  —— 模型用 command 直接跑，代码本身不进上下文（最省 token）
    references/ 参考文档    —— 需要时用 file_explorer 读某一段
    assets/     输出素材    —— 模板 / 图片，只被引用、不被读取

  为什么是「面板」而不是「上传」：
    附件每次都是后端实时扫盘的结果，不写数据库。用户用文件管理器把文件拖进目录，
    刷新一下就生效——不需要走上传流程，也就不需要处理「上传了一半失败」这类状态。

  数据接缝：
    open   -> 抽屉开关
    skill  -> { id, name }；为空或没有 id（新建未保存）时不加载
    GET /skills/{id}/assets -> { dir, assets[], truncated }
-->
<template>
  <aside class="cc-drawer" :class="{ 'is-open': open }" style="--drawer-w: 520px">
    <DrawerResizer storage-key="skill-assets" />
    <div class="cc-drawer__head">
      <div style="font-size: var(--fs-md); font-weight: 700">
        附件资源<span v-if="skill" style="color: var(--text-3); font-weight: 400"> · {{ skill.name }}</span>
      </div>
      <button class="cc-text-btn" style="margin-left: auto" :disabled="loading" @click="load">
        {{ loading ? '读取中…' : '刷新' }}
      </button>
      <button class="cc-icon-btn" title="关闭" @click="close">
        <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
      </button>
    </div>

    <div class="cc-drawer__body">
      <div v-if="errorText" class="cc-field">
        <div class="cc-skill-meta" style="color: var(--danger)">{{ errorText }}</div>
      </div>

      <template v-if="skill">
        <!-- 技能目录：可复制，方便用户去文件管理器里放文件 -->
        <div class="cc-field">
          <label class="cc-field__label">技能目录</label>
          <div style="display: flex; gap: 6px">
            <input class="cc-input" :value="dir" readonly placeholder="加载中…" />
            <button class="cc-btn" :disabled="!dir" @click="copyDir">复制</button>
          </div>
          <div class="cc-field__hint">
            把文件放进 scripts / references / assets 对应子目录即可生效，无需上传，刷新即可看到
          </div>
        </div>

        <!-- 空状态：把三个目录的用途讲清楚，否则用户不知道该建什么 -->
        <div v-if="!loading && !assets.length" class="cc-field">
          <label class="cc-field__label">当前还没有附件</label>
          <div class="cc-skill-meta">· <b>scripts/</b> — 可执行脚本（Python / Bash），模型会用 command 直接运行</div>
          <div class="cc-skill-meta">· <b>references/</b> — 参考文档（API 说明、schema、长表格），需要时按段读取</div>
          <div class="cc-skill-meta">· <b>assets/</b> — 输出素材（模板、图片），按路径引用</div>
          <div class="cc-field__hint">
            技能加载时只会看到「有哪些文件」，不会把内容读进上下文——所以放多少都不心疼
          </div>
        </div>

        <!-- 附件清单：按类别分组 -->
        <div v-for="group in grouped" :key="group.category" class="cc-field">
          <label class="cc-field__label">{{ group.label }}（{{ group.items.length }}）</label>
          <div
            v-for="item in group.items"
            :key="item.relativePath"
            style="display: flex; align-items: center; gap: 8px; padding: 3px 0"
          >
            <svg class="cc-i cc-i--sm" style="color: var(--text-3)"><use href="#i-file" /></svg>
            <span class="cc-skill-name" style="flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis">
              {{ item.relativePath }}
            </span>
            <span class="cc-skill-meta">{{ item.sizeText }}</span>
            <span v-if="item.oversized" class="cc-tag cc-tag--warn" title="文件较大，整份读取会占用大量上下文">大</span>
          </div>
        </div>

        <div v-if="truncated" class="cc-field">
          <div class="cc-field__hint">文件较多，上面只列出每类前若干个；完整清单请直接在技能目录里查看</div>
        </div>
      </template>
    </div>
  </aside>
</template>

<script setup lang="ts">
import DrawerResizer from './DrawerResizer.vue'
import { computed, ref, watch } from 'vue'
import { getSkillAssets, type SkillAsset } from '../api/skill'

const props = withDefaults(
  defineProps<{
    open: boolean
    skill?: { id: number | string; name: string } | null
  }>(),
  { skill: null }
)

const emit = defineEmits<{ (e: 'update:open', v: boolean): void }>()

const loading = ref(false)
const errorText = ref('')
const dir = ref('')
const assets = ref<SkillAsset[]>([])
const truncated = ref(false)

/** 三个类别的中文名（顺序与后端 CATEGORIES 一致，不存在的类别不显示） */
const CATEGORY_LABELS: Record<string, string> = {
  scripts: '脚本 scripts',
  references: '参考文档 references',
  assets: '素材 assets'
}

const grouped = computed(() =>
  Object.keys(CATEGORY_LABELS)
    .map(category => ({
      category,
      label: CATEGORY_LABELS[category],
      items: assets.value.filter(a => a.category === category)
    }))
    .filter(g => g.items.length > 0)
)

async function load() {
  const id = props.skill?.id
  if (!id) return
  loading.value = true
  errorText.value = ''
  try {
    // request 的返回在部分接口上会包一层 ApiResponse，这里两种形态都兼容
    const res: any = await getSkillAssets(Number(id))
    const payload = res?.data ?? res
    dir.value = payload?.dir ?? ''
    assets.value = Array.isArray(payload?.assets) ? payload.assets : []
    truncated.value = Boolean(payload?.truncated)
  } catch (e) {
    errorText.value = '读取附件目录失败：' + (e instanceof Error ? e.message : String(e))
    dir.value = ''
    assets.value = []
  } finally {
    loading.value = false
  }
}

async function copyDir() {
  if (!dir.value) return
  try {
    await navigator.clipboard.writeText(dir.value)
  } catch {
    // 剪贴板不可用（非安全上下文 / 权限被拒）：退化成选中输入框，用户手动复制
    const input = document.querySelector<HTMLInputElement>('.cc-drawer.is-open input.cc-input[readonly]')
    input?.select()
  }
}

function close() {
  emit('update:open', false)
}

// 打开时加载；切换技能时重新加载（同一抽屉复用于不同技能）
watch(
  () => [props.open, props.skill?.id] as const,
  () => {
    if (!props.open) return
    void load()
  },
  { immediate: true }
)
</script>
