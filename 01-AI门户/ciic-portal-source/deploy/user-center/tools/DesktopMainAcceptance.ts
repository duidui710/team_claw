import { app, BrowserWindow, Menu, type MenuItem } from 'electron'
import { readFileSync, writeFileSync, existsSync } from 'node:fs'
import { resolve, join, basename, dirname } from 'node:path'

// Observe the built application; do not replace its window, preload or IPC handlers.
const root = resolve(process.env.DESKTOP_MAIN_ACCEPTANCE_ROOT || '')
if (!/^desktop-main-[a-f0-9]{10}$/.test(basename(root)) || !root.endsWith('/.runtime/user-center/' + basename(root))) {
  throw Error('Private desktop acceptance directory required')
}
// Use the configured public portal origin, including the development reverse proxy.
const base = 'http://localhost:5175'
const visible = process.env.DESKTOP_MAIN_ACCEPTANCE_VISIBLE === '1'
const application = join(root, 'application')
const entry = join(application, 'dist-electron/main/index.js')
if (!existsSync(entry) || dirname(application) !== root) throw Error('Built application copy missing')
app.setPath('appData', join(root, 'app-data'))
app.setPath('userData', join(root, 'profile'))
app.disableHardwareAcceleration()
const checks: Record<string, string> = {}
const observations: Record<string, unknown> = {
  realDesktopMainStarted: true, realPreloadUsed: true, realSplashUsed: true,
  packagedInstallerVerified: false, realCompanyLoginVerified: false,
  authenticatedDesktopSessionVerified: false, remoteVariantOnly: true,
  visibleWindowSuppressed: !visible, nativeMenuClickInvokedProgrammatically: false,
  screenshotsOptional: !visible,
}
let mainWindow: BrowserWindow | null = null
const pageEvents: unknown[] = []
function safeUrl(raw: string) {
  try { const value = new URL(raw); return value.origin + value.pathname } catch { return 'invalid-url' }
}
app.on('browser-window-created', (_event, window) => {
  if (!mainWindow) mainWindow = window
  if (!visible) window.on('show', () => window.hide())
  window.webContents.on('devtools-opened', () => window.webContents.closeDevTools())
  window.webContents.on('did-fail-load', (_event, code, description, url) => pageEvents.push({ event: 'did-fail-load', code, description, url: safeUrl(url) }))
  window.webContents.on('render-process-gone', (_event, details) => pageEvents.push({ event: 'render-process-gone', reason: details.reason }))
  window.webContents.session.webRequest.onErrorOccurred(details => pageEvents.push({ event: 'network-error', error: details.error, url: safeUrl(details.url) }))
  window.webContents.on('did-start-navigation', (_event, url, _inPlace, isMainFrame) => {
    if (!isMainFrame || !url.startsWith(base)) return
    try {
      if (!window.webContents.debugger.isAttached()) window.webContents.debugger.attach('1.3')
      void window.webContents.debugger.sendCommand('Runtime.enable')
      void window.webContents.debugger.sendCommand('Network.enable')
    } catch { pageEvents.push({ event: 'debugger-unavailable' }) }
  })
  window.webContents.debugger.on('message', (_event, method, params) => {
    if (method === 'Runtime.exceptionThrown') pageEvents.push({ event: method, text: params.exceptionDetails?.exception?.description || params.exceptionDetails?.text })
    if (method === 'Network.responseReceived' && params.type === 'Script') pageEvents.push({ event: method, url: safeUrl(params.response.url), status: params.response.status, mime: params.response.mimeType })
  })
})

async function waitFor(predicate: () => Promise<boolean>, message: string, seconds = 30) {
  const deadline = Date.now() + seconds * 1000
  while (Date.now() < deadline) {
    try { if (await predicate()) return } catch { /* navigation may replace the document */ }
    await new Promise(resolve => setTimeout(resolve, 100))
  }
  throw Error(message)
}
async function evaluate(expression: string) {
  if (!mainWindow || mainWindow.isDestroyed()) throw Error('Built main window unavailable')
  return mainWindow.webContents.executeJavaScript(expression)
}
async function capture(name: string) {
  // A hidden macOS window can lose its compositor surface after navigation.
  // Record that limitation; DOM/IPC checks must not claim a pixel inspection.
  try {
    if (visible) {
      await waitFor(async () => mainWindow!.isVisible() && await evaluate("document.visibilityState === 'visible' && [...document.querySelectorAll('.logo-section,.status-card,.login-logo,.login-btn')].every(e => Number(getComputedStyle(e).opacity) > 0.99 && e.getBoundingClientRect().width > 0)"), 'Visible page has not finished painting', 10)
      await evaluate("Promise.allSettled(document.getAnimations().filter(a => a.effect?.getComputedTiming().iterations !== Infinity).map(a => a.finished))")
      await evaluate("Promise.allSettled([...document.images].map(image => image.decode()))")
      await evaluate('document.fonts.ready.then(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))')
    }
    const image = await mainWindow!.webContents.capturePage(undefined, { stayHidden: !visible, stayAwake: true })
    if (image.isEmpty()) throw Error('Empty image')
    writeFileSync(join(root, name + '.png'), image.toPNG(), { mode: 0o600 })
  } catch {
    const missing = (observations.unavailableScreenshots ||= []) as string[]
    missing.push(name)
    if (visible) throw Error('A required visible page could not be captured: ' + name)
  }
}
function findMenu(items: MenuItem[]): MenuItem | undefined {
  for (const item of items) {
    if (item.label === 'Switch Server…') return item
    const nested = item.submenu && findMenu(item.submenu.items)
    if (nested) return nested
  }
}
function record(passed: boolean, failure?: string) {
  writeFileSync(join(root, 'application-result.json'), JSON.stringify({
    checkedAt: new Date().toISOString(), passed, checks, observations,
    electronVersion: process.versions.electron, ...(failure ? { failure } : {}),
  }, null, 2) + '\n', { mode: 0o600 })
}

