<template>
  <div class="wiki-library">
    <div class="mc-page-header">
      <div>
        <div class="mc-page-kicker">{{ t('wiki.kicker') }}</div>
        <h1 class="mc-page-title">{{ t('nav.wiki') }}</h1>
        <p class="mc-page-desc">{{ t('wiki.desc') }}</p>
      </div>
      <div class="page-actions">
        <div
          class="auto-retrieval-control"
          :class="{ enabled: autoRetrievalEnabled, readonly: !canToggleAutoRetrieval }"
          :title="canToggleAutoRetrieval
            ? t('wiki.autoRetrieval.hint')
            : t('wiki.autoRetrieval.adminOnly')"
        >
          <div class="auto-retrieval-copy">
            <span class="auto-retrieval-title">{{ t('wiki.autoRetrieval.title') }}</span>
            <span class="auto-retrieval-status">
              {{ autoRetrievalEnabled
                ? t('wiki.autoRetrieval.on')
                : t('wiki.autoRetrieval.off') }}
            </span>
          </div>
          <button
            type="button"
            class="switch"
            role="switch"
            :aria-checked="autoRetrievalEnabled"
            :disabled="autoRetrievalLoading || !canToggleAutoRetrieval"
            @click="$emit('toggle-auto-retrieval', !autoRetrievalEnabled)"
          >
            <span class="switch-thumb"></span>
          </button>
        </div>
        <button v-if="canManageWiki" class="btn-primary page-cta" @click="$emit('create')">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
          </svg>
          {{ t('wiki.createKB') }}
        </button>
      </div>
    </div>

    <div class="library-toolbar mc-surface-card">
      <div class="library-count">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/></svg>
        {{ t('wiki.library.countLabel', { count: filtered.length }) }}
      </div>
      <div class="library-search">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/></svg>
        <input
          v-model="searchInput"
          type="text"
          :placeholder="t('wiki.library.searchPlaceholder')"
          class="library-search-input"
        />
        <button v-if="searchInput" class="library-search-clear" @click="searchInput = ''">✕</button>
      </div>
      <div class="library-sort">
        <select v-model="sortInput" class="library-sort-select">
          <option value="recent">{{ t('wiki.library.sortRecent') }}</option>
          <option value="name">{{ t('wiki.library.sortName') }}</option>
          <option value="pages">{{ t('wiki.library.sortPages') }}</option>
        </select>
      </div>
    </div>

    <div v-if="loading" class="library-message">{{ t('common.loading') }}</div>

    <div v-else-if="kbs.length === 0" class="library-empty mc-surface-card">
      <div class="library-empty-icon">
        <svg width="56" height="56" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.2">
          <path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/>
        </svg>
      </div>
      <h3 class="library-empty-title">{{ t('wiki.library.empty') }}</h3>
      <p class="library-empty-hint">{{ t('wiki.library.emptyHint') }}</p>
      <button v-if="canManageWiki" class="btn-primary" @click="$emit('create')">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/></svg>
        {{ t('wiki.createKB') }}
      </button>
    </div>

    <div v-else-if="filtered.length === 0" class="library-message">
      {{ t('wiki.library.noMatch') }}
    </div>

    <template v-else>
      <div class="kb-table">
        <div class="kb-table-head">
          <span class="kb-col kb-col-index">序号</span>
          <span class="kb-col kb-col-name">名称</span>
          <span class="kb-col kb-col-desc">详情</span>
          <span class="kb-col kb-col-time">修改时间</span>
          <span class="kb-col kb-col-wiki">
            知识点模式
            <span
              class="wiki-mode-hint"
              tabindex="0"
              :aria-label="wikiModeHintText"
              @mouseenter="showWikiModeTooltip"
              @mouseleave="hideWikiModeTooltip"
              @focus="showWikiModeTooltip"
              @blur="hideWikiModeTooltip"
            >
              ?
            </span>
          </span>
          <span class="kb-col kb-col-actions">编辑</span>
        </div>

        <div
          v-for="(kb, index) in pageItems"
          :key="kb.id"
          class="kb-table-row"
          :class="{
            'kb-table-row--warn': (kbStats[kb.id]?.failedJobCount || 0) > 0,
          }"
          @click="$emit('open', kb.id)"
        >
          <span class="kb-col kb-col-index">{{ (page - 1) * size + index + 1 }}</span>
          <span class="kb-col kb-col-name">
            <span class="kb-list-icon" :style="kbIconStyle(kb)">{{ kbInitial(kb) }}</span>
            <span class="kb-name-main">
              <span class="kb-name-text" :title="kb.name">{{ kb.name }}</span>
              <span class="kb-name-meta">
                <span>{{ kb.rawCount || 0 }} 个文件</span>
                <span>{{ kb.pageCount || 0 }} 个页面</span>
                <span
                  class="kb-status-dot"
                  :class="kb.status"
                  :title="t(`wiki.status.${kb.status}`)"
                ></span>
              </span>
            </span>
          </span>
          <span class="kb-col kb-col-desc">
            <span v-if="kb.description" class="kb-desc-text" :title="kb.description">{{ kb.description }}</span>
            <span v-else class="kb-desc-empty"></span>
          </span>
          <span class="kb-col kb-col-time">{{ formatDateTime(kb.updateTime || kb.createTime) }}</span>
          <span class="kb-col kb-col-wiki">
            <button
              type="button"
              class="kb-wiki-entry"
              :class="{ disabled: !hasWikiPages(kb) }"
              :disabled="!hasWikiPages(kb)"
              :title="hasWikiPages(kb) ? '进入 wiki 页面' : '暂无知识点提取页面'"
              @click.stop="hasWikiPages(kb) ? $emit('open-wiki', kb.id) : null"
            >
              {{ hasWikiPages(kb) ? '进入' : '无页面' }}
            </button>
          </span>
          <span class="kb-col kb-col-actions" @click.stop>
            <button
              v-if="canManageWiki"
              type="button"
              class="btn-link"
              @click="renameKB(kb)"
            >
              重命名
            </button>
            <button
              v-if="canManageWiki"
              type="button"
              class="btn-link"
              @click="$emit('manage', kb.id)"
            >
              管理
            </button>
            <button
              v-if="canDeleteWiki"
              type="button"
              class="btn-link danger"
              @click="$emit('delete', kb)"
            >
              删除
            </button>
            <span v-if="!canManageWiki && !canDeleteWiki" class="kb-actions-empty">—</span>
          </span>
          <span v-if="(kbStats[kb.id]?.failedJobCount || 0) > 0" class="kb-row-warning">
            ⚠ {{ t('wiki.stats.failedJobs', { count: kbStats[kb.id]?.failedJobCount || 0 }) }}
          </span>
        </div>
      </div>

      <div class="library-pager">
        <McPagination
          v-model:page="page"
          v-model:size="size"
          :total="filtered.length"
          :sizes="[12, 24, 48]"
          hide-on-single-page
        />
      </div>
    </template>

    <Teleport to="body">
      <div
        v-if="wikiModeTooltipVisible"
        class="wiki-mode-tooltip"
        role="tooltip"
        :style="wikiModeTooltipStyle"
      >
        <strong>文件夹中有文件使用“知识点提取”方式入库后，</strong>
        <strong>可点击“进入”查看知识点内容。</strong>
        <span>以“保留原文”方式入库的文件不会出现在知识点模式中。</span>
      </div>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessageBox } from 'element-plus'
