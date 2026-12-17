import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, defineComponent, h } from 'vue'
import { createI18n } from 'vue-i18n'
import SettingsLayout from '../Layout.vue'
import { productFeatures } from '@/config/productFeatures'

vi.mock('@/stores/useWorkspaceStore', () => ({
  useWorkspaceStore: () => ({ isGlobalAdmin: true, can: () => true }),
}))
vi.mock('vue-router', () => ({ useRoute: () => ({ path: '/settings/memory' }) }))
let app: ReturnType<typeof createApp> | undefined
function mount() {
  const host = document.createElement('div')
  document.body.append(host)
  app = createApp(SettingsLayout)
  app.use(createI18n({ legacy: false, locale: 'en', messages: { en: {} }, missingWarn: false, fallbackWarn: false }))
  app.component('RouterLink', defineComponent({ props: ['to'], setup: (props, { slots }) =>
    () => h('a', { href: props.to }, slots.default?.()) }))
  app.component('RouterView', { render: () => null })
  app.component('ElTooltip', defineComponent({ setup: (_, { slots }) => () => slots.default?.() }))
  app.mount(host)
  return host
}
afterEach(() => { app?.unmount(); document.body.innerHTML = ''; productFeatures.workspaceUi = false })
describe('workspace settings visibility', () => {
  it('hides workspace management and context editing even for administrators', () => {
    productFeatures.workspaceUi = false
    const host = mount()
    expect(host.querySelector('a[href="/settings/workspaces"]')).toBeNull()
    expect(host.querySelector('a[href="/settings/agent-context"]')).toBeNull()
    expect(host.querySelector('a[href="/settings/memory"]')).not.toBeNull()
    expect(host.querySelector('a[href="/settings/models"]')).not.toBeNull()
    expect(host.querySelector('a[href="/settings/users"]')).not.toBeNull()
  })
  it('restores the preserved management and context links when enabled', () => {
    productFeatures.workspaceUi = true
    const host = mount()
    expect(host.querySelector('a[href="/settings/workspaces"]')).not.toBeNull()
    expect(host.querySelector('a[href="/settings/agent-context"]')).not.toBeNull()
  })
})
