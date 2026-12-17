<template>
  <div class="wiki-workspace">
    <WikiWorkspaceHeader
      :kb="kb"
      :mode="store.workspaceMode"
      :can-manage="canManageWiki"
      :can-upload="canUploadWiki"
      :reading-tab="readingTab"
      :back-label="backLabel"
      :config-open="configOpen"
      :quick-upload-open="quickUploadOpen"
      @back="$emit('back')"
      @switch-mode="store.setWorkspaceMode($event)"
      @switch-reading="onSwitchReading"
      @open-quick-upload="quickUploadOpen = true"
      @toggle-config="configOpen = !configOpen"
    />

    <!--
      Broken-link banner — surfaces lint state so the user can trigger a scan
      or view results. Only shown in the reading (browse) view; the management
      view is config/raw surfaces where page-lint state isn't relevant.
      Hidden per user request.
    -->
    <!-- <template v-if="store.workspaceMode === 'browse'">
      <WikiBrokenLinksBanner @view="brokenPanelOpen = true" />
      <WikiBrokenLinksPanel :open="brokenPanelOpen" @close="brokenPanelOpen = false" />
    </template> -->

    <div class="wiki-layout">
      <!--
        Page directory tree — reading-view navigation for the page viewer only.
        Hidden on the graph (the graph is its own navigation) and in manage
        mode, so the content area spans full width in both.
      -->
      <WikiPageSidebar
        v-if="store.workspaceMode === 'browse' && activeTab === 'pages'"
        @open-page="onOpenPage"
      />

      <div class="wiki-content mc-surface-card">
        <div class="wiki-content-body">
          <div v-if="store.workspaceMode === 'manage'" class="content-tabs">
            <button
              v-for="tab in tabs" :key="tab.key"
              class="tab-btn" :class="{ active: activeTab === tab.key }"
              @click="activeTab = tab.key"
            >
              {{ tab.label }}
            </button>
          </div>

          <div v-if="activeTab === 'raw'" class="tab-content">
            <RawMaterialPanel />
          </div>

          <div v-if="activeTab === 'pages'" class="tab-content">
            <WikiPageViewer v-if="store.currentPage" />
            <div v-else class="empty-state">
              <svg width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1">
                <path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/>
              </svg>
              <p>{{ t('wiki.selectPage') }}</p>
            </div>
          </div>

          <div v-if="activeTab === 'originals'" class="tab-content">
            <RawMaterialPanel :show-ingest-controls="false" />
          </div>

          <div v-if="activeTab === 'graph'" class="tab-content tab-content--graph">
            <WikiGraphView :pages="store.pages" @open-page="onOpenPage" />
          </div>

          <div v-if="activeTab === 'hotCache'" class="tab-content tab-content--hot-cache">
            <HotCachePanel />
          </div>

          <div v-if="activeTab === 'transformations'" class="tab-content">
            <TransformationsPanel />
          </div>

          <div v-if="activeTab === 'advanced'" class="tab-content">
            <WikiAdvancedPanel />
          </div>

        </div>
      </div>
    </div>

    <!-- Config modal -->
    <Teleport to="body">
      <Transition name="modal-fade">
        <div v-if="configOpen" class="modal-overlay" @click.self="configOpen = false">
          <div class="config-modal" @click.stop>
            <div class="config-modal-header">
              <h2 class="config-modal-title">{{ t('wiki.config') }}</h2>
              <button class="modal-close-btn" @click="configOpen = false">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <line x1="18" y1="6" x2="6" y2="18"/>
                  <line x1="6" y1="6" x2="18" y2="18"/>
                </svg>
              </button>
            </div>
            <div class="config-modal-body">
              <WikiConfig />
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>

    <!-- The browse-view Config button opens only upload + ingest-mode controls. -->
    <Teleport to="body">
      <Transition name="modal-fade">
        <div v-if="quickUploadOpen" class="modal-overlay" @click.self="quickUploadOpen = false">
          <div class="manage-modal" @click.stop>
            <div class="config-modal-header">
              <h2 class="config-modal-title">{{ t('wiki.quickUpload.entry') }}</h2>
              <button class="modal-close-btn" @click="quickUploadOpen = false">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <line x1="18" y1="6" x2="6" y2="18"/>
                  <line x1="6" y1="6" x2="18" y2="18"/>
                </svg>
              </button>
            </div>
            <div class="manage-modal-body">
              <SimpleKnowledgeUpload />
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { useWikiStore, type WikiKB } from '@/stores/useWikiStore'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import RawMaterialPanel from './RawMaterialPanel.vue'
import SimpleKnowledgeUpload from './SimpleKnowledgeUpload.vue'
import WikiPageViewer from './WikiPageViewer.vue'
import WikiConfig from './WikiConfig.vue'
import WikiGraphView from './WikiGraphView.vue'
import HotCachePanel from './HotCachePanel.vue'
import TransformationsPanel from './TransformationsPanel.vue'
import WikiAdvancedPanel from './WikiAdvancedPanel.vue'
import WikiWorkspaceHeader from './WikiWorkspaceHeader.vue'
import WikiPageSidebar from './WikiPageSidebar.vue'
import WikiBrokenLinksBanner from './WikiBrokenLinksBanner.vue'
import WikiBrokenLinksPanel from './WikiBrokenLinksPanel.vue'
import { getDefaultWikiReadingTab, nextWikiPageQuery } from '../wikiNavigation'

