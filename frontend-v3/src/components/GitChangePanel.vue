<!--
  聊天页右侧抽屉 · Git
  ----------------------------------------------------------------------------
  数据接缝（projectRoot = 当前 Agent 工作目录，可被上层覆盖）：
    GET  /api/git/status?projectRoot=                  仓库状态 + 变更列表
    GET  /api/git/diff?projectRoot=&file=&staged=      单文件 diff
    POST /api/git/add { projectRoot, files, all }      暂存（单个 / 全部）
    POST /api/git/unstage { projectRoot, files, all }  取消暂存（单个 / 全部）
    POST /api/git/restore { projectRoot, file }        撤销工作区改动
    POST /api/git/commit { projectRoot, message }      提交
    POST /api/git/pull  |  push  |  fetch              远程同步
    POST /api/git/stash { message }                   储藏当前改动
    GET  /api/git/stash                               储藏列表（原始文本）
    POST /api/git/stash/pop | /stash/drop { index }   弹出 / 删除储藏
    GET  /api/git/branches                            分支列表 + 当前分支
    POST /api/git/branch/create | /branch/switch | /branch/delete | /merge
    GET  /api/git/tags                                标签列表
    POST /api/git/tag | /tag/push  DELETE /api/git/tag

  能力对齐（v3 补全，此前只有「看变更 → 暂存 → 提交」一条最短闭环）：
    · 远程同步：拉取 / 推送 / 获取
    · 暂存区：全部暂存 / 全部取消暂存 / 逐个勾选暂存 / 撤销单个文件改动
    · 储藏栈：储藏当前改动、列出储藏、弹出、删除
    · 分支：新建并切换、切换、合并到当前分支、删除
    · 标签：创建（可带说明）、推送、删除
    · 提交：提交信息 + 「N 个文件已暂存」提示

  说明：远端仓库地址/凭据（git remote / token）没有放进抽屉——那属于「仓库初始化」这类一次性配置，
       放在这里会让窄抽屉过载；Token 已保存的场景下 pull/push 会自动注入。
