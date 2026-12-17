/**
 * 认证工具函数
 * 统一处理 token 失效跳转和自动续期
 */
import { appPath } from '@/utils/publicPath'
import { clearWorkspaceSelection } from '@/utils/workspaceSession'

export const usesUserCenter = (import.meta.env.VITE_IDENTITY_MODE || 'user-center') === 'user-center'
let isRedirecting = false
let configuration: Promise<void> | undefined

/** Deployment mode is explicit; a failed center check never enables password/JWT login. */
export function verifyAuthenticationMode(): Promise<void> {
  if (!usesUserCenter) return Promise.resolve()
  if (!configuration) {
    configuration = window.fetch(appPath('/api/v1/auth/config'), { credentials: 'same-origin', signal: AbortSignal.timeout(5000) })
      .then(async response => {
        if (!response.ok) throw new Error('无法读取门户认证配置')
        const body = await response.json()
        if (body.data?.mode !== 'user-center') throw new Error('门户与页面的认证配置不一致')
        window.localStorage.removeItem('token')
      }).catch(error => { configuration = undefined; throw error })
  }
  return configuration
}

export async function requestAuthenticationHeaders(_method = 'GET', _path = ''): Promise<Record<string, string>> {
  if (!usesUserCenter) {
    const token = window.localStorage.getItem('token')
    return token ? { Authorization: `Bearer ${token}` } : {}
  }
  await verifyAuthenticationMode()
  return {}
}

/** Covers native fetch streams, files, Canvas and onboarding without changing their response shape. */
export async function authenticatedFetch(input: RequestInfo | URL, init: RequestInit = {}): Promise<Response> {
  const url = new URL(input instanceof Request ? input.url : String(input), window.location.href)
  if (url.origin !== window.location.origin || !(url.pathname.startsWith(appPath('/api/')) || url.pathname === appPath('/logout'))) {
    const safeHeaders = new Headers(input instanceof Request ? input.headers : init.headers)
    safeHeaders.delete('Authorization')
    return window.fetch(input, { ...init, headers: safeHeaders, credentials: 'omit' })
  }
  const headers = new Headers(input instanceof Request ? input.headers : undefined)
  new Headers(init.headers).forEach((value, key) => headers.set(key, value))
  if (usesUserCenter) headers.delete('Authorization')
  const extra = await requestAuthenticationHeaders(init.method || (input instanceof Request ? input.method : 'GET'), url.pathname)
  Object.entries(extra).forEach(([name, value]) => headers.set(name, value))
  const response = await window.fetch(input, { ...init, headers, credentials: 'same-origin' })
  if (response.status === 401) handleAuthFailure()
  return response
}

/** Returns false only for a real 401. Unavailability preserves the current application session. */
export async function loadPortalSession(): Promise<boolean> {
  if (!usesUserCenter) return !!window.localStorage.getItem('token')
  await verifyAuthenticationMode()
  const response = await window.fetch(appPath('/api/v1/auth/me'), { credentials: 'same-origin', signal: AbortSignal.timeout(5000) })
  if (response.status === 401) {
    clearAuthSession()
    return false
  }
  if (!response.ok) throw new Error('用户中心暂不可用，请稍后重试')
  const body = await response.json()
  for (const key of ['userId', 'username', 'role']) {
    if (typeof body.data?.[key] !== 'string') throw new Error('门户会话信息不完整')
    window.localStorage.setItem(key, body.data[key])
  }
  const nickname = typeof body.data?.nickname === 'string' ? body.data.nickname.trim() : ''
  window.localStorage.setItem('nickname', nickname)
  return true
}

export async function logoutPortal(): Promise<void> {
  if (usesUserCenter) {
    await verifyAuthenticationMode()
  }
  for (const key of ['token', 'username', 'nickname', 'role', 'userId', 'mustChangePassword', 'mc-workspace-id']) window.localStorage.removeItem(key)
  clearWorkspaceSelection()
  if (usesUserCenter) {
    const form = document.createElement('form')
    form.method = 'POST'
    form.action = appPath('/logout')
    document.body.appendChild(form)
    form.submit()
    return
  }
  window.location.href = appPath('/login')
}

/**
 * 处理认证失败：清除 token 并跳转登录页
 * 使用 isRedirecting 标记防止多个并发请求同时触发跳转
 */
export function clearAuthSession() {
  localStorage.removeItem('token')
  localStorage.removeItem('userId')
  localStorage.removeItem('username')
  localStorage.removeItem('nickname')
  localStorage.removeItem('role')
  localStorage.removeItem('mustChangePassword')
  clearWorkspaceSelection()
}

export function handleAuthFailure(expectedToken?: string | null) {
  if (expectedToken !== undefined && localStorage.getItem('token') !== expectedToken) return
  clearAuthSession()
  // 已经在登录页则不再跳转，避免死循环
  if (window.location.pathname === appPath('/login')) {
    return
  }
  if (!isRedirecting) {
    isRedirecting = true
    window.location.href = appPath('/login')
  }
}

/**
 * 从响应头中提取新 token 并更新 localStorage
 * 支持 fetch Headers 和 Axios headers（对象格式）
 */
export function updateTokenFromHeader(headers: any, expectedToken?: string | null) {
  if (expectedToken !== undefined && localStorage.getItem('token') !== expectedToken) return
  if (!headers || usesUserCenter) return
  const newToken =
    typeof headers.get === 'function'
      ? headers.get('x-new-token')
      : headers['x-new-token']
  if (newToken && typeof newToken === 'string') {
    window.localStorage.setItem('token', newToken)
  }
}
