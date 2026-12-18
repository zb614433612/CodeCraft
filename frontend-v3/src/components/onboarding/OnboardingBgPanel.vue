<!--
  O3 · 背景图面板（**旁挂**，挂在 `.ob-prefs` 之后、`#reel` 之前；`.ob-anim[--i:9]`）
  ----------------------------------------------------------------------------
  · 不改原主题 / 皮肤 / 字体选择器，**不进 `#reel`**、不打断过场时序（SY-13）
  · 未揭幕时由 CSS `[data-step="2"]:not(.is-revealed) .ob-bgpanel { opacity:0 }` 隐藏
  · 上传走**现有** `POST /api/appearance/background`（需会话）→ 401 走 ST-9 就地阻塞 + 自动重放
  · 引导页不铺整页背景（U1）：只影响预览框与 settings store
--><template>
  <section class="ob-panel ob-bgpanel ob-anim" style="--i: 9">
    <div class="ob-panel__head">
      <div class="ob-panel__t">
        <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-image" /></svg></span>
        <div>
          <h3>背景图</h3>
          <small>可选 · 进入主界面后生效</small>
        </div>
      </div>
    </div>

    <div class="ob-bgpanel__row ob-seq" style="--d: 0.2s">
      <div class="ob-bgpanel__preview">
        <img
          v-if="settings.bgImageUrl"
          :src="settings.bgImageUrl"
          alt="背景图预览"
          :style="{ opacity: settings.bgOpacity, filter: `blur(${settings.bgBlur}px)` }"
        />
        <span v-else>尚未设置背景图</span>
      </div>

      <div>
        <div class="ob-bgpanel__btns">
          <button class="ob-btn ob-btn--sm" type="button" :disabled="uploading" @click="pickFile">
            {{ settings.bgImageUrl ? '更换背景图' : '上传背景图' }}
          </button>
          <button class="ob-btn ob-btn--sm" type="button" :disabled="uploading || !settings.bgImageUrl" @click="remove">
            <svg class="ob-icon"><use href="#i-trash" /></svg>
            移除
          </button>
        </div>

        <label class="ob-slider">
          <span>不透明度 <b>{{ Math.round(settings.bgOpacity * 100) }}%</b></span>
          <input v-model.number="settings.bgOpacity" type="range" min="0.1" max="1" step="0.05" />
        </label>
        <label class="ob-slider">
          <span>模糊 <b>{{ settings.bgBlur }}px</b></span>
          <input v-model.number="settings.bgBlur" type="range" min="0" max="20" step="1" />
        </label>
      </div>
    </div>

    <input ref="fileInput" type="file" accept="image/*" style="display: none" @change="onFileChange" />
    <p v-if="error" class="ob-alert ob-alert--danger" role="alert">{{ error }}</p>
  </section>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { deleteBackground, uploadBackground } from '@/api/appearance'
import { OnboardingBlockedError } from '@/utils/http-client'
import { useSettingsStore } from '@/store/settings'
import { useOnboardingSession } from '../../composables/useOnboardingSession'

const settings = useSettingsStore()
const session = useOnboardingSession()

const fileInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const error = ref('')

function pickFile(): void {
  fileInput.value?.click()
}

async function upload(file: File): Promise<void> {
  if (uploading.value) return
  if (file.size > 10 * 1024 * 1024) {
    error.value = '背景图不能超过 10MB'
    return
  }
  uploading.value = true
  error.value = ''
  try {
    const res = await uploadBackground(file, settings.bgImageUrl || undefined)
    if (res.data?.url) settings.bgImageUrl = res.data.url
  } catch (err) {
    if (err instanceof OnboardingBlockedError) {
      // 被 401 接管：登录成功后自动重放这次上传（只重放一次）
      session.markBlocked(() => upload(file))
      return
    }
    error.value = err instanceof Error ? err.message : '背景图上传失败，请重试'
  } finally {
    uploading.value = false
  }
}

function onFileChange(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) void upload(file)
}

async function remove(): Promise<void> {
  const url = settings.bgImageUrl
  if (!url) return
  settings.bgImageUrl = ''
  try {
    await deleteBackground(url)
  } catch {
    // best-effort：删文件失败不影响「已移除」的界面结果
  }
}
</script>