-->
<template>
  <div class="cc-git">
    <!-- 分支行 -->
    <div class="cc-git__bar">
      <button
        class="cc-git__branch-btn"
        :title="status?.remoteUrl || (status?.isRepo ? '点击展开分支面板' : '')"
        @click="toggleSection('branch')"
      >
        <svg class="cc-i cc-i--sm"><use href="#i-branch" /></svg>
        <span class="cc-git__branch">{{ branchLabel }}</span>
      </button>
      <button class="cc-icon-btn cc-icon-btn--sm" title="刷新" :disabled="loading || anyBusy" @click="refresh">
        <svg class="cc-i cc-i--sm" :class="{ 'is-spin': loading }"><use href="#i-refresh" /></svg>
      </button>
    </div>

    <div v-if="!root" class="cc-git__state">当前智能体没有设置工作目录</div>
    <div v-else-if="!status && loading" class="cc-git__state">加载中…</div>
    <div v-else-if="error" class="cc-git__state is-error">{{ error }}</div>
    <div v-else-if="!status?.isRepo" class="cc-git__state">
      当前工作目录不是 Git 仓库
      <span v-if="status?.error" class="cc-git__state-sub">{{ status.error }}</span>
    </div>

    <template v-else>
      <!-- 远程同步 -->
      <div class="cc-git__ops">
        <button class="cc-git__op" :disabled="anyBusy" @click="doSync('pull')">
          <svg class="cc-i cc-i--sm"><use href="#i-cloud-down" /></svg>{{ syncBusy === 'pull' ? '拉取中…' : '拉取' }}
        </button>
        <button class="cc-git__op" :disabled="anyBusy" @click="doSync('push')">
          <svg class="cc-i cc-i--sm"><use href="#i-cloud-up" /></svg>{{ syncBusy === 'push' ? '推送中…' : '推送' }}
        </button>
        <button class="cc-git__op" :disabled="anyBusy" @click="doSync('fetch')">
          <svg class="cc-i cc-i--sm" :class="{ 'is-spin': syncBusy === 'fetch' }"><use href="#i-sync" /></svg>
          {{ syncBusy === 'fetch' ? '获取中…' : '获取' }}
        </button>
      </div>

      <!-- 暂存区工具 -->
      <div class="cc-git__ops">
        <button class="cc-git__op" :disabled="anyBusy || !hasChanges" @click="stageAll">全部暂存</button>
        <button class="cc-git__op" :disabled="anyBusy || !hasStaged" @click="unstageAll">全部取消暂存</button>
        <button class="cc-git__op" :disabled="anyBusy || !hasChanges" @click="stashAll">
          {{ changeBusy === 'stash' ? '储藏中…' : '储藏变更' }}
        </button>
      </div>

      <!--
        变更筛选：Git 变更数量通常几十个以内，本地过滤即可（不发请求、即时响应）。
        只影响「列表显示」，不影响「全部暂存 / 全部取消暂存」的作用范围（仍是全量）。
      -->
      <div v-if="hasChanges" class="cc-git__search">
        <svg class="cc-i cc-i--sm cc-git__search-icon"><use href="#i-search" /></svg>
        <input
          v-model="changeKeyword"
          class="cc-git__search-input"
          type="text"
          placeholder="筛选变更文件…（Esc 清空）"
          spellcheck="false"
          @keydown.esc.prevent="changeKeyword = ''"
        />
        <span v-if="changeKeyword" class="cc-git__search-count">{{ filteredChanges.length }}/{{ changes.length }}</span>
        <button v-if="changeKeyword" class="cc-icon-btn cc-icon-btn--sm" title="清空筛选（Esc）" @click="changeKeyword = ''">
          <svg class="cc-i cc-i--sm" style="transform: rotate(45deg)"><use href="#i-plus" /></svg>
        </button>
      </div>

      <!-- 中部滚动区：变更列表 + diff + 折叠区 -->
      <div class="cc-git__scroll">
        <!-- 变更列表 -->
        <div class="cc-git__changes">
          <!--
            列表全选：作用范围是「当前筛选出来的这些文件」，与逐行勾选完全等价，只是省掉逐个点。
            顶部那个「全部暂存」是另一回事 —— 它走 git add 的 all 语义（连未跟踪文件一起、
            不受筛选影响），两者刻意分开，避免「筛了 3 个却把 30 个都暂存了」的意外。
          -->
          <div v-if="filteredChanges.length" class="cc-git__select-all">
            <label class="cc-git__select-all-label">
              <input
                type="checkbox"
                class="cc-git__check"
                :checked="allVisibleStaged"
                :indeterminate="someVisibleStaged"
                :disabled="anyBusy"
                @change="toggleSelectAll"
              />
              <span>
                全选{{ changeKeyword ? `筛选结果 ${filteredChanges.length} 个` : ` ${changes.length} 个文件` }}
              </span>
            </label>
            <span v-if="visibleStagedCount" class="cc-git__select-all-count">
              已暂存 {{ visibleStagedCount }}
            </span>
          </div>
          <div v-for="c in filteredChanges" :key="c.file" class="cc-git__row">
            <input
              type="checkbox"
              class="cc-git__check"
              :checked="c.status === 'staged'"
              :disabled="anyBusy"
              :title="c.status === 'staged' ? '取消暂存' : '暂存'"
              @change="toggleStage(c)"
            />
            <span class="cc-git__badge" :class="badgeClass(c)" :title="c.label">{{ badgeText(c) }}</span>
            <!--
              文件类型徽章：与文件树用同一套 fileBadgeOf 映射，两处视觉一致。
              放在状态徽章之后——M/A/U 是 Git 的核心信息，优先级高于文件类型。
            -->
            <!-- 与文件树同一套：有图形图标用图标，没有回退文字徽章 -->
            <Icon
              v-if="fileBadgeOf(baseName(c.file))?.icon"
              :icon="fileBadgeOf(baseName(c.file))!.icon!"
              class="cc-ftree__ficon cc-git__ficon"
              aria-hidden="true"
            />
            <span
              v-else-if="fileBadgeOf(baseName(c.file))"
              class="cc-ftree__badge cc-git__type"
              :style="fileBadgeStyle(fileBadgeOf(baseName(c.file))!)"
              aria-hidden="true"
            >{{ fileBadgeOf(baseName(c.file))!.label }}</span>
            <span class="cc-git__file" :title="c.file" @click="openDiff(c)">{{ baseName(c.file) }}<small
              v-if="dirOf(c.file)"
              class="cc-git__dir"
            >{{ dirOf(c.file) }}</small></span>
            <button
              class="cc-git__act"
              title="撤销该文件的改动（不可恢复）"
              :disabled="anyBusy"
              @click.stop="restoreFile(c)"
            >
              <svg class="cc-i cc-i--sm"><use href="#i-undo" /></svg>
            </button>
          </div>
          <div v-if="!changes.length" class="cc-git__state">工作区干净，没有待提交的改动</div>
          <div v-else-if="!filteredChanges.length" class="cc-git__state">
            没有匹配「{{ changeKeyword }}」的变更
          </div>
        </div>

        <!-- 折叠区：储藏记录 / 分支 / 标签 -->
        <div class="cc-git__sections">
          <!-- 储藏记录 -->
          <div class="cc-git__section">
            <button class="cc-git__section-head" @click="toggleSection('stash')">
              <svg class="cc-i cc-i--sm cc-git__caret" :class="{ 'is-open': sectionOpen.stash }"><use href="#i-chev" /></svg>
              <svg class="cc-i cc-i--sm"><use href="#i-archive" /></svg>
              <span class="cc-git__section-title">储藏记录</span>
              <span v-if="sectionOpen.stash" class="cc-git__section-count">{{ stashLines.length }}</span>
            </button>
            <div v-show="sectionOpen.stash" class="cc-git__section-body">
              <div v-if="stashLoading" class="cc-git__mini-empty">加载中…</div>
              <div v-else-if="!stashLines.length" class="cc-git__mini-empty">没有储藏记录</div>
              <template v-else>
                <div v-for="line in stashLines" :key="line" class="cc-git__mini-row">
                  <span class="cc-git__mini-text" :title="line">{{ line }}</span>
                  <button class="cc-git__mini-btn" :disabled="anyBusy" @click="stashPop(line)">弹出</button>
                  <button class="cc-git__mini-btn is-danger" :disabled="anyBusy" @click="stashDrop(line)">删除</button>
                </div>
              </template>
            </div>
          </div>

          <!-- 分支 -->
          <div class="cc-git__section">
            <button class="cc-git__section-head" @click="toggleSection('branch')">
              <svg class="cc-i cc-i--sm cc-git__caret" :class="{ 'is-open': sectionOpen.branch }"><use href="#i-chev" /></svg>
              <svg class="cc-i cc-i--sm"><use href="#i-branch" /></svg>
              <span class="cc-git__section-title">分支</span>
              <span v-if="sectionOpen.branch" class="cc-git__section-count">{{ branchList.length + remoteBranchList.length }}</span>
            </button>
            <div v-show="sectionOpen.branch" class="cc-git__section-body">
              <div class="cc-git__create-row">
                <input
                  v-model="newBranchName"
                  class="cc-git__mini-input"
                  placeholder="新分支名"
                  @keydown.enter.prevent="branchCreate"
                />
                <button class="cc-git__mini-btn" :disabled="!newBranchName.trim() || anyBusy" @click="branchCreate">
                  新建并切换
                </button>
              </div>
              <div v-if="branchLoading" class="cc-git__mini-empty">加载中…</div>
              <template v-else>
                <!-- 本地分支 -->
                <div class="cc-git__mini-group">
                  <span>本地分支</span>
                  <span class="cc-git__mini-group-count">{{ branchList.length }}</span>
                </div>
                <div v-if="!branchList.length" class="cc-git__mini-empty">暂无本地分支</div>
                <template v-else>
                  <div
                    v-for="b in branchList"
                    :key="b"
                    class="cc-git__mini-row"
                    :class="{ 'is-current': b === currentBranch }"
                  >
                    <span class="cc-git__mini-text" :title="b">{{ b }}</span>
                    <template v-if="b !== currentBranch">
                      <button class="cc-git__mini-btn" :disabled="anyBusy" @click="branchSwitch(b)">切换</button>
                      <button class="cc-git__mini-btn" :disabled="anyBusy" @click="branchMerge(b)">合并</button>
                      <button class="cc-git__mini-btn is-danger" :disabled="anyBusy" @click="branchDelete(b)">删除</button>
                    </template>
                    <span v-else class="cc-git__mini-current">当前</span>
                  </div>
                </template>

                <!-- 远程分支：本地有同名就切换，没有就建跟踪分支并切过去 -->
                <div class="cc-git__mini-group">
                  <span>远程分支</span>
                  <span class="cc-git__mini-group-count">{{ remoteBranchList.length }}</span>
                </div>
                <div v-if="!remoteBranchList.length" class="cc-git__mini-empty">
                  暂无远程分支（先 fetch 一次，或仓库还没配置 remote）
                </div>
                <div v-else class="cc-git__remote-list">
                  <div v-for="item in remoteBranchList" :key="item.name" class="cc-git__mini-row">
                    <span class="cc-git__mini-text" :title="item.name">{{ item.name }}</span>
                    <!-- 本地同名分支就是当前分支：标出来，不再给一个点了也会失败的按钮 -->
                    <span v-if="item.branch === currentBranch" class="cc-git__mini-current">当前</span>
                    <button
                      v-else
                      class="cc-git__mini-btn"
                      :disabled="anyBusy"
                      :title="item.hasLocal ? '本地已有同名分支，直接切换' : '创建本地跟踪分支并切过去'"
                      @click="branchCheckoutRemote(item)"
                    >
                      {{ item.hasLocal ? '切换' : '拉取到本地' }}
                    </button>
                  </div>
                </div>
              </template>
            </div>
          </div>

          <!-- 标签 -->
          <div class="cc-git__section">
            <button class="cc-git__section-head" @click="toggleSection('tag')">
              <svg class="cc-i cc-i--sm cc-git__caret" :class="{ 'is-open': sectionOpen.tag }"><use href="#i-chev" /></svg>
              <svg class="cc-i cc-i--sm"><use href="#i-tag" /></svg>
              <span class="cc-git__section-title">标签</span>
              <span v-if="sectionOpen.tag" class="cc-git__section-count">{{ tagList.length }}</span>
            </button>
            <div v-show="sectionOpen.tag" class="cc-git__section-body">
              <div class="cc-git__create-row">
                <input
                  v-model="newTagName"
                  class="cc-git__mini-input"
                  placeholder="标签名，如 v1.2.0"
                  @keydown.enter.prevent="tagCreate"
                />
                <button class="cc-git__mini-btn" :disabled="!newTagName.trim() || anyBusy" @click="tagCreate">创建</button>
              </div>
              <div v-if="tagLoading" class="cc-git__mini-empty">加载中…</div>
              <div v-else-if="!tagList.length" class="cc-git__mini-empty">暂无标签</div>
              <template v-else>
                <div v-for="t in tagList" :key="t" class="cc-git__mini-row">
                  <span class="cc-git__mini-text" :title="t">{{ t }}</span>
                  <button class="cc-git__mini-btn" :disabled="anyBusy" @click="tagPush(t)">推送</button>
                  <button class="cc-git__mini-btn is-danger" :disabled="anyBusy" @click="tagDelete(t)">删除</button>
                </div>
              </template>
            </div>
          </div>

          <!--
            提交历史：后端 `GET /api/git/log` 只回 `git log --oneline` 的原始文本，
            这里解析成「短哈希 + 提交信息」两列；点击整行复制完整哈希（没有 commit 详情接口，
            复制是当前最有用的动作）。「加载更多」每次 +20 条。
          -->
          <div class="cc-git__section">
            <button class="cc-git__section-head" @click="toggleSection('log')">
              <svg class="cc-i cc-i--sm cc-git__caret" :class="{ 'is-open': sectionOpen.log }"><use href="#i-chev" /></svg>
              <svg class="cc-i cc-i--sm"><use href="#i-clock" /></svg>
              <span class="cc-git__section-title">提交历史</span>
              <span v-if="sectionOpen.log" class="cc-git__section-count">{{ logEntries.length }}</span>
            </button>
            <div v-show="sectionOpen.log" class="cc-git__section-body">
              <div v-if="logLoading && !logEntries.length" class="cc-git__mini-empty">加载中…</div>
              <div v-else-if="logError" class="cc-git__mini-empty is-error">{{ logError }}</div>
              <div v-else-if="!logEntries.length" class="cc-git__mini-empty">暂无提交记录</div>
              <template v-else>
                <div
                  v-for="entry in logEntries"
                  :key="entry.hash"
                  class="cc-git__mini-row cc-git__log-row"
                  :title="`${entry.hash}\n${entry.message || '(无提交信息)'}\n点击复制完整哈希`"
                  @click="copyCommitHash(entry)"
                >
                  <span class="cc-git__log-hash">{{ entry.short }}</span>
                  <span class="cc-git__log-msg">{{ entry.message || '(无提交信息)' }}</span>
                </div>
                <button class="cc-git__mini-btn cc-git__log-more" :disabled="logLoading" @click="loadMoreLog">
                  {{ logLoading ? '加载中…' : '加载更多' }}
                </button>
              </template>
            </div>
          </div>
        </div>
      </div>

      <!-- 提交区 -->
      <div class="cc-git__commit">
        <textarea
          v-model="commitMessage"
          class="cc-git__msg"
          rows="2"
          placeholder="提交信息…"
        />
        <div class="cc-git__commit-ops">
          <span class="cc-git__commit-hint">{{ hasStaged ? `${stagedCount} 个文件已暂存` : '先暂存要提交的文件' }}</span>
          <button class="cc-btn cc-btn--primary" :disabled="commitBusy || !hasStaged" @click="commit">
            {{ commitBusy ? '提交中…' : '提交' }}
          </button>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import {
  getGitStatus,
  getGitDiff,
  gitAdd,
  gitUnstage,
  gitRestore,
  gitRestoreHunks,
  gitCommit,
  gitPull,
  gitPush,
  gitFetch,
  gitStashSave,
  gitStashList,
  gitStashPop,
  gitStashDrop,
  gitBranches,
  gitBranchCheckoutRemote,
  gitBranchCreate,
  gitBranchSwitch,
  gitBranchDelete,
  gitMerge,
  gitTags,
  gitTagCreate,
  gitTagDelete,
  gitTagPush,
  getGitLog,
  type GitChange,
  type GitRemoteBranch,
  type GitStatusResult,
  type GitOperationResult
} from '../api/git'
import { fileBadgeOf, fileBadgeStyle } from '../utils/file-icon'
import { Icon } from '@iconify/vue'
import { ensureFileIcons } from '../utils/file-icons'

