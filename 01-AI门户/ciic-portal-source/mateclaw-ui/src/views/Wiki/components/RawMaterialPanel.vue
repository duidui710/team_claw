<template>
  <div class="raw-panel" :class="{ 'raw-panel--readonly': !props.showIngestControls }">
    <div v-if="canUploadWiki && props.showIngestControls" class="ingest-mode-card">
      <div class="ingest-mode-title">{{ t('wiki.ingestMode.label') }}</div>
      <div class="ingest-mode-options">
        <label class="ingest-mode-option" :class="{ active: ingestMode === 'auto' }">
          <input v-model="ingestMode" type="radio" value="auto" />
          <span>
            <strong>{{ t('wiki.ingestMode.auto') }}</strong>
            <small>{{ t('wiki.ingestMode.autoHint') }}</small>
          </span>
        </label>
        <label class="ingest-mode-option" :class="{ active: ingestMode === 'standard' }">
          <input v-model="ingestMode" type="radio" value="standard" />
          <span>
            <strong>{{ t('wiki.ingestMode.standard') }}</strong>
            <small>{{ t('wiki.ingestMode.standardHint') }}</small>
          </span>
        </label>
        <label class="ingest-mode-option" :class="{ active: ingestMode === 'wiki' }">
          <input v-model="ingestMode" type="radio" value="wiki" />
          <span>
            <strong>{{ t('wiki.ingestMode.wiki') }}</strong>
            <small>{{ t('wiki.ingestMode.wikiHint') }}</small>
          </span>
        </label>
      </div>
    </div>

    <!-- Upload + Add text row -->
    <div v-if="canUploadWiki && props.showIngestControls" class="upload-row">
      <div
        class="upload-zone"
        :class="{ 'is-dragging': isDragging, 'is-uploading': uploadingFiles.length > 0 }"
        @click="triggerFileInput"
        @dragover.prevent
        @dragenter.prevent="onDragEnter"
        @dragleave.prevent="onDragLeave"
        @drop.prevent="handleDrop"
      >
        <!-- Spinner while uploading -->
        <svg v-if="uploadingFiles.length > 0" class="upload-spinner" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M21 12a9 9 0 1 1-6.219-8.56"/>
        </svg>
        <!-- Arrow-up icon in drag-over state -->
        <svg v-else-if="isDragging" width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <polyline points="17 8 12 3 7 8"/>
          <line x1="12" y1="3" x2="12" y2="21"/>
        </svg>
        <!-- Default upload icon -->
        <svg v-else width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/>
          <polyline points="17 8 12 3 7 8"/>
          <line x1="12" y1="3" x2="12" y2="15"/>
        </svg>
        <div class="upload-text">
          <span class="upload-label">
            <template v-if="uploadingFiles.length > 0">{{ t('wiki.uploading') }}</template>
            <template v-else-if="isDragging">{{ t('wiki.dropToUpload') }}</template>
            <template v-else>{{ t('wiki.dropFiles') }}</template>
          </span>
          <span class="upload-hint">.txt .md .csv .pdf .docx .xlsx .pptx .html</span>
        </div>
      </div>
      <input ref="fileInput" type="file" style="display:none" accept=".txt,.md,.csv,.pdf,.docx,.doc,.xlsx,.xls,.pptx,.ppt,.html,.htm" multiple @change="handleFileSelect" />
      <button class="btn-secondary add-text-btn" @click="showAddText = true">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
        </svg>
        {{ t('wiki.addText') }}
      </button>
    </div>

    <!-- Directory scan -->
    <div v-if="canManageWiki && props.showIngestControls" class="dir-scan-row">
      <div class="dir-input-wrap">
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>
        </svg>
        <input
          v-model="dirPath"
          type="text"
          class="dir-input"
          :placeholder="t('wiki.dirPlaceholder')"
          @keyup.enter="handleScanDir"
        />
      </div>
      <button class="btn-secondary" @click="handleScanDir" :disabled="scanning || !dirPath.trim()">
        <svg v-if="!scanning" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>
        </svg>
        {{ scanning ? t('wiki.scanning') : t('wiki.scan') }}
      </button>
    </div>
    <div v-if="scanResult" class="scan-result">
      {{ t('wiki.scanResult', { scanned: scanResult.scanned, added: scanResult.added, skipped: scanResult.skipped }) }}
      <div v-if="scanResult.errors?.length" class="scan-errors">
        <span v-for="(err, i) in scanResult.errors" :key="i" class="scan-error-item">{{ err }}</span>
      </div>
    </div>

    <!-- Auto-sync (per-KB source watcher): periodically scans the directory above -->
    <div v-if="canManageWiki && props.showIngestControls" class="auto-sync-row">
      <label class="auto-sync-toggle" :class="{ disabled: !watcher.globalEnabled || watcher.busy }">
        <input
          type="checkbox"
          :checked="watcher.kbEnabled"
          :disabled="!watcher.globalEnabled || watcher.busy"
          @change="toggleWatcher(($event.target as HTMLInputElement).checked)"
        />
        <span>{{ t('wiki.sources.autoSync') }}</span>
      </label>
      <span v-if="watcher.globalEnabled && watcher.kbEnabled" class="auto-sync-meta">
        {{ t('wiki.sources.autoSyncInterval', { sec: Math.round(watcher.intervalMs / 1000) }) }}
        <template v-if="watcher.sourceType"> · {{ watcher.sourceType }}</template>
      </span>
      <span v-else-if="!watcher.globalEnabled" class="auto-sync-hint">
        {{ t('wiki.sources.autoSyncGlobalOffHint') }}
      </span>
    </div>

    <!-- Raw materials list -->
    <div class="raw-list">
      <h4 class="raw-list-title">
        {{ t('wiki.rawMaterials') }} ({{ store.rawMaterials.length + uploadingFiles.length }})
      </h4>

      <!-- Filter bar: status / source type / title keyword. Filters are held in
           the store so they survive background refreshes. -->
      <div v-if="props.showIngestControls && (store.rawMaterials.length > 0 || hasActiveFilter)" class="raw-toolbar">
        <div class="raw-filters">
          <select v-model="filterStatus" class="raw-filter-select" @change="applyFilters">
            <option value="">{{ t('wiki.batch.allStatus') }}</option>
            <option v-for="s in RAW_STATUSES" :key="s" :value="s">{{ t(`wiki.status.${s}`) }}</option>
          </select>
          <select v-model="filterSourceType" class="raw-filter-select" @change="applyFilters">
            <option value="">{{ t('wiki.batch.allTypes') }}</option>
            <option v-for="st in RAW_SOURCE_TYPES" :key="st" :value="st">{{ st }}</option>
          </select>
          <input
            v-model="filterKeyword"
            type="text"
            class="raw-filter-input"
            :placeholder="t('wiki.batch.keywordPlaceholder')"
          />
          <button v-if="hasActiveFilter" class="btn-text" @click="clearFilters">
            {{ t('wiki.batch.clearFilter') }}
          </button>
        </div>
        <button
          v-if="canManageWiki && failedCount > 0"
          class="btn-text retry-all-failed"
          :disabled="batchBusy"
          @click="retryAllFailed"
        >
          {{ t('wiki.batch.retryAllFailed', { n: failedCount }) }}
        </button>
      </div>

      <!-- Selection + batch actions. Only shown in manage mode. -->
      <div v-if="props.showIngestControls && canManageWiki && store.rawMaterials.length > 0" class="raw-selection-bar">
        <label class="raw-select-all" @click.stop>
          <input type="checkbox" :checked="allSelected" @change="toggleSelectAll" />
          <span>{{ selectedIds.size > 0
            ? t('wiki.batch.selectedCount', { n: selectedIds.size })
            : t('wiki.batch.selectAll') }}</span>
        </label>
        <div class="raw-selection-actions">
          <button class="btn-text" :disabled="batchBusy || selectedIds.size === 0" @click="batchReprocess">
            {{ t('wiki.batch.reprocess') }}
          </button>
          <button
            v-if="canDeleteWiki"
            class="btn-text btn-danger-text"
            :disabled="batchBusy || selectedIds.size === 0"
            @click="batchDelete"
          >
            {{ t('wiki.batch.delete') }}
          </button>
        </div>
      </div>

      <div v-if="store.rawMaterials.length === 0 && uploadingFiles.length === 0" class="empty-hint">
        {{ hasActiveFilter ? t('wiki.batch.noMatch') : t('wiki.noRawMaterials') }}
      </div>

      <div v-if="store.rawMaterials.length > 0 || uploadingFiles.length > 0" class="raw-table">
        <div class="raw-table-head">
          <span class="raw-col raw-col-name">名称</span>
          <span class="raw-col raw-col-time">修改时间</span>
          <span class="raw-col raw-col-mode">文件处理方式</span>
          <span class="raw-col raw-col-status">状态</span>
          <span class="raw-col raw-col-actions">编辑</span>
        </div>

        <!-- Optimistic uploading items shown at the top -->
        <div
          v-for="uf in uploadingFiles"
          :key="uf.tempId"
          class="raw-table-item raw-table-item--pinned"
        >
          <div class="raw-table-row">
            <div class="raw-col raw-col-name">
              <span class="raw-file-icon" aria-hidden="true">
                <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
                  <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/>
                  <polyline points="14 2 14 8 20 8"/>
                </svg>
              </span>
              <span class="raw-file-main">
                <span class="raw-file-title">{{ uf.name }}</span>
                <span class="raw-file-sub">准备写入知识库</span>
              </span>
            </div>
            <div class="raw-col raw-col-time">刚刚</div>
            <div class="raw-col raw-col-mode">
              <span class="ingest-mode-chip" :class="ingestMode">{{ ingestModeLabel({ ingestMode }) }}</span>
            </div>
            <div class="raw-col raw-col-status">
              <span v-if="uf.status === 'error'" class="status-badge failed">{{ t('wiki.status.failed') }}</span>
              <span v-else class="status-badge uploading">{{ t('wiki.status.uploading') }}</span>
              <span
                v-if="uf.status === 'error' && uf.errorMsg"
                class="error-hint" :title="uf.errorMsg"
              >{{ uf.errorMsg }}</span>
            </div>
            <div class="raw-col raw-col-actions">
              <button
                v-if="uf.status === 'error'"
                class="btn-link danger"
                type="button"
                @click="removeUploadingFile(uf.tempId)"
              >
                {{ t('common.delete') }}
              </button>
            </div>
          </div>
          <!-- 进度条已隐藏，改用状态栏环形加载 -->
        </div>

        <div
          v-for="raw in rawTableMaterials"
          :key="raw.id"
          class="raw-table-item"
          :class="{
            'raw-table-item--active': store.selectedRawId === raw.id,
            'raw-table-item--pinned': isPinnedRaw(raw),
          }"
          @click="toggleRawFilter(raw.id)"
        >
          <div class="raw-table-row">
            <div class="raw-col raw-col-name">
              <label v-if="props.showIngestControls && canManageWiki" class="raw-select-box" @click.stop>
                <input
                  type="checkbox"
                  :checked="selectedIds.has(String(raw.id))"
                  @change="toggleSelect(raw.id)"
                />
              </label>
              <span class="raw-file-icon" :class="raw.sourceType" aria-hidden="true">
                <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
                  <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/>
                  <polyline points="14 2 14 8 20 8"/>
                </svg>
              </span>
              <span class="raw-file-main">
                <span class="raw-file-title" :title="raw.title">{{ raw.title }}</span>
                <span class="raw-file-sub">
                  <span>{{ raw.sourceType }}</span>
                  <span v-if="formatFileSize(raw.fileSize) !== '—'">{{ formatFileSize(raw.fileSize) }}</span>
                  <span v-if="raw.pageCount != null && raw.pageCount > 0">{{ raw.pageCount }} 页</span>
                </span>
              </span>
            </div>
            <div class="raw-col raw-col-time">{{ rawDisplayTime(raw) }}</div>
            <div class="raw-col raw-col-mode">
              <span class="ingest-mode-chip" :class="raw.ingestMode || 'wiki'">
                {{ ingestModeLabel(raw) }}
              </span>
            </div>
            <div class="raw-col raw-col-status">
              <span
                class="status-badge"
                :class="cancellingIds.has(raw.id) && raw.processingStatus === 'processing' ? 'cancelling' : raw.processingStatus"
              >
                <svg
                  v-if="raw.processingStatus === 'processing' || raw.processingStatus === 'uploading' || raw.processingStatus === 'pending'"
                  class="status-spinner"
                  width="12"
                  height="12"
                  viewBox="0 0 24 24"
                  fill="none"
                >
                  <circle
                    cx="12"
                    cy="12"
                    r="10"
                    stroke="#3b82f6"
                    stroke-width="2.5"
                    stroke-linecap="round"
                    stroke-dasharray="50"
                    stroke-dashoffset="25"
                  />
                </svg>
                {{ rawStatusLabel(raw) }}
              </span>
              <span
                v-if="raw.processingStatus === 'cancelled'"
                class="error-hint" :title="raw.errorMessage || ''"
              >
                {{ t('wiki.cancelledHint') }}
              </span>
              <span
                v-else-if="(raw.errorCode || raw.errorMessage) && (raw.processingStatus === 'failed' || raw.processingStatus === 'partial')"
                class="error-hint" :title="raw.errorMessage || friendlyError(raw)"
              >
                {{ friendlyError(raw) }}
              </span>
              <span
                v-if="(raw.warningCode || raw.warningMessage) && raw.processingStatus !== 'failed'"
                class="warning-hint" :title="raw.warningMessage || friendlyWarning(raw)"
              >
                ⚠ {{ friendlyWarning(raw) }}
              </span>
            </div>
            <div class="raw-col raw-col-actions" @click.stop>
              <button
                v-if="raw.processingStatus !== 'uploading'"
                class="btn-link"
                type="button"
                @click="previewRaw(raw)"
              >
                预览
              </button>
              <KeepOriginalButton v-if="canUploadWiki" :raw="raw" @switched="refreshSwitchedRaw" />
              <template v-if="canManageWiki">
                <button v-if="['completed', 'failed', 'partial', 'cancelled'].includes(raw.processingStatus)"
                  class="btn-link" type="button" @click="reidentifyRaw(raw.id)">重新识别</button>
                <button
                  class="btn-link"
                  type="button"
                  @click="renameRaw(raw)"
                >
                  重命名
                </button>
                <button
                  v-if="raw.processingStatus === 'processing' && !cancellingIds.has(raw.id)"
                  class="btn-link danger"
                  type="button"
                  @click="cancelRaw(raw.id)"
                >
                  {{ t('wiki.cancel') }}
                </button>
                <button
                  v-else-if="raw.processingStatus === 'processing' && cancellingIds.has(raw.id)"
                  class="btn-link muted"
                  type="button"
                  disabled
                >
                  {{ t('wiki.cancelling') }}
                </button>
                <button
                  v-else-if="raw.processingStatus === 'partial'"
                  class="btn-link"
                  type="button"
                  @click="reprocess(raw.id)"
                >
                  {{ t('wiki.resume') }}
                </button>
                <button
                  v-else-if="raw.processingStatus === 'failed' || raw.processingStatus === 'completed' || raw.processingStatus === 'cancelled'"
                  class="btn-link"
                  type="button"
                  @click="reprocess(raw.id)"
                >
                  {{ t('wiki.reprocess') }}
                </button>
                <button
                  v-if="raw.processingStatus !== 'uploading'"
                  class="btn-link"
                  type="button"
                  @click="downloadRaw(raw)"
                >
                  {{ t('wiki.download') }}
                </button>
                <button
                  v-if="canDeleteWiki"
                  class="btn-link danger"
                  type="button"
                  @click="deleteRaw(raw.id)"
                >
                  {{ t('common.delete') }}
                </button>
              </template>
            </div>
          </div>
          <!-- Keep processing progress directly under every active source row,
               including the initial queued/routing period. -->
          <JobStageBar
            v-if="isProcessingRaw(raw) && rawJobs[raw.id]"
            :ingest-mode="raw.ingestMode || 'wiki'"
            :stage="rawJobs[raw.id].stage"
            :status="rawJobs[raw.id].status"
            :current-model="rawJobs[raw.id].currentModelName ?? (rawJobs[raw.id].currentModelId ? `Model #${rawJobs[raw.id].currentModelId}` : undefined)"
            :is-fallback-active="rawJobs[raw.id].currentModelId != null && rawJobs[raw.id].currentModelId !== rawJobs[raw.id].primaryModelId"
            :error-code="rawJobs[raw.id].errorCode ?? undefined"
            :error-message="rawJobs[raw.id].errorMessage ?? undefined"
            :done="rawJobs[raw.id].done ?? raw.progressDone"
            :total="rawJobs[raw.id].total ?? raw.progressTotal"
            :started-at="rawJobs[raw.id].startedAt ?? undefined"
            @reprocess="reprocess(raw.id)"
            @repair="handleLocalRepair(raw.id)"
          />
        </div>
      </div>
    </div>

    <!-- Process all button -->
    <button
      v-if="props.showIngestControls && store.currentKB && store.rawMaterials.some(r => r.processingStatus === 'pending')"
      class="btn-primary process-btn"
      @click="processAll"
    >
      {{ t('wiki.processAll') }}
    </button>

    <!-- Add Text Modal -->
    <div v-if="showAddText" class="modal-overlay">
      <div class="modal-content">
        <h3 class="modal-title">{{ t('wiki.addText') }}</h3>
        <div class="form-group">
          <label>{{ t('wiki.materialTitle') }}</label>
          <input v-model="textTitle" type="text" class="form-input" />
        </div>
        <div class="form-group">
          <label>{{ t('wiki.materialContent') }}</label>
          <textarea v-model="textContent" class="form-input" rows="12" :placeholder="t('wiki.pasteContent')"></textarea>
        </div>
        <div class="modal-actions">
          <button class="btn-secondary" @click="showAddText = false">{{ t('common.cancel') }}</button>
          <button class="btn-primary" @click="handleAddText" :disabled="!textTitle.trim() || !textContent.trim()">
            {{ t('common.add') }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch, onBeforeUnmount } from 'vue'
