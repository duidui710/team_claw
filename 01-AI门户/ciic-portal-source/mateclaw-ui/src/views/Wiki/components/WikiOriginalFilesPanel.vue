<template>
  <section class="original-files">
    <div class="original-files__intro">
      <div>
        <h2>{{ t('wiki.originalFiles.title') }}</h2>
        <p>{{ t('wiki.originalFiles.description') }}</p>
      </div>
      <span class="original-files__count">{{ materials.length }}</span>
    </div>

    <div class="original-files__table">
      <div class="original-files__head">
        <span class="original-files__col original-files__col--name">名称</span>
        <span class="original-files__col original-files__col--time">修改时间</span>
        <span class="original-files__col original-files__col--mode">文件处理方式</span>
        <span class="original-files__col original-files__col--status">状态</span>
        <span class="original-files__col original-files__col--action">编辑</span>
      </div>
      <button
        v-for="raw in materials"
        :key="String(raw.id)"
        type="button"
        class="original-file"
        :class="{ 'original-file--pinned': raw.processingStatus === 'processing' || raw.processingStatus === 'uploading' }"
        :disabled="raw.processingStatus === 'uploading'"
        @click="previewRaw(raw)"
      >
        <span class="original-files__col original-files__col--name">
          <span class="original-file__icon" :class="raw.sourceType" aria-hidden="true">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
              <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/>
              <polyline points="14 2 14 8 20 8"/>
            </svg>
          </span>
          <span class="original-file__body">
            <strong :title="raw.title">{{ raw.title }}</strong>
            <span class="original-file__meta">
              <span>{{ raw.sourceType }}</span>
              <span v-if="raw.fileSize > 0">{{ formatFileSize(raw.fileSize) }}</span>
              <span v-if="raw.pageCount != null && raw.pageCount > 0">{{ raw.pageCount }} 页</span>
            </span>
          </span>
        </span>
        <span class="original-files__col original-files__col--time">{{ formatDateTime(raw.updateTime || raw.lastProcessedAt || raw.createTime) }}</span>
        <span class="original-files__col original-files__col--mode">
          <span class="original-file__mode" :class="raw.ingestMode || 'wiki'">{{ ingestModeLabel(raw) }}</span>
        </span>
        <span class="original-files__col original-files__col--status">
          <span class="original-file__status" :class="raw.processingStatus">
            {{ t(`wiki.status.${raw.processingStatus}`) }}
          </span>
        </span>
        <span class="original-files__col original-files__col--action original-file__action">
          {{ t('wiki.originalFiles.preview') }}
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <path d="M9 18l6-6-6-6"/>
          </svg>
        </span>
      </button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { WikiRawMaterial } from '@/stores/useWikiStore'
import { useWikiStore } from '@/stores/useWikiStore'
import { useSourcePreview } from '@/composables/useSourcePreview'

defineProps<{ materials: WikiRawMaterial[] }>()

const { t } = useI18n()
const store = useWikiStore()
const { openSourcePreview } = useSourcePreview()

function previewRaw(raw: WikiRawMaterial) {
  if (!store.currentKB || raw.processingStatus === 'uploading') return
  openSourcePreview({
    kbId: String(store.currentKB.id),
    rawId: String(raw.id),
    title: raw.title,
  })
}

function formatFileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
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

function ingestModeLabel(raw: Pick<WikiRawMaterial, 'ingestMode'>) {
  return raw.ingestMode === 'standard'
    ? t('wiki.ingestMode.standardShort')
    : raw.ingestMode === 'auto'
      ? t('wiki.ingestMode.autoShort')
      : raw.ingestMode === 'wiki'
        ? t('wiki.ingestMode.wikiShort')
        : t('wiki.ingestMode.legacy')
}
</script>

