<template>
  <div class="mc-page-shell memory-shell">
    <div class="mc-page-frame memory-frame">
      <div class="memory-card mc-surface-card">
        <header class="memory-header">
          <div>
            <div class="mc-page-kicker">{{ t('memory.kicker') }}</div>
            <h2>{{ t('memory.tabPersonal') }}</h2>
            <p>{{ t('memory.personal.pageDescription') }}</p>
          </div>
        </header>

        <PersonalMemoryBrowser
          v-if="selectedAgentId"
          :agent-id="selectedAgentId"
        />
        <MemoryEmptyState
          v-else
          icon="profile"
          :text="t('memory.shared.noAssistant')"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useAgentStore } from '@/stores/useAgentStore'
import PersonalMemoryBrowser from './components/PersonalMemoryBrowser.vue'
import MemoryEmptyState from './components/MemoryEmptyState.vue'

const { t } = useI18n()
const agentStore = useAgentStore()
const selectedAgentId = ref<string | number>('')

onMounted(async () => {
  await agentStore.fetchAgents()
  selectedAgentId.value = agentStore.agents[0]?.id || ''
})
</script>

<style scoped>
.memory-frame {
  max-width: 1040px;
}

.memory-card {
  min-height: calc(100vh - 120px);
  padding: 26px;
}

.memory-header {
  display: flex;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 24px;
  padding-bottom: 18px;
  border-bottom: 1px solid var(--mc-border-light);
}

.memory-header h2 {
  margin: 3px 0 6px;
  color: var(--mc-text-primary);
  font-size: 22px;
  letter-spacing: -0.03em;
}

.memory-header p {
  margin: 0;
  color: var(--mc-text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

@media (max-width: 768px) {
  .memory-card {
    min-height: 0;
    padding: 18px;
  }
}
</style>