// The copied production entry performs normal menu/window/IPC/connection startup.
require(entry)
app.whenReady().then(async () => {
  try {
    if (!visible) app.dock?.hide()
    await waitFor(async () => await evaluate("Boolean(window.mateClawAPI && document.querySelector('.conn-input'))"), 'First-run remote connection form missing')
    const initial = await evaluate('window.mateClawAPI.getConnectionConfig()')
    if (initial.mode !== null || initial.buildMode !== 'remote' || initial.servers.length) throw Error('Profile was not a fresh remote application')
    if (await evaluate('window.mateClawAPI.getUserDataPath()') !== join(root, 'profile')) throw Error('Application profile escaped private directory')
    checks.fresh_profile_uses_actual_main_preload_and_remote_form = 'passed'
    await capture('first-run-remote-form')

    // Remote-only builds intentionally open the server form without a local/remote chooser.
    await evaluate(`(() => { const input = document.querySelector('.conn-input'); input.value = ${JSON.stringify(base)}; input.dispatchEvent(new Event('input', {bubbles:true})); })()`)
    await evaluate("[...document.querySelectorAll('button')].find(b=>b.textContent==='测试连接').click()")
    await waitFor(async () => await evaluate("document.body.innerText.includes('连接成功')"), 'Actual connection test failed')
    checks.remote_form_tests_actual_portal_backend = 'passed'
    await capture('remote-connection-tested')
    await evaluate("document.querySelector('.conn-btn.primary').click()")
    await waitFor(async () => mainWindow!.webContents.getURL().startsWith(base + '/login') && await evaluate("document.body.innerText.includes('通过用户中心登录')"), 'Actual desktop did not reach portal center-login page')
    const login = await evaluate("({buttons:[...document.querySelectorAll('button')].map(b=>b.textContent.trim()),passwordFields:document.querySelectorAll('input[type=password]').length,providers:document.querySelectorAll('.sso-btn').length})")
    if (login.passwordFields || login.providers) throw Error('Legacy password/provider chooser exposed in center mode')
    observations.portalLogin = login
    checks.actual_main_loads_portal_single_center_login = 'passed'
    await capture('portal-center-login')

    await evaluate("[...document.querySelectorAll('button')].find(b=>b.textContent.includes('通过用户中心登录')).click()")
    await waitFor(async () => mainWindow!.webContents.getURL().startsWith('http://localhost:19090/') && await evaluate("document.body.innerText.includes('公司统一认证尚未配置')"), 'Unconfigured company page missing')
    const denied = await evaluate("({text:document.body.innerText,businessPasswordFields:[...document.querySelectorAll('input[type=password]')].filter(p=>p.closest('form')?.getAttribute('action')!=='/center/session').length,adminPasswordFields:document.querySelectorAll('form[action=\"/center/session\"] input[type=password]').length,adminFormCollapsed:!document.querySelector('form[action=\"/center/session\"]')?.closest('details')?.open,upstreamForms:[...document.querySelectorAll('form[action^=\"/login/upstream/\"]')].map(f=>f.getAttribute('action'))})")
    if (denied.businessPasswordFields || denied.upstreamForms.length || !denied.adminFormCollapsed || /飞书|企业微信/.test(denied.text)) throw Error('Unconfigured company page exposed another business login source')
    observations.companyUnconfigured = denied
    checks.actual_desktop_company_unconfigured_flow_fails_closed = 'passed'
    await capture('company-unconfigured')

    const menu = findMenu(Menu.getApplicationMenu()?.items || [])
    if (!menu) throw Error('Production Switch Server menu missing')
    menu.click(menu, mainWindow!, {} as any)
    observations.nativeMenuClickInvokedProgrammatically = true
    await waitFor(async () => mainWindow!.webContents.getURL().startsWith('file:') && await evaluate("Boolean(document.querySelector('.conn-input'))"), 'Native menu did not return to remote connection form')
    const switched = await evaluate('window.mateClawAPI.getConnectionConfig()')
    const tools = await evaluate('window.mateClawAPI.getLocalToolsConfig()')
    if (!switched.forceChoose || switched.remoteUrl !== base || tools.connected) throw Error('Switch did not reset the active tunnel/chooser')
    observations.savedConnection = JSON.parse(readFileSync(join(root, 'profile/connection.json'), 'utf8'))
    observations.localToolsConnectedAfterSwitch = tools.connected
    checks.production_switch_server_menu_returns_to_remote_form = 'passed'
    await capture('after-switch-remote-form')
    record(true)
    app.quit()
  } catch (error) {
    try {
      observations.failurePage = await evaluate("({location:location.origin+location.pathname,title:document.title,text:document.body.innerText.slice(0,8000),readyState:document.readyState,appHtml:document.querySelector('#app')?.innerHTML.slice(0,2000),scripts:[...document.scripts].map(s=>s.src),resources:performance.getEntriesByType('resource').map(r=>({name:new URL(r.name).pathname,bytes:r.transferSize})),passwordFields:document.querySelectorAll('input[type=password]').length})")
      await capture('failure-page')
    } catch { observations.failurePageUnavailable = true }
    observations.pageEvents = pageEvents
    record(false, error instanceof Error ? error.message : 'Desktop main acceptance failed')
    app.quit()
  }
}).catch(() => { record(false, 'Desktop acceptance startup failed'); app.exit(1) })
