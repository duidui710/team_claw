"""Built desktop main with actual Java session/tickets and read-only model tools.

This proof observes server closure and tool replies, not raw desktop RPC frame counts.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import time
import uuid
from configure import ROOT
from local_control import LocalFailure, private_write
from electron_joint_probe import portal_cookie, ElectronJoint


class DesktopMainProtocol(ElectronJoint):
    def __init__(self, root, browser, user):
        self.root = root / 'desktop-main'; self.root.mkdir(mode=0o700)
        for name in ('profile', 'app-data', 'home', 'allowed', 'application'):
            (self.root / name).mkdir(mode=0o700)
        self.proof = 'DESKTOP_MAIN_JOINT_PROOF_' + secrets.token_hex(20)
        self.marker = self.root / 'allowed/proof.txt'
        private_write(self.marker, (self.proof + '\n').encode())
        self.original_cookie = portal_cookie(browser)
        private_write(self.root / 'bootstrap.json', json.dumps({'base':'http://localhost:19100', 'cookie':self.original_cookie, 'centerUserId':user, 'userId':'1'}).encode())
        desktop = ROOT / 'mateclaw-desktop'; application = self.root / 'application'
        self.bundle_hashes = {}
        for folder in ('dist', 'dist-electron', 'build'):
            source = desktop / folder
            if not source.is_dir(): continue
            shutil.copytree(source, application / folder)
            for path in (application / folder).rglob('*'):
                if path.is_file():
                    self.bundle_hashes[str(path.relative_to(application))] = hashlib.sha256(path.read_bytes()).hexdigest(); path.chmod(0o400)
        if not all(name in self.bundle_hashes for name in ('dist/index.html','dist-electron/main/index.js','dist-electron/preload/index.js')):
            raise LocalFailure('Build desktop main, preload and splash before joint acceptance')
        shutil.copyfile(desktop / 'package.json', application / 'package.json')
        (application / 'node_modules').symlink_to(desktop / 'node_modules', target_is_directory=True)
        package = (desktop / 'node_modules/electron').resolve()
        binary = package / 'dist' / (package / 'path.txt').read_text().strip()
        builders = list((desktop / 'node_modules/.pnpm').glob('esbuild@*/node_modules/esbuild/lib/main.js'))
        if len(builders) != 1: raise LocalFailure('Desktop esbuild dependency is ambiguous')
        source = ROOT / 'deploy/user-center/tools/DesktopMainProtocol.ts'; bundle = self.root / 'observer.cjs'
        script = "require(process.argv[1]).buildSync({entryPoints:[process.argv[2]],outfile:process.argv[3],bundle:true,platform:'node',format:'cjs',external:['electron'],target:'node22'})"
        built = subprocess.run(['node','-e',script,str(builders[0]),str(source),str(bundle)],text=True,capture_output=True)
        private_write(self.root / 'build.log',(built.stdout+'\n'+built.stderr).encode())
        if built.returncode: raise LocalFailure('Built desktop observer failed to compile; inspect private log')
        files = [source, Path(__file__), ROOT/'deploy/user-center/electron_joint_probe.py',
                 *(desktop/'electron/main'/name for name in ('index.ts','rendererIdentity.ts','localBridge.ts','localToolsApproval.ts','localToolsExecutor.ts','localToolsConfig.ts','config.ts'))]
        self.hashes = {str(path.relative_to(ROOT)):hashlib.sha256(path.read_bytes()).hexdigest() for path in files}
        snapshots = self.root / 'probe-sources'; snapshots.mkdir(mode=0o700)
        for path in files:
            target = snapshots / path.relative_to(ROOT); target.parent.mkdir(mode=0o700,parents=True,exist_ok=True); private_write(target,path.read_bytes())
        self.portal_log = root/'portal.log'; self.log_offset = self.portal_log.stat().st_size
        env = {k:v for k,v in os.environ.items() if k in ('PATH','TMPDIR','LANG','LC_ALL','TZ','DISPLAY','XAUTHORITY') or k.startswith('LC_')}
        env.update(HOME=str(self.root/'home'), DESKTOP_PROTOCOL_ROOT=str(self.root))
        fd = os.open(self.root/'electron.log',os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'ab',buffering=0) as output:
            self.process = subprocess.Popen([str(binary),str(bundle)],cwd=self.root,env=env,stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        private_write(self.root/'electron.pid',str(self.process.pid).encode())

    def replace_session(self, browser):
        cookie = portal_cookie(browser)
        if cookie == self.original_cookie: raise LocalFailure('Built main needs an actual fresh portal session')
        command = uuid.uuid4().hex; self.command({'action':'replace-session','cookie':cookie,'id':command})
        return self.wait(lambda s:s.get('lastCommand')==command and s.get('freshIdentity') and s.get('successfulTickets',0)>=2,'Built main did not reconnect with its fresh real session')

    def server_events(self):
        with self.portal_log.open('rb') as source: source.seek(self.log_offset); return source.read().decode(errors='replace')


def exercise(desktop, browser, admin, chats, tag, user, checks):
    from chat_probe import ChatSse
    from stream_probe import BASE
    first = desktop.wait(lambda s:s.get('initialIdentity') and s.get('localToolsEnabledViaProductionIpc') and s.get('successfulTickets',0)>=1,'Built main did not establish its own actual desktop tunnel')
    if first['initialIdentity']['centerUserId']!=user or first['initialIdentity']['userId']!='1' or first['legacyTokenUsed']:
        raise LocalFailure('Built main identity mismatch or legacy credential')
    desktop.wait(lambda s:bool(re.search(r'\[DesktopBridge\] Registered desktop for user=admin, protocol=1, caps=\[read, list, stat, write, edit, shell\], platform=',desktop.server_events())), 'Built main did not register its configured local capabilities')
    pairs=re.findall(r'\[DesktopBridge\] WebSocket connected: ([^ ]+) \(user=admin\).*?\[DesktopBridge\] Registered desktop for user=admin, protocol=1, caps=\[read, list, stat, write, edit, shell\]',desktop.server_events(),re.S)
    if len(pairs)!=1: raise LocalFailure('Cannot attribute the built main to exactly one registered backend connection')
    connection = pairs[0]
    checks['desktop_main_uses_actual_built_entry_preload_and_portal_session']='passed'
    with chats.fixture.lock:
        chats.fixture.desktop_marker=desktop.marker; chats.fixture.desktop_proof=desktop.proof
    streams=[]
    def positive(number):
        before=chats.fixture.snapshot()['desktop']['protocol-electron-read']['replies']
        deadline=time.monotonic()+15
        while time.monotonic()<deadline:
            if browser.json(BASE+'/api/v1/desktop/status').get('online'):break
            time.sleep(.1)
        else:raise LocalFailure('Built main is not registered with Java')
        stream=ChatSse(browser,chats.chat_agent,chats.provider,'protocol-electron-read','protocol-built-main-'+tag+'-'+str(number));streams.append(stream);stream.started(control=True)
        outcome=chats.fixture.snapshot()['desktop']['protocol-electron-read']
        if not outcome['toolAdvertised'] or not outcome['proofSeen'] or outcome['replies']!=before+1:raise LocalFailure('Built main did not return its actual private file proof')
    try:
        positive(1);checks['desktop_main_actual_local_read_tool_returns_private_proof']='passed'
        pending=ChatSse(browser,chats.chat_agent,chats.provider,'protocol-electron-old','protocol-built-main-old-'+tag);streams.append(pending);pending.started()
        old_cookie=portal_cookie(browser);start=time.monotonic();admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':False})
        desktop.wait(lambda s:bool(re.search(r'WebSocket disconnected: '+re.escape(connection)+r'.*code=1008',desktop.server_events())),'Built main did not close with backend policy violation',timeout=60)
        closed=round(time.monotonic()-start,3);pending_closed=pending.closed(start)
        if closed>60:raise LocalFailure('Built main revocation exceeded 60 seconds')
        checks['desktop_main_disable_closes_original_connection_before_api_probe']='passed'
        if browser.request(BASE+'/api/v1/auth/me',headers={'Cookie':'PORTAL_SESSION='+old_cookie})[0]!=401:raise LocalFailure('Built main original Cookie survived disable')
        checks['desktop_main_original_cookie_rejected']='passed'
        admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':True});browser.login(19100);browser.login(19101)
        fresh=desktop.replace_session(browser)
        if fresh['freshIdentity']['centerUserId']!=user or fresh['freshIdentity']['userId']!='1':raise LocalFailure('Built main fresh identity changed')
        positive(2);checks['desktop_main_fresh_session_keeps_identity_and_reads']='passed'
        chats.fixture.desktop_release.set();deadline=time.monotonic()+25
        while time.monotonic()<deadline:
            old=chats.fixture.snapshot()['desktop']['protocol-electron-old']
            if old['proofSeen'] or old['timedOut']:raise LocalFailure('Old built-main work leaked file proof or timed out')
            if old['denied'] and old['finalized']:break
            time.sleep(.1)
        else:raise LocalFailure('Old built-main task lacks an explicit completed tool denial')
        checks['desktop_main_old_work_denied_after_reconnect']='passed'
        command=uuid.uuid4().hex;desktop.command({'action':'switch-server','id':command})
        desktop.wait(lambda s:s.get('lastCommand')==command and s.get('menuInvoked'),'Built main menu did not disconnect its actual bridge')
        deadline=time.monotonic()+10
        while time.monotonic()<deadline:
            if not browser.json(BASE+'/api/v1/desktop/status').get('online'):break
            time.sleep(.1)
        else:raise LocalFailure('Java still reports desktop online after menu switch')
        checks['desktop_main_switch_server_disconnects_real_backend']='passed'
        return {'fullDesktopMainStarted':True,'realBuiltMainUsed':True,'realPreloadUsed':True,'bootstrapSessionCameFromProtocolLogin':True,
                'companyLoginVerified':False,'packagedInstallerVerified':False,'rawRpcObservationUsed':False,'visibleWindowUsed':False,
                'electronVersion':fresh['electronVersion'],'initialIdentity':first['initialIdentity'],'freshIdentity':fresh['freshIdentity'],
                'successfulTickets':fresh['successfulTickets'],'legacyTokenUsed':False,'backendConnectionId':connection,
                'disableClosure':{'seconds':closed,'closeCode':1008,'observedBeforeApplicationApiProbe':True},
                'pendingChatClosure':pending_closed,'originalCookieRejected':True,'freshCookieDifferent':True,
                'positiveLocalReadProofs':2,'oldTask':old,'nativeMenuDisconnectedBackend':True,'sourceSha256':desktop.hashes,'applicationBundleSha256':desktop.bundle_hashes}
    finally:
        for stream in streams:stream.close()
        desktop.close()
