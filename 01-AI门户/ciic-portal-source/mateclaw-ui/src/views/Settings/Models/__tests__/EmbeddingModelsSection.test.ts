import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
const api = vi.hoisted(() => ({ listByType: vi.fn(), getDefaultEmbedding: vi.fn(), listProviders: vi.fn(),
  testEmbedding: vi.fn(), setDefaultEmbedding: vi.fn() }))
vi.mock('@/api', () => ({ modelApi: api }))
import EmbeddingModelsSection from '../EmbeddingModelsSection.vue'
import { productFeatures } from '@/config/productFeatures'

const apps: ReturnType<typeof createApp>[] = []
const fixtures = [
  { id: 1, name: 'Text Embedding v3', provider: 'dashscope', modelName: 'text-embedding-v3', builtin: true },
  { id: 2, name: 'Text Embedding v2', provider: 'dashscope', modelName: 'text-embedding-v2', builtin: true },
  { id: 3, name: '公司 Embedding', provider: 'company', modelName: 'qwen3-embedding-4b', builtin: false },
]
async function mount() {
  const host = document.createElement('div'); document.body.appendChild(host)
  const app = createApp(EmbeddingModelsSection)
  app.use(createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': {} }, missingWarn: false, fallbackWarn: false }))
  app.mount(host); apps.push(app)
  await new Promise(resolve => setTimeout(resolve, 0)); await nextTick()
  return host
}
beforeEach(() => {
  vi.clearAllMocks(); productFeatures.builtinEmbeddingModels = false
  api.listByType.mockResolvedValue({ data: fixtures })
  api.getDefaultEmbedding.mockResolvedValue({ data: { defaultModelId: '3' } })
  api.listProviders.mockResolvedValue({ data: [{ id: 'company', name: '公司模型服务' }] })
})
afterEach(() => {
  apps.splice(0).forEach(app => app.unmount()); document.body.innerHTML = ''
  productFeatures.builtinEmbeddingModels = false
})
describe('embedding model presentation', () => {
  it('hides only the two bundled cards and retains company/default and add controls', async () => {
    const host = await mount()
    expect(host.querySelectorAll('.embedding-card')).toHaveLength(1)
    expect(host.textContent).toContain('qwen3-embedding-4b')
    expect(host.textContent).not.toContain('text-embedding-v2')
    expect(host.textContent).not.toContain('text-embedding-v3')
    expect(host.querySelector('.default-badge')).not.toBeNull()
    expect(host.querySelector('.embedding-add-box')).not.toBeNull()
    expect(api.setDefaultEmbedding).not.toHaveBeenCalled()
  })
  it('can restore the built-in cards using the presentation switch', async () => {
    productFeatures.builtinEmbeddingModels = true
    expect((await mount()).querySelectorAll('.embedding-card')).toHaveLength(3)
  })
  it('keeps manually added models even when they have the same model identifier', async () => {
    api.listByType.mockResolvedValue({ data: [...fixtures,
      { id: 4, name: 'Manual model', provider: 'dashscope', modelName: 'text-embedding-v3', builtin: false }] })
    const host = await mount()
    expect(host.querySelectorAll('.embedding-card')).toHaveLength(2)
    expect(host.textContent).toContain('Manual model')
  })
  it('warns when the stored default is hidden without silently changing it', async () => {
    api.getDefaultEmbedding.mockResolvedValue({ data: { defaultModelId: '1' } })
    const host = await mount()
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('请将公司模型设为系统默认')
    expect(api.setDefaultEmbedding).not.toHaveBeenCalled()
  })
  it('continues testing the company model using its actual ID', async () => {
    api.testEmbedding.mockResolvedValue({ data: { success: true, dimensions: 2560 } })
    const host = await mount()
    host.querySelector<HTMLButtonElement>('.test-btn')!.click(); await nextTick()
    expect(api.testEmbedding).toHaveBeenCalledWith(3)
  })
})
