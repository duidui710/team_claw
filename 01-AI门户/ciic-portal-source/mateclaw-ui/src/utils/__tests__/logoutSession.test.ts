import { beforeEach, expect, it, vi } from 'vitest'
import { revokeCurrentLogin } from '../logoutSession'
const api = vi.hoisted(() => ({ logout: vi.fn() }))
vi.mock('@/api', () => ({ authApi: api }))
beforeEach(() => { vi.clearAllMocks(); localStorage.clear(); localStorage.setItem('token', 'alice'); localStorage.setItem('userId', '1') })
it('revokes on the server before removing the local identity', async () => {
  api.logout.mockImplementation(async () => { expect(localStorage.getItem('token')).toBe('alice') })
  expect(await revokeCurrentLogin()).toBe(true)
  expect(api.logout).toHaveBeenCalledOnce()
  expect(localStorage.getItem('token')).toBeNull()
  expect(localStorage.getItem('userId')).toBeNull()
})
it('does not claim a server logout succeeded after network failure', async () => {
  api.logout.mockRejectedValue(new Error('offline'))
  await expect(revokeCurrentLogin()).rejects.toThrow('offline')
  expect(localStorage.getItem('token')).toBe('alice')
})
it('never clears another account that signs in while the logout is pending', async () => {
  api.logout.mockImplementation(async () => { localStorage.setItem('token', 'bob'); localStorage.setItem('userId', '2') })
  expect(await revokeCurrentLogin()).toBe(false)
  expect(localStorage.getItem('token')).toBe('bob')
})
it('allows navigation after a 401 already cleared the invalid session', async () => {
  api.logout.mockImplementation(async () => { localStorage.removeItem('token'); throw new Error('401') })
  expect(await revokeCurrentLogin()).toBe(true)
  expect(localStorage.getItem('userId')).toBeNull()
})
