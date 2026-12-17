<template>
  <section class="catalog" aria-labelledby="learning-title">
    <header class="catalog-header">
      <div>
        <h2 id="learning-title">平台视频学习</h2>
        <p>观看平台操作演示与内部培训录屏。</p>
      </div>
      <el-button v-if="admin" type="primary" @click="openEditor()">上传视频</el-button>
    </header>

    <el-alert v-if="listError" :title="listError" type="error" :closable="false">
      <el-button link @click="load(page)">重试</el-button>
    </el-alert>
    <p v-else-if="loading" class="catalog-empty" role="status">正在加载视频…</p>
    <p v-else-if="!items.length" class="catalog-empty">{{ page ? '这一页没有更多视频了' : '暂无学习视频' }}</p>
    <div v-else class="video-grid">
      <article v-for="item in items" :key="item.id" class="video-card">
        <button type="button" class="card-button" :disabled="!item.playable"
          :aria-label="`播放 ${item.title}`" @click="openVideo(item)">
          <div class="cover">
            <ProtectedMediaImage v-if="item.hasCover" :key="coverVersion"
              :path="learningVideosApi.coverPath(item.id, admin)" alt="" />
            <span v-if="item.playable" class="play-badge" aria-hidden="true">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5.2v13.6L19 12 8 5.2Z"/></svg>
            </span>
            <span v-else class="draft-badge">待上传 · 仅管理员可见</span>
          </div>
          <div class="card-copy">
            <h3>{{ item.title }}</h3>
            <p>{{ item.description || '暂无简介' }}</p>
          </div>
        </button>
        <footer v-if="admin" class="card-actions">
          <el-button link type="primary" @click="openEditor(item)">{{ item.playable ? '编辑' : '继续上传' }}</el-button>
        </footer>
      </article>
    </div>
    <div v-if="page > 0 || items.length === 24" class="pager">
      <el-button :disabled="loading || page === 0" @click="load(page - 1)">上一页</el-button>
      <span>第 {{ page + 1 }} 页</span>
      <el-button :disabled="loading || items.length < 24" @click="load(page + 1)">下一页</el-button>
    </div>
  </section>

  <el-dialog v-model="playerOpen" :title="playing?.title ?? '播放视频'" width="min(920px, 94vw)"
    append-to-body destroy-on-close @close="clearPlayer">
    <p v-if="playerLoading" role="status">正在准备视频…</p>
    <p v-if="playerError" role="alert">
      {{ playerError }} <el-button link type="primary" @click="prepareVideo">重新加载</el-button>
    </p>
    <video v-if="streamUrl" :src="streamUrl" class="player" controls playsinline preload="metadata"
      @error="playerError = '暂时无法播放，可能是播放授权已过期或浏览器不支持该视频编码。'"></video>
    <p v-if="playing?.description" class="player-description">{{ playing.description }}</p>
  </el-dialog>

  <el-dialog v-if="admin" v-model="editorOpen" :title="editorTitle" width="min(580px, 94vw)"
    append-to-body destroy-on-close :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving">
    <el-form label-position="top" :disabled="saving" @submit.prevent="save">
      <el-alert v-if="saveError" :title="saveError" type="error" :closable="false" class="editor-error" />
      <el-form-item label="视频标题" required>
        <el-input v-model="title" placeholder="例如：如何使用工作区知识库" maxlength="160" show-word-limit />
      </el-form-item>
      <el-form-item label="视频简介">
        <el-input v-model="description" type="textarea" :rows="4" placeholder="简单介绍视频内容和适用场景" maxlength="4000" show-word-limit />
      </el-form-item>
      <el-form-item label="视频封面（可选）">
        <div class="cover-field">
          <img v-if="coverPreview" :src="coverPreview" alt="新封面预览" />
          <ProtectedMediaImage v-else-if="editing?.hasCover" :key="coverVersion"
            :path="learningVideosApi.coverPath(editing.id, true)" alt="当前封面" />
          <input class="portal-media-file-picker" type="file" accept="image/jpeg,image/png,image/webp,image/gif" aria-label="选择视频封面" :disabled="saving" @change="pickCover" />
          <small>建议 16:9，支持 JPG、PNG、WebP、GIF，最多 8 MB。</small>
        </div>
      </el-form-item>
      <el-form-item :label="editing?.playable ? '替换视频（可选）' : '视频文件'">
        <div class="cover-field">
          <input class="portal-media-file-picker" type="file" accept=".mp4,.webm,video/mp4,video/webm" aria-label="选择视频文件" :disabled="saving" @change="pickVideo" />
          <span v-if="videoFile">{{ videoFile.name }}</span>
          <small>支持 MP4 或 WebM，建议使用 H.264 编码的 MP4。</small>
          <el-select v-if="existingFiles.length" v-model="existing" clearable filterable aria-label="选用服务器上的录屏"
            placeholder="或选用服务器上已有的录屏" @change="selectExisting">
            <el-option v-for="file in existingFiles" :key="file" :value="file" :label="file" />
          </el-select>
        </div>
      </el-form-item>
      <el-progress v-if="progress !== null" :percentage="progress" />
      <p v-if="saving && progress === 100" role="status">文件已发送，正在等待服务器完成保存…</p>
      <div class="editor-actions">
        <el-button :disabled="saving" @click="editorOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" :loading="saving">{{ videoFile ? '保存并上传' : '保存' }}</el-button>
      </div>
    </el-form>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { learningVideosApi, type LearningVideo } from '@/api/learningVideos'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import ProtectedMediaImage from './ProtectedMediaImage.vue'

