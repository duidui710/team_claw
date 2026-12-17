import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import Dialog from '../ChangePasswordDialog.vue'
const api = vi.hoisted(() => ({ changePassword: vi.fn(), logout: vi.fn() }))
const fail = vi.hoisted(() => vi.fn())
vi.mock('@/api/index', () => ({ authApi: api }))
vi.mock('@/utils/auth', () => ({ handleAuthFailure: fail }))
vi.mock('vue-i18n', () => ({ useI18n: () => ({ t: (key: string) => key }) }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { error: vi.fn(), success: vi.fn(), warning: vi.fn() } }))
let app: ReturnType<typeof createApp>
let closed: ReturnType<typeof vi.fn>
async function settle() { await new Promise(r => setTimeout(r, 0)); await nextTick() }
async function mount(required = true) {
  const host = document.createElement('div'); document.body.appendChild(host)
  closed = vi.fn(); app = createApp(Dialog, { visible: true, required, 'onUpdate:visible': closed }); app.mount(host); await settle()
}
beforeEach(() => {
  vi.clearAllMocks(); localStorage.clear(); localStorage.setItem('token', 'synthetic-token')
  localStorage.setItem('userId', '17'); localStorage.setItem('mustChangePassword', 'true')
  api.changePassword.mockResolvedValue({}); api.logout.mockResolvedValue({})
})
afterEach(() => { app?.unmount(); document.body.innerHTML = '' })
it('cannot dismiss mandatory password change by overlay or close/cancel controls', async () => {
  await mount()
  expect(document.querySelector('.modal-close')).toBeNull()
  expect(document.querySelector('.modal-footer')!.textContent).not.toContain('common.cancel')
  document.querySelector<HTMLElement>('.modal-overlay')!.click(); await settle()
  expect(closed).not.toHaveBeenCalled()
  expect(document.querySelector('.initial-password-notice')).not.toBeNull()
})
it('submits the current account password change and returns to login after success', async () => {
  await mount()
  const inputs = document.querySelectorAll<HTMLInputElement>('.modal input')
  for (const [i, value] of ['zhujunjie1@123', 'Safer-Password-2026!', 'Safer-Password-2026!'].entries()) {
    inputs[i]!.value = value; inputs[i]!.dispatchEvent(new Event('input'))
  }
  await nextTick(); document.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!.click(); await settle()
  expect(api.changePassword).toHaveBeenCalledWith('17', 'zhujunjie1@123', 'Safer-Password-2026!')
  expect(localStorage.getItem('mustChangePassword')).toBeNull()
  expect(fail).toHaveBeenCalledWith('synthetic-token')
})
it('keeps the mandatory screen and identity on failed password change', async () => {
  api.changePassword.mockRejectedValue(new Error('wrong old password')); await mount()
  const inputs = document.querySelectorAll<HTMLInputElement>('.modal input')
  for (const [i, value] of ['wrong', 'Safer-Password-2026!', 'Safer-Password-2026!'].entries()) {
    inputs[i]!.value = value; inputs[i]!.dispatchEvent(new Event('input'))
  }
  await nextTick(); document.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!.click(); await settle()
  expect(localStorage.getItem('mustChangePassword')).toBe('true'); expect(fail).not.toHaveBeenCalled()
})
it('offers explicit logout without granting access to the normal portal', async () => {
  await mount(); document.querySelector<HTMLButtonElement>('.modal-footer .btn-secondary')!.click(); await settle()
  expect(api.logout).toHaveBeenCalledOnce(); expect(fail).toHaveBeenCalledWith('synthetic-token')
})
it('preserves cancellation for an ordinary voluntary password change', async () => {
  await mount(false); document.querySelector<HTMLButtonElement>('.modal-close')!.click(); await nextTick()
  expect(closed).toHaveBeenCalledWith(false)
})
it('a late success for account A cannot clear account Bs mandatory-password flag', async () => {
  api.changePassword.mockImplementation(async () => {
    localStorage.setItem('token', 'account-b'); localStorage.setItem('userId', '18')
    localStorage.setItem('mustChangePassword', 'true')
  })
  await mount()
  const inputs = document.querySelectorAll<HTMLInputElement>('.modal input')
  for (const [i, value] of ['zhujunjie1@123', 'Safer-Password-2026!', 'Safer-Password-2026!'].entries()) {
    inputs[i]!.value = value; inputs[i]!.dispatchEvent(new Event('input'))
  }
  await nextTick(); document.querySelector<HTMLButtonElement>('.modal-footer .btn-primary')!.click(); await settle()
  expect(localStorage.getItem('mustChangePassword')).toBe('true')
  expect(localStorage.getItem('userId')).toBe('18'); expect(fail).not.toHaveBeenCalled()
})
