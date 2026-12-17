import { app, dialog } from 'electron'
import { WebSocketServer, WebSocket } from 'ws'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { resolve, join, basename, dirname } from 'node:path'
import { LocalBridge, type BridgeTicket } from '../../../mateclaw-desktop/electron/main/localBridge'
import { saveLocalToolsConfig } from '../../../mateclaw-desktop/electron/main/localToolsConfig'
import { requestApproval } from '../../../mateclaw-desktop/electron/main/localToolsApproval'

const root = resolve(process.env.BRIDGE_ACCEPTANCE_ROOT || '')
if (!/^electron-bridge-[a-f0-9]{10}$/.test(basename(root)) || !dirname(root).endsWith('/.runtime/user-center')) throw Error('Private bridge test root required')
app.setPath('userData', join(root, 'profile'))
app.disableHardwareAcceleration()
const delay = (ms: number) => new Promise<void>(done => setTimeout(done, ms))
async function until(predicate: () => boolean, timeout = 4000): Promise<void> {
  const deadline = Date.now() + timeout
  while (!predicate()) { if (Date.now() >= deadline) throw Error('Bridge observation timed out'); await delay(20) }
}
function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { promise, resolve }
}
type Peer = { ws: WebSocket; ticket: string | null; hello: boolean }
async function fixture() {
  const server = new WebSocketServer({ host: '127.0.0.1', port: 0 })
  await new Promise<void>(done => server.once('listening', done))
  const address = server.address()
  if (!address || typeof address === 'string') throw Error('Local WebSocket fixture unavailable')
  const base = `http://127.0.0.1:${address.port}`
  const peers: Peer[] = []; const results = new Map<string, any>(); const transports: boolean[] = []
  server.on('connection', (ws, request) => {
    const url = new URL(request.url || '', base)
    const peer = { ws, ticket: url.searchParams.get('ticket'), hello: false }; peers.push(peer)
    transports.push(url.pathname === '/api/v1/desktop/ws' && !url.searchParams.has('token')
      && request.headers.cookie === 'PORTAL_SESSION=fixture-only' && request.headers.origin === base)
    ws.on('message', raw => {
      const value = JSON.parse(raw.toString())
      if (value.type === 'hello') { peer.hello = true; ws.send(JSON.stringify({ type: 'hello-ack', ok: true })) }
      if (value.type === 'result') results.set(value.id, value)
    })
  })
  return { base, peers, results, transports,
    token: (ticket = 'fixture-ticket'): BridgeTicket => ({ ticket, cookie: 'PORTAL_SESSION=fixture-only', origin: base }),
    async close() { for (const peer of peers) peer.ws.terminate(); await new Promise<void>(done => server.close(() => done())) },
  }
}

