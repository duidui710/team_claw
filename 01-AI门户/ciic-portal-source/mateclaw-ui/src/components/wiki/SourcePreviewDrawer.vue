<template>
  <el-drawer
    v-model="sourcePreviewVisible"
    direction="rtl"
    size="min(720px, 92vw)"
    class="source-preview-drawer"
    destroy-on-close
    @closed="resetPreview"
  >
    <template #header>
      <div class="source-preview__header">
        <div class="source-preview__heading">
          <span class="source-preview__eyebrow">{{ t('wiki.sourcePreview.eyebrow') }}</span>
          <strong>{{ preview?.title || sourcePreviewTarget?.title || t('wiki.sourcePreview.title') }}</strong>
        </div>
        <button
          v-if="preview"
          type="button"
          class="source-preview__download"
          :disabled="downloading"
          @click="downloadOriginal"
        >
          {{ downloading ? t('wiki.sourcePreview.downloading') : t('wiki.sourcePreview.download') }}
        </button>
      </div>
    </template>

    <div v-if="loading" class="source-preview__state">
      <span class="source-preview__spinner"></span>
      {{ t('wiki.sourcePreview.loading') }}
    </div>
    <div v-else-if="error" class="source-preview__state source-preview__state--error">
      {{ error }}
    </div>
      <div v-else-if="preview" class="source-preview">
      <div class="source-preview__meta">
        <span v-if="preview.sourceType">{{ preview.sourceType }}</span>
      </div>

      <iframe
        v-if="viewerKind === 'pdf' && originalUrl"
        class="source-preview__pdf"
        :src="originalUrl"
        :title="preview.title"
      ></iframe>
      <div v-else-if="viewerKind === 'image' && originalUrl" class="source-preview__image-wrap">
        <img :src="originalUrl" :alt="preview.title" class="source-preview__image" />
      </div>
      <div
        v-else-if="viewerKind === 'docx' && originalBlob"
        class="source-preview__office source-preview__office--docx"
      >
        <VueOfficeDocx :src="originalBlob" @rendered="onDocumentRendered" @error="onDocumentRenderError" />
      </div>
      <div
        v-else-if="viewerKind === 'excel' && originalUrl && !excelFallback"
        class="source-preview__office source-preview__office--excel"
      >
        <VueOfficeExcel :key="String(excelCompat)" :src="originalUrl" :options="{ xls: excelCompat || preview.title.toLowerCase().endsWith('.xls') }" @rendered="onDocumentRendered" @error="onDocumentRenderError" />
      </div>
      <div
        v-else-if="viewerKind === 'pptx' && originalBlob"
        class="source-preview__office source-preview__office--pptx"
      >
        <VueOfficePptx :src="originalBlob" @rendered="onDocumentRendered" @error="onDocumentRenderError" />
      </div>
      <iframe
        v-else-if="viewerKind === 'html' && originalUrl"
        class="source-preview__html"
        :src="originalUrl"
        :title="preview.title"
        sandbox=""
      ></iframe>
      <div
        v-else-if="viewerKind === 'markdown'"
        class="source-preview__formatted source-preview__markdown markdown-body"
        v-html="formattedMarkdown"
      ></div>
      <div v-else-if="viewerKind === 'csv'" class="source-preview__csv-wrap">
        <table class="source-preview__csv">
          <tbody>
            <tr v-for="(row, rowIndex) in csvRows" :key="rowIndex">
              <component
                :is="rowIndex === 0 ? 'th' : 'td'"
                v-for="(cell, columnIndex) in row"
                :key="columnIndex"
              >{{ cell }}</component>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="source-preview__text-wrap">
        <div v-if="excelFallback" class="source-preview__legacy-warning" role="status">
          {{ t('wiki.sourcePreview.excelFallback') }}
        </div>
        <div v-else-if="viewerKind === 'legacy-office'" class="source-preview__legacy-warning">
          {{ t('wiki.sourcePreview.legacyOfficeFallback') }}
        </div>
        <pre class="source-preview__text">{{ preview.content || '' }}</pre>
      </div>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { wikiApi } from '@/api/index'
import { mcToast } from '@/composables/useMcToast'
import { useMarkdownRenderer } from '@/composables/useMarkdownRenderer'
import { detectSourcePreviewKind, parseCsvPreview, preparePdfPreview } from '@/utils/sourcePreviewFormat'
import {
  sourcePreviewTarget,
  sourcePreviewVisible,
} from '@/composables/useSourcePreview'
import '@vue-office/docx/lib/v3/index.css'
import '@vue-office/excel/lib/v3/index.css'

