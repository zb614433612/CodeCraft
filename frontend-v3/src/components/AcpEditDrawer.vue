<script setup lang="ts">
/**
 * 外部 ACP Agent 新建 / 编辑抽屉（PG-2，二期 T18）。
 *
 * <p>4 组字段：基本信息 / 启动配置 / 权限与超时 / 状态。保存前有一次性风险说明（新建必勾）；
 * 环境变量按「键 / 值 / 是否敏感」录入，**编辑时值留空 = 保持原值**（后端动态更新保护密钥）。</p>
 */
import { computed, ref, watch } from 'vue'
import { getAcpAgent, type AcpAgentSaveRequest, type AcpAgentVO } from '../api/acp'
import { readErrorMessage } from '../utils/api-error'

const props = defineProps<{ visible: boolean; agentId: number | null }>()
const emit = defineEmits<{
  (e: 'close'): void
  (e: 'submit', payload: AcpAgentSaveRequest, id: number | null): void
}>()

const loading = ref(false)
const error = ref('')
const form = ref({
  name: '',
  description: '',
  command: '',
  argsText: '',
  workDir: '',
  permissionLevel: 'MANUAL' as 'MANUAL' | 'AUTO',
  connectTimeoutSec: 30,
  taskTimeoutSec: 600,
  enabled: false,
  autoConnect: true,
  riskAcknowledged: false
})
const envRows = ref<Array<{ key: string; value: string; secret: boolean; valuePlaceholder: string }>>([])
const isEdit = computed(() => props.agentId != null)

watch(
  () => [props.visible, props.agentId] as const,
  async ([visible, id]) => {
    if (!visible) return
    error.value = ''
    form.value = {
      name: '', description: '', command: '', argsText: '', workDir: '',
      permissionLevel: 'MANUAL', connectTimeoutSec: 30, taskTimeoutSec: 600,
      enabled: false, autoConnect: true, riskAcknowledged: false
    }
    envRows.value = []
    if (id == null) return
    loading.value = true
    try {
      const resp = await getAcpAgent(id)
      const vo: AcpAgentVO | undefined = resp.data
      if (vo) {
        form.value.name = vo.name
        form.value.description = vo.description || ''
        form.value.command = ''
        form.value.argsText = (vo.argsLines || []).join('\n')
        form.value.workDir = vo.workDir
        form.value.permissionLevel = (vo.permissionLevel === 'AUTO' ? 'AUTO' : 'MANUAL')
        form.value.connectTimeoutSec = vo.connectTimeoutSec
        form.value.taskTimeoutSec = vo.taskTimeoutSec
        form.value.enabled = vo.enabled
        form.value.autoConnect = vo.autoConnect
        // 只回填 key（value 永不回显）：编辑时留空 = 保持原值
        envRows.value = (vo.envKeys || []).map((k) => ({
          key: k.key, value: '', secret: k.secret, valuePlaceholder: '留空保持原值'
        }))
      }
    } catch (err) {
      error.value = readErrorMessage(err, '加载配置失败')
    } finally {
      loading.value = false
    }
  },
  { immediate: true }
)

function addEnv() {
  envRows.value.push({ key: '', value: '', secret: false, valuePlaceholder: '值' })
}

function removeEnv(idx: number) {
  envRows.value.splice(idx, 1)
}

function submit() {
  error.value = ''
  if (!form.value.name.trim()) {
    error.value = '名称不能为空'
    return
  }
  if (!isEdit.value && !form.value.command.trim()) {
    error.value = '启动命令不能为空'
    return
  }
  if (!form.value.workDir.trim()) {
    error.value = '工作目录不能为空（绝对路径）'
    return
  }
  if (!isEdit.value && !form.value.riskAcknowledged) {
    error.value = '请先勾选风险说明（会以你的本机身份启动该命令）'
    return
  }
  const payload: AcpAgentSaveRequest = {
    name: form.value.name.trim(),
    description: form.value.description,
    args: form.value.argsText.split('\n').map((s) => s.trim()).filter((s) => s),
    workDir: form.value.workDir.trim(),
    permissionLevel: form.value.permissionLevel,
    connectTimeoutSec: Number(form.value.connectTimeoutSec),
    taskTimeoutSec: Number(form.value.taskTimeoutSec),
    enabled: form.value.enabled,
    autoConnect: form.value.autoConnect,
    riskAcknowledged: form.value.riskAcknowledged,
    env: envRows.value
      .filter((r) => r.key.trim())
      .map((r) => ({ key: r.key.trim(), value: r.value, secret: r.secret }))
  }
  if (form.value.command.trim()) {
    payload.command = form.value.command.trim()
  }
  emit('submit', payload, props.agentId)
}
</script>