// 图标离线注册（幂等），与文件树共用同一套
ensureFileIcons()
import { toast } from '../utils/toast'
import { confirm } from '../utils/confirm'
import { useWorkspaceStore } from '../store/workspace'

const props = withDefaults(defineProps<{ root?: string }>(), { root: '' })

/** 右侧工作区：变更文件的 diff 摊在独立标签里打开，与文件树「点文件」的行为保持一致 */
const workspace = useWorkspaceStore()

/* ---------------- 仓库状态 ---------------- */

const status = ref<GitStatusResult | null>(null)
const loading = ref(false)
const error = ref('')
const commitBusy = ref(false)
const commitMessage = ref('')

const changes = computed<GitChange[]>(() => status.value?.changes ?? [])
const hasChanges = computed(() => changes.value.length > 0)
const stagedCount = computed(() => changes.value.filter(c => c.status === 'staged').length)
const hasStaged = computed(() => stagedCount.value > 0)

/**
 * 变更列表筛选关键字。
 *
 * <p>只在本地过滤（Git 变更最多几十个），不做接口请求：输入即出结果，
 * 也不会因为筛选而改变「全部暂存 / 全部取消暂存」的作用范围（那两者始终是全量操作）。</p>
 */
const changeKeyword = ref('')

/** 过滤后的变更列表（文件路径匹配，忽略大小写；空关键字时等于全量） */
const filteredChanges = computed<GitChange[]>(() => {
  const kw = changeKeyword.value.trim().toLowerCase()
  if (!kw) return changes.value
  return changes.value.filter(c => (c.file || '').toLowerCase().includes(kw))
})

