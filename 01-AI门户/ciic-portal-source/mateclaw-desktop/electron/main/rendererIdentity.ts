import type { BrowserWindow } from 'electron'
import type { BridgeTicket } from './localBridge'

// Shared by the desktop main window and real-renderer integration acceptance.
export async function readRendererCredential(mainWindow: BrowserWindow | null, backendUrl: string): Promise<string | BridgeTicket | null> {
  if (!mainWindow || mainWindow.isDestroyed()) return null
  try {
    const authentication = await mainWindow.webContents.executeJavaScript(`(async () => {
      const config = await fetch('/api/v1/auth/config', { credentials: 'same-origin', signal: AbortSignal.timeout(5000) })
      if (!config.ok) return null
      const mode = (await config.json()).data?.mode
      if (mode === 'local') return window.localStorage?.getItem('token') || null
      if (mode !== 'user-center') return null
      const csrfResponse = await fetch('/api/v1/auth/csrf', { credentials: 'same-origin', signal: AbortSignal.timeout(5000) })
      if (!csrfResponse.ok) return null
      const csrf = (await csrfResponse.json()).data
      if (!csrf?.headerName || !csrf?.token) return null
      const issued = await fetch('/api/v1/identity/connection-tickets', {
        method: 'POST', credentials: 'same-origin', signal: AbortSignal.timeout(5000),
        headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token },
        body: JSON.stringify({ purpose: 'desktop' }),
      })
      if (!issued.ok) return null
      return { ticket: (await issued.json()).data?.ticket }
    })()`)
    if (typeof authentication === 'string') return authentication || null
    if (typeof authentication?.ticket !== 'string') return null
    const origin = new URL(mainWindow.webContents.getURL()).origin
    if (!/^https?:/.test(origin)) return null
    const cookies = await mainWindow.webContents.session.cookies.get({ url: backendUrl, name: 'PORTAL_SESSION' })
    if (!cookies.length) return null
    return { ticket: authentication.ticket, cookie: 'PORTAL_SESSION=' + cookies[0].value, origin }

  } catch {
    return null
  }
}