const props = defineProps<{
  kb: WikiKB
  embedded?: boolean
  backLabel?: string
}>()
defineEmits<{ (e: 'back'): void }>()

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const store = useWikiStore()
const workspace = useWorkspaceStore()

// Temporarily expose the advanced management workspace only to global admins.
// Upload remains capability-based so ordinary workspace users can still add
// and use knowledge-base content without seeing the advanced management UI.
const canManageWiki = computed(() => workspace.isGlobalAdmin)
const canUploadWiki = computed(() =>
  workspace.can('upload:wiki') || workspace.can('manage:wiki'),
)

// Reading-view surfaces (driven by the header toggle) vs management-only surfaces
// (driven by the manage-view tab strip). 'raw' and 'hotCache' appear in both: in
// the reading toggle for read-only viewers, and in the management tab strip for
// managers — so the union spans every key activeTab can take.
type ReadingTab = 'pages' | 'graph' | 'originals'
type WikiTab = ReadingTab | 'raw' | 'hotCache' | 'transformations' | 'advanced'

const activeTab = ref<WikiTab>('pages')
const brokenPanelOpen = ref(false)
const configOpen = ref(false)
const quickUploadOpen = ref(false)
const hasOriginalFiles = computed(() => store.rawMaterials.length > 0)
const hasUserWikiPages = computed(() =>
  store.pages.some(page => page.pageType !== 'system'),
)
const userSelectedReadingTab = ref(false)

function defaultReadingTab(): 'pages' | 'originals' {
  return getDefaultWikiReadingTab({
    hasUserWikiPages: hasUserWikiPages.value,
    hasOriginalFiles: hasOriginalFiles.value,
  })
}

function onSwitchReading(tab: ReadingTab) {
  userSelectedReadingTab.value = true
  activeTab.value = tab
}

// Narrow activeTab to the reading subset for the header toggle's highlight. In
// browse mode activeTab is always a reading key; the management-only keys map to
// 'pages' as a harmless default (the toggle isn't rendered in manage mode).
const readingTab = computed<ReadingTab>(() => {
  const t = activeTab.value
  return t === 'graph' || t === 'originals' ? t : 'pages'
})

watch([hasOriginalFiles, hasUserWikiPages], () => {
  if (store.workspaceMode !== 'browse' || userSelectedReadingTab.value) return
  activeTab.value = defaultReadingTab()
})

// When a page becomes the currentPage (e.g. via the global wikilink click
// handler that lands on /wiki?kbId=X&slug=Y), switch the tab to 'pages' so
// the viewer is the thing the user sees. Only meaningful in the reading view —
// the management view has no 'pages' tab.
watch(() => store.currentPage, (page) => {
  if (page && store.workspaceMode === 'browse') {
    userSelectedReadingTab.value = true
    activeTab.value = 'pages'
  }
})

watch(
  [() => workspace.accessLoaded, () => workspace.isGlobalAdmin, () => store.workspaceMode],
  ([accessLoaded, isGlobalAdmin, mode]) => {
    if (accessLoaded && !isGlobalAdmin && mode === 'manage') {
      store.setWorkspaceMode('browse')
    }
  },
  { immediate: true },
)

const tabs = computed<{ key: WikiTab; label: string }[]>(() => {
  if (!canManageWiki.value) return []
  return [
    { key: 'raw', label: t('wiki.sources.tab') },
    { key: 'transformations', label: t('wiki.transformations.tab') },
    { key: 'advanced', label: t('wiki.adv.tab') },
    { key: 'hotCache', label: t('wiki.hotCache.tab') },
  ]
})

