<template>
  <div class="simple-upload">
    <div class="simple-upload__intro">
      <div class="simple-upload__icon">
        <svg width="26" height="26" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
          <path d="M12 3v11"/><polyline points="7 8 12 3 17 8"/>
          <path d="M5 14v5h14v-5"/>
        </svg>
      </div>
      <div>
        <div class="simple-upload__kicker">{{ t('wiki.quickUpload.kicker') }}</div>
        <h2>{{ t('wiki.quickUpload.title') }}</h2>
        <p>{{ t('wiki.quickUpload.desc') }}</p>
      </div>
    </div>

    <div class="simple-ingest-mode">
      <div class="simple-ingest-mode__title">{{ t('wiki.ingestMode.label') }}</div>
      <div class="simple-ingest-mode__options">
        <label :class="{ active: ingestMode === 'auto' }">
          <input v-model="ingestMode" type="radio" value="auto" />
          <span>
            <strong>{{ t('wiki.ingestMode.auto') }}</strong>
            <small>{{ t('wiki.ingestMode.autoHint') }}</small>
          </span>
        </label>
        <label :class="{ active: ingestMode === 'standard' }">
          <input v-model="ingestMode" type="radio" value="standard" />
          <span>
            <strong>{{ t('wiki.ingestMode.standard') }}</strong>
            <small>{{ t('wiki.ingestMode.standardHint') }}</small>
          </span>
        </label>
        <label :class="{ active: ingestMode === 'wiki' }">
          <input v-model="ingestMode" type="radio" value="wiki" />
          <span>
            <strong>{{ t('wiki.ingestMode.wiki') }}</strong>
            <small>{{ t('wiki.ingestMode.wikiHint') }}</small>
          </span>
        </label>
      </div>
    </div>

    <button
      type="button"
      class="simple-drop-zone"
      :class="{ dragging }"
      @click="fileInput?.click()"
      @dragenter.prevent="dragging = true"
      @dragover.prevent
      @dragleave.prevent="dragging = false"
      @drop.prevent="onDrop"
    >
      <span class="simple-drop-zone__graphic">
        <svg width="34" height="34" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6">
          <path d="M4 15.5A4.5 4.5 0 0 1 8.5 11h.3A6 6 0 0 1 20 14a4 4 0 0 1-4 4H8a4 4 0 0 1-4-2.5z"/>
          <path d="M12 16V8"/><polyline points="9 11 12 8 15 11"/>
        </svg>
      </span>
      <strong>{{ dragging ? t('wiki.quickUpload.dropNow') : t('wiki.quickUpload.choose') }}</strong>
      <span>{{ t('wiki.quickUpload.formats') }}</span>
    </button>
    <input
      ref="fileInput"
      type="file"
      hidden
      multiple
      accept=".txt,.md,.csv,.pdf,.docx,.doc,.xlsx,.xls,.pptx,.ppt,.html,.htm"
      @change="onFileSelect"
    />

    <div v-if="items.length > 0" class="simple-file-list">
      <div v-for="item in items" :key="item.key" class="simple-file-row">
        <div class="simple-file-icon">
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/>
            <polyline points="14 2 14 8 20 8"/>
          </svg>
        </div>
        <div class="simple-file-main">
          <div class="simple-file-title">{{ item.file.name }}</div>
          <div class="simple-file-meta">{{ formatSize(item.file.size) }}</div>
          <div v-if="item.detail" class="simple-detail" role="status">{{ item.detail }}</div>
          <KeepOriginalButton v-if="item.raw && !busy" :raw="item.raw" @switched="resumeAsOriginal(item)" />
          <div v-if="item.status === 'uploading'" class="simple-progress">
            <span :style="{ width: `${item.progress}%` }"></span>
          </div>
        </div>
        <span class="simple-status" :class="item.status">
          <span v-if="item.status === 'processing'" class="simple-spinner"></span>
          {{ statusLabel(item.status) }}<span v-if="item.status === 'uploading'">{{ item.progress }}%</span>
        </span>
        <button
          v-if="item.status !== 'uploading' && item.status !== 'processing'"
          type="button"
          class="simple-remove"
          :title="t('common.delete')"
          @click="removeItem(item.key)"
        >
          ×
        </button>
      </div>
    </div>

    <div v-if="allCompleted" class="simple-result success">
      <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2">
        <circle cx="12" cy="12" r="9"/><polyline points="8 12 11 15 16 9"/>
      </svg>
      <div>
        <strong>{{ t('wiki.quickUpload.successTitle') }}</strong>
        <span>{{ t('wiki.quickUpload.successDesc') }}</span>
      </div>
    </div>

    <div class="simple-upload__actions">
      <span>{{ t('wiki.quickUpload.autoHint') }}</span>
      <button
        type="button"
        class="simple-start-btn"
        :disabled="!hasStartableFiles || busy"
        @click="startUpload"
      >
        <span v-if="busy" class="simple-spinner"></span>
        {{ busy ? t('wiki.quickUpload.working') : t('wiki.quickUpload.start') }}
      </button>
    </div>

  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { wikiApi } from '@/api/index'
