import { beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useSystemSettingsStore } from '../useSystemSettingsStore'
const api = vi.hoisted(() => ({ getRuntime: vi.fn(), get: vi.fn(), update: vi.fn() }))
vi.mock('@/api', () => ({ settingsApi: api }))
beforeEach(() => { setActivePinia(createPinia()); localStorage.clear(); vi.clearAllMocks() })
it('loads ordinary chat switches through the restricted runtime read endpoint', async () => {
  api.getRuntime.mockResolvedValue({ data: { streamEnabled: false, debugMode: true, searchEnabled: false } })
  const store = useSystemSettingsStore(); await store.load()
  expect(api.getRuntime).toHaveBeenCalledTimes(1); expect(api.get).not.toHaveBeenCalled(); expect(api.update).not.toHaveBeenCalled()
  expect(store.streamEnabled).toBe(false); expect(store.debugMode).toBe(true); expect(store.searchEnabled).toBe(false)
})
it('does not fall back to global administration endpoints on runtime read failure', async () => {
  api.getRuntime.mockRejectedValue(new Error('offline'))
  const store = useSystemSettingsStore(); await store.load()
  expect(store.streamEnabled).toBe(true); expect(store.debugMode).toBe(false)
  expect(api.get).not.toHaveBeenCalled(); expect(api.update).not.toHaveBeenCalled()
})
