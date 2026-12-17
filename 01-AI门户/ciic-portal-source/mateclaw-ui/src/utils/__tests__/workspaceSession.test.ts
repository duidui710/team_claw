import { beforeEach, describe, expect, it, vi } from 'vitest'
import { clearAuthSession, handleAuthFailure, updateTokenFromHeader } from '../auth'
import { getSessionWorkspaceId, installAccountChangeGuard } from '../workspaceSession'

beforeEach(() => localStorage.clear())
describe('account-bound workspace session', () => {
  it('discards live pages in other tabs after an account change, not a token renewal', () => {
    const reload = vi.fn()
    const cleanup = installAccountChangeGuard(reload)
    window.dispatchEvent(new StorageEvent('storage', { key: 'token', oldValue: 'a', newValue: 'renewed' }))
    expect(reload).not.toHaveBeenCalled()
    window.dispatchEvent(new StorageEvent('storage', { key: 'userId', oldValue: 'alice', newValue: 'bob' }))
    expect(reload).toHaveBeenCalledOnce()
    cleanup()
  })
  it('never attaches a previous accounts workspace to a new token', () => {
    localStorage.setItem('token', 'b-token')
    localStorage.setItem('userId', 'bob')
    localStorage.setItem('mc-workspace-id', 'alice-ws')
    localStorage.setItem('mc-workspace-account', 'alice')
    expect(getSessionWorkspaceId()).toBeNull()
    localStorage.setItem('mc-workspace-account', 'bob')
    localStorage.setItem('mc-workspace-id', 'bob-ws')
    expect(getSessionWorkspaceId()).toBe('bob-ws')
  })
  it('does not accept an unbound legacy selection or an unauthenticated selection', () => {
    localStorage.setItem('mc-workspace-id', 'legacy')
    expect(getSessionWorkspaceId()).toBeNull()
    localStorage.setItem('token', 'new')
    localStorage.setItem('userId', 'bob')
    expect(getSessionWorkspaceId()).toBeNull()
  })
  it('logout clears the identity, workspace and owner binding together', () => {
    for (const key of ['token', 'userId', 'username', 'role', 'mc-workspace-id', 'mc-workspace-account']) localStorage.setItem(key, 'old')
    clearAuthSession()
    for (const key of ['token', 'userId', 'username', 'role', 'mc-workspace-id', 'mc-workspace-account']) expect(localStorage.getItem(key)).toBeNull()
  })
  it('late token renewal and 401 responses from account A cannot replace or log out account B', () => {
    localStorage.setItem('token', 'b-token')
    localStorage.setItem('userId', 'bob')
    updateTokenFromHeader({ 'x-new-token': 'a-renewed' }, 'a-token')
    handleAuthFailure('a-token')
    expect(localStorage.getItem('token')).toBe('b-token')
    expect(localStorage.getItem('userId')).toBe('bob')
    updateTokenFromHeader({ 'x-new-token': 'b-renewed' }, 'b-token')
    expect(localStorage.getItem('token')).toBe('b-renewed')
  })
})