import type { WikiIngestMode } from '@/api/index'
import KeepOriginalButton from './KeepOriginalButton.vue'
import { useWikiStore, type WikiRawMaterial } from '@/stores/useWikiStore'
import { mcToast } from '@/composables/useMcToast'
import { isUploadCancelled } from '@/utils/wikiUpload'

type SimpleStatus = 'queued' | 'uploading' | 'processing' | 'completed' | 'error' | 'partial' | 'cancelled' | 'uploadError'

interface SimpleUploadItem {
  key: string
  file: File
  status: SimpleStatus
  progress: number
  rawId?: string
  raw?: WikiRawMaterial
  detail?: string
  uploadedAt?: number
  fallbackTriggered?: boolean
}

const { t, te } = useI18n()
const store = useWikiStore()
const fileInput = ref<HTMLInputElement | null>(null)
const items = ref<SimpleUploadItem[]>([])
const dragging = ref(false)
const busy = ref(false)
const ingestMode = ref<WikiIngestMode>('auto')
let pollTimer: number | null = null
let polling = false
const supportedExtensions = new Set([
  'txt', 'md', 'csv', 'pdf', 'docx', 'doc', 'xlsx', 'xls', 'pptx', 'ppt', 'html', 'htm',
])

const hasStartableFiles = computed(() =>
  items.value.some(item => item.status === 'queued' || item.status === 'error' || item.status === 'uploadError'),
)
const allCompleted = computed(() =>
  items.value.length > 0 && items.value.every(item => item.status === 'completed'),
)

function fileKey(file: File): string {
  return `${file.name}:${file.size}:${file.lastModified}`
}

function addFiles(files: File[]) {
  const existing = new Set(items.value.map(item => item.key))
  let rejected = 0
  for (const file of files) {
    const extension = file.name.includes('.') ? file.name.split('.').pop()?.toLowerCase() || '' : ''
    if (!supportedExtensions.has(extension)) {
      rejected += 1
      continue
    }
    const key = fileKey(file)
    if (existing.has(key)) continue
    existing.add(key)
    items.value.push({ key, file, status: 'queued', progress: 0 })
  }
  if (rejected > 0) mcToast.warning(t('wiki.quickUpload.unsupported', { count: rejected }))
}

function onFileSelect(event: Event) {
  const input = event.target as HTMLInputElement
  if (input.files) addFiles(Array.from(input.files))
  input.value = ''
}

function onDrop(event: DragEvent) {
  dragging.value = false
  if (event.dataTransfer?.files) addFiles(Array.from(event.dataTransfer.files))
}

function removeItem(key: string) {
  items.value = items.value.filter(item => item.key !== key)
}

function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

function statusLabel(status: SimpleStatus): string {
  return t(`wiki.quickUpload.status.${status}`)
}

function normalizeStatus(status?: string): SimpleStatus {
  if (status === 'completed' || status === 'partial' || status === 'cancelled') return status
  if (status === 'failed') return 'error'
  return 'processing'
}

function processingDetail(raw: WikiRawMaterial): string {
  if (raw.processingStatus === 'failed' || raw.processingStatus === 'partial') {
    const key = `wiki.errorCode.${raw.errorCode}`
    if (raw.errorCode && raw.errorCode !== 'UNKNOWN' && te(key)) return t(key)
    return raw.processingStatus === 'partial' ? t('wiki.quickUpload.partialHint') : t('wiki.errorCode.UNKNOWN')
  }
  if (raw.processingStatus === 'pending') return t('wiki.quickUpload.waiting')
  if (raw.processingStatus !== 'processing') return ''
  const counts = { done: raw.progressDone || 0, total: raw.progressTotal }
  switch (raw.progressPhase) {
    case 'classify': return t('wiki.quickUpload.classifying')
    case 'standard':
    case 'lazy': return t('wiki.quickUpload.indexing')
    case 'route': return counts.total ? t('wiki.quickUpload.routing', counts) : t('wiki.quickUpload.analyzing')
    case 'phase-b': return counts.total ? t('wiki.quickUpload.generating', counts) : ''
    default: return ''
  }
}

function resumeAsOriginal(item: SimpleUploadItem) {
  item.raw = undefined
  item.status = 'processing'
  item.detail = t('wiki.quickUpload.waiting')
  item.uploadedAt = Date.now()
  item.fallbackTriggered = false
  startPolling()
}