const branchLabel = computed(() => {
  if (!props.root) return '—'
  if (!status.value) return '读取中…'
  if (!status.value.isRepo) return '非 Git 仓库'
  return status.value.branch || '(detached)'
})

/* ---------------- 通用 busy ---------------- */

type SyncKind = '' | 'pull' | 'push' | 'fetch'
type ChangeKind = '' | 'stageAll' | 'unstageAll' | 'stash'

const syncBusy = ref<SyncKind>('')
const changeBusy = ref<ChangeKind>('')
const rowBusy = ref('')
const branchBusy = ref(false)
const tagBusy = ref(false)
const stashBusy = ref(false)

/** 任一时长操作进行中：用于禁用整片按钮，避免并发 git 命令互相踩（index.lock） */
const anyBusy = computed(
  () =>
    !!syncBusy.value ||
    !!changeBusy.value ||
    !!rowBusy.value ||
    branchBusy.value ||
    tagBusy.value ||
    stashBusy.value ||
    commitBusy.value ||
    loading.value
)

function actionError(title: string, res: { success?: boolean; error?: string }) {
  if (res.success) return false
  toast.error(title, { description: res.error || '请稍后重试' })
  return true
}

async function refresh() {
  if (!props.root) {
    status.value = null
    return
  }
  loading.value = true
  error.value = ''
  try {
    status.value = await getGitStatus(props.root)
    // 折叠区已展开的列表跟着一起刷新（分支/标签/储藏在操作后可能变化）
    if (sectionOpen.branch) void loadBranches()
    if (sectionOpen.tag) void loadTags()
    if (sectionOpen.stash) void loadStashes()
    // 提交 / 拉取 / 回滚都会改变提交历史，展开着就一起刷新
    if (sectionOpen.log) void loadLog()
  } catch (err) {
    error.value = err instanceof Error ? err.message : '读取 Git 状态失败'
    status.value = null
  } finally {
    loading.value = false
  }
}

