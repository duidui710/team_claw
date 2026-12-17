<template>
  <button
    v-if="raw.ingestMode === 'wiki' && ['failed', 'partial'].includes(raw.processingStatus)"
    type="button"
    class="keep-original"
    :disabled="busy"
    @click.stop="switchMode"
  >{{ t('wiki.quickUpload.keepOriginal') }}</button>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { wikiApi } from '@/api/index'
import { mcConfirm } from '@/components/common/useConfirm'
import { mcToast } from '@/composables/useMcToast'
import type { WikiRawMaterial } from '@/stores/useWikiStore'

const props = defineProps<{ raw: WikiRawMaterial }>()
const emit = defineEmits<{ switched: [kbId: number] }>()
const { t } = useI18n()
const busy = ref(false)

async function switchMode() {
  if (busy.value) return
  const { kbId, id, title } = props.raw
  busy.value = true
  try {
    const confirmed = await mcConfirm({
      title: t('wiki.quickUpload.keepOriginal'),
      message: t('wiki.quickUpload.switchHint', { title }),
      confirmText: t('wiki.quickUpload.keepOriginal'),
      tone: 'primary',
    })
    if (!confirmed || props.raw.id !== id || props.raw.kbId !== kbId) return
    await wikiApi.changeRawMode(kbId, id, 'standard')
    emit('switched', kbId)
  } catch (error) {
    mcToast.error(error instanceof Error ? error.message.replace('MATERIAL_BUSY: ', '') : t('wiki.quickUpload.switchFailed'))
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.keep-original { padding: 3px 0; border: 0; background: none; color: var(--mc-primary); cursor: pointer; font-size: 12px; }
.keep-original:disabled { opacity: .55; cursor: wait; }
</style>