async function uploadOne(item: SimpleUploadItem, kbId: number) {
  item.raw = undefined
  item.detail = ''
  item.fallbackTriggered = false
  item.status = 'uploading'
  item.progress = 0
  try {
    const raw: any = await store.uploadRawFile(kbId, item.file, pct => {
      item.progress = pct
    }, ingestMode.value)
    item.rawId = String(raw.id)
    item.uploadedAt = Date.now()
    // A duplicate failed/partial raw is automatically re-queued by the
    // backend, while the upload response may still contain its old status.
    item.status = raw.processingStatus === 'cancelled' ? 'cancelled'
      : raw.processingStatus === 'completed' ? 'completed' : 'processing'
  } catch (error) {
    if (isUploadCancelled(error)) {
      item.status = 'queued'
      return
    }
    item.status = 'uploadError'
    const status = (error as { response?: { status?: number } })?.response?.status
    const message = error instanceof Error ? error.message.replace('MATERIAL_BUSY: ', '') : ''
    if (status === 413) item.detail = t('wiki.quickUpload.tooLarge')
    else if (status === 504 || status === 408 || /timeout|timed out/i.test(message)) item.detail = t('wiki.quickUpload.timeout')
    else if (message === 'Network Error') item.detail = t('wiki.quickUpload.network')
    else item.detail = message || t('wiki.quickUpload.status.uploadError')
  }
}

async function startUpload() {
  if (!store.currentKB || busy.value) return
  const kbId = store.currentKB.id
  const pending = items.value.filter(item => item.status === 'queued' || item.status === 'error' || item.status === 'uploadError')
  if (pending.length === 0) return
  busy.value = true
  await Promise.all(pending.map(item => uploadOne(item, kbId)))
  busy.value = false
  if (pending.some(item => item.status === 'uploadError')) {
    mcToast.warning(t('wiki.quickUpload.someFailed'))
  }
  startPolling()
}

function startPolling() {
  if (pollTimer != null) return
  void pollStatuses()
  pollTimer = window.setInterval(() => void pollStatuses(), 2500)
}

async function pollStatuses() {
  if (polling || !store.currentKB) return
  const active = items.value.filter(item => item.rawId && item.status === 'processing')
  if (active.length === 0) {
    stopPolling()
    return
  }
  polling = true
  const kbId = store.currentKB.id
  try {
    const res: any = await wikiApi.listRaw(kbId)
    const raws: WikiRawMaterial[] = res.data || []
    for (const item of active) {
      const raw = raws.find(entry => String(entry.id) === item.rawId)
      if (!raw) {
        item.detail = t('wiki.quickUpload.statusUnavailable')
        continue
      }
      item.raw = raw
      item.detail = processingDetail(raw)
      item.status = normalizeStatus(raw.processingStatus)
      // Auto-processing is enabled by default. This fallback keeps the
      // one-click promise true even when an administrator disabled that flag.
      if (
        raw.processingStatus === 'pending'
        && item.uploadedAt
        && Date.now() - item.uploadedAt > 4000
        && !item.fallbackTriggered
      ) {
        item.fallbackTriggered = true
        await wikiApi.reprocessRaw(kbId, raw.id)
      }
    }
    if (items.value.every(item => item.status !== 'processing')) {
      stopPolling()
      await store.fetchRawMaterials(kbId)
    }
  } catch {
    for (const item of active) {
      if (item.status === 'processing') item.detail = t('wiki.quickUpload.statusUnavailable')
    }
  } finally {
    polling = false
  }
}