function baseName(file: string): string {
  const parts = file.split(/[\\/]/)
  return parts[parts.length - 1] || file
}

/**
 * 取父目录用于在文件名后显示。
 *
 * <p>变更列表只显示文件名时，`src/api/user.ts` 和 `src/model/user.ts`
 * 会显示成两行一模一样的 `user.ts`，完全分不清改的是哪个。</p>
 */
function dirOf(file: string): string {
  const parts = file.split(/[\\/]/)
  // 只剩文件名本身（在仓库根目录）→ 不显示目录，避免出现「.」或空片段
  return parts.length > 1 ? parts.slice(0, -1).join('/') : ''
}

function badgeClass(change: GitChange): string {
  if (change.status === 'staged') return 'is-staged'
  if (change.status === 'untracked') return 'is-untracked'
  return 'is-modified'
}

/**
 * 状态徽章文案：优先用后端给的单字母状态（stagedStatus / workingStatus，如 M / A / D），
 * 拿不到时按 status 兜底。中文 label（"已暂存"/"修改"）放在 title 里，避免窄抽屉里被撑宽。
 */
function badgeText(change: GitChange): string {
  const raw = (change.stagedStatus || change.workingStatus || '').trim()
  if (raw) return raw.charAt(0).toUpperCase()
  if (change.status === 'untracked') return 'U'
  if (change.status === 'staged') return 'A'
  return 'M'
}

/* ---------------- diff ---------------- */

const diffFile = ref('')
const diffText = ref('')
const diffLoading = ref(false)
const diffError = ref('')
/** 撤销请求进行中（块撤销与行撤销共用一把锁，避免并发写同一文件） */
const restoreBusy = ref(false)

/** 只有 git 仓库才能做 hunk 级撤销（后端走 `git apply --reverse`） */
const restorable = computed(() => !!status.value?.isRepo)

/** 拉取单文件 diff；撤销后需要就地重算，故从 openDiff 里拆出来 */
async function fetchDiff(file: string, staged: boolean): Promise<void> {
  if (!props.root) return
  diffLoading.value = true
  diffError.value = ''
  diffText.value = ''
  try {
    const res = await getGitDiff(props.root, file, staged)
    if (!res.success) {
      diffError.value = res.error || '读取 diff 失败'
      return
    }
    diffText.value = res.diff || ''
    if (!diffText.value.trim()) diffError.value = '该文件已无差异（可能已还原，或为二进制文件）'
  } catch (err) {
    diffError.value = err instanceof Error ? err.message : '读取 diff 失败'
  } finally {
    diffLoading.value = false
  }
}

/**
 * 打开某个变更文件的 diff。
 *
 * <p><b>为什么开成独立标签而不是内联展开</b>：内联会把变更列表顶下去，文件一长就得在
 * 「列表」和「diff」之间来回滚；右侧工作区本就支持多标签与分屏，diff 摊在标签里
 * 既能和文件内容并排看，也不会把 git 面板撑变形。</p>
 *
 * <p>撤销能力没有丢：{@link WorkspaceDiffView} 已经把逐块 / 逐行撤销接上了，
 * 与原先内联时调的是同一个后端接口。</p>
 */
function openDiff(change: GitChange) {
  if (!props.root) return
  workspace.openTab('diff', { path: change.file, staged: change.status === 'staged' })
}

/**
 * 应用一段 patch（撤销块 / 撤销行统一入口）。
 * <p>后端 `POST /api/git/restore-hunks` 会补 `--- a/f` `+++ b/f` 头后执行
 * `git apply --reverse --unidiff-zero`；失败时把后端 error 原文透出，不吞错。</p>
 */
