import { app, BrowserWindow } from 'electron'
import { existsSync, readFileSync, writeFileSync, renameSync, unlinkSync } from 'node:fs'
import { resolve, join, basename, dirname } from 'node:path'
import { LocalBridge } from '../../../mateclaw-desktop/electron/main/localBridge'
import { readRendererCredential } from '../../../mateclaw-desktop/electron/main/rendererIdentity'
import { saveLocalToolsConfig } from '../../../mateclaw-desktop/electron/main/localToolsConfig'

const root = resolve(process.env.ELECTRON_JOINT_ROOT || '')
if (basename(root) !== 'electron' || !/^protocol-[a-f0-9]{10}$/.test(basename(dirname(root))) || !dirname(dirname(root)).endsWith('/.runtime/user-center')) throw Error('Private protocol Electron directory required')
const config = JSON.parse(readFileSync(join(root, 'bootstrap.json'), 'utf8'))
const base = 'http://localhost:19100'
if (config.base !== base || config.userId !== '1') throw Error('Unexpected integration target')
app.setPath('userData', join(root, 'profile')); app.disableHardwareAcceleration()
const state: any = { actualElectronRuntime: true, electronVersion: process.versions.electron,
  realJavaBackendUsed: true, fullDesktopMainStarted: false, realCompanyLoginVerified: false,
  initialIdentity: null, refreshedIdentity: null, successfulTickets: 0, ticketAttempts: 0,
  legacyTokenUsed: false, rpcReadCalls: 0, closeCode: null, closedAt: null, connected: false }
let window: BrowserWindow; let bridge: LocalBridge; let observed: unknown = null; let busy = false
function record() {
  const temp = join(root, 'state.tmp')
  writeFileSync(temp, JSON.stringify(state) + '\n', { mode: 0o600 }); renameSync(temp, join(root, 'state.json'))
}
async function identity() {
  return window.webContents.executeJavaScript("fetch('/api/v1/auth/me',{credentials:'same-origin'}).then(async r=>({status:r.status,body:await r.json()}))")
}
async function session(value: string) {
  await window.webContents.session.cookies.set({ url: base, name: 'PORTAL_SESSION', value, path: '/', httpOnly: true, secure: false, sameSite: 'lax' })
  await window.loadURL(base + '/chat')
  const result = await identity()
  if (result.status !== 200 || result.body.data?.centerUserId !== config.centerUserId || result.body.data?.userId !== config.userId) throw Error('Renderer identity did not match the real portal session')
  return result.body.data
}
async function main() {
  await app.whenReady(); app.dock?.hide()
  saveLocalToolsConfig({ enabled: true, allowedDirs: [join(root, 'allowed')], failClosed: true })
  window = new BrowserWindow({ show: false, webPreferences: { contextIsolation: true, nodeIntegration: false, sandbox: true } })
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }))
  window.webContents.on('will-navigate', (event, url) => { if (new URL(url).origin !== base) event.preventDefault() })
  state.initialIdentity = await session(config.cookie); unlinkSync(join(root, 'bootstrap.json'))
  bridge = new LocalBridge(() => base, async () => {
    state.ticketAttempts++
    const result = await readRendererCredential(window, base)
    if (typeof result === 'string') { state.legacyTokenUsed = true; throw Error('Legacy credential in center mode') }
    if (result) state.successfulTickets++
    record(); return result
  })
  bridge.start()
  setInterval(async () => {
    if (busy) return
    busy = true
    try {
      const socket = (bridge as any).ws
      if (socket && socket !== observed) {
        observed = socket
        socket.on('message', (raw: any) => {
          const frame = JSON.parse(raw.toString())
          if (frame.type === 'call' && frame.method === 'read_file' && frame.params?.filePath === join(root, 'allowed/proof.txt')) state.rpcReadCalls++
          record()
        })
        socket.on('close', (code: number) => { state.closeCode = code; state.closedAt = Date.now(); record() })
      }
      state.connected = bridge.isConnected()
      const commandPath = join(root, 'command.json')
      if (existsSync(commandPath)) {
        const command = JSON.parse(readFileSync(commandPath, 'utf8')); unlinkSync(commandPath)
        if (command.action === 'replace-session') {
          bridge.stop(); state.refreshedIdentity = await session(command.cookie); bridge.start()
          state.lastCommand = command.id
        } else if (command.action === 'stop') {
          bridge.stop(); state.lastCommand = command.id; state.stopped = true; record(); window.destroy(); app.exit(0); return
        } else throw Error('Unknown private integration command')
      }
      record()
    } catch { state.failure = 'electron_joint_operation_failed'; record(); bridge.stop(); window.destroy(); app.exit(1) }
    finally { busy = false }
  }, 50)
}
void main().catch(() => { state.failure = 'electron_joint_start_failed'; record(); app.exit(1) })
