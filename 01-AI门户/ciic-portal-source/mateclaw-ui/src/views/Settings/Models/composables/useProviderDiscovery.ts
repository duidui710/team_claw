import { computed, reactive, ref, type Ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { modelApi } from '@/api'
import type { DiscoverResult, ProviderInfo, ProviderModelInfo, TestResult } from '@/types'

interface ListDeps {
  currentProvider: Ref<ProviderInfo | null>
  refreshCurrentProvider: (providerId: string) => Promise<void>
}

/**
 * RFC-074 PR-1: manage-models modal + per-provider model discovery and
 * connection / model testing. All testing state (connectionResults,
 * modelTestResults) lives here so the cards can render results without the
 * list composable knowing about probes.
 */
export function useProviderDiscovery(deps: ListDeps) {
  const { t } = useI18n()

  const showManageModelsModal = ref(false)
  const providerModelForm = reactive({
    id: '',
    name: '',
  })
  const renamingModelId = ref<string | null>(null)
  const modelNameDraft = ref('')
  const savingModelName = ref(false)

  function startRenameModel(model: ProviderModelInfo) {
    if (savingModelName.value) return
    renamingModelId.value = model.id
    modelNameDraft.value = model.name
  }

  function cancelRenameModel() {
    if (savingModelName.value) return
    renamingModelId.value = null
    modelNameDraft.value = ''
  }

  async function saveModelName() {
    const providerId = deps.currentProvider.value?.id
    const modelId = renamingModelId.value
    const name = modelNameDraft.value.trim()
    if (!providerId || !modelId || savingModelName.value) return false
    if (!name || name.length > 128) {
      mcToast.error(t('settings.model.modelNameInvalid'))
      return false
    }
    savingModelName.value = true
    try {
      await modelApi.renameModel(providerId, modelId, name)
      await deps.refreshCurrentProvider(providerId)
      renamingModelId.value = null
      modelNameDraft.value = ''
      return true
    } catch (error) {
      mcToast.error(error instanceof Error ? error.message : t('settings.model.modelRenameFailed'))
      return false
    } finally {
      savingModelName.value = false
    }
  }

  const discovering = ref(false)
  const discoverResult = ref<DiscoverResult | null>(null)
  const selectedNewModelIds = ref<string[]>([])
  const applyingModels = ref(false)

  const connectionTestingId = ref<string | null>(null)
  const connectionResults = ref<Record<string, TestResult>>({})
  const testingModelId = ref<string | null>(null)
  const modelTestResults = ref<Record<string, TestResult>>({})

  const allNewSelected = computed(() => {
    if (!discoverResult.value || discoverResult.value.newCount === 0) return false
    return selectedNewModelIds.value.length === discoverResult.value.newModels.length
  })

  function openManageModelsModal(provider: ProviderInfo) {
    cancelRenameModel()
    deps.currentProvider.value = provider
    providerModelForm.id = ''
    providerModelForm.name = ''
    showManageModelsModal.value = true
  }

  function closeManageModelsModal() {
    if (savingModelName.value) return
    cancelRenameModel()
    showManageModelsModal.value = false
    deps.currentProvider.value = null
    discoverResult.value = null
    selectedNewModelIds.value = []
    modelTestResults.value = {}
    testingModelId.value = null
  }

  function isExtraModel(modelId: string) {
    return !!deps.currentProvider.value?.extraModels?.some(model => model.id === modelId)
  }

  async function addProviderModel() {
    if (!deps.currentProvider.value || !providerModelForm.id) return
    await modelApi.addProviderModel(deps.currentProvider.value.id, {
      id: providerModelForm.id,
      name: providerModelForm.name || providerModelForm.id,
    })
    await deps.refreshCurrentProvider(deps.currentProvider.value.id)
    providerModelForm.id = ''
    providerModelForm.name = ''
  }

  async function removeProviderModel(model: ProviderModelInfo) {
    if (!deps.currentProvider.value) return
    if (!confirm(t('settings.model.removeConfirm', { name: model.name }))) return
    await modelApi.removeProviderModel(deps.currentProvider.value.id, model.id)
    await deps.refreshCurrentProvider(deps.currentProvider.value.id)
  }

  function toggleSelectAll() {
    if (!discoverResult.value) return
    if (allNewSelected.value) {
      selectedNewModelIds.value = []
    } else {
      selectedNewModelIds.value = discoverResult.value.newModels.map(m => m.id)
    }
  }

  async function handleDiscoverModels() {
    if (!deps.currentProvider.value) return
    discovering.value = true
    discoverResult.value = null
    selectedNewModelIds.value = []
    try {
      const res: any = await modelApi.discoverModels(deps.currentProvider.value.id)
      discoverResult.value = res.data
      if (res.data?.newCount > 0) {
        selectedNewModelIds.value = res.data.newModels.map((m: ProviderModelInfo) => m.id)
      }
    } catch (error) {
      mcToast.error(error instanceof Error ? error.message : String(error))
    } finally {
      discovering.value = false
    }
  }

  async function handleApplyModels() {
    if (!deps.currentProvider.value || selectedNewModelIds.value.length === 0) return 0
    applyingModels.value = true
    try {
      const res: any = await modelApi.applyDiscoveredModels(
        deps.currentProvider.value.id, selectedNewModelIds.value)
      const added = res.data?.added ?? selectedNewModelIds.value.length
      discoverResult.value = null
      selectedNewModelIds.value = []
      await deps.refreshCurrentProvider(deps.currentProvider.value.id)
      return added
    } catch (error) {
      mcToast.error(error instanceof Error ? error.message : String(error))
      return 0
    } finally {
      applyingModels.value = false
    }
  }

  async function handleTestConnection(provider: ProviderInfo) {
    connectionTestingId.value = provider.id
    delete connectionResults.value[provider.id]
    try {
      const res: any = await modelApi.testConnection(provider.id)
      connectionResults.value[provider.id] = res.data
    } catch (error) {
      connectionResults.value[provider.id] = {
        success: false,
        latencyMs: 0,
        errorMessage: error instanceof Error ? error.message : String(error),
      }
    } finally {
      connectionTestingId.value = null
    }
  }

  async function handleTestModel(model: ProviderModelInfo) {
    if (!deps.currentProvider.value) return
    testingModelId.value = model.id
    delete modelTestResults.value[model.id]
    try {
      const res: any = await modelApi.testModel(deps.currentProvider.value.id, model.id)
      modelTestResults.value[model.id] = res.data
    } catch (error) {
      modelTestResults.value[model.id] = {
        success: false,
        latencyMs: 0,
        errorMessage: error instanceof Error ? error.message : String(error),
      }
    } finally {
      testingModelId.value = null
    }
  }

  return {
    renamingModelId,
    modelNameDraft,
    savingModelName,
    startRenameModel,
    cancelRenameModel,
    saveModelName,
    showManageModelsModal,
    providerModelForm,
    discovering,
    discoverResult,
    selectedNewModelIds,
    applyingModels,
    connectionTestingId,
    connectionResults,
    testingModelId,
    modelTestResults,
    allNewSelected,
    openManageModelsModal,
    closeManageModelsModal,
    isExtraModel,
    addProviderModel,
    removeProviderModel,
    toggleSelectAll,
    handleDiscoverModels,
    handleApplyModels,
    handleTestConnection,
    handleTestModel,
  }
}