async function onRestorePatch(patch: string): Promise<void> {
  if (!props.root || !diffFile.value || restoreBusy.value || !patch) return
  const file = diffFile.value
  restoreBusy.value = true
  try {
    const res = await gitRestoreHunks(props.root, file, patch)
    if (!res.success) {
      toast.error('撤销失败', { description: res.error || res.output || '后端未返回失败原因' })
      return
    }
    toast.success('已撤销', { description: file })
    await refresh()
    // 撤销后差异变了：还有变更就重算 diff，彻底干净就收起面板
    const stillChanged = changes.value.find(item => item.file === file)
    if (stillChanged) await fetchDiff(file, stillChanged.status === 'staged')
    else closeDiff()
  } catch (err) {
    toast.error('撤销失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    restoreBusy.value = false
  }
}

function closeDiff() {
  diffFile.value = ''
  diffText.value = ''
  diffError.value = ''
}

/* ---------------- 暂存 / 撤销 / 提交 ---------------- */

/** 当前筛选列表里已暂存的数量：驱动表头复选框的选中 / 半选状态 */
const visibleStagedCount = computed(() => filteredChanges.value.filter(c => c.status === 'staged').length)
const allVisibleStaged = computed(
  () => filteredChanges.value.length > 0 && visibleStagedCount.value === filteredChanges.value.length
)
const someVisibleStaged = computed(() => visibleStagedCount.value > 0 && !allVisibleStaged.value)

/**
 * 全选 / 取消全选（只作用于当前列表里看得见的文件）。
 *
 * <p>与顶部「全部暂存」的区别：那个走 git add 的 all 语义（连未跟踪文件一起、不受筛选影响）；
 * 这个与逐个勾选复选框完全等价，只是省掉逐个点。半选状态下点一下一律补成「全选」，
 * 避免用户看到半勾以为点不出确定结果。</p>
 */
async function toggleSelectAll() {
  if (!props.root || anyBusy.value) return
  const targets = filteredChanges.value
  if (!targets.length) return
  const toUnstage = allVisibleStaged.value
  changeBusy.value = toUnstage ? 'unstageAll' : 'stageAll'
  try {
    const files = targets.map(c => c.file)
    const res = toUnstage
      ? await gitUnstage(props.root, files)
      : await gitAdd(props.root, files)
    if (actionError(toUnstage ? '取消暂存失败' : '暂存失败', res)) return
    closeDiff()
    await refresh()
  } catch (err) {
    toast.error(toUnstage ? '取消暂存失败' : '暂存失败', {
      description: err instanceof Error ? err.message : '请稍后重试'
    })
  } finally {
    changeBusy.value = ''
  }
}

async function toggleStage(change: GitChange) {
  if (!props.root || anyBusy.value) return
  rowBusy.value = change.file
  try {
    const res =
      change.status === 'staged'
        ? await gitUnstage(props.root, [change.file])
        : await gitAdd(props.root, [change.file])
    if (actionError(change.status === 'staged' ? '取消暂存失败' : '暂存失败', res)) return
    closeDiff()
    await refresh()
  } catch (err) {
    toast.error('Git 操作失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    rowBusy.value = ''
  }
}

async function stageAll() {
  if (!props.root || anyBusy.value) return
  changeBusy.value = 'stageAll'
  try {
    const res = await gitAdd(props.root, undefined, true)
    if (actionError('全部暂存失败', res)) return
    closeDiff()
    await refresh()
    toast.success('已全部暂存')
  } catch (err) {
    toast.error('全部暂存失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    changeBusy.value = ''
  }
}

async function unstageAll() {
  if (!props.root || anyBusy.value) return
  changeBusy.value = 'unstageAll'
  try {
    const res = await gitUnstage(props.root, undefined, true)
    if (actionError('全部取消暂存失败', res)) return
    closeDiff()
    await refresh()
    toast.success('已全部取消暂存')
  } catch (err) {
    toast.error('全部取消暂存失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    changeBusy.value = ''
  }
}

/** 撤销单个文件的改动：会丢内容，先确认 */
async function restoreFile(change: GitChange) {
  if (!props.root || anyBusy.value) return
  const ok = await confirm({
    title: '撤销文件改动',
    content: `将丢弃「${change.file}」尚未提交的修改，且无法恢复。`,
    okText: '撤销改动',
    type: 'danger'
  })
  if (!ok) return
  rowBusy.value = change.file
  try {
    const res = await gitRestore(props.root, change.file)
    if (actionError('撤销改动失败', res)) return
    closeDiff()
    await refresh()
    toast.success('已撤销改动', { description: change.file })
  } catch (err) {
    toast.error('撤销改动失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    rowBusy.value = ''
  }
}

async function commit() {
  if (!props.root || commitBusy.value || !hasStaged.value) return
  commitBusy.value = true
  try {
    const message = commitMessage.value.trim() || 'chore: 通过 CodeCraft 提交'
    const res = await gitCommit(props.root, message)
    if (actionError('提交失败', res)) return
    commitMessage.value = ''
    closeDiff()
    /*
      提交成功后自动展开「提交历史」：刚提交完最想确认的就是「这条提交进去了吗」，
      而历史区默认收起，不自动展开等于让用户再点两下才看得到。
      refresh() 内部会顺带 loadLog()（见其中的 sectionOpen.log 分支）。
    */
    sectionOpen.log = true
    await refresh()
    toast.success('已提交', { description: message })
  } catch (err) {
    toast.error('提交失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    commitBusy.value = false
  }
}

/* ---------------- 远程同步 ---------------- */

async function doSync(kind: 'pull' | 'push' | 'fetch') {
  if (!props.root || anyBusy.value) return
  syncBusy.value = kind
  try {
    const label = kind === 'pull' ? '拉取' : kind === 'push' ? '推送' : '获取'
    const res: GitOperationResult =
      kind === 'pull'
        ? await gitPull(props.root)
        : kind === 'push'
          ? await gitPush(props.root)
          : await gitFetch(props.root)
    if (actionError(`${label}失败`, res)) return
    await refresh()
    toast.success(`${label}完成`, { description: (res.output || '').trim().slice(0, 200) || undefined })
  } catch (err) {
    toast.error('远程操作失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    syncBusy.value = ''
  }
}

/* ---------------- 折叠区 ---------------- */

type SectionKey = 'stash' | 'branch' | 'tag' | 'log'
const sectionOpen = reactive<Record<SectionKey, boolean>>({
  stash: false,
  branch: false,
  tag: false,
  log: false
})

function toggleSection(key: SectionKey) {
  // 分支入口在顶栏，其余在折叠区；统一走这里，展开时才拉数据
  if (key === 'branch' && !status.value?.isRepo) return
  sectionOpen[key] = !sectionOpen[key]
  if (!sectionOpen[key]) return
  if (key === 'stash') void loadStashes()
  if (key === 'branch') void loadBranches()
  if (key === 'tag') void loadTags()
  if (key === 'log') void loadLog()
}

/* ---------------- 提交历史 ---------------- */

/** 一条提交（从 `git log --oneline` 的一行解析而来） */
interface GitLogEntry {
  /** 完整哈希（40 位，点击行时复制它） */
  hash: string
  /** 短哈希（前 7 位，列表展示） */
  short: string
  /** 提交主题（第一行信息） */
  message: string
}

const logEntries = ref<GitLogEntry[]>([])
const logLoading = ref(false)
const logError = ref('')
/** 当前请求条数：点「加载更多」每次 +20（后端按 maxCount 截断，没有分页游标） */
const logLimit = ref(20)

/**
 * 解析 `git log --oneline` 的输出。
 *
 * <p>格式是 `<hash> <subject>`，hash 后可能带 ` (HEAD -> main)` 之类的装饰（取决于
 * git 配置的 decorate 策略），所以只按**第一个空格**切分：前半段当哈希，
 * 后面的整体当提交信息 —— 装饰会保留在信息里，但比丢弃整行要好。</p>
 */
function parseGitLog(text: string): GitLogEntry[] {
  return text
    .split(/\r?\n/)
    .map(line => line.trim())
    .filter(Boolean)
    .map(line => {
      const spaceAt = line.indexOf(' ')
      const hash = spaceAt === -1 ? line : line.slice(0, spaceAt)
      const message = spaceAt === -1 ? '' : line.slice(spaceAt + 1).trim()
      return { hash, short: hash.slice(0, 7), message }
    })
}

async function loadLog() {
  if (!props.root) return
  logLoading.value = true
  logError.value = ''
  try {
    const res = await getGitLog(props.root, logLimit.value)
    if (!res.success) {
      logError.value = res.error || '读取提交历史失败'
      logEntries.value = []
      return
    }
    logEntries.value = parseGitLog(res.log || '')
  } catch (err) {
    logError.value = err instanceof Error ? err.message : '读取提交历史失败'
    logEntries.value = []
  } finally {
    logLoading.value = false
  }
}

/** 加载更多：扩大 maxCount 后整段重拉（`--oneline` 没有游标接口，重拉最省心） */
function loadMoreLog() {
  if (logLoading.value) return
  logLimit.value += 20
  void loadLog()
}

/** 点击提交行：复制完整哈希（面板里没有 commit 详情接口，复制是最实用的动作） */
async function copyCommitHash(entry: GitLogEntry) {
  try {
    await navigator.clipboard.writeText(entry.hash)
    toast.success('已复制提交哈希', { description: entry.short })
  } catch {
    // 非安全上下文（http 访问）或权限被拒时 clipboard 会抛错，退回提示让用户手抄
    toast.warning('复制失败，请手动复制', { description: entry.hash })
  }
}

/* ---------------- 储藏栈 ---------------- */

const stashLines = ref<string[]>([])
const stashLoading = ref(false)

async function loadStashes() {
  if (!props.root) return
  stashLoading.value = true
  try {
    const res = await gitStashList(props.root)
    stashLines.value = (res.output || '')
      .split('\n')
      .map(line => line.trim())
      .filter(Boolean)
  } catch {
    stashLines.value = []
  } finally {
    stashLoading.value = false
  }
}

/** 从 `stash@{2}: WIP on …` 里取序号；取不到时按最新（0）处理 */
function stashIndexOf(line: string): number {
  const matched = line.match(/stash@\{(\d+)\}/)
  return matched ? Number(matched[1]) : 0
}

async function stashAll() {
  if (!props.root || anyBusy.value || !hasChanges.value) return
  changeBusy.value = 'stash'
  try {
    const res = await gitStashSave(props.root, commitMessage.value.trim() || undefined)
    if (actionError('储藏失败', res)) return
    closeDiff()
    await refresh()
    if (sectionOpen.stash) await loadStashes()
    toast.success('已储藏当前改动')
  } catch (err) {
    toast.error('储藏失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    changeBusy.value = ''
  }
}

async function stashPop(line: string) {
  if (!props.root || anyBusy.value) return
  stashBusy.value = true
  try {
    const res = await gitStashPop(props.root, stashIndexOf(line))
    if (actionError('弹出储藏失败', res)) return
    await refresh()
    await loadStashes()
    toast.success('已弹出储藏')
  } catch (err) {
    toast.error('弹出储藏失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    stashBusy.value = false
  }
}

async function stashDrop(line: string) {
  if (!props.root || anyBusy.value) return
  const ok = await confirm({
    title: '删除储藏',
    content: '删除后无法恢复，确定要丢弃这条储藏吗？',
    okText: '删除',
    type: 'danger'
  })
  if (!ok) return
  stashBusy.value = true
  try {
    const res = await gitStashDrop(props.root, stashIndexOf(line))
    if (actionError('删除储藏失败', res)) return
    await loadStashes()
    toast.success('已删除储藏')
  } catch (err) {
    toast.error('删除储藏失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    stashBusy.value = false
  }
}

/* ---------------- 分支 ---------------- */

const branchList = ref<string[]>([])
/** 远程分支。hasLocal 决定按钮是「切换」还是「拉取到本地」 */
const remoteBranchList = ref<GitRemoteBranch[]>([])
const currentBranch = ref('')
const branchLoading = ref(false)
const newBranchName = ref('')

async function loadBranches() {
  if (!props.root) return
  branchLoading.value = true
  try {
    const res = await gitBranches(props.root)
    branchList.value = (res.branches ?? []).map(b => b.replace(/^\*?\s*/, '').trim()).filter(Boolean)
    remoteBranchList.value = res.remotes ?? []
    currentBranch.value = (res.current || status.value?.branch || '').replace(/^\*?\s*/, '').trim()
  } catch {
    branchList.value = []
    remoteBranchList.value = []
  } finally {
    branchLoading.value = false
  }
}

/**
 * 检出远程分支：本地已有同名分支就直接切换，没有则建本地跟踪分支（--track）并切过去。
 *
 * <p>两种语义合并到一个按钮（文案跟着 hasLocal 变）：用户关心的只是「我要在这个分支上干活」，
 * 拆成两个按钮反而要求用户先自己判断本地到底有没有。</p>
 */
async function branchCheckoutRemote(item: GitRemoteBranch) {
  if (!props.root || anyBusy.value) return
  branchBusy.value = true
  try {
    const res = await gitBranchCheckoutRemote(props.root, item.remote, item.branch)
    if (actionError('拉取远程分支失败', res)) return
    closeDiff()
    await refresh()
    await loadBranches()
    toast.success(item.hasLocal ? '已切换到' : '已拉取到本地并切换', { description: item.name })
  } catch (err) {
    toast.error('拉取远程分支失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    branchBusy.value = false
  }
}

async function branchCreate() {
  const name = newBranchName.value.trim()
  if (!props.root || anyBusy.value || !name) return
  branchBusy.value = true
  try {
    const res = await gitBranchCreate(props.root, name, true)
    if (actionError('新建分支失败', res)) return
    newBranchName.value = ''
    await refresh()
    await loadBranches()
    toast.success('已新建并切换到', { description: name })
  } catch (err) {
    toast.error('新建分支失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    branchBusy.value = false
  }
}

async function branchSwitch(name: string) {
  if (!props.root || anyBusy.value) return
  branchBusy.value = true
  try {
    const res = await gitBranchSwitch(props.root, name)
    if (actionError('切换分支失败', res)) return
    closeDiff()
    await refresh()
    await loadBranches()
    toast.success('已切换到', { description: name })
  } catch (err) {
    toast.error('切换分支失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    branchBusy.value = false
  }
}

async function branchMerge(name: string) {
  if (!props.root || anyBusy.value) return
  const ok = await confirm({
    title: '合并分支',
    content: `把「${name}」合并到当前分支「${currentBranch.value || 'HEAD'}」，可能产生冲突。`,
    okText: '合并'
  })
  if (!ok) return
  branchBusy.value = true
  try {
    const res = await gitMerge(props.root, name)
    if (actionError('合并分支失败', res)) return
    closeDiff()
    await refresh()
    await loadBranches()
    toast.success('已合并', { description: `${name} → ${currentBranch.value || 'HEAD'}` })
  } catch (err) {
    toast.error('合并分支失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    branchBusy.value = false
  }
}

async function branchDelete(name: string) {
  if (!props.root || anyBusy.value) return
  const ok = await confirm({
    title: '删除分支',
    content: `确定删除分支「${name}」？未合并的提交会一并丢失。`,
    okText: '删除',
    type: 'danger'
  })
  if (!ok) return
  branchBusy.value = true
  try {
    const res = await gitBranchDelete(props.root, name)
    if (actionError('删除分支失败', res)) return
    await loadBranches()
    toast.success('已删除分支', { description: name })
  } catch (err) {
    toast.error('删除分支失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    branchBusy.value = false
  }
}

/* ---------------- 标签 ---------------- */

const tagList = ref<string[]>([])
const tagLoading = ref(false)
const newTagName = ref('')

async function loadTags() {
  if (!props.root) return
  tagLoading.value = true
  try {
    const res = await gitTags(props.root)
    tagList.value = res.tags ?? []
  } catch {
    tagList.value = []
  } finally {
    tagLoading.value = false
  }
}

async function tagCreate() {
  const name = newTagName.value.trim()
  if (!props.root || anyBusy.value || !name) return
  tagBusy.value = true
  try {
    const res = await gitTagCreate(props.root, name)
    if (actionError('创建标签失败', res)) return
    newTagName.value = ''
    await loadTags()
    toast.success('已创建标签', { description: name })
  } catch (err) {
    toast.error('创建标签失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    tagBusy.value = false
  }
}

async function tagPush(name: string) {
  if (!props.root || anyBusy.value) return
  tagBusy.value = true
  try {
    const res = await gitTagPush(props.root, name)
    if (actionError('推送标签失败', res)) return
    toast.success('已推送标签', { description: name })
  } catch (err) {
    toast.error('推送标签失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    tagBusy.value = false
  }
}

async function tagDelete(name: string) {
  if (!props.root || anyBusy.value) return
  const ok = await confirm({
    title: '删除标签',
    content: `仅删除本地标签「${name}」，远端标签不受影响。`,
    okText: '删除',
    type: 'danger'
  })
  if (!ok) return
  tagBusy.value = true
  try {
    const res = await gitTagDelete(props.root, name)
    if (actionError('删除标签失败', res)) return
    await loadTags()
    toast.success('已删除标签', { description: name })
  } catch (err) {
    toast.error('删除标签失败', { description: err instanceof Error ? err.message : '请稍后重试' })
  } finally {
    tagBusy.value = false
  }
}

/* ---------------- 生命周期 ---------------- */

/** 首次进入或切换工作目录时拉一次状态，并清掉上一目录的残留 */
watch(
  () => props.root,
  () => {
    closeDiff()
    commitMessage.value = ''
    stashLines.value = []
    branchList.value = []
    remoteBranchList.value = []
    tagList.value = []
    newBranchName.value = ''
    newTagName.value = ''
    void refresh()
  },
  { immediate: true }
)
</script>
