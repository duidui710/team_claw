import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, h, nextTick, ref } from 'vue'
import { createI18n } from 'vue-i18n'
import { useProviderDiscovery } from '../../composables/useProviderDiscovery'
import ManageModelsModal from '../ManageModelsModal.vue'
import type { ProviderInfo } from '@/types'

const mocks = vi.hoisted(() => ({ rename: vi.fn(), error: vi.fn() }))
vi.mock('@/api', () => ({ modelApi: { renameModel: mocks.rename } }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { error: mocks.error } }))
const apps: ReturnType<typeof createApp>[] = []

async function mount() {
  const model = { id: 'deepseek-v4-flash-2', name: '旧名称' }
  const currentProvider = ref<ProviderInfo | null>({
    id: 'company', name: '公司模型', models: [], extraModels: [model],
    isCustom: true, isLocal: false, supportModelDiscovery: false,
    supportConnectionCheck: true, freezeUrl: false, requireApiKey: true,
    configured: true, available: true,
  })
  const refresh = vi.fn(async () => {
    currentProvider.value = { ...currentProvider.value!, extraModels: [{ ...model, name: mocks.rename.mock.calls.at(-1)?.[2] ?? model.name }] }
  })
  let state!: ReturnType<typeof useProviderDiscovery>
  const host = document.createElement('div')
  document.body.append(host)
  const app = createApp({ setup() {
    state = useProviderDiscovery({ currentProvider, refreshCurrentProvider: refresh })
    state.openManageModelsModal(currentProvider.value!)
    return () => h(ManageModelsModal, {
      show: state.showManageModelsModal.value, provider: currentProvider.value,
      modelForm: state.providerModelForm,
      renamingModelId: state.renamingModelId.value, renameDraft: state.modelNameDraft.value,
      renameSaving: state.savingModelName.value,
      'onUpdate:renameDraft': (value: string) => { state.modelNameDraft.value = value },
      onStartRename: state.startRenameModel, onCancelRename: state.cancelRenameModel,
      onSaveRename: () => { void state.saveModelName() },
      discovering: false, discoverResult: null, selectedNewModelIds: [],
      applyingModels: false, allNewSelected: false, testingModelId: null,
      modelTestResults: {}, isExtraModel: () => true, isActiveModel: () => false,
      getProviderIcon: () => '', onIconError: () => {},
    })
  } })
  app.use(createI18n({ legacy: false, locale: 'zh', messages: { zh: {} }, missingWarn: false, fallbackWarn: false }))
  app.mount(host); apps.push(app); await nextTick()
  return { host, state, model, refresh }
}

beforeEach(() => { vi.clearAllMocks(); mocks.rename.mockResolvedValue({ data: null }) })
afterEach(() => { apps.splice(0).forEach(app => app.unmount()); document.body.innerHTML = '' })

describe('existing model rename', () => {
  it('shows inline editing and saves a trimmed display name without altering the model ID', async () => {
    const { host, state, refresh } = await mount()
    host.querySelector<HTMLButtonElement>('.rename-model-btn')!.click(); await nextTick(); await nextTick()
    const input = host.querySelector<HTMLInputElement>('.model-rename-input')!
    expect(input.value).toBe('旧名称')
    expect(document.activeElement).toBe(input)
    input.value = '  公司 DeepSeek  '; input.dispatchEvent(new Event('input', { bubbles: true }))
    expect(await state.saveModelName()).toBe(true); await nextTick()
    expect(mocks.rename).toHaveBeenCalledWith('company', 'deepseek-v4-flash-2', '公司 DeepSeek')
    expect(refresh).toHaveBeenCalledWith('company')
    expect(host.querySelector('.model-list-name')?.textContent).toBe('公司 DeepSeek')
    expect(host.querySelector('.model-list-id')?.textContent).toBe('deepseek-v4-flash-2')
  })

  it('cancels without a network request and blocks a blank name', async () => {
    const { state, model } = await mount()
    state.startRenameModel(model); state.modelNameDraft.value = '   '
    expect(await state.saveModelName()).toBe(false)
    expect(mocks.rename).not.toHaveBeenCalled()
    state.cancelRenameModel(); expect(state.renamingModelId.value).toBeNull()
  })

  it('keeps the draft open when saving fails', async () => {
    const { state, model } = await mount()
    mocks.rename.mockRejectedValueOnce(new Error('保存失败'))
    state.startRenameModel(model); state.modelNameDraft.value = '新名称'
    expect(await state.saveModelName()).toBe(false)
    expect(state.renamingModelId.value).toBe(model.id)
    expect(state.modelNameDraft.value).toBe('新名称')
    expect(state.savingModelName.value).toBe(false)
    expect(mocks.error).toHaveBeenCalledWith('保存失败')
  })

  it('blocks duplicate saves and closing while the request is pending', async () => {
    const { state, model } = await mount()
    let resolve!: (value: unknown) => void
    mocks.rename.mockImplementationOnce(() => new Promise(done => { resolve = done }))
    state.startRenameModel(model); state.modelNameDraft.value = '新名称'
    const pending = state.saveModelName()
    expect(await state.saveModelName()).toBe(false)
    state.closeManageModelsModal(); expect(state.showManageModelsModal.value).toBe(true)
    expect(mocks.rename).toHaveBeenCalledTimes(1)
    resolve({ data: null }); await pending
    expect(state.savingModelName.value).toBe(false)
  })
})
