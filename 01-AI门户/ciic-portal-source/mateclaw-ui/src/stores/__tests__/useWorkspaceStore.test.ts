// @vitest-environment jsdom
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

vi.mock('@/api/index', () => ({
  workspaceTeamApi: {
    list: vi.fn(),
    getAccess: vi.fn(),
  },
}))

import { workspaceTeamApi } from '@/api/index'
import { useWorkspaceStore } from '../useWorkspaceStore'
import { productFeatures } from '@/config/productFeatures'

describe('useWorkspaceStore login bootstrap', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    localStorage.clear()
    localStorage.setItem('userId', 'alice')
    localStorage.setItem('token', 'test-token')
    vi.clearAllMocks()
    productFeatures.workspaceUi = false
  })

  it('hydrates capabilities from the workspace list without a second request', async () => {
    ;(workspaceTeamApi.list as any).mockResolvedValue({
      data: [{
        id: '1900000000000000001',
        name: 'Default',
        slug: 'default',
        ownerId: 'alice', personalDefault: true,
        effectiveRole: 'member',
        capabilities: ['chat', 'view:wiki', 'view:memory'],
      }],
    })

    const store = useWorkspaceStore()
    await store.fetchWorkspaces()

    expect(store.currentWorkspaceId).toBe('1900000000000000001')
    expect(store.accessLoaded).toBe(true)
    expect(store.can('chat')).toBe(true)
    expect(store.can('manage:settings')).toBe(false)
    expect(workspaceTeamApi.getAccess).not.toHaveBeenCalled()
  })

  it('falls back to the access endpoint for an older backend response', async () => {
    ;(workspaceTeamApi.list as any).mockResolvedValue({
      data: [{ id: '1', name: 'Default', slug: 'personal-alice', ownerId: 'alice', personalDefault: true, effectiveRole: 'owner' }],
    })
    ;(workspaceTeamApi.getAccess as any).mockResolvedValue({
      data: { capabilities: ['chat', 'view:wiki'] },
    })

    const store = useWorkspaceStore()
    await store.fetchWorkspaces()

    expect(store.accessLoaded).toBe(true)
    expect(store.can('chat')).toBe(true)
    expect(workspaceTeamApi.getAccess).toHaveBeenCalledOnce()
    expect(workspaceTeamApi.getAccess).toHaveBeenCalledWith('1')
  })

  it('ignores a previously selected team workspace and chooses the server-designated personal default', async () => {
    localStorage.setItem('mc-workspace-id', 'team')
    ;(workspaceTeamApi.list as any).mockResolvedValue({ data: [
      { id: 'team', slug: 'team', capabilities: ['manage:settings'] },
      { id: 'shared', slug: 'default', capabilities: ['chat'] },
      { id: '1900000000000000009', slug: 'personal-alice', ownerId: 'alice', personalDefault: true, capabilities: ['chat'] },
    ] })
    const store = useWorkspaceStore()
    expect(store.currentWorkspaceId).toBeNull()
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBe('1900000000000000009')
    expect(localStorage.getItem('mc-workspace-id')).toBe('1900000000000000009')
    expect(store.can('manage:settings')).toBe(false)
    await store.switchWorkspace('team')
    expect(store.currentWorkspaceId).toBe('1900000000000000009')
  })

  it('uses the current users own accessible workspace when no shared default is returned', async () => {
    localStorage.setItem('userId', 'alice')
    ;(workspaceTeamApi.list as any).mockResolvedValue({ data: [
      { id: 'other', slug: 'other', ownerId: 'bob', capabilities: ['chat'] },
      { id: 'mine', slug: 'mine', ownerId: 'alice', personalDefault: true, capabilities: ['chat'] },
    ] })
    const store = useWorkspaceStore()
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBe('mine')
  })

  it('clears stale selection and access if no workspace is authorized', async () => {
    localStorage.setItem('mc-workspace-id', 'old-account-team')
    ;(workspaceTeamApi.list as any).mockResolvedValue({ data: [] })
    const store = useWorkspaceStore()
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBeNull()
    expect(localStorage.getItem('mc-workspace-id')).toBeNull()
    expect(store.can('chat')).toBe(false)
  })

  it('restores saved selection and switching when the workspace feature is re-enabled', async () => {
    productFeatures.workspaceUi = true
    localStorage.setItem('mc-workspace-account', 'alice')
    localStorage.setItem('mc-workspace-id', 'team')
    ;(workspaceTeamApi.list as any).mockResolvedValue({ data: [
      { id: 'default', slug: 'default', capabilities: ['chat'] },
      { id: 'team', slug: 'team', capabilities: ['chat'] },
    ] })
    ;(workspaceTeamApi.getAccess as any).mockResolvedValue({ data: { capabilities: ['chat'] } })
    const store = useWorkspaceStore()
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBe('team')
    await store.switchWorkspace('default')
    expect(store.currentWorkspaceId).toBe('default')
    productFeatures.workspaceUi = false
  })

  it('fails closed rather than falling back to the shared default on an older backend', async () => {
    ;(workspaceTeamApi.list as any).mockResolvedValue({ data: [{ id: '1', slug: 'default', capabilities: ['chat'] }] })
    const store = useWorkspaceStore()
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBeNull()
    expect(store.workspaces).toEqual([])
    expect(store.can('chat')).toBe(false)
  })

  it('does not let a late old-account response overwrite the new personal workspace', async () => {
    let resolveAlice!: (value: any) => void
    let resolveBob!: (value: any) => void
    ;(workspaceTeamApi.list as any)
      .mockReturnValueOnce(new Promise(resolve => { resolveAlice = resolve }))
      .mockReturnValueOnce(new Promise(resolve => { resolveBob = resolve }))
    const store = useWorkspaceStore()
    const aliceRequest = store.fetchWorkspaces()
    localStorage.setItem('userId', 'bob')
    const bobRequest = store.fetchWorkspaces()
    resolveBob({ data: [{ id: 'bob-ws', ownerId: 'bob', personalDefault: true, capabilities: ['chat'] }] })
    await bobRequest
    resolveAlice({ data: [{ id: 'alice-ws', ownerId: 'alice', personalDefault: true, capabilities: ['manage:settings'] }] })
    await aliceRequest
    expect(store.currentWorkspaceId).toBe('bob-ws')
    expect(store.can('manage:settings')).toBe(false)
    expect(localStorage.getItem('mc-workspace-account')).toBe('bob')
  })

  it('clears the old account selection and permissions when a new login fails to load', async () => {
    ;(workspaceTeamApi.list as any).mockResolvedValueOnce({ data: [
      { id: 'alice-ws', ownerId: 'alice', personalDefault: true, capabilities: ['chat', 'manage:settings'] },
    ] }).mockRejectedValueOnce(new Error('network unavailable'))
    const store = useWorkspaceStore()
    await store.fetchWorkspaces()
    localStorage.setItem('userId', 'bob')
    expect(store.can('manage:settings')).toBe(false)
    await store.fetchWorkspaces()
    expect(store.currentWorkspaceId).toBeNull()
    expect(store.can('chat')).toBe(false)
    expect(localStorage.getItem('mc-workspace-id')).toBeNull()
  })
})