import type { WikiKB } from '@/stores/useWikiStore'
import { useWikiStore } from '@/stores/useWikiStore'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { wikiApi } from '@/api/index'
import { mcToast } from '@/composables/useMcToast'
import McPagination from '@/components/common/McPagination.vue'
import { kbAccent, kbAccentFg, kbInitial } from '../utils/kbVisual'

interface KBStats {
  pageCount?: number
  wikiPageCount?: number
  enrichedPageCount?: number
  rawCount?: number
  failedJobCount: number
  [k: string]: any
}

const props = defineProps<{
  kbs: WikiKB[]
  kbStats: Record<number, KBStats>
  loading: boolean
  autoRetrievalEnabled: boolean
  autoRetrievalLoading: boolean
}>()

defineEmits<{
  (e: 'open', id: number): void
  (e: 'open-wiki', id: number): void
  (e: 'manage', id: number): void
  (e: 'create'): void
  (e: 'delete', kb: WikiKB): void
  (e: 'toggle-auto-retrieval', enabled: boolean): void
}>()

const { t } = useI18n()
const workspace = useWorkspaceStore()
const store = useWikiStore()

// view:wiki users without manage:wiki may browse but not create knowledge bases.
const canManageWiki = computed(() => workspace.can('manage:wiki'))
const canDeleteWiki = computed(() => workspace.can('delete:wiki'))
// Automatic Q&A is a workspace usage preference. Members who can contribute
// knowledge may toggle it; model/provider configuration remains admin-only.
const canToggleAutoRetrieval = computed(() => workspace.can('upload:wiki'))

