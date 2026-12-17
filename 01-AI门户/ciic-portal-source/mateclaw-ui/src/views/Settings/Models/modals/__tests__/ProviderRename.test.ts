import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, defineComponent, h, nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { useProviderForm } from '../../composables/useProviderForm'
import ProviderConfigModal from '../ProviderConfigModal.vue'
import type { ProviderInfo } from '@/types'

const mocks = vi.hoisted(() => ({ update: vi.fn(), error: vi.fn() }))
vi.mock('@/api', () => ({ modelApi: { updateProviderConfig: mocks.update } }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { error: mocks.error } }))
vi.mock('@/components/common/useConfirm', () => ({ mcConfirm: vi.fn() }))
let app: ReturnType<typeof createApp> | undefined
afterEach(() => { app?.unmount(); document.body.innerHTML = ''; vi.clearAllMocks() })

async function mount() {
  let form!: ReturnType<typeof useProviderForm>
  const reload = vi.fn().mockResolvedValue(undefined)
  app = createApp(defineComponent({
    setup() {
      form = useProviderForm({ loadProviders: reload, loadActiveModel: reload })
      return () => h(ProviderConfigModal, {
        show: form.showProviderModal.value, editingProvider: form.editingProvider.value,
        form: form.providerForm, advancedOpen: false,
        protocolOptions: [{ value: 'openai-compatible', label: 'OpenAI' }],
        baseUrlPlaceholder: '', baseUrlHint: '', apiKeyPlaceholder: '',
      })
    },
  }))
  app.use(createI18n({ legacy: false, locale: 'zh', messages: { zh: {} }, missingWarn: false, fallbackWarn: false }))
  app.mount(document.createElement('div'))
  form.openProviderConfigModal({ id: 'ciic-deepseek-test', name: '公司 DeepSeek 测试',
    isCustom: true, protocol: 'openai-compatible', baseUrl: 'http://company.test/llm/apis/ais-v2',
    generateKwargs: {}, models: [] } as unknown as ProviderInfo)
  await nextTick()
  return { form, reload }
}

describe('existing provider rename', () => {
  it('exposes the name while editing and submits it with the original provider id', async () => {
    const { form, reload } = await mount()
    const input = document.querySelector<HTMLInputElement>('input[aria-label="settings.model.fields.providerName"]')!
    expect(input.value).toBe('公司 DeepSeek 测试')
    input.value = '  公司模型服务  '
    input.dispatchEvent(new Event('input', { bubbles: true }))
    expect(await form.saveProvider()).toBe(true)
    expect(mocks.update).toHaveBeenCalledWith('ciic-deepseek-test', expect.objectContaining({
      name: '公司模型服务', apiKey: '', baseUrl: 'http://company.test/llm/apis/ais-v2',
    }))
    expect(reload).toHaveBeenCalledTimes(2)
  })

  it('does not submit blank or overlong provider names', async () => {
    const { form } = await mount()
    for (const name of ['  ', 'x'.repeat(129)]) {
      form.providerForm.name = name
      expect(await form.saveProvider()).toBe(false)
    }
    expect(mocks.update).not.toHaveBeenCalled()
    expect(form.showProviderModal.value).toBe(true)
  })
})
