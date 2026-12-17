import { beforeEach, afterEach, expect, it, vi } from 'vitest'

beforeEach(() => {
  vi.resetModules()
  vi.stubEnv('VITE_IDENTITY_MODE', 'local')
  localStorage.clear()
  localStorage.setItem('token', 'synthetic-token')
  vi.stubGlobal('fetch', vi.fn())
})
afterEach(() => { vi.unstubAllGlobals(); vi.unstubAllEnvs() })

async function subject() {
  return (await import('@/api')).fetchAuthenticatedBlob
}

it('never sends a bearer token to external hosts or non-API paths', async () => {
  const fetchAuthenticatedBlob = await subject()
  await expect(fetchAuthenticatedBlob('https://outside.invalid/api/v1/files/generated/id')).rejects.toThrow('same-origin')
  await expect(fetchAuthenticatedBlob('/not-an-api')).rejects.toThrow('same-origin')
  expect(fetch).not.toHaveBeenCalled()
})
it('authenticated file reads reject redirects and preserve the token only in headers', async () => {
  const fetchAuthenticatedBlob = await subject()
  vi.mocked(fetch).mockResolvedValue({ ok: true, blob: async () => new Blob(['ok']) } as Response)
  await fetchAuthenticatedBlob('/api/v1/files/generated/one')
  const [url, init] = vi.mocked(fetch).mock.calls[0]
  expect(String(url)).not.toContain('synthetic-token')
  expect(init?.redirect).toBe('error')
  expect(init?.credentials).toBe('same-origin')
  expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer synthetic-token')
})
it('discards downloaded bytes when the account changes while loading', async () => {
  const fetchAuthenticatedBlob = await subject()
  vi.mocked(fetch).mockResolvedValue({ ok: true, blob: async () => {
    localStorage.setItem('token', 'another-account'); return new Blob(['private'])
  } } as Response)
  await expect(fetchAuthenticatedBlob('/api/v1/files/generated/one')).rejects.toThrow('Account changed')
})
it('uses only a workspace selection bound to the current account', async () => {
  const fetchAuthenticatedBlob = await subject()
  localStorage.setItem('userId', 'alice'); localStorage.setItem('mc-workspace-account', 'alice'); localStorage.setItem('mc-workspace-id', '11')
  vi.mocked(fetch).mockResolvedValue({ ok: true, blob: async () => new Blob(['ok']) } as Response)
  await fetchAuthenticatedBlob('/api/v1/files/generated/one')
  let init = vi.mocked(fetch).mock.lastCall?.[1]
  expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer synthetic-token')
  expect(new Headers(init?.headers).get('X-Workspace-Id')).toBe('11')
  expect(init?.redirect).toBe('error')
  localStorage.setItem('userId', 'bob')
  await fetchAuthenticatedBlob('/api/v1/files/generated/one')
  init = vi.mocked(fetch).mock.lastCall?.[1]
  expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer synthetic-token')
  expect(new Headers(init?.headers).get('X-Workspace-Id')).toBeNull()
  expect(init?.redirect).toBe('error')
})