const searchInput = ref('')
type SortMode = 'recent' | 'name' | 'pages'
const sortInput = ref<SortMode>('recent')
const wikiModeTooltipVisible = ref(false)
const wikiModeTooltipStyle = ref<Record<string, string>>({})

const page = ref(1)
const size = ref(12)

const filtered = computed<WikiKB[]>(() => {
  const q = searchInput.value.trim().toLowerCase()
  let list = props.kbs.slice()
  if (q) {
    list = list.filter(kb =>
      kb.name.toLowerCase().includes(q) ||
      (kb.description || '').toLowerCase().includes(q)
    )
  }
  if (sortInput.value === 'name') {
    list.sort((a, b) => a.name.localeCompare(b.name))
  } else if (sortInput.value === 'pages') {
    list.sort((a, b) => (b.pageCount || 0) - (a.pageCount || 0))
  } else {
    list.sort((a, b) => {
      const ta = a.updateTime ? new Date(a.updateTime).getTime() : 0
      const tb = b.updateTime ? new Date(b.updateTime).getTime() : 0
      return tb - ta
    })
  }
  return list
})

// Reset to page 1 whenever the filtered/sorted set changes shape — otherwise
// you can land on an out-of-range page after a search.
watch([searchInput, sortInput], () => { page.value = 1 })
watch(() => props.kbs.length, () => { page.value = 1 })

const pageItems = computed(() => {
  const start = (page.value - 1) * size.value
  return filtered.value.slice(start, start + size.value)
})

const wikiModeHintText = '文件夹中有文件使用"知识点提取"方式入库后，可点击"进入"查看知识点内容。以"保留原文"方式入库的文件不会出现在知识点进入模式中。'

function showWikiModeTooltip(event: MouseEvent | FocusEvent) {
  const target = event.currentTarget as HTMLElement | null
  if (!target) return
  const rect = target.getBoundingClientRect()
  wikiModeTooltipStyle.value = {
    left: `${rect.left + rect.width / 2}px`,
    top: `${rect.bottom + 10}px`,
  }
  wikiModeTooltipVisible.value = true
}

function hideWikiModeTooltip() {
  wikiModeTooltipVisible.value = false
}

function kbIconStyle(kb: WikiKB) {
  return {
    background: kbAccent(kb),
    color: kbAccentFg(kb),
  }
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

function hasWikiPages(kb: WikiKB) {
  const stats = props.kbStats[kb.id]
  if (typeof stats?.wikiPageCount === 'number') return stats.wikiPageCount > 0
  // Backward-compatible fallback before the refreshed backend stats arrive.
  // Most KBs have two system pages; user-generated wiki pages make this > 2.
  return (stats?.pageCount ?? kb.pageCount ?? 0) > 2
}

async function renameKB(kb: WikiKB) {
  if (!canManageWiki.value) return
  try {
    const result = await ElMessageBox.prompt('第一行填写名称；第二行可填写描述（可留空）', '重命名知识库', {
      inputValue: kb.description ? `${kb.name}\n${kb.description}` : kb.name,
      inputType: 'textarea',
      inputPattern: /\S+/,
      inputErrorMessage: '名称不能为空',
      confirmButtonText: '保存',
      cancelButtonText: t('common.cancel'),
    })
    const lines = String(result.value || '').split(/\r?\n/)
    const name = (lines.shift() || '').trim()
    const description = lines.join('\n').trim()
    if (!name) return
    if (name === kb.name && description === (kb.description || '')) return
    await wikiApi.updateKB(kb.id, { name, description })
    await store.fetchKnowledgeBases()
    mcToast.success('已更新知识库信息')
  } catch (e: any) {
    if (e === 'cancel' || e === 'close') return
    mcToast.error(e?.response?.data?.message || e?.message || '更新知识库失败')
  }
}
</script>

<style scoped>
.wiki-library { display: flex; flex-direction: column; }

.btn-primary { display: inline-flex; align-items: center; gap: 6px; padding: 10px 18px; background: linear-gradient(135deg, var(--mc-primary), var(--mc-primary-hover)); color: white; border: none; border-radius: 14px; font-size: 14px; font-weight: 600; cursor: pointer; box-shadow: var(--mc-shadow-soft); transition: opacity 0.15s; }
.btn-primary:hover { opacity: 0.9; }
.page-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; justify-content: flex-end; }
.auto-retrieval-control {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 210px;
  padding: 8px 12px;
  border: 1px solid var(--mc-border-light);
  border-radius: 14px;
  background: var(--mc-bg-elevated);
  transition: border-color 0.15s, background 0.15s;
}
.auto-retrieval-control.enabled {
  border-color: color-mix(in srgb, var(--mc-primary) 42%, var(--mc-border-light));
  background: var(--mc-primary-bg);
}
.auto-retrieval-control.readonly { opacity: 0.82; }
.auto-retrieval-copy { display: flex; flex: 1; min-width: 0; flex-direction: column; gap: 2px; }
.auto-retrieval-title { color: var(--mc-text-primary); font-size: 13px; font-weight: 650; white-space: nowrap; }
.auto-retrieval-status { color: var(--mc-text-tertiary); font-size: 11px; white-space: nowrap; }
.switch {
  position: relative;
  width: 42px;
  height: 24px;
  flex: 0 0 auto;
  padding: 0;
  border: none;
  border-radius: 9999px;
  background: var(--mc-border);
  cursor: pointer;
  transition: background 0.18s;
}
.auto-retrieval-control.enabled .switch { background: var(--mc-primary); }
.switch:disabled { cursor: not-allowed; }
.switch-thumb {
  position: absolute;
  top: 3px;
  left: 3px;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: #fff;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.2);
  transition: transform 0.18s;
}
.auto-retrieval-control.enabled .switch-thumb { transform: translateX(18px); }

