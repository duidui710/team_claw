<template>
  <div class="shared-memory-browser">
    <div class="shared-note">
      <MemoryIcon name="memory" :size="18" />
      <div>
        <h3>{{ t('memory.shared.title') }}</h3>
        <p>{{ t('memory.shared.description', { name: workspaceName }) }}</p>
      </div>
      <span>{{ t('memory.shared.badge') }}</span>
    </div>
    <p v-if="editable" class="edit-hint">{{ t('memory.shared.editHint') }}</p>

    <div v-if="files.length" class="file-nav">
      <button
        v-for="file in files"
        :key="file.filename"
        class="file-nav-btn"
        :class="{ active: currentFile === file.filename }"
        @click="loadFile(file.filename)"
      >
        <MemoryIcon :name="fileIconName(file.filename)" :size="14" />
        {{ fileLabel(file.filename) }}
      </button>
    </div>

    <MemorySkeleton v-if="loading" />

    <MemoryEmptyState
      v-else-if="error"
      icon="alert"
      :text="error"
    >
      <button class="secondary-btn" @click="loadFileList">{{ t('memory.retry') }}</button>
    </MemoryEmptyState>

    <div v-else-if="sections.length" class="section-list">
      <MemorySection
        v-for="(section, index) in sections"
        :key="`${currentFile}-${index}`"
        :section="section"
        :save-handler="editable ? body => saveSection(index, body) : undefined"
        :editable="editable"
      />
    </div>

    <MemoryEmptyState v-else icon="file-text" :text="t('memory.shared.empty')">
      <button v-if="editable" class="primary-btn" :disabled="creating" @click="createStarter">
        {{ creating ? '…' : t('memory.shared.create') }}
      </button>
    </MemoryEmptyState>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { agentContextApi } from '@/api'
import { mcToast } from '@/composables/useMcToast'
import MemoryIcon from './MemoryIcon.vue'
import MemorySection from './MemorySection.vue'
import MemorySkeleton from './MemorySkeleton.vue'
import MemoryEmptyState from './MemoryEmptyState.vue'
import type { MemoryIconName } from './icons'
import type { MemorySectionData } from './types'

const props = defineProps<{
  agentId: string | number
  workspaceId: string | number
  workspaceName: string
  editable?: boolean
}>()
const { t } = useI18n()

interface FileInfo {
  filename: string
  fileSize: number
  enabled: boolean
}

const files = ref<FileInfo[]>([])
const currentFile = ref('')
const sections = ref<MemorySectionData[]>([])
const loading = ref(false)
const creating = ref(false)
const error = ref('')

watch(
  [() => props.agentId, () => props.workspaceId],
  loadFileList,
  { immediate: true },
)

async function loadFileList() {
  if (!props.agentId || !props.workspaceId) return
  loading.value = true
  error.value = ''
  currentFile.value = ''
  sections.value = []
  try {
    const response: any = await agentContextApi.listWorkspaceSharedMemoryFiles(props.agentId)
    files.value = (response.data || []).sort(
      (a: FileInfo, b: FileInfo) =>
        fileRank(a.filename) - fileRank(b.filename) || a.filename.localeCompare(b.filename),
    )
    if (files.value.length) {
      await loadFile(files.value[0].filename)
    }
  } catch (e: any) {
    files.value = []
    error.value = e?.message || t('memory.shared.loadFailed')
  } finally {
    loading.value = false
  }
}

async function loadFile(filename: string) {
  currentFile.value = filename
  loading.value = true
  error.value = ''
  try {
    const response: any = await agentContextApi.getWorkspaceSharedMemoryFile(
      props.agentId,
      filename,
    )
    sections.value = parseSections(response.data?.content || '')
  } catch (e: any) {
    sections.value = []
    error.value = e?.message || t('memory.shared.loadFailed')
  } finally {
    loading.value = false
  }
}