function stopPolling() {
  if (pollTimer != null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

onBeforeUnmount(stopPolling)
</script>

<style scoped>
.simple-upload {
  width: min(820px, 100%);
  margin: 0 auto;
  padding: 18px 12px 28px;
}
.simple-upload__intro {
  display: flex;
  align-items: center;
  gap: 15px;
  margin-bottom: 22px;
}
.simple-upload__icon {
  width: 52px;
  height: 52px;
  border-radius: 15px;
  display: grid;
  place-items: center;
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
  flex: 0 0 auto;
}
.simple-upload__kicker {
  margin-bottom: 3px;
  color: var(--mc-primary);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
}
.simple-upload h2 { margin: 0; color: var(--mc-text-primary); font-size: 21px; }
.simple-upload p { margin: 5px 0 0; color: var(--mc-text-secondary); font-size: 13px; }
.simple-ingest-mode { margin-bottom: 16px; padding: 12px; border: 1px solid var(--mc-border-light); border-radius: 14px; background: var(--mc-bg-muted); }
.simple-ingest-mode__title { margin-bottom: 8px; color: var(--mc-text-secondary); font-size: 12px; font-weight: 700; }
.simple-ingest-mode__options { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.simple-ingest-mode__options label { display: flex; align-items: flex-start; gap: 8px; padding: 10px; border: 1px solid var(--mc-border); border-radius: 11px; background: var(--mc-bg-elevated); cursor: pointer; }
.simple-ingest-mode__options label.active { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.simple-ingest-mode__options input { margin-top: 3px; accent-color: var(--mc-primary); }
.simple-ingest-mode__options span { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.simple-ingest-mode__options strong { color: var(--mc-text-primary); font-size: 12px; }
.simple-ingest-mode__options small { color: var(--mc-text-tertiary); font-size: 11px; line-height: 1.45; }
.simple-drop-zone {
  width: 100%;
  min-height: 190px;
  padding: 28px;
  border: 2px dashed color-mix(in srgb, var(--mc-primary) 38%, var(--mc-border));
  border-radius: 18px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--mc-text-secondary);
  background: color-mix(in srgb, var(--mc-primary) 4%, var(--mc-bg-elevated));
  font-family: inherit;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, transform 0.15s;
}
.simple-drop-zone:hover,
.simple-drop-zone.dragging {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  transform: translateY(-1px);
}
.simple-drop-zone__graphic { color: var(--mc-primary); }
.simple-drop-zone strong { color: var(--mc-text-primary); font-size: 16px; }
.simple-drop-zone span:last-child { font-size: 12px; color: var(--mc-text-tertiary); }
.simple-file-list { margin-top: 18px; display: flex; flex-direction: column; gap: 8px; }
.simple-file-row {
  min-height: 62px;
  padding: 10px 12px;
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  display: flex;
  align-items: center;
  gap: 11px;
  background: var(--mc-bg-elevated);
}
.simple-file-icon {
  width: 36px;
  height: 36px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}
.simple-file-main { flex: 1; min-width: 0; }
.simple-file-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--mc-text-primary); font-size: 13px; font-weight: 600; }
.simple-file-meta { margin-top: 2px; color: var(--mc-text-tertiary); font-size: 11px; }
.simple-progress { height: 3px; margin-top: 7px; overflow: hidden; border-radius: 999px; background: var(--mc-bg-muted); }
.simple-progress span { display: block; height: 100%; border-radius: inherit; background: var(--mc-primary); transition: width 0.2s; }
.simple-status { min-width: 70px; display: inline-flex; align-items: center; justify-content: center; gap: 5px; font-size: 12px; color: var(--mc-text-secondary); }
.simple-status.completed { color: var(--mc-success); }
.simple-detail { margin-top: 4px; font-size: 12px; line-height: 1.5; color: var(--mc-text-secondary); }
.simple-status.partial { color: var(--mc-warning); }
.simple-status.uploadError, .simple-status.error { color: var(--mc-danger); }
.simple-remove { width: 27px; height: 27px; border: 0; border-radius: 7px; color: var(--mc-text-tertiary); background: transparent; font-size: 19px; cursor: pointer; }
.simple-remove:hover { color: var(--mc-danger); background: color-mix(in srgb, var(--mc-danger) 8%, transparent); }
.simple-spinner { width: 13px; height: 13px; border: 2px solid currentColor; border-right-color: transparent; border-radius: 50%; animation: simple-spin 0.8s linear infinite; }
.simple-result {
  margin-top: 18px;
  padding: 13px 15px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  gap: 11px;
}
.simple-result.success { color: var(--mc-success); background: color-mix(in srgb, var(--mc-success) 9%, transparent); }
.simple-result div { display: flex; flex-direction: column; gap: 2px; }
.simple-result strong { font-size: 13px; }
.simple-result span { color: var(--mc-text-secondary); font-size: 12px; }
.simple-upload__actions {
  margin-top: 22px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}
.simple-upload__actions > span { color: var(--mc-text-tertiary); font-size: 12px; }
.simple-start-btn {
  min-width: 180px;
  min-height: 42px;
  padding: 10px 20px;
  border: 0;
  border-radius: 11px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #fff;
  background: linear-gradient(135deg, var(--mc-primary), var(--mc-primary-hover));
  box-shadow: 0 7px 18px color-mix(in srgb, var(--mc-primary) 28%, transparent);
  font-family: inherit;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
}
.simple-start-btn:disabled { opacity: 0.45; cursor: not-allowed; box-shadow: none; }
@keyframes simple-spin { to { transform: rotate(360deg); } }
@media (max-width: 640px) {
  .simple-upload { padding-inline: 0; }
  .simple-ingest-mode__options { grid-template-columns: 1fr; }
  .simple-upload__actions { align-items: stretch; flex-direction: column; }
  .simple-start-btn { width: 100%; }
}
</style>
