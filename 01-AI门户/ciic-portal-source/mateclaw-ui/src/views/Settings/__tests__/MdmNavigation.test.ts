import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, defineComponent, h, nextTick } from 'vue'
import Layout from '../Layout.vue'

const access = vi.hoisted(() => ({ isGlobalAdmin: true, can: vi.fn((_capability: string) => true) }))
vi.mock('@/stores/useWorkspaceStore', () => ({ useWorkspaceStore: () => access }))
vi.mock('vue-router', () => ({ useRoute: () => ({ path: '/settings/mdm' }) }))
vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))

let app: ReturnType<typeof createApp> | undefined
async function mount() {
  const host = document.createElement('div')
  document.body.appendChild(host)
  app = createApp(Layout)
  app.component('RouterLink', defineComponent({
    props: ['to'],
    setup: (props, { slots }) => () => h('a', { href: props.to }, slots.default?.()),
  }))
  app.component('RouterView', { render: () => null })
  app.component('ElTooltip', defineComponent({ setup: (_, { slots }) => () => slots.default?.() }))
  app.mount(host)
  await nextTick()
}
beforeEach(() => {
  localStorage.clear()
  access.isGlobalAdmin = true
  access.can.mockReset().mockReturnValue(true)
})
afterEach(() => { app?.unmount(); document.body.innerHTML = '' })

it('shows MDM directly after user management even when workspace UI is hidden', async () => {
  await mount()
  const links = [...document.querySelectorAll<HTMLAnchorElement>('a.nav-item')]
  const users = links.findIndex(link => link.getAttribute('href') === '/settings/users')
  expect(users).toBeGreaterThanOrEqual(0)
  expect(links[users + 1]?.getAttribute('href')).toBe('/settings/mdm')
  expect(links[users + 1]?.classList.contains('active')).toBe(true)
})
it('hides MDM from ordinary accounts even if they have settings capabilities', async () => {
  access.isGlobalAdmin = false
  await mount()
  expect(document.querySelector('a[href="/settings/mdm"]')).toBeNull()
})
it('hides MDM without the required settings capability', async () => {
  access.can.mockImplementation(capability => capability !== 'manage:settings')
  await mount()
  expect(document.querySelector('a[href="/settings/mdm"]')).toBeNull()
})
