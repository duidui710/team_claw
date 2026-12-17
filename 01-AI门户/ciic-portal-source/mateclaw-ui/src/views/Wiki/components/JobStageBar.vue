<template>
  <div class="job-stage-bar" :class="[`job-stage-bar--${modeClass}`, { 'is-terminal': isTerminal, 'is-failed': isTerminalFailure }]">
    <div class="stage-summary">
      <div class="stage-summary__main">
        <span class="stage-mode-chip">
          {{ modeTitle }}
        </span>
        <span class="stage-current">
          {{ currentStageText }}
        </span>
      </div>
      <div class="stage-summary__meta">
        <span v-if="pagesProgress" class="stage-percent">{{ pagesProgress }}</span>
        <span v-else class="stage-percent">{{ stagePercent }}%</span>
      </div>
    </div>

    <div class="stage-progress-track" aria-hidden="true">
      <div class="stage-progress-fill" :style="{ width: `${stagePercent}%` }"></div>
    </div>

    <div class="stage-dots">
      <div
        v-for="(stage, idx) in stages"
        :key="stage.key"
        class="stage-dot-group"
      >
        <div
          class="stage-dot"
          :class="dotClass(stage.key)"
          :title="stage.key === currentStage && errorCode ? `${errorCode}: ${errorMessage}` : ''"
        />
        <span v-if="idx < stages.length - 1" class="stage-line" :class="{ done: isStageComplete(stage.key) }" />
      </div>
    </div>
    <div class="stage-labels">
      <div
        v-for="stage in stages"
        :key="stage.key"
        class="stage-label-cell"
      >
        <span class="stage-label" :class="{ active: stage.key === currentStage && !isTerminal, done: stage.key === currentStage && isTerminal }">
          {{ t(`wiki.jobStage.${stage.key}`) }}
        </span>
      </div>
    </div>

    <!-- Model & progress info -->
    <div class="stage-info">
      <span v-if="currentModel" class="info-model">
        {{ t('wiki.jobInfo.currentModel') }}: {{ currentModel }}
      </span>
      <span v-if="isFallbackActive" class="info-fallback">
        ⚡ {{ t('wiki.jobInfo.fallbackActive') }}
      </span>
      <span v-if="pagesProgress" class="info-pages">
        {{ pagesProgress }}
      </span>
      <span v-if="elapsed" class="info-elapsed">
        {{ t('wiki.jobInfo.elapsedTime') }}: {{ elapsed }}
      </span>
    </div>

    <!-- Error state with actions -->
    <div v-if="status === 'failed'" class="stage-error">
      <span class="error-badge">❌ {{ t('wiki.jobStage.failed') }} — {{ errorCode }}</span>
      <div v-if="canManageWiki" class="error-actions">
        <button class="btn-mini" @click="$emit('reprocess')">{{ t('wiki.reprocess') }}</button>
        <button class="btn-mini btn-mini-alt" @click="$emit('repair')">{{ t('wiki.page.repair') }}</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'

const { t } = useI18n()
const workspace = useWorkspaceStore()

// Reprocess / repair are write actions — viewers see job status without them.
const canManageWiki = computed(() => workspace.can('manage:wiki'))

const props = defineProps<{
  ingestMode?: string
  stage: string
  status: string
  currentModel?: string
  isFallbackActive?: boolean
  errorCode?: string
  errorMessage?: string
  done?: number
  total?: number
  startedAt?: string
}>()

defineEmits<{
  reprocess: []
  repair: []
}>()

const stages = [
  { key: 'queued' },
  { key: 'routing' },
  { key: 'phase_a_running' },
  { key: 'phase_b_running' },
  { key: 'enriching' },
  { key: 'embedding' },
  { key: 'completed' },
]

const stageOrder = stages.map(s => s.key)

// Map backend stage values (including intermediates/terminals not shown as dots)
// to their logical position in the visible stage list.
const stageMapping: Record<string, string> = {
  phase_a_done: 'phase_b_running',  // between phase_a and phase_b → show as phase_b active
  failed: 'completed',              // terminal → all dots done up to failure point
  partial: 'completed',
  cancelled: 'completed',
}

const currentStage = computed(() => {
  const raw = props.stage
  return stageMapping[raw] ?? raw
})