async function createStarter() {
  creating.value = true
  try {
    await agentContextApi.saveWorkspaceSharedMemoryFile(
      props.agentId,
      'MEMORY.md',
      t('memory.shared.starter'),
    )
    mcToast.success(t('memory.hil.saved'))
    await loadFileList()
  } catch (e: any) {
    mcToast.error(e?.message || t('memory.shared.saveFailed'))
  } finally {
    creating.value = false
  }
}

async function saveSection(index: number, body: string) {
  const next = sections.value.map((section, sectionIndex) => ({
    ...section,
    body: sectionIndex === index ? body.trim() : section.body,
  }))
  const content = next
    .map(section => `## ${section.heading}\n${section.body.trim()}`)
    .join('\n\n')
    .trim()
  await agentContextApi.saveWorkspaceSharedMemoryFile(
    props.agentId,
    currentFile.value,
    content,
  )
  mcToast.success(t('memory.hil.saved'))
  await loadFile(currentFile.value)
}

function parseSections(content: string): MemorySectionData[] {
  if (!content.trim()) return []
  const result: MemorySectionData[] = []
  for (const part of content.split(/(?=^## )/m)) {
    const match = part.match(/^## (.+)\n([\s\S]*)/)
    if (match) {
      result.push({
        heading: match[1].trim(),
        body: match[2].trim(),
        userEdited: false,
      })
    } else if (part.trim()) {
      result.push({
        heading: t('memory.memoryBrowser.header'),
        body: part.trim(),
        userEdited: false,
      })
    }
  }
  return result
}

function fileRank(filename: string) {
  if (filename === 'MEMORY.md') return 0
  if (filename === 'PROFILE.md') return 1
  return 2
}

function fileIconName(filename: string): MemoryIconName {
  if (filename === 'MEMORY.md') return 'memory'
  if (filename === 'PROFILE.md') return 'profile'
  if (filename.startsWith('structured/')) return 'list'
  return 'file'
}

function fileLabel(filename: string) {
  if (filename === 'MEMORY.md') return t('memory.shared.files.memory')
  if (filename === 'PROFILE.md') return t('memory.shared.files.profile')
  const base = filename.includes('/') ? filename.slice(filename.lastIndexOf('/') + 1) : filename
  return base.replace(/\.md$/i, '')
}
</script>

<style scoped>
.shared-memory-browser {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.shared-note {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid color-mix(in srgb, var(--mc-primary) 24%, var(--mc-border-light));
  border-radius: 14px;
  background: color-mix(in srgb, var(--mc-primary-bg) 60%, var(--mc-bg-elevated));
  color: var(--mc-primary);
}
.shared-note div {
  flex: 1;
}
.shared-note h3 {
  margin: 0 0 4px;
  color: var(--mc-text-primary);
  font-size: 14px;
}
.shared-note p {
  margin: 0;
  color: var(--mc-text-secondary);
  font-size: 12px;
  line-height: 1.55;
}
.shared-note > span {
  padding: 4px 8px;
  border-radius: 999px;
  background: var(--mc-bg-elevated);
  color: var(--mc-primary);
  font-size: 11px;
  font-weight: 600;
}
.file-nav {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.file-nav-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
}
.file-nav-btn.active {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  color: var(--mc-text-primary);
}
.section-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.section-list :deep(.section-actions) {
  opacity: 1;
}
.edit-hint {
  margin: -10px 0 0;
  color: var(--mc-primary);
  font-size: 12px;
}
.primary-btn,
.secondary-btn {
  margin-top: 10px;
  padding: 7px 15px;
  border-radius: 9px;
  font-size: 12px;
  cursor: pointer;
}
.primary-btn {
  border: 1px solid var(--mc-primary);
  background: var(--mc-primary);
  color: #fff;
}
.secondary-btn {
  border: 1px solid var(--mc-border);
  background: transparent;
  color: var(--mc-text-secondary);
}
</style>
