import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, defineComponent, h, nextTick, reactive } from 'vue'
import { createPinia } from 'pinia'
import PortalLinks from '../index.vue'
import PortalHeaderLinks from '@/components/common/PortalHeaderLinks.vue'
import { defaultPortalLinks, type PortalLink } from '@/utils/portalLinks'
import { usePortalLinksStore } from '@/stores/usePortalLinksStore'

const api = vi.hoisted(() => ({ getPortalLinks: vi.fn(), updatePortalLinks: vi.fn() }))
vi.mock('@/api', () => ({ settingsApi: api }))
const access = reactive({ isGlobalAdmin: false })
vi.mock('@/stores/useWorkspaceStore', () => ({ useWorkspaceStore: () => access }))
const apps: ReturnType<typeof createApp>[] = []
let pinia = createPinia()
function mount(component: any) {
  const host = document.createElement('div'); document.body.append(host)
  const app = createApp(component); app.use(pinia)
  app.component('RouterLink', defineComponent({ props: ['to'], setup: (props, { slots }) => () => h('a', { href: props.to }, slots.default?.()) }))
  app.mount(host); apps.push(app); return host
}
async function flush() { for (let i = 0; i < 10; i++) await Promise.resolve(); await nextTick() }
beforeEach(() => {
  pinia = createPinia(); vi.clearAllMocks(); access.isGlobalAdmin = false
  api.getPortalLinks.mockResolvedValue({ data: defaultPortalLinks() })
  api.updatePortalLinks.mockImplementation(async (links: PortalLink[]) => ({ data: links.map(link => ({ ...link })) }))
})
afterEach(() => { apps.splice(0).forEach(app => app.unmount()); document.body.innerHTML = '' })
describe('portal shortcut editor and header', () => {
  it('does not let a late read overwrite a completed save', async () => {
    mount(PortalHeaderLinks); await flush()
    const store = usePortalLinksStore(pinia)
    let finishSave!: (value: any) => void
    let finishRead!: (value: any) => void
    api.updatePortalLinks.mockReturnValue(new Promise(resolve => { finishSave = resolve }))
    const save = store.save([])
    api.getPortalLinks.mockReturnValue(new Promise(resolve => { finishRead = resolve }))
    const read = store.load()
    finishSave({ data: [] }); await save
    finishRead({ data: defaultPortalLinks() }); await read
    expect(store.links).toEqual([])
  })
  it('respects administrator visibility and renders the configured tooltip and target safely', async () => {
    api.getPortalLinks.mockResolvedValue({ data: [
      ...defaultPortalLinks(),
      { id: 'company', name: '公司平台', icon: 'globe', tooltip: '进入公司平台', url: 'https://ai-agent-platform.ciic.com.cn', newTab: true, adminOnly: false, enabled: true },
    ] })
    const header = mount(PortalHeaderLinks); await flush()
    expect(header.querySelector('a[href="/agents"]')).toBeNull()
    const link = header.querySelector<HTMLAnchorElement>('a[href="https://ai-agent-platform.ciic.com.cn"]')!
    expect(link.title).toBe('进入公司平台'); expect(link.target).toBe('_blank')
    expect(link.rel).toContain('noopener'); expect(link.querySelector('svg path')).not.toBeNull()
    access.isGlobalAdmin = true; await nextTick()
    expect(header.querySelector('a[href="/agents"]')).not.toBeNull()
  })
  it('adds and saves a new link and immediately updates the shared header', async () => {
    const header = mount(PortalHeaderLinks)
    const editor = mount(PortalLinks); await flush()
    Array.from(editor.querySelectorAll('button')).find(button => button.textContent?.includes('添加链接'))!.click()
    await nextTick()
    const inputs = editor.querySelectorAll<HTMLElement>('article')[3]!.querySelectorAll<HTMLInputElement>('.link-fields input')
    for (const [index, value] of [' 新平台 ', '悬浮说明', 'https://example.com/platform'].entries()) {
      inputs[index]!.value = value; inputs[index]!.dispatchEvent(new Event('input', { bubbles: true }))
    }
    editor.querySelector<HTMLButtonElement>('.save-links')!.click(); await flush()
    expect(api.updatePortalLinks).toHaveBeenCalledOnce()
    expect(api.updatePortalLinks.mock.calls[0]![0][3]).toMatchObject({ name: '新平台', tooltip: '悬浮说明', url: 'https://example.com/platform' })
    expect(header.querySelector('a[href="https://example.com/platform"]')?.textContent).toBe('新平台')
  })
  it('allows removal of every shortcut without restoring the defaults', async () => {
    const header = mount(PortalHeaderLinks)
    const editor = mount(PortalLinks); await flush()
    for (let i = 0; i < 3; i++) {
      editor.querySelector<HTMLButtonElement>('.link-actions button:last-child')!.click(); await nextTick()
    }
    editor.querySelector<HTMLButtonElement>('.save-links')!.click(); await flush()
    expect(api.updatePortalLinks).toHaveBeenCalledWith([])
    expect(header.querySelector('a')).toBeNull()
  })
  it('prevents overwriting configuration after a failed initial load', async () => {
    api.getPortalLinks.mockRejectedValue(new Error('unavailable'))
    const editor = mount(PortalLinks); await flush()
    expect(editor.querySelector('fieldset')?.disabled).toBe(true)
    expect(editor.querySelector('[role="alert"]')).not.toBeNull()
    expect(api.updatePortalLinks).not.toHaveBeenCalled()
  })
})