<style scoped>
.original-files { display: flex; flex-direction: column; gap: 18px; min-height: 100%; }
.original-files__intro { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; padding: 4px 2px 16px; border-bottom: 1px solid var(--mc-border-light); }
.original-files__intro h2 { margin: 0 0 6px; color: var(--mc-text-primary); font-size: 19px; font-weight: 700; }
.original-files__intro p { margin: 0; color: var(--mc-text-secondary); font-size: 13px; line-height: 1.6; }
.original-files__count { min-width: 28px; height: 28px; padding: 0 9px; display: inline-flex; align-items: center; justify-content: center; border-radius: 999px; background: var(--mc-primary-bg); color: var(--mc-primary); font-size: 12px; font-weight: 700; }
.original-files__table { overflow: hidden; border: 1px solid var(--mc-border-light); border-radius: 16px; background: var(--mc-bg-elevated); box-shadow: 0 10px 28px rgba(15, 23, 42, 0.04); }
.original-files__head,
.original-file {
  display: grid;
  grid-template-columns: minmax(250px, 1.9fr) minmax(105px, .72fr) minmax(118px, .78fr) minmax(150px, 1fr) minmax(76px, .5fr);
  align-items: center;
  gap: 12px;
}
.original-files__head { min-height: 38px; padding: 0 16px; border-bottom: 1px solid var(--mc-border-light); background: linear-gradient(180deg, var(--mc-bg-muted), var(--mc-bg-elevated)); color: var(--mc-text-tertiary); font-size: 12px; font-weight: 700; }
.original-file { width: 100%; min-height: 58px; padding: 10px 16px; border: 0; border-bottom: 1px solid var(--mc-border-light); background: var(--mc-bg-elevated); color: var(--mc-text-primary); text-align: left; cursor: pointer; transition: background .15s, box-shadow .15s; }
.original-file:last-child { border-bottom: none; }
.original-file:hover:not(:disabled) { background: var(--mc-bg-muted); box-shadow: inset 3px 0 0 var(--mc-primary); }
.original-file--pinned { background: color-mix(in srgb, var(--mc-warning, #d98e00) 8%, var(--mc-bg-elevated)); }
.original-file:disabled { cursor: wait; opacity: .65; }
.original-files__col { min-width: 0; }
.original-files__col--name { display: flex; align-items: center; gap: 10px; }
.original-files__col--time { color: var(--mc-text-secondary); font-size: 12px; font-variant-numeric: tabular-nums; }
.original-files__col--mode,
.original-files__col--status,
.original-files__col--action { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.original-files__col--action { justify-content: flex-end; }
.original-file__icon { width: 34px; height: 34px; flex: 0 0 auto; display: inline-flex; align-items: center; justify-content: center; border-radius: 11px; color: var(--mc-primary); background: var(--mc-primary-bg); }
.original-file__icon.pdf { color: #dc2626; background: rgba(220, 38, 38, .08); }
.original-file__icon.docx { color: #2563eb; background: rgba(37, 99, 235, .08); }
.original-file__icon.xlsx { color: #16a34a; background: rgba(22, 163, 74, .08); }
.original-file__icon.pptx { color: #ea580c; background: rgba(234, 88, 12, .08); }
.original-file__body { min-width: 0; flex: 1; display: flex; flex-direction: column; gap: 6px; }
.original-file__body strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13.5px; font-weight: 650; }
.original-file__meta { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; color: var(--mc-text-tertiary); font-size: 11px; }
.original-file__meta > span + span::before { content: '·'; margin-right: 8px; color: var(--mc-border); }
.original-file__status,
.original-file__mode { flex-shrink: 0; padding: 2px 8px; border-radius: 999px; font-size: 10px; font-weight: 650; }
.original-file__status.pending { background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); }
.original-file__status.uploading { background: rgba(59, 130, 246, 0.12); color: #3b82f6; }
.original-file__status.processing { background: var(--mc-primary-bg); color: var(--mc-primary); }
.original-file__status.completed { background: rgba(90, 138, 90, 0.15); color: var(--mc-success); }
.original-file__status.failed, .original-file__status.partial { background: var(--mc-danger-bg); color: var(--mc-danger); }
.original-file__status.cancelled { background: var(--mc-bg-sunken); color: var(--mc-text-tertiary); }
.original-file__mode.standard { color: var(--mc-success); background: color-mix(in srgb, var(--mc-success) 13%, transparent); }
.original-file__mode.auto { color: var(--mc-warning); background: color-mix(in srgb, var(--mc-warning) 13%, transparent); }
.original-file__mode.wiki { color: var(--mc-primary); background: var(--mc-primary-bg); }
.original-file__action { color: var(--mc-primary); font-size: 12px; font-weight: 650; }
@media (max-width: 720px) {
  .original-files__head { display: none; }
  .original-file { grid-template-columns: 1fr; gap: 8px; align-items: flex-start; }
  .original-files__col--action { justify-content: flex-start; }
}
</style>
