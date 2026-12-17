import { app, BrowserWindow, Menu, type MenuItem } from 'electron'
import { existsSync, readFileSync, writeFileSync, renameSync, unlinkSync } from 'node:fs'
import { resolve, join, basename, dirname } from 'node:path'
import WebSocket from 'ws'

// Load the built main unchanged; observations stay in this private test process.
const root = resolve(process.env.DESKTOP_PROTOCOL_ROOT || '')
if (basename(root) !== 'desktop-main' || !/^protocol-[a-f0-9]{10}$/.test(basename(dirname(root))) || !dirname(dirname(root)).endsWith('/.runtime/user-center')) throw Error('Private protocol root required')
const config = JSON.parse(readFileSync(join(root, 'bootstrap.json'), 'utf8'))
const base = 'http://localhost:19100'
if (config.base !== base || config.userId !== '1') throw Error('Unexpected protocol identity target')
app.setPath('appData', join(root, 'app-data')); app.setPath('userData', join(root, 'profile'))
app.disableHardwareAcceleration()
writeFileSync(join(root, 'profile/connection.json'), JSON.stringify({mode:'remote',remoteUrl:base,servers:[]}), {mode:0o600})
// Avoid starting a bridge before the real renderer has a portal session.  The
// observer enables it below via the application's normal IPC handler.
writeFileSync(join(root, 'profile/local-tools.json'), JSON.stringify({enabled:false,allowedDirs:[join(root,'allowed')],failClosed:true}), {mode:0o600})
let window: BrowserWindow | null = null; let busy = false
const state: any = { realBuiltMainUsed:true, realPreloadUsed:true, fullDesktopMainStarted:true,
  connected:false, successfulTickets:0, legacyTokenUsed:false, initialIdentity:null, freshIdentity:null,
  electronVersion:process.versions.electron, rawRpcObservationUsed:false, companyLoginVerified:false }
// Observe frames emitted by the unmodified production LocalBridge.  Values
// carrying tickets, cookies, paths or tool data are deliberately not recorded.
const originalSend = WebSocket.prototype.send
WebSocket.prototype.send = function (data: any, ...rest: any[]) {
  try {
    const frame = JSON.parse(typeof data === 'string' ? data : data.toString())
    if (frame?.type) (state.outboundFrameTypes ||= []).push(frame.type)
    if (frame?.type === 'hello') state.hello = { protocolVersion: frame.protocolVersion, capabilities: frame.capabilities, platform: frame.platform }
  } catch { /* not a protocol JSON frame */ }
  record()
  return originalSend.call(this, data, ...rest)
} as any
function record() {
  const temp = join(root,'state.tmp')
  writeFileSync(temp,JSON.stringify(state)+'\n',{mode:0o600});renameSync(temp,join(root,'state.json'))
}
app.on('browser-window-created', (_event, value) => {
  if (!window) window = value
  value.on('show',()=>value.hide())
  value.webContents.on('devtools-opened',()=>value.webContents.closeDevTools())
  value.webContents.session.webRequest.onCompleted({urls:[base+'/api/v1/identity/connection-tickets']}, details => {
    if (details.method==='POST' && details.statusCode===200) { state.successfulTickets++;record() }
  })
})
async function evaluate(expression:string) { return window!.webContents.executeJavaScript(expression) }
async function identity(cookie:string) {
  await window!.webContents.session.cookies.set({url:base,name:'PORTAL_SESSION',value:cookie,path:'/',httpOnly:true,secure:false,sameSite:'lax'})
  await window!.loadURL(base+'/chat')
  const result=await evaluate("fetch('/api/v1/auth/me',{credentials:'same-origin'}).then(async r=>({status:r.status,body:await r.json()}))")
  if (result.status!==200 || result.body.data?.centerUserId!==config.centerUserId || result.body.data?.userId!==config.userId) throw Error('Built main session identity mismatch')
  if (await evaluate("Boolean(localStorage.getItem('token'))")) throw Error('Legacy token present in center desktop')
  return result.body.data
}
function menuItem(items:MenuItem[]):MenuItem|undefined {
  for (const item of items) { if(item.label==='Switch Server…') return item;const nested=item.submenu&&menuItem(item.submenu.items);if(nested)return nested }
}
require(join(root,'application/dist-electron/main/index.js'))
app.whenReady().then(async()=>{
  app.dock?.hide()
  if(!window)throw Error('Production main window missing')
  state.initialIdentity=await identity(config.cookie);unlinkSync(join(root,'bootstrap.json'));record()
  const enabled=await evaluate("window.mateClawAPI.setLocalToolsConfig({enabled:true})")
  if(!enabled?.enabled)throw Error('Production local-tools IPC did not enable the configured bridge')
  state.localToolsEnabledViaProductionIpc=true;record()
  setInterval(async()=>{
    if(busy)return;busy=true
    try {
      const commandPath=join(root,'command.json')
      if(existsSync(commandPath)) {
        const command=JSON.parse(readFileSync(commandPath,'utf8'));unlinkSync(commandPath)
        if(command.action==='replace-session')state.freshIdentity=await identity(command.cookie)
        else if(command.action==='switch-server') {
          const item=menuItem(Menu.getApplicationMenu()?.items||[]);if(!item)throw Error('Production menu missing')
          item.click(item,window!,{} as any);state.menuInvoked=true
        } else if(command.action==='stop') {state.stopped=true;record();app.exit(0);return}
        else throw Error('Unknown private command')
        state.lastCommand=command.id
      }
      record()
    } catch (error) {state.failure=error instanceof Error ? error.name : 'built_main_protocol_operation_failed';record();app.exit(1)}
    finally {busy=false}
  },100)
}).catch((error)=>{state.failure=error instanceof Error ? `built_main_protocol_startup_failed:${error.message}` : 'built_main_protocol_startup_failed';record();app.exit(1)})
