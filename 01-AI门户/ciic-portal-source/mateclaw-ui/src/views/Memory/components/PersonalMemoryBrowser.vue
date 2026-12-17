<template>
  <div class="personal-memory-browser">
    <div class="privacy-note">
      <div class="privacy-icon">
        <MemoryIcon name="profile" :size="18" />
      </div>
      <div>
        <h3>{{ t('memory.personal.title') }}</h3>
        <p>{{ t('memory.personal.description') }}</p>
      </div>
      <span class="private-badge">{{ t('memory.personal.privateBadge') }}</span>
    </div>

    <div v-if="productFeatures.workspaceUi" class="scope-tabs" role="tablist">
      <button
        class="scope-tab"
        :class="{ active: activeScope === 'global' }"
        @click="activeScope = 'global'"
      >
        {{ t('memory.personal.globalTab') }}
      </button>
      <button
        class="scope-tab"
        :class="{ active: activeScope === 'workspace' }"
        @click="activeScope = 'workspace'"
      >
        {{ t('memory.personal.workspaceTab') }}
      </button>
    </div>
    <p v-if="productFeatures.workspaceUi" class="scope-description">
      {{
        activeScope === 'global'
          ? t('memory.personal.globalDescription')
          : t('memory.personal.workspaceDescription', { name: currentWorkspaceName })
      }}
    </p>
    <p v-if="productFeatures.memoryEditing" class="edit-hint">{{ t('memory.personal.editHint') }}</p>

    <div v-if="files.length > 0" class="file-nav">
      <button
        v-for="file in files"
        :key="file.filename"
        class="file-nav-btn"
        :class="{ active: currentFile === file.filename }"
        :title="file.filename"
        @click="loadFile(file.filename)"
      >
        <MemoryIcon :name="fileIconName(file.filename)" :size="14" />
        <span>{{ fileLabel(file.filename) }}</span>
      </button>
    </div>

    <MemorySkeleton v-if="loading" />

    <MemoryEmptyState
      v-else-if="error"
      icon="alert"
      :text="error"
    >
      <button class="retry-btn" @click="loadFileList">
        {{ t('memory.retry') }}
      </button>
    </MemoryEmptyState>

    <div v-else-if="sections.length > 0" class="section-list">
      <MemorySection
        v-for="(section, index) in sections"
        :key="`${props.agentId}-${currentFile}-${index}`"
        :section="section"
        :editable="productFeatures.memoryEditing"
        :save-handler="body => saveSection(index, body)"
      />
    </div>

    <MemoryEmptyState
      v-else
      icon="profile"
      :text="t('memory.personal.empty')"
    >
      <button v-if="productFeatures.memoryEditing" class="create-btn" :disabled="creating" @click="createStarter">
        {{ creating ? '…' : t('memory.personal.create') }}
      </button>
    </MemoryEmptyState>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { agentContextApi } from '@/api'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { productFeatures } from '@/config/productFeatures'
import { mcToast } from '@/composables/useMcToast'
import MemoryIcon from './MemoryIcon.vue'
import MemorySection from './MemorySection.vue'
import MemorySkeleton from './MemorySkeleton.vue'
import MemoryEmptyState from './MemoryEmptyState.vue'
import type { MemoryIconName } from './icons'
import type { MemorySectionData } from './types'

const props = defineProps<{ agentId: string | number }>()
const { t } = useI18n()
const workspaceStore = useWorkspaceStore()
const currentWorkspaceName = computed(() => workspaceStore.currentWorkspace?.name || '-')
const activeScope = ref<'global' | 'workspace'>('global')

interface PersonalFileInfo {
  filename: string
  fileSize: number
  enabled: boolean
  scope: 'PERSONAL'
  updateTime?: string
}

const files = ref<PersonalFileInfo[]>([])
const currentFile = ref('')
const sections = ref<MemorySectionData[]>([])
const loading = ref(false)
const creating = ref(false)
const error = ref('')

watch(
  [() => props.agentId, activeScope, () => workspaceStore.currentWorkspaceId],
  loadFileList,
  { immediate: true },
)

async function loadFileList() {
  currentFile.value = ''
  sections.value = []
  error.value = ''
  loading.value = true
  try {
    const response: any = activeScope.value === 'global'
      ? await agentContextApi.listGlobalMemoryFiles(props.agentId)
      : await agentContextApi.listPersonalMemoryFiles(props.agentId)
    const personalFiles: PersonalFileInfo[] = response.data || []
    files.value = personalFiles.sort((a, b) =>
      fileRank(a.filename) - fileRank(b.filename) ||
      a.filename.localeCompare(b.filename)
    )
    if (files.value.length > 0) {
      await loadFile(files.value[0].filename)
    }
  } catch {
    files.value = []
    error.value = t('memory.personal.loadFailed')
  } finally {
    loading.value = false
  }
}

async function loadFile(filename: string) {
  currentFile.value = filename
  error.value = ''
  loading.value = true
  try {
    const response: any = activeScope.value === 'global'
      ? await agentContextApi.getGlobalMemoryFile(props.agentId, filename)
      : await agentContextApi.getPersonalMemoryFile(props.agentId, filename)
    sections.value = parseSections(response.data?.content || '')
  } catch {
    sections.value = []
    error.value = t('memory.personal.loadFailed')
  } finally {
    loading.value = false
  }
}

async function saveContent(filename: string, content: string) {
  if (!productFeatures.memoryEditing) return
  if (activeScope.value === 'global') {
    await agentContextApi.saveGlobalMemoryFile(props.agentId, filename, content)
  } else {
    await agentContextApi.savePersonalMemoryFile(props.agentId, filename, content)
  }
}