.library-toolbar {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 14px;
  margin-bottom: 18px;
}
.library-count {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  padding-right: 14px;
  border-right: 1px solid var(--mc-border-light);
}
.library-search {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 12px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  color: var(--mc-text-tertiary);
  transition: border-color 0.15s;
  max-width: 360px;
}
.library-search:focus-within { border-color: var(--mc-primary); }
.library-search-input {
  flex: 1;
  border: none;
  background: transparent;
  font-size: 13px;
  color: var(--mc-text-primary);
  outline: none;
  min-width: 0;
}
.library-search-input::placeholder { color: var(--mc-text-tertiary); }
.library-search-clear { border: none; background: none; cursor: pointer; color: var(--mc-text-tertiary); font-size: 12px; padding: 0; line-height: 1; }
.library-search-clear:hover { color: var(--mc-text-secondary); }

.library-sort { margin-left: auto; }
.library-sort-select {
  padding: 7px 12px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  color: var(--mc-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  outline: none;
  transition: border-color 0.15s;
}
.library-sort-select:focus { border-color: var(--mc-primary); }

.library-message {
  text-align: center;
  padding: 48px 16px;
  color: var(--mc-text-tertiary);
  font-size: 14px;
}

.library-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 60px 20px;
  gap: 14px;
}
.library-empty-icon { color: var(--mc-text-tertiary); opacity: 0.6; }
.library-empty-title { font-size: 18px; font-weight: 700; color: var(--mc-text-primary); margin: 0; }
.library-empty-hint { font-size: 13px; color: var(--mc-text-tertiary); margin: 0 0 8px; max-width: 380px; line-height: 1.5; }