async function main() {
await app.whenReady()
app.dock?.hide()
saveLocalToolsConfig({ enabled: true, allowedDirs: [join(root, 'allowed')], failClosed: true })
const checks: Record<string, string> = {}; let unhandled = 0
process.on('unhandledRejection', () => { unhandled++ })
const report: any = { actualElectronRuntime: true, electronVersion: process.versions.electron,
  fullDesktopApplicationStarted: false, realJavaBackendUsed: false, realCompanyLoginVerified: false,
  approvalResponseSimulated: true, privateFixtureDirectoryOnly: true, checks }
try {
  {
    const server = await fixture(); const pending = deferred<BridgeTicket>(); let called = false
    const bridge = new LocalBridge(() => server.base, () => { called = true; return pending.promise })
    try {
      bridge.start(); await until(() => called); bridge.stop(); pending.resolve(server.token())
      await delay(200)
      checks.stop_during_ticket_wait_opens_no_connection = server.peers.length === 0 && !bridge.isConnected() ? 'passed' : 'failed'
    } finally { bridge.stop(); await server.close() }
  }
  {
    const server = await fixture(); const old = deferred<BridgeTicket>(); let calls = 0
    const bridge = new LocalBridge(() => server.base, () => ++calls === 1 ? old.promise : Promise.resolve(server.token('new-ticket')))
    try {
      bridge.start(); await until(() => calls === 1); bridge.stop(); bridge.start()
      await until(() => server.peers.some(peer => peer.ticket === 'new-ticket' && peer.hello))
      old.resolve(server.token('old-ticket')); await delay(200)
      checks.stale_ticket_cannot_replace_new_connection = !server.peers.some(peer => peer.ticket === 'old-ticket') && bridge.isConnected() ? 'passed' : 'failed'
    } finally { bridge.stop(); await server.close() }
  }
  {
    const server = await fixture(); let calls = 0; const before = unhandled
    const bridge = new LocalBridge(() => server.base, () => ++calls === 1 ? Promise.reject(Error('fixture provider failure')) : Promise.resolve(server.token()))
    try {
      bridge.start(); await delay(2400)
      checks.provider_failure_retries_without_unhandled_rejection = calls >= 2 && bridge.isConnected() && unhandled === before ? 'passed' : 'failed'
    } finally { bridge.stop(); await server.close() }
  }
  {
    const server = await fixture(); const bridge = new LocalBridge(() => server.base, () => Promise.resolve(server.token()))
    const originalDialog = dialog.showMessageBox
    try {
      bridge.start(); await until(() => server.peers.some(peer => peer.hello))
      const peer = server.peers[0]
      peer.ws.send(JSON.stringify({ type: 'call', id: 'allowed-read', method: 'read_file', params: { filePath: join(root, 'allowed/proof.txt') } }))
      peer.ws.send(JSON.stringify({ type: 'call', id: 'denied-read', method: 'read_file', params: { filePath: join(root, 'denied/proof.txt') } }))
      await until(() => server.results.has('allowed-read') && server.results.has('denied-read'))
      const expected = readFileSync(join(root, 'allowed/proof.txt'), 'utf8').trim()
      checks.real_electron_reads_only_allowed_fixture = server.results.get('allowed-read').ok === true
        && server.results.get('allowed-read').data.content.includes(expected)
        && server.results.get('denied-read').ok === false && server.results.get('denied-read').code === 'WHITELIST' ? 'passed' : 'failed'
      checks.center_ticket_transport_uses_cookie_origin_and_no_legacy_token = server.transports.every(Boolean) ? 'passed' : 'failed'
      const approval = deferred<any>(); let requested = false
      dialog.showMessageBox = (() => { requested = true; return approval.promise }) as any
      const target = join(root, 'allowed/late-approval.txt')
      peer.ws.send(JSON.stringify({ type: 'call', id: 'late-write', method: 'write_file', params: { filePath: target, content: 'private fixture only' } }))
      await until(() => requested); bridge.stop(); approval.resolve({ response: 1, checkboxChecked: true }); await delay(200)
      checks.stop_cancels_pending_approved_write = !existsSync(target) ? 'passed' : 'failed'
      let newDialogs = 0
      dialog.showMessageBox = (async () => { newDialogs++; return { response: 0, checkboxChecked: false } }) as any
      const next = await requestApproval({ kind: 'write_file', subject: target, detail: 'fixture new session refusal' })
      checks.late_approval_does_not_repopulate_next_session_cache = !next.approved && newDialogs === 1 ? 'passed' : 'failed'
    } finally { dialog.showMessageBox = originalDialog; bridge.stop(); await server.close() }
  }
  {
    const server = await fixture(); let tokens = 0
    const bridge = new LocalBridge(() => server.base, () => Promise.resolve(server.token(++tokens === 1 ? 'initial-ticket' : 'renewed-ticket')))
    const originalDialog = dialog.showMessageBox
    try {
      bridge.start(); await until(() => server.peers.some(peer => peer.hello))
      const approval = deferred<any>(); let requested = false
      dialog.showMessageBox = (() => { requested = true; return approval.promise }) as any
      const target = join(root, 'allowed/late-disconnect-approval.txt')
      server.peers[0].ws.send(JSON.stringify({ type: 'call', id: 'late-disconnect-write', method: 'write_file', params: { filePath: target, content: 'private fixture only' } }))
      await until(() => requested)
      server.peers[0].ws.close(1008, 'fixture credential invalidated')
      await until(() => !bridge.isConnected()); await delay(50)
      approval.resolve({ response: 1, checkboxChecked: true }); await delay(150)
      checks.server_disconnect_cancels_pending_approved_write = !existsSync(target) ? 'passed' : 'failed'
      await until(() => server.peers.some(peer => peer.ticket === 'renewed-ticket' && peer.hello))
      let newDialogs = 0
      dialog.showMessageBox = (async () => { newDialogs++; return { response: 0, checkboxChecked: false } }) as any
      const next = await requestApproval({ kind: 'write_file', subject: target, detail: 'fixture refusal after fresh ticket' })
      checks.server_disconnect_invalidates_late_approval_cache = !next.approved && newDialogs === 1 && tokens >= 2 ? 'passed' : 'failed'
    } finally { dialog.showMessageBox = originalDialog; bridge.stop(); await server.close() }
  }
} catch (error) {
  report.failure = error instanceof Error ? error.message : 'Electron bridge acceptance failed'
} finally {
  report.passed = Object.keys(checks).length === 9 && Object.values(checks).every(value => value === 'passed')
  writeFileSync(join(root, 'evidence.json'), JSON.stringify(report, null, 2) + '\n', { mode: 0o600 })
  app.exit(report.passed ? 0 : 1)
}
}
void main().catch(() => app.exit(2))