<template>
  <div v-if="visible" class="cc-mask" @click.self="emit('close')">
    <aside class="cc-acp-drawer">
      <div class="cc-acp-sec__title">{{ isEdit ? '编辑外部 ACP Agent' : '新增外部 ACP Agent' }}</div>
      <div v-if="loading" class="cc-skel-row">加载中…</div>
      <template v-else>
        <div class="cc-form__group-title">基本信息</div>
        <div class="cc-kv-row"><input v-model="form.name" class="cc-input" placeholder="名称（唯一）" /></div>
        <div class="cc-kv-row"><input v-model="form.description" class="cc-input" placeholder="说明（可选）" /></div>

        <div class="cc-form__group-title">启动配置</div>
        <div class="cc-kv-row">
          <input v-model="form.command" class="cc-input cc-input--mono"
                 :placeholder="isEdit ? '启动命令（留空 = 不改）' : '启动命令（绝对路径或 PATH 上的可执行名）'" />
        </div>
        <div class="cc-kv-row">
          <textarea v-model="form.argsText" class="cc-input cc-input--mono" rows="3" placeholder="参数（一行一个，不做 shell 展开）"></textarea>
        </div>
        <div class="cc-kv-row"><input v-model="form.workDir" class="cc-input cc-input--mono" placeholder="工作目录（绝对路径，须存在）" /></div>
        <div class="cc-form__group-title">环境变量（密钥永不回显）</div>
        <div v-for="(row, idx) in envRows" :key="idx" class="cc-kv-row">
          <input v-model="row.key" class="cc-input cc-input--mono" placeholder="KEY" />
          <input v-model="row.value" class="cc-input cc-input--mono" :placeholder="row.valuePlaceholder" type="password" />
          <label class="cc-check"><input v-model="row.secret" type="checkbox" /><span>敏感</span></label>
          <button type="button" class="cc-btn cc-btn--ghost" @click="removeEnv(idx)">移除</button>
        </div>
        <button type="button" class="cc-btn cc-btn--ghost" @click="addEnv">+ 添加环境变量</button>

        <div class="cc-form__group-title">权限与超时</div>
        <div class="cc-seg">
          <button type="button" :class="{ 'is-active': form.permissionLevel === 'MANUAL' }"
                  @click="form.permissionLevel = 'MANUAL'">手动（默认）</button>
          <button type="button" :class="{ 'is-active': form.permissionLevel === 'AUTO' }"
                  @click="form.permissionLevel = 'AUTO'">自动（仅放宽工作目录内只读）</button>
        </div>
        <div class="cc-kv-row">
          <label class="cc-acp-row__hint">连接超时（5~300s）</label>
          <input v-model.number="form.connectTimeoutSec" class="cc-input" type="number" min="5" max="300" />
          <label class="cc-acp-row__hint">单任务超时（30~3600s）</label>
          <input v-model.number="form.taskTimeoutSec" class="cc-input" type="number" min="30" max="3600" />
        </div>

        <div class="cc-form__group-title">状态</div>
        <label class="cc-check"><input v-model="form.enabled" type="checkbox" /><span>启用</span></label>
        <label class="cc-check"><input v-model="form.autoConnect" type="checkbox" /><span>应用启动时自动连接</span></label>

        <label v-if="!isEdit" class="cc-check">
          <input v-model="form.riskAcknowledged" type="checkbox" />
          <span>我了解：会以我的本机身份启动该命令，只填信任的程序，可随时停用</span>
        </label>

        <div v-if="error" class="cc-notice cc-notice--danger">{{ error }}</div>

        <div class="cc-acp-drawer__ops">
          <button type="button" class="cc-btn" @click="submit">保存</button>
          <button type="button" class="cc-btn cc-btn--ghost" @click="emit('close')">取消</button>
        </div>
      </template>
    </aside>
  </div>
</template>

<style scoped>
.cc-acp-drawer { position: fixed; right: 0; top: 0; bottom: 0; width: 520px; max-width: 92vw; overflow: auto; background: var(--bg-1); padding: 16px; border-left: 1px solid var(--border); display: flex; flex-direction: column; gap: 6px; }
.cc-acp-drawer__ops { display: flex; gap: 8px; margin-top: 12px; }
</style>