const VueOfficeDocx = defineAsyncComponent(
  () => import('@vue-office/docx/lib/v3/vue-office-docx.mjs').then(module => module.default),
)
const VueOfficeExcel = defineAsyncComponent(
  () => import('@vue-office/excel/lib/v3/vue-office-excel.mjs').then(module => module.default),
)
const VueOfficePptx = defineAsyncComponent(
  () => import('@vue-office/pptx/lib/v3/vue-office-pptx.mjs').then(module => module.default),
)

interface PreviewPayload {
  kbId: string
  rawId: string
  title: string
  sourceType?: string | null
  mimeType?: string | null
  ingestMode?: string | null
  content?: string | null
}

const { t } = useI18n()
const { renderMarkdown } = useMarkdownRenderer()
const preview = ref<PreviewPayload | null>(null)
const loading = ref(false)
const downloading = ref(false)
const error = ref('')
const excelFallback = ref(false)
const excelCompat = ref(false)
const originalUrl = ref('')
const originalBlob = ref<Blob | null>(null)

const viewerKind = computed(() =>
  detectSourcePreviewKind(
    preview.value?.title,
    preview.value?.mimeType,
    preview.value?.sourceType,
  ),
)
const formattedMarkdown = computed(() => renderMarkdown(preview.value?.content || '', { wikilink: 'none' }))
const csvRows = computed(() => parseCsvPreview(preview.value?.content || ''))

function revokeOriginalUrl() {
  excelFallback.value = false
  excelCompat.value = false
  if (originalUrl.value) URL.revokeObjectURL(originalUrl.value)
  originalUrl.value = ''
  originalBlob.value = null
}

function resetPreview() {
  revokeOriginalUrl()
  preview.value = null
  error.value = ''
  loading.value = false
}

function onDocumentRendered() {
  error.value = ''
}

function onDocumentRenderError(reason: unknown) {
  // Namespaced workbook XML can leave the native parser without a sheets list.
  // Retry once through the converter, never feed arbitrary corrupt files to it.
  if (viewerKind.value === 'excel' && !excelCompat.value && /\.xlsx$/i.test(preview.value?.title || '')
      && /sheets/i.test(String(reason))) {
    excelCompat.value = true
    return
  }
  if (viewerKind.value === 'excel' && preview.value?.content?.trim()) {
    excelFallback.value = true
    return
  }
  const message = reason instanceof Error ? reason.message : String(reason || '')
  error.value = message || t('wiki.sourcePreview.renderFailed')
}

async function fetchOriginalBlob() {
  const target = sourcePreviewTarget.value
  if (!target) return null
  if (originalBlob.value) return originalBlob.value
  const blob = await wikiApi.downloadRaw(target.kbId, target.rawId) as unknown as Blob
  if (sourcePreviewVisible.value && sourcePreviewTarget.value === target) originalBlob.value = blob
  return blob
}

async function loadPreview() {
  const target = sourcePreviewTarget.value
  if (!sourcePreviewVisible.value || !target) return
  const isCurrent = () => sourcePreviewVisible.value && sourcePreviewTarget.value === target
  loading.value = true
  preview.value = null
  error.value = ''
  revokeOriginalUrl()
  try {
    const response: any = await wikiApi.previewRaw(target.kbId, target.rawId)
    if (!isCurrent()) return
    preview.value = response?.data ?? response
    const blob = await fetchOriginalBlob()
    if (blob && isCurrent()) {
      const previewBlob = viewerKind.value === 'pdf'
        ? await preparePdfPreview(blob).catch(() => { throw new Error(t('wiki.sourcePreview.renderFailed')) })
        : blob
      if (!isCurrent()) return
      originalUrl.value = URL.createObjectURL(previewBlob)
    }
  } catch (e: any) {
    if (isCurrent()) {
      if (viewerKind.value === 'excel' && preview.value?.content?.trim()) excelFallback.value = true
      else error.value = e?.response?.data?.message || e?.message || t('wiki.sourcePreview.failed')
    }
  } finally {
    if (isCurrent()) loading.value = false
  }
}

async function downloadOriginal() {
  if (!preview.value || !sourcePreviewTarget.value) return
  downloading.value = true
  try {
    const blob = await fetchOriginalBlob()
    if (!blob) return
    const url = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = preview.value.title || `raw-${sourcePreviewTarget.value.rawId}`
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    setTimeout(() => URL.revokeObjectURL(url), 0)
  } catch (e: any) {
    mcToast.error(e?.message || t('wiki.sourcePreview.downloadFailed'))
  } finally {
    downloading.value = false
  }
}

