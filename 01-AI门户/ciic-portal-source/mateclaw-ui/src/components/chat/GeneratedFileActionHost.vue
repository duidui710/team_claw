<template>
  <Teleport to="body">
    <Transition name="generated-file-fade">
      <div
        v-if="target"
        class="generated-file-overlay"
        @click.self="close"
        @keydown.esc="close"
      >
        <div class="generated-file-panel" role="dialog" aria-modal="true">
          <template v-if="step === 'action'">
            <div class="generated-file-heading">
              <span class="generated-file-icon">📄</span>
              <div>
                <h3>{{ t('chat.generatedFile.title') }}</h3>
                <p>{{ target.name }}</p>
              </div>
            </div>
            <p class="generated-file-hint">{{ t('chat.generatedFile.actionHint') }}</p>
            <div class="generated-file-choice-grid">
              <button type="button" class="generated-file-choice" :disabled="busy" @click="download">
                <span class="generated-file-choice-icon">↓</span>
                <strong>{{ t('chat.generatedFile.download') }}</strong>
                <small>{{ t('chat.generatedFile.downloadHint') }}</small>
              </button>
              <button type="button" class="generated-file-choice" :disabled="busy" @click="step = 'knowledge'">
                <span class="generated-file-choice-icon">◈</span>
                <strong>{{ t('chat.generatedFile.saveToKnowledge') }}</strong>
                <small>{{ t('chat.generatedFile.saveToKnowledgeHint') }}</small>
              </button>
            </div>
            <div class="generated-file-actions">
              <button type="button" class="generated-file-btn generated-file-btn--ghost" @click="close">
                {{ t('common.cancel') }}
              </button>
            </div>
          </template>

          <template v-else>
            <div class="generated-file-heading">
              <span class="generated-file-icon">◈</span>
              <div>
                <h3>{{ t('chat.generatedFile.knowledgeTitle') }}</h3>
                <p>{{ target.name }}</p>
              </div>
            </div>

            <label class="generated-file-label" for="generated-kb-name">
              {{ t('chat.generatedFile.kbName') }}
            </label>
            <input
              id="generated-kb-name"
              v-model="knowledgeBaseName"
              class="generated-file-input"
              type="text"
              :placeholder="t('chat.generatedFile.kbNamePlaceholder', { name: defaultKnowledgeBaseName })"
              :disabled="busy"
              maxlength="120"
            />

            <div class="generated-file-label generated-file-label--mode">
              {{ t('wiki.ingestMode.label') }}
            </div>
            <div class="generated-file-modes">
              <label v-for="mode in modes" :key="mode.value" :class="{ active: ingestMode === mode.value }">
                <input v-model="ingestMode" type="radio" :value="mode.value" :disabled="busy" />
                <span>
                  <strong>{{ mode.label }}</strong>
                  <small>{{ mode.hint }}</small>
                </span>
              </label>
            </div>

            <div class="generated-file-actions">
              <button
                type="button"
                class="generated-file-btn generated-file-btn--ghost"
                :disabled="busy"
                @click="step = 'action'"
              >
                {{ t('chat.generatedFile.back') }}
              </button>
              <button
                type="button"
                class="generated-file-btn generated-file-btn--primary"
                :disabled="busy"
                @click="saveToKnowledgeBase"
              >
                {{ busy ? t('chat.generatedFile.saving') : t('chat.generatedFile.createAndSave') }}
              </button>
            </div>
          </template>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { fetchAuthenticatedBlob, wikiApi, type WikiIngestMode } from '@/api/index'
import { mcToast } from '@/composables/useMcToast'
import {
  activeGeneratedFile,
  closeGeneratedFileAction,
} from '@/composables/useGeneratedFileAction'

const { t } = useI18n()
const target = computed(() => activeGeneratedFile.value)
const step = ref<'action' | 'knowledge'>('action')
const knowledgeBaseName = ref('')
const ingestMode = ref<WikiIngestMode>('auto')
const busy = ref(false)

const defaultKnowledgeBaseName = computed(() => {
  const filename = target.value?.name?.trim() || ''
  // Remove only the final extension so "report.final.docx" becomes
  // "report.final". Dotfiles keep their original name.
  const withoutExtension = filename.replace(/\.[^./\\]+$/, '')
  return withoutExtension || filename
})

const modes = computed(() => [
  { value: 'auto' as const, label: t('wiki.ingestMode.auto'), hint: t('wiki.ingestMode.autoHint') },
  { value: 'standard' as const, label: t('wiki.ingestMode.standard'), hint: t('wiki.ingestMode.standardHint') },
  { value: 'wiki' as const, label: t('wiki.ingestMode.wiki'), hint: t('wiki.ingestMode.wikiHint') },
])

watch(target, () => {
  step.value = 'action'
  knowledgeBaseName.value = ''
  ingestMode.value = 'auto'
  busy.value = false
})

function close() {
  if (busy.value) return
  closeGeneratedFileAction()
}

async function fetchTargetBlob() {
  if (!target.value) throw new Error('Missing generated file')
  return fetchAuthenticatedBlob(target.value.url)
}

async function download() {
  if (!target.value || busy.value) return
  busy.value = true
  try {
    const blob = await fetchTargetBlob()
    const objectUrl = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = objectUrl
    anchor.download = target.value.name
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    window.setTimeout(() => URL.revokeObjectURL(objectUrl), 10000)
    mcToast.success(t('chat.downloadStarted', { name: target.value.name }))
    closeGeneratedFileAction()
  } catch (err: any) {
    showFileError(err)
  } finally {
    busy.value = false
  }
}