async function saveSection(index: number, body: string) {
  const content = sections.value
    .map((section, sectionIndex) =>
      `## ${section.heading}\n${sectionIndex === index ? body.trim() : section.body.trim()}`,
    )
    .join('\n\n')
    .trim()
  await saveContent(currentFile.value, content)
  mcToast.success(t('memory.hil.saved'))
  await loadFile(currentFile.value)
}

async function createStarter() {
  creating.value = true
  try {
    const filename = activeScope.value === 'global' ? 'PROFILE.md' : 'MEMORY.md'
    const content = activeScope.value === 'global'
      ? t('memory.personal.globalStarter')
      : t('memory.personal.workspaceStarter')
    await saveContent(filename, content)
    mcToast.success(t('memory.hil.saved'))
    await loadFileList()
  } catch (e: any) {
    mcToast.error(e?.message || t('memory.personal.saveFailed'))
  } finally {
    creating.value = false
  }
}

function parseSections(content: string): MemorySectionData[] {
  if (!content.trim()) return []
  const parts = content.split(/(?=^## )/m)
  const result: MemorySectionData[] = []
  for (const part of parts) {
    const match = part.match(/^## (.+)\n([\s\S]*)/)
    if (match) {
      result.push({
        heading: match[1].trim(),
        body: stripMarker(match[2]),
        userEdited: match[2].includes('\x3c!-- user-edited'),
      })
    } else if (part.trim() && result.length === 0) {
      result.push({
        heading: t('memory.memoryBrowser.header'),
        body: part.trim(),
        userEdited: false,
        synthetic: true,
      })
    }
  }
  return result
}

function stripMarker(body: string): string {
  return body
    .replace(/^[ \t]*\x3c!-- user-edited:.*-->[ \t]*$/gm, '')
    .trim()
}

function fileRank(filename: string): number {
  if (filename === 'PROFILE.md') return 0
  if (filename === 'structured/user.md') return 1
  if (filename === 'MEMORY.md') return 2
  if (filename.startsWith('structured/')) return 3
  if (filename.startsWith('memory/')) return 4
  return 5
}

function fileIconName(filename: string): MemoryIconName {
  if (filename === 'PROFILE.md') return 'profile'
  if (filename === 'MEMORY.md') return 'memory'
  if (filename === 'structured/reference.md') return 'link'
  if (filename.startsWith('structured/')) return 'list'
  return 'file'
}

function fileLabel(filename: string): string {
  const known = ({
    'PROFILE.md': 'profile',
    'MEMORY.md': 'memory',
    'structured/user.md': 'userFacts',
    'structured/feedback.md': 'feedback',
    'structured/project.md': 'projects',
    'structured/reference.md': 'references',
  } as Record<string, string>)[filename]
  if (known) {
    const key = `memory.personal.files.${known}`
    const translated = t(key)
    if (translated !== key) return translated
  }
  if (filename.startsWith('memory/')) {
    return filename.slice('memory/'.length).replace(/\.md$/i, '')
  }
  const base = filename.includes('/') ? filename.slice(filename.lastIndexOf('/') + 1) : filename
  return base.replace(/\.md$/i, '')
}
</script>

<style scoped>
.personal-memory-browser {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.privacy-note {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 16px;
  border: 1px solid color-mix(in srgb, var(--mc-primary) 24%, var(--mc-border-light));
  border-radius: 14px;
  background: color-mix(in srgb, var(--mc-primary-bg) 72%, var(--mc-bg-elevated));
}
.privacy-icon {
  width: 34px;
  height: 34px;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  color: var(--mc-primary);
}
.privacy-note h3 {
  margin: 0 0 4px;
  font-size: 14px;
  color: var(--mc-text-primary);
}
.privacy-note p {
  margin: 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--mc-text-secondary);
}
.private-badge {
  margin-left: auto;
  flex: 0 0 auto;
  padding: 4px 8px;
  border-radius: 999px;
  background: var(--mc-bg-elevated);
  color: var(--mc-primary);
  font-size: 11px;
  font-weight: 600;
}
.scope-tabs {
  display: inline-flex;
  align-self: flex-start;
  gap: 3px;
  padding: 3px;
  border-radius: 10px;
  background: var(--mc-bg-sunken);
}
.scope-tab {
  padding: 6px 13px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--mc-text-tertiary);
  font-size: 12px;
  cursor: pointer;
}
.scope-tab.active {
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06);
}
.scope-description {
  margin: -10px 0 0;
  color: var(--mc-text-tertiary);
  font-size: 12px;
  line-height: 1.55;
}
.edit-hint {
  margin: -12px 0 0;
  color: var(--mc-primary);
  font-size: 12px;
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
  font-weight: 500;
  cursor: pointer;
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}
.file-nav-btn:hover {
  color: var(--mc-text-primary);
  background: var(--mc-bg-elevated);
}
.file-nav-btn.active {
  background: var(--mc-primary-bg);
  border-color: var(--mc-primary);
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
.create-btn {
  margin-top: 10px;
  padding: 7px 15px;
  border: 1px solid var(--mc-primary);
  border-radius: 9px;
  background: var(--mc-primary);
  color: #fff;
  font-size: 12px;
  cursor: pointer;
}
.create-btn:disabled {
  opacity: 0.5;
  cursor: wait;
}
.retry-btn {
  margin-top: 8px;
  padding: 6px 16px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: transparent;
  color: var(--mc-text-secondary);
  font-size: 12px;
  cursor: pointer;
}
.retry-btn:hover {
  border-color: var(--mc-primary);
  color: var(--mc-primary);
}
</style>
