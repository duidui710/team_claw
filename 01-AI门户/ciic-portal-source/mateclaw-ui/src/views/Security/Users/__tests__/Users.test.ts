import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import Users from '../index.vue'
const api = vi.hoisted(() => ({ listUsers: vi.fn(), createUser: vi.fn() }))
vi.mock('@/api', () => ({ authApi: api }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { error: vi.fn(), success: vi.fn() } }))
const apps: ReturnType<typeof createApp>[] = []
async function settle() { await new Promise(resolve => setTimeout(resolve, 0)); await nextTick() }
async function mount() {
  const host = document.createElement('div'); document.body.appendChild(host)
  const app = createApp(Users); app.mount(host); apps.push(app); await settle(); return host
}
beforeEach(() => { vi.clearAllMocks(); api.listUsers.mockResolvedValue({ data: [] }); api.createUser.mockResolvedValue({ data: {} }) })
afterEach(() => { apps.splice(0).forEach(app => app.unmount()); document.body.innerHTML = '' })
it('shows real organization fields and handles existing accounts without them', async () => {
  api.listUsers.mockResolvedValue({ data: [
    { id: '1', username: 'first', role: 'user', department: '技术部', jobTitle: '工程师' },
    { id: '2', username: 'legacy', role: 'user' },
  ] })
  const host = await mount()
  expect(host.textContent).toContain('技术部'); expect(host.textContent).toContain('工程师')
  expect(host.textContent).toContain('未填写')
})
it('submits department and job title using the existing create account endpoint', async () => {
  const host = await mount(); host.querySelector<HTMLButtonElement>('.btn-primary')!.click(); await nextTick()
  const inputs = document.body.querySelectorAll<HTMLInputElement>('.modal input')
  for (const [index, value] of ['bob', 'Test-2026-password', '小李', '技术部', '工程师'].entries()) {
    inputs[index]!.value = value; inputs[index]!.dispatchEvent(new Event('input'))
  }
  await nextTick(); document.body.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!.click(); await settle()
  expect(api.createUser).toHaveBeenCalledWith({ username: 'bob', password: 'Test-2026-password', nickname: '小李', department: '技术部', jobTitle: '工程师', role: 'user' })
})