async function saveToKnowledgeBase() {
  if (!target.value || busy.value) return
  busy.value = true
  const fileTarget = target.value
  const kbName = knowledgeBaseName.value.trim() || defaultKnowledgeBaseName.value
  try {
    const blob = await fetchTargetBlob()
    const file = new File([blob], fileTarget.name, {
      type: blob.type || 'application/octet-stream',
      lastModified: Date.now(),
    })
    const createResponse: any = await wikiApi.createKB({
      name: kbName,
      description: t('chat.generatedFile.kbDescription', { name: fileTarget.name }),
    })
    const kb = createResponse?.data || createResponse
    if (!kb?.id) throw new Error(t('chat.generatedFile.createFailed'))

    const formData = new FormData()
    formData.append('file', file)
    formData.append('ingestMode', ingestMode.value)
    await wikiApi.uploadRaw(kb.id, formData)

    mcToast.success(t('chat.generatedFile.saved', { name: fileTarget.name, kb: kbName }))
    closeGeneratedFileAction()
  } catch (err: any) {
    const status = /(\d{3})/.exec(err?.message || '')?.[1]
    if (status === '404' || status === '410') {
      mcToast.error(t('chat.downloadExpired'))
    } else {
      mcToast.error(t('chat.generatedFile.saveFailed', { reason: err?.message || 'unknown' }))
    }
  } finally {
    busy.value = false
  }
}

function showFileError(err: any) {
  const status = /(\d{3})/.exec(err?.message || '')?.[1]
  if (status === '404' || status === '410') {
    mcToast.error(t('chat.downloadExpired'))
  } else {
    mcToast.error(t('chat.downloadFailed', { reason: err?.message || 'unknown' }))
  }
}
</script>

<style scoped>
.generated-file-overlay {
  position: fixed;
  inset: 0;
  z-index: 2100;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(20, 14, 10, 0.32);
  backdrop-filter: blur(8px) saturate(140%);
}
.generated-file-panel {
  width: min(460px, 100%);
  padding: 22px;
  border: 1px solid var(--mc-border);
  border-radius: 18px;
  background: var(--mc-bg-elevated);
  box-shadow: 0 24px 60px rgba(25, 14, 8, 0.22);
}
.generated-file-heading { display: flex; align-items: center; gap: 12px; }
.generated-file-heading h3 { margin: 0; color: var(--mc-text-primary); font-size: 17px; }
.generated-file-heading p { margin: 4px 0 0; color: var(--mc-text-secondary); font-size: 13px; overflow-wrap: anywhere; }
.generated-file-icon { width: 38px; height: 38px; display: grid; place-items: center; border-radius: 12px; background: var(--mc-primary-bg); color: var(--mc-primary); font-size: 19px; }
.generated-file-hint { margin: 18px 0 12px; color: var(--mc-text-secondary); font-size: 14px; }
.generated-file-choice-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
.generated-file-choice { min-height: 118px; display: flex; flex-direction: column; align-items: flex-start; gap: 5px; padding: 16px; border: 1px solid var(--mc-border); border-radius: 14px; background: var(--mc-bg-sunken); color: var(--mc-text-primary); text-align: left; cursor: pointer; }
.generated-file-choice:hover { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.generated-file-choice-icon { font-size: 20px; color: var(--mc-primary); }
.generated-file-choice strong { font-size: 14px; }
.generated-file-choice small { color: var(--mc-text-secondary); line-height: 1.45; }
.generated-file-label { display: block; margin: 20px 0 8px; color: var(--mc-text-primary); font-size: 13px; font-weight: 600; }
.generated-file-label--mode { margin-top: 16px; }
.generated-file-input { width: 100%; box-sizing: border-box; padding: 10px 12px; border: 1px solid var(--mc-border); border-radius: 10px; background: var(--mc-bg-sunken); color: var(--mc-text-primary); outline: none; }
.generated-file-input:focus { border-color: var(--mc-primary); box-shadow: 0 0 0 3px var(--mc-primary-bg); }
.generated-file-modes { display: grid; gap: 8px; }
.generated-file-modes label { display: flex; gap: 10px; padding: 11px 12px; border: 1px solid var(--mc-border); border-radius: 11px; cursor: pointer; }
.generated-file-modes label.active { border-color: var(--mc-primary); background: var(--mc-primary-bg); }
.generated-file-modes input { margin-top: 3px; accent-color: var(--mc-primary); }
.generated-file-modes span { display: flex; flex-direction: column; gap: 3px; }
.generated-file-modes strong { color: var(--mc-text-primary); font-size: 13px; }
.generated-file-modes small { color: var(--mc-text-secondary); font-size: 12px; line-height: 1.4; }
.generated-file-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 20px; }
.generated-file-btn { padding: 9px 16px; border: 0; border-radius: 10px; font-weight: 600; cursor: pointer; }
.generated-file-btn:disabled, .generated-file-choice:disabled { opacity: 0.55; cursor: wait; }
.generated-file-btn--ghost { background: var(--mc-bg-sunken); color: var(--mc-text-primary); }
.generated-file-btn--primary { background: var(--mc-primary); color: #fff; }
.generated-file-fade-enter-active, .generated-file-fade-leave-active { transition: opacity 0.18s ease; }
.generated-file-fade-enter-from, .generated-file-fade-leave-to { opacity: 0; }
@media (max-width: 520px) { .generated-file-choice-grid { grid-template-columns: 1fr; } }
</style>
