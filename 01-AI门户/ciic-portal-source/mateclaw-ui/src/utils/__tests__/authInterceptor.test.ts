import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { AxiosError, AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from 'axios'
import { http } from '@/api'
import { appPath } from '@/utils/publicPath'
import { clearAuthSession } from '../auth'

const originalAdapter = http.defaults.adapter
const sessionKeys = ['token', 'userId', 'username', 'role', 'mc-workspace-id', 'mc-workspace-account']
function session(account: string) {
  for (const key of sessionKeys) localStorage.setItem(key, key === 'token' ? `${account}-token` : account)
}
function response(config: InternalAxiosRequestConfig, code: number, renewed = 'alice-renewed') {
  return { config, data: { code, msg: 'expired', data: null }, status: 200, statusText: 'OK', headers: new AxiosHeaders({ 'x-new-token': renewed }) }
}
beforeEach(() => {
  localStorage.clear()
  window.history.replaceState({}, '', appPath('/login'))
  session('alice')
})
afterEach(() => { http.defaults.adapter = originalAdapter })
describe('authentication response ordering', () => {
  it('business 401 clears identity even if the same response renews its token', async () => {
    http.defaults.adapter = async config => response(config, 401)
    await expect(http.get('/auth-interceptor-test')).rejects.toThrow('expired')
    for (const key of sessionKeys) expect(localStorage.getItem(key)).toBeNull()
  })
  it('successful responses still renew the current session', async () => {
    http.defaults.adapter = async config => response(config, 200)
    await http.get('/auth-interceptor-test')
    expect(localStorage.getItem('token')).toBe('alice-renewed')
    expect(localStorage.getItem('userId')).toBe('alice')
  })
  it('late business 401 from A cannot log out B or restore A via renewal', async () => {
    let resolve!: () => void
    http.defaults.adapter = (async config => {
      await new Promise<void>(r => { resolve = r })
      return response(config, 401)
    }) satisfies AxiosAdapter
    const pending = http.get('/auth-interceptor-test')
    await new Promise(r => setTimeout(r, 0))
    session('bob'); resolve()
    await expect(pending).rejects.toThrow('expired')
    expect(localStorage.getItem('token')).toBe('bob-token')
    expect(localStorage.getItem('userId')).toBe('bob')
    expect(localStorage.getItem('mc-workspace-account')).toBe('bob')
  })
  it('HTTP 401 clears the current identity without applying renewal', async () => {
    http.defaults.adapter = async config => {
      throw new AxiosError('expired', 'ERR_BAD_REQUEST', config, undefined, { ...response(config, 401), status: 401 })
    }
    await expect(http.get('/auth-interceptor-test')).rejects.toThrow('expired')
    for (const key of sessionKeys) expect(localStorage.getItem(key)).toBeNull()
  })
  it('late successful renewal does not resurrect an explicitly logged out session', async () => {
    http.defaults.adapter = async config => { clearAuthSession(); return response(config, 200) }
    await http.get('/auth-interceptor-test')
    for (const key of sessionKeys) expect(localStorage.getItem(key)).toBeNull()
  })
})