import { useI18n } from 'vue-i18n'
import KeepOriginalButton from './KeepOriginalButton.vue'
import { appPath } from '@/utils/publicPath'
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import { useFileDrop } from '@/composables/useFileDrop'
import { ElMessageBox } from 'element-plus'
import { useWikiStore } from '@/stores/useWikiStore'
import type { WikiRawMaterial } from '@/stores/useWikiStore'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { wikiApi } from '@/api/index'
import type { WikiIngestMode } from '@/api/index'
import { useSourcePreview } from '@/composables/useSourcePreview'
import JobStageBar from './JobStageBar.vue'
import type { WikiProcessingJob } from '@/composables/useWikiJobPoller'

const props = withDefaults(defineProps<{
  /** The outer Config page has its own upload form; only show file management there. */
  showIngestControls?: boolean
}>(), {
  showIngestControls: true,
})

const { t } = useI18n()
const store = useWikiStore()
const workspace = useWorkspaceStore()
const { openSourcePreview } = useSourcePreview()

// Members can configure and process knowledge bases, while destructive
// operations remain behind the separate delete:wiki capability.
const canUploadWiki = computed(() => workspace.can('upload:wiki') || workspace.can('manage:wiki'))
const canManageWiki = computed(() => workspace.can('manage:wiki'))
const canDeleteWiki = computed(() => workspace.can('delete:wiki'))
const fileInput = ref<HTMLInputElement | null>(null)
const ingestMode = ref<WikiIngestMode>('auto')