const workspace = useWorkspaceStore()
const admin = computed(() => workspace.isGlobalAdmin)
const items = ref<LearningVideo[]>([])
const page = ref(0)
const loading = ref(false)
const listError = ref('')
const coverVersion = ref(0)
let listRequest = 0

const playerOpen = ref(false)
const playing = ref<LearningVideo | null>(null)
const playerLoading = ref(false)
const playerError = ref('')
const streamUrl = ref('')
let playerRequest = 0

const editorOpen = ref(false)
const editorTitle = ref('')
const editing = ref<LearningVideo | null>(null)
const title = ref('')
const description = ref('')
const cover = ref<File | null>(null)
const coverPreview = ref('')
const videoFile = ref<File | null>(null)
const existing = ref('')
const existingFiles = ref<string[]>([])
const saving = ref(false)
const saveError = ref('')
const progress = ref<number | null>(null)
const message = (e: unknown) => e instanceof Error ? e.message : '操作失败，请稍后重试'

async function load(target: number) {
  const request = ++listRequest
  loading.value = true
  listError.value = ''
  try {
    const response = await learningVideosApi.list(admin.value, target)
    if (request === listRequest) {
      items.value = response.data
      page.value = target
    }
  } catch (e) {
    if (request === listRequest) listError.value = message(e)
  } finally {
    if (request === listRequest) loading.value = false
  }
}
watch(admin, () => {
  items.value = []
  void load(0)
}, { immediate: true })

function openVideo(item: LearningVideo) {
  playing.value = item
  playerOpen.value = true
  void prepareVideo()
}
async function prepareVideo() {
  if (!playing.value) return
  const id = playing.value.id
  const request = ++playerRequest
  streamUrl.value = ''
  playerError.value = ''
  playerLoading.value = true
  try {
    await learningVideosApi.mediaSession(id)
    if (request === playerRequest) streamUrl.value = learningVideosApi.streamUrl(id)
  } catch (e) {
    if (request === playerRequest) playerError.value = message(e)
  } finally {
    if (request === playerRequest) playerLoading.value = false
  }
}
function clearPlayer() {
  ++playerRequest
  streamUrl.value = ''
  playing.value = null
}