// Snap to each view's default tab whenever the KB or the view mode changes, so
// the user never lands on a stale tab (or one that doesn't exist in this mode).
// Use an array of getters (not a single getter returning an array): the latter
// returns a fresh array reference on every evaluation, so Vue's Object.is check
// always reports a change and the callback fires on *any* currentKB
// reassignment — including background refreshes (refreshCurrentKB) that keep the
// same id. That would yank the user off the config tab back to 'raw' every time
// a poll/SSE refresh reassigned the KB object. The array-of-getters form
// compares each source individually, so it fires only on a real id/mode change.
watch(
  [() => store.currentKB?.id, () => store.workspaceMode],
  () => {
    if (store.workspaceMode === 'manage') {
      userSelectedReadingTab.value = false
      activeTab.value = 'raw'
    } else if (store.initialReadingTab) {
      // 使用指定的初始tab，并标记为用户选择，避免被其他watch覆盖
      userSelectedReadingTab.value = true
      activeTab.value = store.initialReadingTab
      // 清除初始tab标志，避免影响后续切换
      store.setInitialReadingTab(null as any)
    } else {
      userSelectedReadingTab.value = false
      activeTab.value = defaultReadingTab()
    }
  },
  { immediate: true },
)

async function onOpenPage(slug: string) {
  if (!store.currentKB) return
  if (store.currentPage?.slug === slug) return
  userSelectedReadingTab.value = true
  if (!props.embedded && route.name === 'Wiki') {
    await router.push({
      name: 'Wiki',
      query: nextWikiPageQuery(route.query, String(store.currentKB.id), slug),
    })
    activeTab.value = 'pages'
    return
  }
  await store.loadPage(store.currentKB.id, slug)
  activeTab.value = 'pages'
}
</script>

<style scoped>
.wiki-workspace {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}

.wiki-layout { display: flex; gap: 16px; flex: 1; min-height: 0; overflow: hidden; }

.wiki-content { flex: 1; overflow: hidden; min-width: 0; padding: 16px; display: flex; flex-direction: column; min-height: 0; }
.wiki-content-body { display: flex; flex-direction: column; flex: 1; min-height: 0; }
.content-tabs { display: inline-flex; gap: 4px; padding: 4px; background: var(--mc-bg-muted); border-radius: 14px; margin-bottom: 14px; border: 1px solid var(--mc-border-light); align-self: flex-start; }
.tab-btn { padding: 7px 14px; border: none; background: none; cursor: pointer; font-size: 13px; color: var(--mc-text-secondary); border-radius: 10px; transition: all 0.15s; font-weight: 500; }
.tab-btn:hover { color: var(--mc-text-primary); }
.tab-btn.active { color: var(--mc-primary); background: var(--mc-bg-elevated); box-shadow: 0 1px 4px rgba(0,0,0,0.08); font-weight: 600; }
.tab-content { flex: 1; min-height: 0; overflow-y: auto; padding-right: 2px; }
.tab-content--config { overflow-y: auto; padding-right: 0; }
.tab-content--quick-upload { overflow-y: auto; padding-right: 0; }
.tab-content--graph { overflow: hidden; padding: 0; }

.empty-state { display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 12px; min-height: 200px; color: var(--mc-text-tertiary); text-align: center; }
.empty-state p { font-size: 14px; }

@media (max-width: 980px) {
  .wiki-layout { flex-direction: column; overflow: visible; }
  .wiki-content { overflow: visible; }
  .tab-content { overflow: visible; }
  .tab-content--config { overflow: visible; }
}

/* Config modal */
.modal-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 1000;
  padding: 20px;
}
.config-modal {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 16px;
  width: 100%;
  max-width: 560px;
  max-height: 85vh;
  display: flex;
  flex-direction: column;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.2);
}
.manage-modal {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 16px;
  width: min(880px, 100%);
  max-height: 90vh;
  display: flex;
  flex-direction: column;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.2);
}
.manage-modal-body {
  padding: 4px 20px 8px;
  overflow-y: auto;
  flex: 1;
  min-height: 0;
}
.config-modal-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 20px;
  border-bottom: 1px solid var(--mc-border-light);
}
.config-modal-title {
  margin: 0;
  font-size: 17px;
  font-weight: 600;
  color: var(--mc-text-primary);
}
.modal-close-btn {
  width: 32px;
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
  border: none;
  background: none;
  color: var(--mc-text-secondary);
  cursor: pointer;
  border-radius: 8px;
  transition: all 0.15s;
}
.modal-close-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}
.config-modal-body {
  padding: 0;
  overflow-y: auto;
  flex: 1;
  min-height: 0;
}

/* Modal fade transition */
.modal-fade-enter-active,
.modal-fade-leave-active {
  transition: opacity 0.2s ease;
}
.modal-fade-enter-from,
.modal-fade-leave-to {
  opacity: 0;
}
.modal-fade-enter-active .config-modal,
.modal-fade-leave-active .config-modal {
  transition: transform 0.2s ease;
}
.modal-fade-enter-from .config-modal,
.modal-fade-leave-to .config-modal {
  transform: scale(0.95);
}
</style>
