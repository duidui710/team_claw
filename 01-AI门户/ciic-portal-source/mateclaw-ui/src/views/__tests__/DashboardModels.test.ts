import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, nextTick, reactive } from 'vue'
import { createI18n } from 'vue-i18n'
import Dashboard from '../Dashboard.vue'

const api = vi.hoisted(() => ({ catalog: vi.fn(), providers: vi.fn(), active: vi.fn(), push: vi.fn() }))
const access = reactive({ isGlobalAdmin: false })
vi.mock('@/stores/useWorkspaceStore', () => ({ useWorkspaceStore: () => access }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.push }) }))
vi.mock('@/components/dashboard/OperationalExport.vue', () => ({ default: { render: () => null } }))
vi.mock('@/api', () => ({
  dashboardApi: { overview: async () => ({ data: {} }), recentRuns: async () => ({ data: [] }), trend: async () => ({ data: [] }) },
  modelApi: { getChatCatalog: api.catalog, listProviders: api.providers, getActive: api.active },
  http: { get: async () => ({ data: {} }) },
}))
let app: ReturnType<typeof createApp> | undefined
const messages = { common: { loading: 'Loading', retry: 'Retry' }, chat: { loadModelFailed: 'Model loading failed' },
  dashboard: { models: { empty: 'No models configured', emptyCta: 'Configure', manage: 'Manage' } } }
async function flush() { await new Promise(resolve => setTimeout(resolve, 0)); await nextTick() }
async function mount() {
  const host = document.createElement('div'); document.body.append(host)
  app = createApp(Dashboard)
  app.use(createI18n({ legacy: false, locale: 'en', messages: { en: messages }, missingWarn: false, fallbackWarn: false }))
  app.component('ElIcon', { template: '<span><slot /></span>' })
  app.mount(host); await flush(); return host
}
const catalog = { providers: [{ id: 'company', name: 'Company models', liveness: 'LIVE', configured: true, models: [] }],
  models: [{ provider: 'company', modelName: 'chat-model' }], defaultModel: { provider: 'company', modelName: 'chat-model' } }
beforeEach(() => { vi.clearAllMocks(); access.isGlobalAdmin = false })
afterEach(() => { app?.unmount(); document.body.innerHTML = '' })
describe('dashboard model catalog', () => {
  it('shows the shared catalog for an ordinary user without calling admin endpoints', async () => {
    api.catalog.mockResolvedValue({ data: catalog })
    const host = await mount()
    expect(host.textContent).toContain('Company models')
    expect(host.textContent).toContain('chat-model')
    expect(host.textContent).not.toContain('No models configured')
    expect(api.providers).not.toHaveBeenCalled(); expect(api.active).not.toHaveBeenCalled()
    expect(host.querySelector('.models-manage')).toBeNull()
    expect((host.querySelector('.provider-chip') as HTMLButtonElement).disabled).toBe(true)
  })
  it('shows request failure separately and can retry without claiming the model is unconfigured', async () => {
    api.catalog.mockRejectedValueOnce(new Error('403')).mockResolvedValueOnce({ data: catalog })
    const host = await mount()
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('Model loading failed')
    expect(host.textContent).not.toContain('No models configured')
    ;(host.querySelector('[role="alert"] button') as HTMLButtonElement).click(); await flush()
    expect(host.querySelector('[role="alert"]')).toBeNull()
    expect(host.textContent).toContain('chat-model')
  })
  it('shows configuration controls only for an administrator when the catalog really is empty', async () => {
    api.catalog.mockResolvedValue({ data: { providers: [], models: [], defaultModel: null } })
    const host = await mount()
    expect(host.textContent).toContain('No models configured')
    expect(host.querySelector('.models-empty__btn')).toBeNull()
    access.isGlobalAdmin = true; await nextTick()
    expect(host.querySelector('.models-manage')).not.toBeNull()
    ;(host.querySelector('.models-empty__btn') as HTMLButtonElement).click()
    expect(api.push).toHaveBeenCalledWith('/settings/models')
  })
})