function clearPreview() {
  if (coverPreview.value) URL.revokeObjectURL(coverPreview.value)
  coverPreview.value = ''
}
function openEditor(item: LearningVideo | null = null) {
  editorTitle.value = item ? '编辑学习视频' : '上传学习视频'
  editing.value = item
  title.value = item?.title ?? ''
  description.value = item?.description ?? ''
  cover.value = null
  clearPreview()
  videoFile.value = null
  existing.value = ''
  saveError.value = ''
  progress.value = null
  editorOpen.value = true
  void learningVideosApi.existing().then(result => { existingFiles.value = result.data }).catch(() => { existingFiles.value = [] })
}
function fileFrom(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.item(0)
  input.value = ''
  return file
}
function pickCover(event: Event) {
  const file = fileFrom(event)
  if (!file) return
  if (file.size > 8 * 1024 * 1024 || !/^image\/(jpeg|png|webp|gif)$/.test(file.type)) {
    saveError.value = '请选择不超过 8 MB 的 JPG、PNG、WebP 或 GIF 封面'
    return
  }
  saveError.value = ''
  clearPreview()
  cover.value = file
  coverPreview.value = URL.createObjectURL(file)
}
function pickVideo(event: Event) {
  const file = fileFrom(event)
  if (!file) return
  if (!file.size || !/\.(mp4|webm)$/i.test(file.name)) {
    saveError.value = '请选择有效的 MP4 或 WebM 文件'
    return
  }
  videoFile.value = file
  existing.value = ''
  saveError.value = ''
}
function selectExisting(value: string) {
  if (value) videoFile.value = null
}
async function save() {
  if (saving.value) return
  if (!title.value.trim()) { saveError.value = '请填写视频标题'; return }
  if (!videoFile.value && !existing.value && !editing.value?.playable) { saveError.value = '请选择视频文件'; return }
  const wasNew = !editing.value
  saving.value = true
  saveError.value = ''
  progress.value = null
  try {
    const saved = await learningVideosApi.save(editing.value?.id ?? null, title.value.trim(), description.value, cover.value, existing.value)
    editing.value = saved.data
    cover.value = null
    clearPreview()
    coverVersion.value++
    if (videoFile.value) {
      progress.value = 0
      await learningVideosApi.upload(saved.data.id, videoFile.value, value => { progress.value = value })
    }
    editorOpen.value = false
    await load(wasNew ? 0 : page.value)
  } catch (e) {
    saveError.value = (editing.value && progress.value !== null ? '视频未上传完成，已保存标题和简介。可在此重试。' : '') + message(e)
    if (editing.value) void load(wasNew ? 0 : page.value)
  } finally {
    saving.value = false
    progress.value = null
  }
}
watch(editorOpen, open => { if (!open) clearPreview() })
onBeforeUnmount(() => { ++listRequest; clearPlayer(); clearPreview() })
</script>

<style scoped>
.catalog-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-bottom: 20px; }
.catalog-header h2 { margin: 0 0 5px; font-size: 22px; color: var(--mc-text-primary); }
.catalog-header p, .catalog-empty, .pager { margin: 0; color: var(--mc-text-secondary); }
.catalog-empty { text-align: center; padding: 42px 16px; border: 1px dashed var(--mc-border-color, #dce5f3); border-radius: 14px; }
.video-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(232px, 100%), 1fr)); gap: 18px; }
.video-card { min-width: 0; overflow: hidden; border: 1px solid var(--mc-border-color, #e2e8f1); border-radius: 14px; background: var(--mc-bg-card, var(--mc-bg-primary, #fff)); transition: box-shadow .18s ease; }
.video-card:focus-within, .video-card:hover { box-shadow: 0 8px 22px #2b457d1c; }
.card-button { display: block; width: 100%; text-align: left; padding: 0; border: 0; background: none; color: var(--mc-text-primary); font: inherit; cursor: pointer; }
.card-button:disabled { cursor: default; }
.card-button:focus-visible { outline: 2px solid var(--mc-primary, #4865f1); outline-offset: -3px; }
.cover { position: relative; aspect-ratio: 16 / 9; background: radial-gradient(ellipse at 22% 16%, #829fff 0, transparent 56%), linear-gradient(130deg, #3c61e0, #213877); }
.cover :deep(img) { width: 100%; height: 100%; object-fit: cover; display: block; }
.play-badge, .draft-badge { display: inline-flex; align-items: center; justify-content: center; position: absolute; right: 10px; bottom: 10px; border-radius: 6px; padding: 6px 8px; color: #fff; background: #111e39ba; font-size: 12px; }
.card-button:hover .play-badge, .card-button:focus-visible .play-badge { background: #3358ed; }
.card-copy { padding: 13px 14px 16px; }
.card-copy h3, .card-copy p { margin: 0; overflow: hidden; overflow-wrap: anywhere; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; }
.card-copy h3 { font-size: 15px; line-height: 1.45; }
.card-copy p { margin-top: 6px; font-size: 13px; line-height: 1.5; color: var(--mc-text-secondary); }
.card-actions { display: flex; justify-content: flex-end; padding: 0 14px 8px; }
.pager, .editor-actions { display: flex; gap: 12px; justify-content: flex-end; align-items: center; margin-top: 20px; }
.editor-error { margin-bottom: 16px; }
.cover-field { display: grid; width: 100%; gap: 6px; line-height: 1.5; }
.cover-field input { max-width: 100%; }
.cover-field img, .cover-field :deep(img) { width: min(220px, 100%); aspect-ratio: 16 / 9; object-fit: cover; border-radius: 8px; }
.player { display: block; width: 100%; max-height: 64vh; background: #10131a; border-radius: 8px; }
.player-description { white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.65; }
</style>