const modeClass = computed(() => props.ingestMode === 'standard' ? 'standard' : props.ingestMode === 'auto' ? 'auto' : 'wiki')
const modeTitle = computed(() => {
  if (modeClass.value === 'standard') return t('wiki.ingestMode.standardShort')
  if (modeClass.value === 'auto') return t('wiki.ingestMode.autoShort')
  return t('wiki.ingestMode.wikiShort')
})
const currentStageText = computed(() => t(`wiki.jobStage.${currentStage.value}`))

// True when the job has reached any terminal state (dots should not pulse)
const isTerminal = computed(() =>
  props.status === 'completed' || props.status === 'failed' || props.status === 'partial' || props.status === 'cancelled'
)

// True specifically for failure terminals (dots show red instead of done)
const isTerminalFailure = computed(() =>
  props.status === 'failed' || props.status === 'partial' || props.status === 'cancelled'
)

function stageIndex(key: string): number {
  return stageOrder.indexOf(key)
}

function isStageComplete(key: string): boolean {
  const cur = stageIndex(currentStage.value)
  const target = stageIndex(key)
  if (cur < 0) return false
  return target < cur
}

const stagePercent = computed(() => {
  if (props.total && props.total > 0 && props.done != null) {
    return Math.max(8, Math.min(98, Math.round((props.done / props.total) * 100)))
  }
  const cur = stageIndex(currentStage.value)
  if (cur < 0) return 8
  if (isTerminal.value && !isTerminalFailure.value) return 100
  return Math.max(8, Math.min(96, Math.round(((cur + 0.45) / stageOrder.length) * 100)))
})

function dotClass(key: string) {
  const cur = stageIndex(currentStage.value)
  const target = stageIndex(key)
  if (cur < 0) return 'pending' // unknown stage → all pending
  if (isTerminalFailure.value) {
    // Terminal failure: dots before failure point are done, failure point is red
    if (target < cur) return 'done'
    if (target === cur) return 'failed'
    return 'pending'
  }
  if (isTerminal.value) {
    // Successful terminal (completed): all dots up to and including current are done (no pulse)
    if (target <= cur) return 'done'
    return 'pending'
  }
  if (target < cur) return 'done'
  if (target === cur) return 'active'
  return 'pending'
}

const pagesProgress = computed(() => {
  if (props.total && props.total > 0) {
    return t('wiki.jobInfo.pagesProgress', { done: props.done ?? 0, total: props.total })
  }
  return ''
})

const elapsed = computed(() => {
  if (!props.startedAt) return ''
  const start = new Date(props.startedAt).getTime()
  const now = Date.now()
  const sec = Math.floor((now - start) / 1000)
  if (sec < 60) return `${sec}s`
  return `${Math.floor(sec / 60)}m ${sec % 60}s`
})
</script>

<style scoped>
.job-stage-bar {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0 14px 12px 58px;
  padding: 12px 14px;
  border: 1px solid var(--mc-border-light);
  border-radius: 14px;
  background: linear-gradient(180deg, var(--mc-bg-elevated), color-mix(in srgb, var(--mc-bg-elevated) 94%, var(--mc-bg-muted) 6%));
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.05);
}

.job-stage-bar--standard {
  border-color: var(--mc-border-light);
  background: linear-gradient(180deg, var(--mc-bg-elevated), color-mix(in srgb, var(--mc-bg-elevated) 94%, var(--mc-bg-muted) 6%));
}

.stage-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.stage-summary__main {
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.stage-mode-chip {
  flex-shrink: 0;
  padding: 3px 9px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--mc-primary) 9%, var(--mc-bg-elevated));
  color: var(--mc-primary);
  font-size: 11px;
  font-weight: 700;
}

.job-stage-bar--standard .stage-mode-chip {
  color: var(--mc-success);
  background: color-mix(in srgb, var(--mc-success) 9%, var(--mc-bg-elevated));
}

