import { authApi } from '@/api'
import { clearAuthSession } from './auth'

/** True only when this account can leave; an older response must not clear a newer login. */
export async function revokeCurrentLogin(): Promise<boolean> {
  const token = localStorage.getItem('token')
  try {
    await authApi.logout()
  } catch (error) {
    if (localStorage.getItem('token') === token) throw error
  }
  const current = localStorage.getItem('token')
  if (current && current !== token) return false
  clearAuthSession()
  return true
}