// ---- Raw-material filtering + batch operations (issue #506) --------------
// Processing states and source types used to populate the filter dropdowns.
const RAW_STATUSES = ['pending', 'processing', 'completed', 'failed', 'partial', 'cancelled'] as const
const RAW_SOURCE_TYPES = ['text', 'pdf', 'docx', 'xlsx', 'pptx', 'html', 'image', 'url'] as const

// Local mirrors of the store's filter state; edits flow back through
// store.setRawFilters so background refreshes keep the filter applied.
const filterStatus = ref(store.rawFilters.status)
const filterSourceType = ref(store.rawFilters.sourceType)
const filterKeyword = ref(store.rawFilters.keyword)

const hasActiveFilter = computed(
  () => !!(filterStatus.value || filterSourceType.value || filterKeyword.value),
)
const failedCount = computed(
  () => store.rawMaterials.filter(r => r.processingStatus === 'failed').length,
)
const rawTableMaterials = computed(() => store.rawMaterials.slice().sort((a, b) => {
  const ap = isPinnedRaw(a) ? 1 : 0
  const bp = isPinnedRaw(b) ? 1 : 0
  if (ap !== bp) return bp - ap
  return rawSortTime(b) - rawSortTime(a)
}))

// Selected raw ids for batch ops. Keyed by String(id) — raw ids are Snowflake
// values and must stay strings (never coerce to number).
const selectedIds = ref<Set<string>>(new Set())
const batchBusy = ref(false)
const allSelected = computed(
  () => store.rawMaterials.length > 0
    && store.rawMaterials.every(r => selectedIds.value.has(String(r.id))),
)

function applyFilters() {
  if (!store.currentKB) return
  clearSelection()
  void store.setRawFilters(store.currentKB.id, {
    status: filterStatus.value,
    sourceType: filterSourceType.value,
    keyword: filterKeyword.value.trim(),
  })
}

function rawSortTime(raw: WikiRawMaterial) {
  const value = raw.updateTime || raw.lastProcessedAt || raw.createTime
  const time = value ? new Date(value).getTime() : 0
  return Number.isFinite(time) ? time : 0
}

function isPinnedRaw(raw: WikiRawMaterial) {
  return raw.processingStatus === 'processing'
    || raw.processingStatus === 'uploading'
    || cancellingIds.value.has(raw.id)
}

function rawDisplayTime(raw: WikiRawMaterial) {
  return formatDateTime(raw.updateTime || raw.lastProcessedAt || raw.createTime)
}

