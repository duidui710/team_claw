import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import { createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { productFeatures } from '@/config/productFeatures'
import PersonalMemoryBrowser from '../PersonalMemoryBrowser.vue'
import MemorySection from '../MemorySection.vue'

const api = vi.hoisted(() => ({
  listGlobalMemoryFiles: vi.fn(), getGlobalMemoryFile: vi.fn(),
  listPersonalMemoryFiles: vi.fn(), saveGlobalMemoryFile: vi.fn(), savePersonalMemoryFile: vi.fn(),
}))
vi.mock('@/api', () => ({ agentContextApi: api, workspaceTeamApi: {} }))
const apps: ReturnType<typeof createApp>[] = []
function mount(component: any, props: any) {
  const host = document.createElement('div')
  document.body.append(host)
  const app = createApp(component, props)
  app.use(createPinia())
  app.use(createI18n({ legacy: false, locale: 'en', messages: { en: {} }, missingWarn: false, fallbackWarn: false }))
  app.mount(host)
  apps.push(app)
  return host
}
async function flush() { for (let i = 0; i < 8; i++) await Promise.resolve(); await nextTick() }
beforeEach(() => {
  vi.clearAllMocks()
  productFeatures.workspaceUi = false
  productFeatures.memoryEditing = false
  api.listGlobalMemoryFiles.mockResolvedValue({ data: [] })
})
afterEach(() => {
  apps.splice(0).forEach(app => app.unmount())
  document.body.innerHTML = ''
  productFeatures.workspaceUi = false
  productFeatures.memoryEditing = false
})
describe('temporary memory presentation', () => {
  it('keeps personal memory readable without scope tabs or editing controls', async () => {
    api.listGlobalMemoryFiles.mockResolvedValue({ data: [{ filename: 'PROFILE.md' }] })
    api.getGlobalMemoryFile.mockResolvedValue({ data: { content: '## Preferences\nKeep this saved text.' } })
    const host = mount(PersonalMemoryBrowser, { agentId: 'assistant' })
    await flush()
    expect(host.textContent).toContain('Keep this saved text.')
    expect(host.querySelector('.scope-tabs, .edit-hint, .section-actions, textarea')).toBeNull()
    expect(api.listPersonalMemoryFiles).not.toHaveBeenCalled()
    expect(api.saveGlobalMemoryFile).not.toHaveBeenCalled()
  })
  it('does not offer to create new memory when empty', async () => {
    const host = mount(PersonalMemoryBrowser, { agentId: 'assistant' })
    await flush()
    expect(host.querySelector('.create-btn')).toBeNull()
    expect(api.saveGlobalMemoryFile).not.toHaveBeenCalled()
  })
  it('restores memory editing and scope tabs through the switches', async () => {
    productFeatures.workspaceUi = true
    productFeatures.memoryEditing = true
    const host = mount(PersonalMemoryBrowser, { agentId: 'assistant' })
    await flush()
    expect(host.querySelector('.scope-tabs')).not.toBeNull()
    expect(host.querySelector('.create-btn')).not.toBeNull()
    const section = mount(MemorySection, {
      section: { heading: 'Test', body: 'Saved', userEdited: false },
      editable: true, saveHandler: vi.fn(),
    })
    section.querySelector<HTMLButtonElement>('.section-btn')!.click()
    await nextTick()
    expect(section.querySelector('textarea')).not.toBeNull()
  })
})
