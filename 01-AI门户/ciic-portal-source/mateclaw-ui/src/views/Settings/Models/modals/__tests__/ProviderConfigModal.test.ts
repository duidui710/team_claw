import { afterEach, describe, expect, it } from 'vitest'
import { createApp, nextTick, reactive } from 'vue'
import { createI18n } from 'vue-i18n'
import ProviderConfigModal from '../ProviderConfigModal.vue'

const apps: ReturnType<typeof createApp>[] = []

async function mountModal() {
  const host = document.createElement('div')
  host.style.cssText = 'height: 200px; overflow: hidden; transform: translateY(-100px)'
  document.body.appendChild(host)
  const props = reactive({
    show: true,
    editingProvider: null,
    form: {
      id: '', name: '', baseUrl: '', apiKey: '', apiKeyPrefix: 'sk-',
      protocol: 'openai-compatible', chatModel: 'OpenAIChatModel',
      requireApiKey: true, generateKwargsText: '{}', enableSearch: false,
      searchStrategy: '', fallbackPriority: 0,
    },
    advancedOpen: false,
    protocolOptions: [{ value: 'openai-compatible', label: 'OpenAI' }],
    baseUrlPlaceholder: '', baseUrlHint: '', apiKeyPlaceholder: '',
  })
  let saves = 0
  let closes = 0
  const app = createApp(ProviderConfigModal, {
    ...props,
    onSave: () => { saves++ },
    onClose: () => { closes++ },
  })
  app.use(createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': {} }, missingWarn: false, fallbackWarn: false }))
  app.mount(host)
  apps.push(app)
  await nextTick()
  return { host, saves: () => saves, closes: () => closes }
}

afterEach(() => {
  for (const app of apps.splice(0)) app.unmount()
  document.body.innerHTML = ''
})

describe('ProviderConfigModal viewport isolation', () => {
  it('mounts the overlay on body rather than inside the clipped settings container', async () => {
    const { host } = await mountModal()
    const overlay = document.querySelector('.provider-config-overlay')
    expect(overlay?.parentElement).toBe(document.body)
    expect(host.querySelector('.provider-config-overlay')).toBeNull()
    expect(document.querySelector('[role="dialog"]')?.getAttribute('aria-modal')).toBe('true')
    expect(document.querySelector('.modal-overlay, .modal')).toBeNull()
  })

  it('keeps save and close events working after teleporting', async () => {
    const modal = await mountModal()
    document.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!.click()
    document.querySelector<HTMLButtonElement>('.modal-close')!.click()
    expect(modal.saves()).toBe(1)
    expect(modal.closes()).toBe(1)
  })

  it('removes the teleported overlay when the component is unmounted', async () => {
    await mountModal()
    apps.pop()!.unmount()
    expect(document.querySelector('.provider-config-overlay')).toBeNull()
  })
})