function formatDateTime(value?: string | null) {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  const now = new Date()
  const sameDay = date.getFullYear() === now.getFullYear()
    && date.getMonth() === now.getMonth()
    && date.getDate() === now.getDate()
  const time = `${pad(date.getHours())}:${pad(date.getMinutes())}`
  if (sameDay) return time
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${time}`
}

function formatFileSize(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  return `${(bytes / 1024 / 1024 / 1024).toFixed(1)} GB`
}

function ingestModeLabel(raw: Pick<WikiRawMaterial, 'ingestMode'>) {
  return raw.ingestMode === 'standard'
    ? t('wiki.ingestMode.standardShort')
    : raw.ingestMode === 'auto'
      ? t('wiki.ingestMode.autoShort')
      : raw.ingestMode === 'wiki'
        ? t('wiki.ingestMode.wikiShort')
        : t('wiki.ingestMode.legacy')
}

function rawStatusLabel(raw: WikiRawMaterial) {
  return cancellingIds.value.has(raw.id) && raw.processingStatus === 'processing'
    ? t('wiki.status.cancelling')
    : t(`wiki.status.${raw.processingStatus}`)
}

// Debounce keyword typing so we don't refetch on every keystroke.
let keywordTimer: ReturnType<typeof setTimeout> | null = null
watch(filterKeyword, () => {
  if (keywordTimer) clearTimeout(keywordTimer)
  keywordTimer = setTimeout(applyFilters, 350)
})

function clearFilters() {
  filterStatus.value = ''
  filterSourceType.value = ''
  filterKeyword.value = ''
  applyFilters()
}

function toggleSelect(rawId: number | string) {
  const key = String(rawId)
  const next = new Set(selectedIds.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  selectedIds.value = next
}

function toggleSelectAll() {
  if (allSelected.value) {
    selectedIds.value = new Set()
  } else {
    selectedIds.value = new Set(store.rawMaterials.map(r => String(r.id)))
  }
}

function clearSelection() {
  selectedIds.value = new Set()
}

async function batchReprocess() {
  if (!store.currentKB || selectedIds.value.size === 0) return
  const kbId = store.currentKB.id
  batchBusy.value = true
  try {
    const res: any = await wikiApi.batchReprocessRaw(kbId, { ids: [...selectedIds.value] })
    const d = res.data || res || {}
    mcToast.success(t('wiki.batch.reprocessDone', { n: d.processed ?? 0 }))
    clearSelection()
    await store.fetchRawMaterials(kbId)
    setTimeout(() => { store.fetchRawMaterials(kbId) }, 5000)
    setTimeout(() => { store.fetchRawMaterials(kbId) }, 15000)
  } catch (e) {
    mcToast.error(e instanceof Error ? e.message : String(e))
  } finally {
    batchBusy.value = false
  }
}

async function batchDelete() {
  if (!store.currentKB || selectedIds.value.size === 0) return
  const ok = await mcConfirm({
    title: t('wiki.batch.delete'),
    message: t('wiki.batch.deleteConfirm', { n: selectedIds.value.size }),
    confirmText: t('common.delete'),
    tone: 'danger',
  })
  if (!ok) return
  const kbId = store.currentKB.id
  batchBusy.value = true
  try {
    const res: any = await wikiApi.batchDeleteRaw(kbId, { ids: [...selectedIds.value] })
    const d = res.data || res || {}
    mcToast.success(t('wiki.batch.deleteDone', { n: d.deleted ?? 0 }))
    clearSelection()
    await store.fetchRawMaterials(kbId)
  } catch (e) {
    mcToast.error(e instanceof Error ? e.message : String(e))
  } finally {
    batchBusy.value = false
  }
}

async function retryAllFailed() {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  batchBusy.value = true
  try {
    const res: any = await wikiApi.batchReprocessRaw(kbId, { status: 'failed' })
    const d = res.data || res || {}
    mcToast.success(t('wiki.batch.reprocessDone', { n: d.processed ?? 0 }))
    clearSelection()
    await store.fetchRawMaterials(kbId)
    setTimeout(() => { store.fetchRawMaterials(kbId) }, 5000)
    setTimeout(() => { store.fetchRawMaterials(kbId) }, 15000)
  } catch (e) {
    mcToast.error(e instanceof Error ? e.message : String(e))
  } finally {
    batchBusy.value = false
  }
}

// Map a structured backend errorCode to a localized, user-friendly hint.
// Falls back to the raw backend message, then to a generic failure label, so
// the user always sees something meaningful — never a blank "failed" badge.
function friendlyError(raw: { errorCode?: string | null; errorMessage?: string | null }): string {
  const code = raw.errorCode
  if (code) {
    const key = `wiki.errorCode.${code}`
    const msg = t(key)
    if (msg !== key) return msg
  }
  return raw.errorMessage || t('wiki.errorCode.UNKNOWN')
}

// Same idea for the non-blocking warning surface (degraded-but-usable rows).
function friendlyWarning(raw: { warningCode?: string | null; warningMessage?: string | null }): string {
  const code = raw.warningCode
  if (code) {
    const key = `wiki.warningCode.${code}`
    const msg = t(key)
    if (msg !== key) return msg
  }
  return raw.warningMessage || t('wiki.warningCode.UNKNOWN')
}

// While raw materials are active, subscribe to the backend SSE progress stream.
// A slower polling fallback keeps the UI in sync if SSE reconnects or misses a
// terminal event. The database remains the source of truth.
let sse: EventSource | null = null
let fallbackTimer: number | null = null
let activeKbId: number | null = null

const hasProcessing = computed(() =>
  store.rawMaterials.some(r => r.processingStatus === 'processing' || r.processingStatus === 'pending')
)

function isProcessingRaw(raw: { processingStatus: string }): boolean {
  return raw.processingStatus === 'processing' || raw.processingStatus === 'pending'
}

function applyProgressEvent(payload: any) {
  if (!payload || payload.rawId == null) return
  const raw = store.rawMaterials.find(r => r.id === payload.rawId)
  if (!raw) return
  if (typeof payload.done === 'number') raw.progressDone = payload.done
  if (typeof payload.total === 'number') raw.progressTotal = payload.total
}

function openSse(kbId: number) {
  closeSse()
  activeKbId = kbId
  // Vite proxies /api to the backend, so EventSource can use a relative URL.
  const es = new EventSource(appPath(`/api/v1/wiki/knowledge-bases/${kbId}/progress`))
  sse = es

  es.addEventListener('raw.started', (ev: MessageEvent) => {
    try {
      const data = JSON.parse(ev.data)
      const raw = store.rawMaterials.find(r => r.id === data.rawId)
      if (raw) {
        raw.processingStatus = 'processing'
        raw.progressDone = 0
        raw.progressTotal = 0
      }
    } catch { /* ignore */ }
  })
  es.addEventListener('route.done', (ev: MessageEvent) => {
    try { applyProgressEvent(JSON.parse(ev.data)) } catch { /* ignore */ }
  })
  es.addEventListener('chunk.done', (ev: MessageEvent) => {
    try { applyProgressEvent(JSON.parse(ev.data)) } catch { /* ignore */ }
  })
  es.addEventListener('raw.completed', (ev: MessageEvent) => {
    try {
      const data = JSON.parse(ev.data)
      const raw = store.rawMaterials.find(r => r.id === data.rawId)
      if (raw) {
        raw.processingStatus = ['cancelled', 'partial'].includes(data.status) ? data.status : 'completed'
        if (typeof data.totalPages === 'number') {
          raw.progressDone = data.totalPages
          raw.progressTotal = data.totalPages
        }
      }
      // Clear stale job entry so JobStageBar hides
      delete rawJobs[data.rawId]
      if (store.currentKB) void store.refreshCurrentKB()
    } catch { /* ignore */ }
  })
  es.addEventListener('raw.failed', (ev: MessageEvent) => {
    try {
      const data = JSON.parse(ev.data)
      const raw = store.rawMaterials.find(r => r.id === data.rawId)
      if (raw) {
        raw.processingStatus = 'failed'
        // Surface the failure immediately from the event payload instead of
        // waiting for the refresh round-trip — and never drop it: a null
        // message would otherwise leave the user with a blank "failed" badge.
        if (typeof data.error === 'string') raw.errorMessage = data.error
        if (typeof data.errorCode === 'string') raw.errorCode = data.errorCode
      }
      // Clear stale job entry
      delete rawJobs[data.rawId]
      if (store.currentKB) void store.refreshCurrentKB()
    } catch { /* ignore */ }
  })
  es.addEventListener('raw.warning', (ev: MessageEvent) => {
    try {
      const data = JSON.parse(ev.data)
      const raw = store.rawMaterials.find(r => r.id === data.rawId)
      // A warning lands async after the material already completed, so the
      // refresh round-trip on raw.completed has already happened — apply it
      // live here, otherwise it would only appear on the next manual reload.
      if (raw) {
        if (typeof data.warning === 'string') raw.warningMessage = data.warning
        if (typeof data.warningCode === 'string') raw.warningCode = data.warningCode
      }
    } catch { /* ignore */ }
  })
  es.onerror = () => {
    // Browser EventSource auto-reconnects; just log
    // console.debug('Wiki SSE error/reconnect', kbId)
  }
}

function closeSse() {
  if (sse) {
    sse.close()
    sse = null
  }
  activeKbId = null
}

watch(
  () => [hasProcessing.value, store.currentKB?.id] as const,
  ([active, kbId]) => {
    if (active && kbId != null) {
      // SSE main channel
      if (activeKbId !== kbId) openSse(kbId)
      // 60s fallback polling
      if (fallbackTimer == null) {
        fallbackTimer = window.setInterval(() => {
          if (store.currentKB) void store.refreshCurrentKB()
        }, 60000)
      }
    } else {
      closeSse()
      if (fallbackTimer != null) {
        clearInterval(fallbackTimer)
        fallbackTimer = null
      }
    }
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  closeSse()
  if (fallbackTimer != null) {
    clearInterval(fallbackTimer)
    fallbackTimer = null
  }
  // Stop the per-raw job poller too. Without this the setTimeout chain keeps
  // running after the panel unmounts (e.g. switching to the config tab while a
  // raw is still processing), calling refreshCurrentKB() every 3s and snapping
  // the user back to this tab.
  if (jobPoller != null) {
    clearTimeout(jobPoller)
    jobPoller = null
  }
})

// RFC-033: Job polling per raw material
const rawJobs = reactive<Record<number, WikiProcessingJob>>({})
let jobPoller: ReturnType<typeof setTimeout> | null = null

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'partial', 'cancelled'])

// Local optimistic state: rows the user has just clicked "cancel" on.
// Backend cancellation is observed at the next abort checkpoint (which can
// take 10+ seconds while a route-phase LLM call is in flight), so without
// this set the click looks unresponsive — the button stays the same and
// the badge keeps reading "处理中". Cleared as soon as the row's status
// transitions out of "processing" via the next fetchRawMaterials.
const cancellingIds = ref(new Set<number>())

async function pollJobs() {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  const processingRaws = store.rawMaterials.filter(
    r => r.processingStatus === 'processing' || r.processingStatus === 'pending'
  )
  let anyTerminal = false
  for (const raw of processingRaws) {
    try {
      const res: any = await wikiApi.getWikiJobs(kbId, raw.id)
      const list = res.data || res || []
      if (list.length > 0) {
        const job = list[0]
        rawJobs[raw.id] = job
        if (TERMINAL_STATUSES.has(job.status)) {
          anyTerminal = true
        }
      }
    } catch { /* ignore */ }
  }
  // When any job reaches terminal, refresh wiki metadata, pages, and raw badges.
  if (anyTerminal) {
    await store.refreshCurrentKB()
  }
  // Continue polling while there are still processing/pending raws
  const stillActive = store.rawMaterials.some(
    r => r.processingStatus === 'processing' || r.processingStatus === 'pending'
  )
  if (stillActive) {
    jobPoller = setTimeout(pollJobs, 3000)
  }
}

watch(hasProcessing, (active) => {
  if (active) pollJobs()
  else if (jobPoller) { clearTimeout(jobPoller); jobPoller = null }
}, { immediate: true })

// Clear the optimistic "cancelling" flag for any row that has left the
// 'processing' state — the backend has written the terminal status, so
// the badge and action buttons can now reflect reality.
watch(() => store.rawMaterials, (rows) => {
  if (cancellingIds.value.size === 0) return
  const next = new Set(cancellingIds.value)
  for (const r of rows) {
    if (r.processingStatus !== 'processing' && next.has(r.id)) {
      next.delete(r.id)
    }
  }
  if (next.size !== cancellingIds.value.size) {
    cancellingIds.value = next
  }
}, { deep: true })

// Prune batch selections that no longer exist after a refresh (deleted rows,
// or rows filtered out of the current view).
watch(() => store.rawMaterials, (rows) => {
  if (selectedIds.value.size === 0) return
  const present = new Set(rows.map(r => String(r.id)))
  const next = new Set([...selectedIds.value].filter(id => present.has(id)))
  if (next.size !== selectedIds.value.size) selectedIds.value = next
})

async function handleLocalRepair(rawId: number) {
  if (!store.currentKB) return
  // For local repair, we'd need a page slug. For now, reprocess the raw material.
  await reprocess(rawId)
}

const showAddText = ref(false)
const textTitle = ref('')
const textContent = ref('')
const dirPath = ref(store.currentKB?.sourceDirectory || '')
const scanning = ref(false)
const scanResult = ref<{ scanned: number; added: number; skipped: number; errors?: string[] } | null>(null)

// ─── Per-KB auto-sync (source watcher) ────────────────────────────────────────
// Auto-sync periodically scans the directory above. It runs only when the
// server-global master switch (watcher.globalEnabled, ops-controlled) AND this
// KB's toggle (watcher.kbEnabled) are both on. When the global switch is off the
// toggle is disabled with a hint — there's nothing a non-ops user can do here.
const watcher = reactive({
  globalEnabled: false,
  kbEnabled: false,
  intervalMs: 0,
  sourceType: null as string | null,
  busy: false,
})
async function loadWatcher(kbId: number) {
  try {
    const res: any = await wikiApi.getSourceWatcher(kbId)
    const d = res?.data ?? res
    watcher.globalEnabled = !!d.watcherEnabled
    watcher.kbEnabled = !!d.kbWatcherEnabled
    watcher.intervalMs = d.intervalMs || 0
    watcher.sourceType = d.sourceType || null
  } catch { /* leave defaults; auto-sync UI just shows disabled */ }
}
async function toggleWatcher(next: boolean) {
  if (!store.currentKB) return
  watcher.busy = true
  try {
    await wikiApi.setWatcherEnabled(store.currentKB.id, next)
    watcher.kbEnabled = next
    mcToast.success(t('common.saved'))
  } catch (e: any) {
    mcToast.error(e?.response?.data?.message || t('wiki.sources.toggleFailed'))
  } finally {
    watcher.busy = false
  }
}
watch(() => store.currentKB?.id, (id) => {
  if (id) {
    dirPath.value = store.currentKB?.sourceDirectory || ''
    void loadWatcher(id as number)
  }
}, { immediate: true })

// ─── Drag-over state ──────────────────────────────────────────────────────────
const { isDragging, onDragEnter, onDragLeave, onDrop: handleDrop } = useFileDrop(uploadDroppedFiles)

async function uploadDroppedFiles(event: DragEvent) {
  if (!event.dataTransfer?.files || !store.currentKB) return
  const kbId = store.currentKB.id
  await Promise.all(Array.from(event.dataTransfer.files).map(f => uploadFile(kbId, f)))
}

// ─── Optimistic upload items ──────────────────────────────────────────────────
interface UploadingFile {
  tempId: string
  name: string
  httpPct: number
  status: 'uploading' | 'error'
  errorMsg?: string
}

const uploadingFiles = ref<UploadingFile[]>([])
let tempIdCounter = 0

function addUploadingFile(name: string): UploadingFile {
  const item: UploadingFile = {
    tempId: `upload-${++tempIdCounter}`,
    name,
    httpPct: 0,
    status: 'uploading',
  }
  uploadingFiles.value.push(item)
  return item
}

function removeUploadingFile(tempId: string) {
  const idx = uploadingFiles.value.findIndex(f => f.tempId === tempId)
  if (idx >= 0) uploadingFiles.value.splice(idx, 1)
}

// ─── Upload helpers ───────────────────────────────────────────────────────────
async function uploadFile(kbId: number, file: File) {
  const item = addUploadingFile(file.name)
  try {
    await store.uploadRawFile(kbId, file, (pct) => {
      item.httpPct = pct
    }, ingestMode.value)
    // Success: real item was added to store.rawMaterials, remove the optimistic placeholder
    removeUploadingFile(item.tempId)
  } catch (err: any) {
    if (err?.name === 'AbortError') { removeUploadingFile(item.tempId); return }
    item.status = 'error'
    item.errorMsg = err?.response?.data?.message || err?.message || t('wiki.uploadFailed', { name: file.name })
    mcToast.error((item.errorMsg || '上传失败').replace('MATERIAL_BUSY: ', ''))
  }
}

function triggerFileInput() {
  fileInput.value?.click()
}

async function handleFileSelect(event: Event) {
  const input = event.target as HTMLInputElement
  if (!input.files || !store.currentKB) return
  const kbId = store.currentKB.id
  // Upload all files concurrently
  await Promise.all(Array.from(input.files).map(f => uploadFile(kbId, f)))
  input.value = ''
}


async function handleAddText() {
  if (!store.currentKB) return
  try {
    await store.addRawText(store.currentKB.id, textTitle.value, textContent.value, ingestMode.value)
  } catch (error: any) {
    if (error?.name !== 'AbortError') mcToast.error(error?.message?.replace('MATERIAL_BUSY: ', '') || '添加失败')
    return
  }
  showAddText.value = false
  textTitle.value = ''
  textContent.value = ''
}

async function reprocess(rawId: number) {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  await wikiApi.reprocessRaw(kbId, rawId)
  // Immediately mark local state as processing so SSE connects and progress bar shows
  const raw = store.rawMaterials.find(r => r.id === rawId)
  if (raw) {
    raw.processingStatus = 'processing'
    raw.progressDone = 0
    raw.progressTotal = 0
  }
  // Clear stale job entry
  delete rawJobs[rawId]
  await store.fetchRawMaterials(kbId)
  // Delayed re-fetch to catch final status if processing finishes before SSE connects
  setTimeout(() => { store.fetchRawMaterials(kbId) }, 5000)
  setTimeout(() => { store.fetchRawMaterials(kbId) }, 15000)
}

async function refreshSwitchedRaw(kbId: number) {
  if (store.currentKB?.id === kbId) await store.fetchRawMaterials(kbId)
}

async function reidentifyRaw(rawId: number) {
  if (!store.currentKB) return
  const confirmed = await mcConfirm({ title: '重新识别入库方式',
    message: '将重新分析文件并选择入库方式。整理成功后替换旧结果，失败或取消则保留已有知识。是否继续？',
    confirmText: '重新识别', tone: 'primary' })
  if (!confirmed) return
  try {
    await wikiApi.changeRawMode(store.currentKB.id, rawId, 'auto')
    await store.fetchRawMaterials(store.currentKB.id)
  } catch (error: any) { mcToast.error(error?.message?.replace('MATERIAL_BUSY: ', '') || '重新识别失败') }
}

async function deleteRaw(rawId: number) {
  if (!store.currentKB) return
  await wikiApi.deleteRaw(store.currentKB.id, rawId)
  await store.fetchRawMaterials(store.currentKB.id)
}

async function renameRaw(raw: WikiRawMaterial) {
  if (!store.currentKB) return
  try {
    const result = await ElMessageBox.prompt('请输入新的文件名称', '重命名原文件', {
      inputValue: raw.title,
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空',
      confirmButtonText: '保存',
      cancelButtonText: t('common.cancel'),
    })
    const title = String(result.value || '').trim()
    if (!title || title === raw.title) return
    await wikiApi.updateRaw(store.currentKB.id, raw.id, { title })
    mcToast.success('已重命名')
    await store.fetchRawMaterials(store.currentKB.id)
  } catch (e: any) {
    if (e === 'cancel' || e === 'close') return
    mcToast.error(e?.response?.data?.message || e?.message || '重命名失败')
  }
}

async function cancelRaw(rawId: number) {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  // Optimistic flag — drives the spinner button and "正在取消…" badge text
  // so the click is visibly registered even if the pipeline is currently
  // mid-LLM call and won't reach its next abort checkpoint for several seconds.
  cancellingIds.value.add(rawId)
  try {
    await wikiApi.cancelRaw(kbId, rawId)
  } catch (e) {
    // Roll back the optimistic state if the call itself failed (auth /
    // network error). Without this the button would stay stuck in the
    // cancelling state forever.
    cancellingIds.value.delete(rawId)
    throw e
  }
  // Re-fetch periodically so the row's status flips from 'processing' to
  // 'cancelled' as soon as the pipeline observes the flag and writes its
  // terminal status — at which point the watch below clears the flag.
  await store.fetchRawMaterials(kbId)
  setTimeout(() => { store.fetchRawMaterials(kbId) }, 5000)
  setTimeout(() => { store.fetchRawMaterials(kbId) }, 15000)
}

async function downloadRaw(raw: { id: number; title?: string }) {
  if (!store.currentKB) return
  try {
    // The http interceptor returns the raw body for non-R-shaped responses,
    // so this resolves directly to the Blob (no .data unwrap needed).
    const blob = (await wikiApi.downloadRaw(store.currentKB.id, raw.id)) as unknown as Blob
    let filename = raw.title && raw.title.trim().length > 0 ? raw.title : `raw-${raw.id}`
    if (!filename.includes('.')) filename += '.txt'
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    document.body.appendChild(a)
    a.click()
    a.remove()
    // Revoke on next tick — some browsers cancel the in-flight download if we
    // revoke synchronously before the click handler returns.
    setTimeout(() => URL.revokeObjectURL(url), 0)
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e)
    mcToast.error(`${t('wiki.downloadFailed')}: ${msg}`)
  }
}

function previewRaw(raw: { id: number; title?: string }) {
  if (!store.currentKB) return
  openSourcePreview({
    kbId: String(store.currentKB.id),
    rawId: String(raw.id),
    title: raw.title,
  })
}

async function processAll() {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  await wikiApi.processKB(kbId)
  // Mark all pending materials as processing so SSE connects
  store.rawMaterials
    .filter(r => r.processingStatus === 'pending')
    .forEach(r => { r.processingStatus = 'processing'; r.progressDone = 0; r.progressTotal = 0 })
  await store.fetchRawMaterials(kbId)
  setTimeout(() => { store.fetchRawMaterials(kbId) }, 5000)
}

function toggleRawFilter(rawId: number) {
  if (!store.currentKB) return
  const kbId = store.currentKB.id
  if (store.selectedRawId === rawId) {
    store.clearRawFilter(kbId)
  } else {
    store.filterPagesByRaw(kbId, rawId)
  }
}

async function handleScanDir() {
  if (!store.currentKB || !dirPath.value.trim()) return
  scanning.value = true
  scanResult.value = null
  try {
    // Save directory path first
    await wikiApi.setSourceDirectory(store.currentKB.id, dirPath.value.trim())
    // Trigger scan
    const result = await store.scanDirectory(store.currentKB.id)
    scanResult.value = result
  } catch (e: any) {
    const msg = e?.response?.data?.message || e?.message || t('wiki.scanFailed')
    mcToast.error(msg)
  } finally {
    scanning.value = false
  }
}
</script>

<style scoped>
.raw-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ingest-mode-card { padding: 12px; border: 1px solid var(--mc-border-light); border-radius: 14px; background: var(--mc-bg-muted); }
.ingest-mode-title { margin-bottom: 8px; color: var(--mc-text-secondary); font-size: 12px; font-weight: 700; }
.ingest-mode-options { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.ingest-mode-option { display: flex; align-items: flex-start; gap: 8px; padding: 10px; border: 1px solid var(--mc-border); border-radius: 11px; background: var(--mc-bg-elevated); cursor: pointer; transition: border-color .15s, background .15s; }
.ingest-mode-option.active { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.ingest-mode-option input { margin-top: 3px; accent-color: var(--mc-primary); }
.ingest-mode-option span { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.ingest-mode-option strong { color: var(--mc-text-primary); font-size: 12px; }
.ingest-mode-option small { color: var(--mc-text-tertiary); font-size: 11px; line-height: 1.45; }

/* Buttons */
.btn-primary { display: inline-flex; align-items: center; gap: 6px; padding: 8px 16px; background: var(--mc-primary); color: white; border: none; border-radius: 10px; font-size: 14px; font-weight: 500; cursor: pointer; }
.btn-primary:hover { background: var(--mc-primary-hover); }
.btn-primary:disabled { background: var(--mc-border); cursor: not-allowed; }
.btn-secondary { display: inline-flex; align-items: center; gap: 6px; padding: 8px 16px; background: var(--mc-bg-elevated); color: var(--mc-text-primary); border: 1px solid var(--mc-border); border-radius: 10px; font-size: 14px; cursor: pointer; white-space: nowrap; }
.btn-secondary:hover { background: var(--mc-bg-sunken); }

/* Directory scan */
.dir-scan-row { display: flex; gap: 10px; align-items: center; }

/* Auto-sync (per-KB source watcher) */
.auto-sync-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-top: -4px; }
.auto-sync-toggle { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; color: var(--mc-text-secondary); cursor: pointer; }
.auto-sync-toggle.disabled { opacity: 0.55; cursor: not-allowed; }
.auto-sync-toggle input { cursor: inherit; }
.auto-sync-meta { font-size: 12px; color: var(--mc-text-tertiary); font-variant-numeric: tabular-nums; }
.auto-sync-hint { font-size: 12px; color: var(--mc-text-tertiary); }
.dir-input-wrap { flex: 1; display: flex; align-items: center; gap: 8px; padding: 8px 12px; border: 1px solid var(--mc-border); border-radius: 12px; background: var(--mc-bg-elevated); color: var(--mc-text-tertiary); }
.dir-input-wrap:focus-within { border-color: var(--mc-primary); box-shadow: 0 0 0 2px rgba(217,119,87,0.1); }
.dir-input { flex: 1; border: none; background: transparent; font-size: 13px; color: var(--mc-text-primary); outline: none; }
.dir-input::placeholder { color: var(--mc-text-tertiary); }
.scan-result { font-size: 12px; color: var(--mc-text-secondary); padding: 8px 10px; background: rgba(90,138,90,0.1); border-radius: 10px; }
.scan-errors { margin-top: 6px; display: flex; flex-direction: column; gap: 2px; }
.scan-error-item { color: var(--mc-danger); font-size: 11px; }

/* Upload row: zone + add text side by side */
.upload-row { display: flex; gap: 12px; align-items: stretch; }
.upload-zone {
  flex: 1;
  border: 1px dashed var(--mc-border);
  border-radius: 16px;
  padding: 18px 20px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s, box-shadow 0.15s;
  display: flex;
  align-items: center;
  gap: 12px;
  color: var(--mc-text-tertiary);
}
.upload-zone:hover { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.upload-zone.is-dragging {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  box-shadow: 0 0 0 3px rgba(217,119,87,0.15);
  color: var(--mc-primary);
}
.upload-zone.is-uploading {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  cursor: default;
  pointer-events: none;
}
.upload-zone svg { flex-shrink: 0; }
.upload-text { display: flex; flex-direction: column; gap: 2px; }
.upload-label { font-size: 14px; color: var(--mc-text-secondary); }
.upload-hint { font-size: 12px; color: var(--mc-text-tertiary); }
.add-text-btn { flex-shrink: 0; }

/* Spinner animation for uploading state */
.upload-spinner {
  flex-shrink: 0;
  animation: spin 1s linear infinite;
  color: var(--mc-primary);
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}

/* Raw list */
.raw-list { display: flex; flex-direction: column; gap: 8px; padding-top: 4px; }
.raw-list-title { font-size: 12px; font-weight: 600; text-transform: uppercase; letter-spacing: 0.05em; color: var(--mc-text-tertiary); margin-bottom: 4px; }
.empty-hint { text-align: center; padding: 24px 0; font-size: 14px; color: var(--mc-text-tertiary); }

.raw-item { display: flex; flex-direction: column; gap: 8px; padding: 12px 14px; background: linear-gradient(180deg, var(--mc-bg-elevated), var(--mc-bg-muted)); border: 1px solid var(--mc-border-light); border-radius: 14px; font-size: 13px; transition: border-color 0.15s, transform 0.15s; cursor: pointer; }
.raw-item:hover { border-color: var(--mc-border); transform: translateY(-1px); }
.raw-item--active { border-color: var(--mc-primary) !important; background: var(--mc-primary-bg) !important; transform: translateY(-1px); }
.raw-item--uploading { cursor: default; opacity: 0.85; }
.raw-item--uploading:hover { transform: none; border-color: var(--mc-border-light); }
.raw-item-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; }

.raw-item-info { display: flex; align-items: center; gap: 8px; flex: 1; min-width: 0; }
.raw-item-title { font-weight: 500; color: var(--mc-text-primary); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.raw-item-type { font-size: 10px; padding: 2px 6px; background: var(--mc-bg-sunken); border-radius: 4px; text-transform: uppercase; color: var(--mc-text-tertiary); letter-spacing: 0.02em; }
.ingest-mode-chip { flex-shrink: 0; padding: 2px 6px; border-radius: 999px; font-size: 10px; font-weight: 600; }
.ingest-mode-chip.standard { color: var(--mc-success); background: color-mix(in srgb, var(--mc-success) 13%, transparent); }
.ingest-mode-chip.auto { color: var(--mc-warning); background: color-mix(in srgb, var(--mc-warning) 13%, transparent); }
.ingest-mode-chip.wiki { color: var(--mc-primary); background: var(--mc-primary-bg); }
.raw-item-meta { display: flex; align-items: center; gap: 8px; flex-shrink: 0; }
.raw-item-actions { display: flex; gap: 4px; flex-shrink: 0; }
.error-hint { font-size: 11px; color: var(--mc-danger); max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.warning-hint { font-size: 11px; color: var(--mc-warning, #d98e00); max-width: 220px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.page-count-chip { display: inline-flex; align-items: center; gap: 3px; font-size: 11px; font-weight: 500; color: var(--mc-text-secondary); background: var(--mc-bg-sunken); border-radius: 9999px; padding: 2px 7px; }

.raw-table {
  overflow: hidden;
  border: 1px solid var(--mc-border-light);
  border-radius: 16px;
  background: var(--mc-bg-elevated);
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.04);
}
.raw-table-head,
.raw-table-row {
  display: grid;
  grid-template-columns: minmax(260px, 1.9fr) minmax(105px, .72fr) minmax(118px, .78fr) minmax(170px, 1.1fr) minmax(220px, 1.25fr);
  align-items: center;
  gap: 12px;
}
.raw-table-head {
  min-height: 38px;
  padding: 0 16px;
  border-bottom: 1px solid var(--mc-border-light);
  background: linear-gradient(180deg, var(--mc-bg-muted), var(--mc-bg-elevated));
  color: var(--mc-text-tertiary);
  font-size: 12px;
  font-weight: 700;
}
.raw-table-item {
  border-bottom: 1px solid var(--mc-border-light);
  background: var(--mc-bg-elevated);
  cursor: pointer;
  transition: background .15s, box-shadow .15s;
}
.raw-table-item:last-child { border-bottom: none; }
.raw-table-item:hover { background: var(--mc-bg-muted); }
.raw-table-item--active {
  background: var(--mc-primary-bg);
  box-shadow: inset 3px 0 0 var(--mc-primary);
}
.raw-table-item--pinned {
  background: color-mix(in srgb, var(--mc-warning, #d98e00) 8%, var(--mc-bg-elevated));
}
.raw-table-item--pinned:hover {
  background: color-mix(in srgb, var(--mc-warning, #d98e00) 11%, var(--mc-bg-elevated));
}
.raw-table-row {
  min-height: 58px;
  padding: 10px 16px;
}
.raw-col { min-width: 0; }
.raw-col-name {
  display: flex;
  align-items: center;
  gap: 10px;
}
.raw-col-time {
  color: var(--mc-text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.raw-col-mode,
.raw-col-status,
.raw-col-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}
.raw-col-actions {
  justify-content: flex-end;
  row-gap: 3px;
}
.raw-file-icon {
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 11px;
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}
.raw-file-icon.pdf { color: #dc2626; background: rgba(220, 38, 38, .08); }
.raw-file-icon.docx { color: #2563eb; background: rgba(37, 99, 235, .08); }
.raw-file-icon.xlsx { color: #16a34a; background: rgba(22, 163, 74, .08); }
.raw-file-icon.pptx { color: #ea580c; background: rgba(234, 88, 12, .08); }
.raw-file-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.raw-file-title {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--mc-text-primary);
  font-size: 13.5px;
  font-weight: 650;
}
.raw-file-sub {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  overflow: hidden;
  color: var(--mc-text-tertiary);
  font-size: 11px;
  white-space: nowrap;
}
.raw-file-sub > span + span::before {
  content: '·';
  margin-right: 7px;
  color: var(--mc-border);
}
.btn-link {
  padding: 3px 4px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 600;
  line-height: 1.4;
  cursor: pointer;
}
.btn-link:hover:not(:disabled) {
  background: var(--mc-primary-bg);
}
.btn-link.danger { color: var(--mc-danger); }
.btn-link.danger:hover:not(:disabled) { background: var(--mc-danger-bg); }
.btn-link.muted,
.btn-link:disabled {
  color: var(--mc-text-tertiary);
  cursor: not-allowed;
}

/* Two-phase digest progress bar (RFC-012 M2 v2 UI) */
.raw-progress { display: flex; align-items: center; gap: 10px; padding: 0 16px 12px 60px; }
.raw-progress-track { flex: 1; height: 4px; background: var(--mc-bg-sunken); border-radius: 9999px; overflow: hidden; position: relative; }
.raw-progress-fill { height: 100%; background: var(--mc-primary); border-radius: 9999px; transition: width 0.3s ease; }
.raw-progress-fill.indeterminate {
  width: 30%;
  position: absolute;
  left: 0;
  animation: raw-progress-slide 1.6s ease-in-out infinite;
}
@keyframes raw-progress-slide {
  0%   { transform: translateX(-100%); }
  50%  { transform: translateX(170%); }
  100% { transform: translateX(330%); }
}
.raw-progress-label { font-size: 11px; color: var(--mc-text-tertiary); font-variant-numeric: tabular-nums; flex-shrink: 0; min-width: 56px; text-align: right; }

/* Icon button */
.btn-icon { width: 30px; height: 30px; border: 1px solid var(--mc-border-light); background: var(--mc-bg-elevated); cursor: pointer; border-radius: 8px; color: var(--mc-text-secondary); transition: all 0.15s; display: flex; align-items: center; justify-content: center; }
.btn-icon:hover { background: var(--mc-bg-sunken); color: var(--mc-primary); border-color: var(--mc-border); }
.btn-icon-danger:hover { background: var(--mc-danger-bg); color: var(--mc-danger); border-color: var(--mc-danger); }
.btn-icon-resume { color: var(--mc-primary); border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.btn-icon-resume:hover { background: var(--mc-primary); color: #fff; border-color: var(--mc-primary); }

/* Status badges */
.status-badge { font-size: 10px; padding: 2px 8px; border-radius: 9999px; text-transform: uppercase; font-weight: 500; letter-spacing: 0.02em; display: inline-flex; align-items: center; gap: 4px; }
.status-badge.pending { background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); }
.status-badge.uploading { background: rgba(59, 130, 246, 0.12); color: #3b82f6; }
.status-badge.processing { background: var(--mc-primary-bg); color: var(--mc-primary); }
.status-badge.completed { background: rgba(90, 138, 90, 0.15); color: var(--mc-success); }
.status-badge.partial { background: rgba(217, 119, 87, 0.15); color: var(--mc-primary); }
.status-badge.failed { background: var(--mc-danger-bg); color: var(--mc-danger); }
.status-badge.cancelled { background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); }
.status-badge.cancelling { background: var(--mc-bg-sunken); color: var(--mc-text-secondary); }

/* 环形加载条动画 */
.status-spinner {
  animation: spin 1s linear infinite;
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}

.btn-icon.btn-icon-cancelling { cursor: default; opacity: 0.7; }
.btn-icon.btn-icon-cancelling .spinner { animation: rmp-spin 0.9s linear infinite; }
@keyframes rmp-spin { to { transform: rotate(360deg); } }

/* Process button */
.process-btn { width: 100%; justify-content: center; margin-top: 16px; }

/* Modal */
.modal-overlay { position: fixed; inset: 0; background: rgba(0,0,0,0.4); display: flex; align-items: center; justify-content: center; z-index: 1000; padding: 20px; }
.modal-content { background: var(--mc-bg-elevated); border: 1px solid var(--mc-border); border-radius: 16px; width: 100%; max-width: 640px; padding: 24px; max-height: 80vh; overflow-y: auto; box-shadow: 0 20px 60px rgba(0,0,0,0.15); }
.modal-title { font-size: 18px; font-weight: 600; color: var(--mc-text-primary); margin: 0 0 16px; }

/* Form */
.form-group { margin-bottom: 16px; }
.form-group label { display: block; font-size: 13px; font-weight: 500; margin-bottom: 6px; color: var(--mc-text-secondary); }
.form-input { width: 100%; padding: 8px 12px; border: 1px solid var(--mc-border); border-radius: 8px; font-size: 14px; background: var(--mc-bg-sunken); color: var(--mc-text-primary); outline: none; font-family: inherit; }
.form-input:focus { border-color: var(--mc-primary); box-shadow: 0 0 0 2px rgba(217,119,87,0.1); }

.modal-actions { display: flex; justify-content: flex-end; gap: 10px; margin-top: 16px; }

@media (max-width: 768px) {
  .ingest-mode-options {
    grid-template-columns: 1fr;
  }
  .upload-row,
  .dir-scan-row {
    flex-direction: column;
  }

  .add-text-btn,
  .dir-scan-row > .btn-secondary,
  .process-btn {
    width: 100%;
    justify-content: center;
  }

  .raw-item {
    align-items: flex-start;
    flex-direction: column;
  }

  .raw-table-head {
    display: none;
  }
  .raw-table-row {
    grid-template-columns: 1fr;
    align-items: flex-start;
    gap: 8px;
    padding: 12px;
  }
  .raw-col-time,
  .raw-col-mode,
  .raw-col-status,
  .raw-col-actions {
    padding-left: 44px;
  }
  .raw-col-actions {
    justify-content: flex-start;
  }
  .raw-progress {
    padding-left: 56px;
  }

  .raw-item-meta,
  .raw-item-actions {
    width: 100%;
    justify-content: space-between;
  }
}

/* ---- Filter bar + batch operations (issue #506) ---- */
.raw-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.raw-filters {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.raw-filter-select,
.raw-filter-input {
  padding: 5px 10px;
  font-size: 12px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
}
.raw-filter-input { min-width: 140px; }
.raw-filter-select:focus,
.raw-filter-input:focus { outline: none; border-color: var(--mc-primary); }
.btn-text {
  padding: 4px 8px;
  font-size: 12px;
  background: none;
  border: none;
  color: var(--mc-primary);
  cursor: pointer;
  border-radius: 6px;
}
.btn-text:hover:not(:disabled) { background: var(--mc-bg-sunken); }
.btn-text:disabled { color: var(--mc-text-tertiary); cursor: not-allowed; }
.btn-danger-text { color: var(--mc-danger, #e05252); }
.raw-selection-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px;
  margin-bottom: 8px;
  background: var(--mc-bg-sunken);
  border-radius: 8px;
}
.raw-select-all {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--mc-text-secondary);
  cursor: pointer;
}
.raw-selection-actions { display: inline-flex; align-items: center; gap: 4px; }
.raw-select-box {
  display: inline-flex;
  align-items: center;
  margin-right: 8px;
  cursor: pointer;
}

/* Readonly mode optimizations */
.raw-panel--readonly {
  gap: 10px;
}
.raw-panel--readonly .raw-list {
  padding-top: 0;
  gap: 6px;
}
.raw-panel--readonly .raw-list-title {
  font-size: 13px;
  margin-bottom: 8px;
  color: var(--mc-text-secondary);
}
.raw-panel--readonly .raw-item {
  padding: 10px 14px;
  gap: 6px;
}
.raw-panel--readonly .raw-item:hover {
  transform: none;
}
.raw-panel--readonly .raw-item--active {
  transform: none;
}
.raw-panel--readonly .empty-hint {
  padding: 40px 0;
  font-size: 15px;
}
</style>