.stage-current {
  min-width: 0;
  overflow: hidden;
  color: var(--mc-text-primary);
  font-size: 12px;
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stage-summary__meta {
  flex-shrink: 0;
  color: var(--mc-text-tertiary);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.stage-progress-track {
  position: relative;
  height: 6px;
  overflow: hidden;
  border-radius: 999px;
  background: color-mix(in srgb, var(--mc-border-light) 70%, transparent);
}

.stage-progress-fill {
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--mc-primary), color-mix(in srgb, var(--mc-primary) 68%, #fff));
  box-shadow: 0 0 14px color-mix(in srgb, var(--mc-primary) 28%, transparent);
  transition: width 0.35s ease;
}

.job-stage-bar--standard .stage-progress-fill {
  background: linear-gradient(90deg, var(--mc-success), color-mix(in srgb, var(--mc-success) 68%, #fff));
  box-shadow: 0 0 14px color-mix(in srgb, var(--mc-success) 24%, transparent);
}

.stage-dots {
  display: flex;
  align-items: center;
  gap: 0;
  padding: 2px 2px 0;
}

.stage-dot-group {
  display: flex;
  align-items: center;
  flex: 1;
}

/* The last cell only contains a dot (no trailing connector line). With
 * flex:1 it would reserve a full segment of empty space after the dot,
 * which makes the final stage look stranded — the connector going into
 * it appears to stop short and there's a visible blank gap on the right.
 * Pin the last cell to dot-width so the 6 connector lines distribute
 * evenly between the 7 dots and the final dot anchors to the right edge. */
.stage-dot-group:last-child {
  flex: 0 0 auto;
}

.stage-dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex-shrink: 0;
  transition: all 0.3s;
  border: 2px solid var(--mc-bg-elevated);
}

.stage-dot.done { background: var(--mc-primary); }
.stage-dot.active { background: var(--mc-primary); box-shadow: 0 0 0 3px rgba(217,119,87,0.25); animation: pulse 1.5s infinite; }
.stage-dot.pending { background: color-mix(in srgb, var(--mc-border) 76%, transparent); }
.stage-dot.failed { background: var(--mc-danger); box-shadow: 0 0 0 3px rgba(245,108,108,0.2); }

.job-stage-bar--standard .stage-dot.done,
.job-stage-bar--standard .stage-dot.active {
  background: var(--mc-success);
}

@keyframes pulse {
  0%, 100% { box-shadow: 0 0 0 3px rgba(217,119,87,0.25); }
  50% { box-shadow: 0 0 0 5px rgba(217,119,87,0.1); }
}

.stage-line {
  flex: 1;
  height: 3px;
  background: color-mix(in srgb, var(--mc-border) 70%, transparent);
  margin: 0 2px;
  border-radius: 999px;
  transition: background 0.3s;
}
.stage-line.done { background: var(--mc-primary); }
.job-stage-bar--standard .stage-line.done { background: var(--mc-success); }

/* Labels mirror the dot-row's flex structure so each label cell is the
 * same width as its matching dot cell. The last cell pins to dot-width
 * (matching .stage-dot-group:last-child above), and inside every cell the
 * label is centered horizontally over the dot at the cell's left edge by
 * shifting it half the dot width and translating back by half its own
 * width — keeping label text centered above each dot at any container
 * width. */
.stage-labels {
  display: flex;
  align-items: flex-start;
}
.stage-label-cell {
  flex: 1;
  display: flex;
  justify-content: flex-start;
  overflow: visible;
}
.stage-label-cell:last-child {
  flex: 0 0 auto;
}
.stage-label {
  font-size: 10px;
  color: var(--mc-text-tertiary);
  text-align: center;
  white-space: nowrap;
  margin-left: 5px;
  transform: translateX(-50%);
}
.stage-label.active { color: var(--mc-primary); font-weight: 600; }
.stage-label.done { color: var(--mc-success, #5a8a5a); font-weight: 600; }
.job-stage-bar--standard .stage-label.active { color: var(--mc-success); }

.stage-info {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11px;
  color: var(--mc-text-secondary);
}
.stage-info > span {
  padding: 3px 8px;
  border-radius: 999px;
  background: var(--mc-bg-muted);
}
.info-fallback { color: var(--mc-primary); font-weight: 600; }
.info-pages { font-variant-numeric: tabular-nums; }

.stage-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px;
  background: var(--mc-danger-bg);
  border-radius: 8px;
}
.error-badge { font-size: 11px; color: var(--mc-danger); font-weight: 500; }
.error-actions { display: flex; gap: 6px; }
.btn-mini {
  padding: 3px 10px;
  font-size: 11px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  cursor: pointer;
}
.btn-mini:hover { background: var(--mc-bg-sunken); }
.btn-mini-alt { color: var(--mc-primary); border-color: var(--mc-primary); }
</style>