.kb-table {
  overflow: visible;
  border: 1px solid var(--mc-border-light);
  border-radius: 16px;
  background: var(--mc-bg-elevated);
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.04);
}
.kb-table-head,
.kb-table-row {
  display: grid;
  grid-template-columns: 58px minmax(190px, 1.15fr) minmax(220px, 1.65fr) minmax(105px, .72fr) minmax(120px, .72fr) minmax(170px, 1fr);
  align-items: center;
  gap: 12px;
}
.kb-table-head {
  min-height: 40px;
  padding: 0 16px;
  border-bottom: 1px solid var(--mc-border-light);
  background: linear-gradient(180deg, var(--mc-bg-muted), var(--mc-bg-elevated));
  color: var(--mc-text-tertiary);
  font-size: 12px;
  font-weight: 700;
}
.kb-table-row {
  position: relative;
  min-height: 64px;
  padding: 11px 16px;
  border-bottom: 1px solid var(--mc-border-light);
  background: var(--mc-bg-elevated);
  cursor: pointer;
  transition: background .15s, box-shadow .15s;
}
.kb-table-row:last-child { border-bottom: none; }
.kb-table-row:hover {
  background: var(--mc-bg-muted);
  box-shadow: inset 3px 0 0 var(--mc-primary);
}
.kb-table-row--warn {
  background: color-mix(in srgb, var(--mc-danger) 5%, var(--mc-bg-elevated));
}
.kb-col { min-width: 0; }
.kb-col-index {
  color: var(--mc-text-tertiary);
  font-size: 13px;
  font-weight: 700;
  text-align: center;
  font-variant-numeric: tabular-nums;
}
.kb-col-name {
  display: flex;
  align-items: center;
  gap: 10px;
}
.kb-list-icon {
  width: 36px;
  height: 36px;
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 12px;
  font-size: 16px;
  font-weight: 800;
  letter-spacing: -0.03em;
}
.kb-name-main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.kb-name-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--mc-text-primary);
  font-size: 14px;
  font-weight: 700;
}
.kb-name-meta {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--mc-text-tertiary);
  font-size: 11px;
  white-space: nowrap;
}
.kb-name-meta > span + span::before {
  content: '·';
  margin-right: 8px;
  color: var(--mc-border);
}
.kb-status-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
}
.kb-status-dot.active { background: var(--mc-success); }
.kb-status-dot.processing { background: var(--mc-primary); animation: pulse 1.4s ease-in-out infinite; }
.kb-status-dot.error { background: var(--mc-danger); }
@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: .4; }
}
.kb-col-desc {
  color: var(--mc-text-secondary);
  font-size: 13px;
}
.kb-desc-text {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.kb-desc-empty,
.kb-actions-empty {
  color: var(--mc-text-tertiary);
}
.kb-col-time {
  color: var(--mc-text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.kb-col-wiki,
.kb-col-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.wiki-mode-hint {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 17px;
  height: 17px;
  border-radius: 9999px;
  border: 1.5px solid color-mix(in srgb, var(--mc-text-tertiary) 62%, transparent);
  background: var(--mc-bg-elevated);
  color: var(--mc-text-tertiary);
  font-size: 11px;
  font-weight: 800;
  line-height: 1;
  font-family: ui-sans-serif, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  cursor: help;
  box-sizing: border-box;
  transform: translateY(1px);
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.wiki-mode-hint:hover,
.wiki-mode-hint:focus-visible {
  color: var(--mc-primary);
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
}
.wiki-mode-hint:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.wiki-mode-tooltip {
  position: fixed;
  z-index: 10000;
  width: min(390px, 68vw);
  padding: 12px 14px;
  border-radius: 12px;
  background: #1f2937;
  color: rgba(255, 255, 255, 0.9);
  box-shadow: 0 14px 32px rgba(15, 23, 42, 0.24);
  transform: translateX(-50%);
  pointer-events: none;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.72;
  text-align: left;
  white-space: normal;
}
.wiki-mode-tooltip strong,
.wiki-mode-tooltip span {
  display: block;
}
.wiki-mode-tooltip span {
  margin-top: 6px;
  color: rgba(255, 255, 255, 0.76);
}
.kb-col-actions {
  justify-content: flex-end;
}
.kb-wiki-entry {
  padding: 5px 12px;
  border: 1px solid color-mix(in srgb, var(--mc-primary) 35%, var(--mc-border-light));
  border-radius: 999px;
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  transition: background .15s, color .15s, border-color .15s;
}
.kb-wiki-entry:hover:not(:disabled) {
  border-color: var(--mc-primary);
  background: var(--mc-primary);
  color: #fff;
}
.kb-wiki-entry.disabled,
.kb-wiki-entry:disabled {
  border-color: var(--mc-border-light);
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
  cursor: not-allowed;
}
.btn-link {
  padding: 3px 4px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 650;
  line-height: 1.4;
  cursor: pointer;
}
.btn-link:hover {
  background: var(--mc-primary-bg);
}
.btn-link.danger { color: var(--mc-danger); }
.btn-link.danger:hover { background: var(--mc-danger-bg); }
.kb-row-warning {
  grid-column: 2 / -1;
  margin-top: -4px;
  color: var(--mc-danger);
  font-size: 11px;
}

.library-pager {
  margin-top: 18px;
  display: flex;
  justify-content: center;
}

@media (max-width: 980px) {
  .page-actions { width: 100%; justify-content: flex-start; }
  .library-toolbar { flex-wrap: wrap; }
  .library-search { max-width: 100%; }
  .library-sort { margin-left: 0; }
  .kb-table-head { display: none; }
  .kb-table-row {
    grid-template-columns: 42px 1fr;
    align-items: flex-start;
    gap: 8px 12px;
  }
  .kb-col-name,
  .kb-col-desc,
  .kb-col-time,
  .kb-col-wiki,
  .kb-col-actions,
  .kb-row-warning {
    grid-column: 2;
  }
  .kb-col-actions { justify-content: flex-start; }
}
</style>