watch([sourcePreviewVisible, sourcePreviewTarget], () => {
  if (sourcePreviewVisible.value && sourcePreviewTarget.value) void loadPreview()
}, { deep: true })
</script>

<style scoped>
.source-preview__header { width: 100%; display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.source-preview__heading { min-width: 0; display: flex; flex-direction: column; gap: 3px; }
.source-preview__heading strong { overflow: hidden; color: var(--mc-text-primary); font-size: 16px; text-overflow: ellipsis; white-space: nowrap; }
.source-preview__eyebrow { color: var(--mc-text-tertiary); font-size: 11px; letter-spacing: .06em; text-transform: uppercase; }
.source-preview__download { padding: 7px 12px; border: 1px solid var(--mc-border); border-radius: 9px; color: var(--mc-primary); background: var(--mc-bg-elevated); cursor: pointer; white-space: nowrap; }
.source-preview__download:disabled { opacity: .55; cursor: wait; }
.source-preview { height: 100%; display: flex; flex-direction: column; gap: 12px; }
.source-preview__meta { display: flex; flex-wrap: wrap; gap: 6px; }
.source-preview__meta span { padding: 3px 8px; border-radius: 999px; color: var(--mc-text-secondary); background: var(--mc-bg-sunken); font-size: 11px; }
.source-preview__state { min-height: 240px; display: flex; align-items: center; justify-content: center; gap: 9px; color: var(--mc-text-secondary); }
.source-preview__state--error { color: var(--mc-danger); }
.source-preview__spinner { width: 16px; height: 16px; border: 2px solid currentColor; border-right-color: transparent; border-radius: 50%; animation: source-spin .8s linear infinite; }
.source-preview__pdf { width: 100%; flex: 1; min-height: 72vh; border: 1px solid var(--mc-border-light); border-radius: 10px; background: #fff; }
.source-preview__html { width: 100%; flex: 1; min-height: 72vh; border: 1px solid var(--mc-border-light); border-radius: 10px; background: #fff; }
.source-preview__image-wrap { overflow: auto; flex: 1; display: grid; place-items: start center; padding: 12px; border-radius: 10px; background: var(--mc-bg-sunken); }
.source-preview__image { max-width: 100%; height: auto; }
.source-preview__office { min-height: 0; flex: 1; overflow: auto; border: 1px solid var(--mc-border-light); border-radius: 10px; background: #e7e9ed; }
.source-preview__office--docx :deep(.vue-office-docx) { min-height: 100%; }
.source-preview__office--excel { background: #fff; }
.source-preview__office--excel :deep(.vue-office-excel) { min-height: 68vh; }
.source-preview__office--pptx { padding: 16px; background: #2c2c2c; }
.source-preview__office--pptx :deep(.vue-office-pptx) { min-height: 68vh; }
.source-preview__formatted { min-height: 0; flex: 1; overflow: auto; padding: 22px; border: 1px solid var(--mc-border-light); border-radius: 10px; color: var(--mc-text-primary); background: var(--mc-bg-elevated); }
.source-preview__csv-wrap { min-height: 0; flex: 1; overflow: auto; border: 1px solid var(--mc-border-light); border-radius: 10px; background: #fff; }
.source-preview__csv { min-width: 100%; border-collapse: collapse; color: #1f2937; font-size: 12px; }
.source-preview__csv th,
.source-preview__csv td { padding: 7px 10px; border: 1px solid #dfe3e8; text-align: left; white-space: pre-wrap; }
.source-preview__csv th { position: sticky; top: 0; z-index: 1; background: #f3f5f7; font-weight: 700; }
.source-preview__legacy-warning { margin-bottom: 10px; padding: 9px 11px; border-radius: 9px; color: var(--mc-warning, #b7791f); background: color-mix(in srgb, var(--mc-warning, #b7791f) 10%, transparent); font-size: 12px; line-height: 1.5; }
.source-preview__text-wrap { min-height: 0; flex: 1; display: flex; flex-direction: column; }
.source-preview__text { min-height: 0; flex: 1; overflow: auto; margin: 0; padding: 18px; border: 1px solid var(--mc-border-light); border-radius: 12px; color: var(--mc-text-primary); background: var(--mc-bg-sunken); font: 13px/1.8 var(--mc-font-mono, ui-monospace, monospace); white-space: pre-wrap; word-break: break-word; }
@keyframes source-spin { to { transform: rotate(360deg); } }
</style>
