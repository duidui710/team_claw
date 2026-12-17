"""Actual hidden renderer and desktop bridge against the real protocol portal."""
import hashlib
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
import uuid
from configure import ROOT
from local_control import LocalFailure,private_write
from stream_probe import cookie_header


def portal_cookie(browser):
    values=SimpleCookie();values.load(cookie_header(browser,'/api/v1/auth/me'))
    if 'PORTAL_SESSION' not in values:raise LocalFailure('Actual portal session Cookie missing for Electron transfer')
    return values['PORTAL_SESSION'].value


class ElectronJoint:
    def __init__(self,root,browser,user):
        self.root=root/'electron';self.root.mkdir(mode=0o700)
        for name in ['allowed','profile','home']:(self.root/name).mkdir(mode=0o700)
        self.proof='ELECTRON_JOINT_PROOF_'+secrets.token_hex(20);self.marker=self.root/'allowed/proof.txt'
        private_write(self.marker,(self.proof+'\n').encode())
        self.original_cookie=portal_cookie(browser)
        private_write(self.root/'bootstrap.json',json.dumps({'base':'http://localhost:19100','cookie':self.original_cookie,'centerUserId':user,'userId':'1'}).encode())
        desktop=ROOT/'mateclaw-desktop';package=(desktop/'node_modules/electron').resolve()
        if not (package/'path.txt').exists():raise LocalFailure('Install the repository-pinned Electron runtime for joint acceptance')
        binary=package/'dist'/(package/'path.txt').read_text().strip()
        builders=list((desktop/'node_modules/.pnpm').glob('esbuild@*/node_modules/esbuild/lib/main.js'))
        if len(builders)!=1:raise LocalFailure('Desktop esbuild dependency is ambiguous')
        source=ROOT/'deploy/user-center/tools/ElectronJointAcceptance.ts';bundle=self.root/'joint.cjs'
        script="require(process.argv[1]).buildSync({entryPoints:[process.argv[2]],outfile:process.argv[3],bundle:true,platform:'node',format:'cjs',external:['electron'],nodePaths:[process.argv[4]],target:'node22'})"
        result=subprocess.run(['node','-e',script,str(builders[0]),str(source),str(bundle),str(desktop/'node_modules')],cwd=ROOT,text=True,capture_output=True)
        private_write(self.root/'build.log',(result.stdout+'\n'+result.stderr).encode())
        if result.returncode:raise LocalFailure('Electron joint bundle failed; inspect its private build log')
        self.hashes={str(path.relative_to(ROOT)):hashlib.sha256(path.read_bytes()).hexdigest() for path in [source,Path(__file__),
            desktop/'electron/main/rendererIdentity.ts',desktop/'electron/main/localBridge.ts',desktop/'electron/main/localToolsApproval.ts',desktop/'electron/main/localToolsExecutor.ts',desktop/'electron/main/localToolsConfig.ts']}
        env={k:v for k,v in os.environ.items() if k in ('PATH','TMPDIR','LANG','LC_ALL','TZ','DISPLAY','XAUTHORITY') or k.startswith('LC_')}
        env.update(HOME=str(self.root/'home'),ELECTRON_JOINT_ROOT=str(self.root))
        fd=os.open(self.root/'electron.log',os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'ab',buffering=0) as output:
            self.process=subprocess.Popen([str(binary),str(bundle)],cwd=self.root,env=env,stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        private_write(self.root/'electron.pid',str(self.process.pid).encode())

    def state(self):
        path=self.root/'state.json'
        return json.loads(path.read_text()) if path.exists() else {}

    def wait(self,predicate,message,timeout=45):
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            state=self.state()
            if state.get('failure') or self.process.poll() is not None:raise LocalFailure(message+'; Electron exited or reported failure')
            if predicate(state):return state
            time.sleep(.1)
        raise LocalFailure(message+'; observation expired without restarting Electron')

    def replace_session(self,browser):
        cookie=portal_cookie(browser)
        if cookie==self.original_cookie:raise LocalFailure('Electron reconnection needs the actual fresh portal session')
        command=uuid.uuid4().hex;self.command({'action':'replace-session','cookie':cookie,'id':command})
        return self.wait(lambda state:state.get('lastCommand')==command and state.get('connected') and state.get('successfulTickets',0)>=2,'Electron did not reconnect through its actual renderer credentials')

    def command(self,value):
        target=self.root/'command.json';temporary=self.root/('command-'+uuid.uuid4().hex+'.tmp')
        private_write(temporary,json.dumps(value).encode());os.replace(temporary,target)

    def close(self):
        if self.process.poll() is None:
            self.command({'action':'stop','id':uuid.uuid4().hex})
            try:self.process.wait(timeout=8)
            except subprocess.TimeoutExpired:self.process.terminate()
            try:self.process.wait(timeout=20)
            except subprocess.TimeoutExpired:raise LocalFailure('Owned Electron is still stopping; no replacement launched') from None


def exercise(electron,browser,admin,chats,tag,user,checks):
    from chat_probe import ChatSse
    from stream_probe import BASE
    first=electron.wait(lambda s:s.get('connected') and s.get('initialIdentity') and s.get('successfulTickets',0)>=1,'Electron renderer did not establish its real desktop tunnel')
    if first['legacyTokenUsed'] or first['initialIdentity']['centerUserId']!=user or first['initialIdentity']['userId']!='1':raise LocalFailure('Electron did not preserve the expected real portal identity')
    checks['electron_real_renderer_uses_portal_session_and_actual_ticket']='passed'
    with chats.fixture.lock:
        chats.fixture.desktop_marker=electron.marker;chats.fixture.desktop_proof=electron.proof
    streams=[]
    def positive(number):
        before=electron.state().get('rpcReadCalls',0);replies=chats.fixture.snapshot()['desktop']['protocol-electron-read']['replies']
        deadline=time.monotonic()+10
        while not browser.json(BASE+'/api/v1/desktop/status').get('online'):
            if time.monotonic()>deadline:raise LocalFailure('Java backend did not register the actual Electron desktop')
            time.sleep(.1)
        stream=ChatSse(browser,chats.chat_agent,chats.provider,'protocol-electron-read','protocol-electron-read-'+tag+'-'+str(number));streams.append(stream);stream.started(control=True)
        electron.wait(lambda s:s.get('rpcReadCalls')==before+1,'Actual Java local_read_file did not reach Electron')
        outcome=chats.fixture.snapshot()['desktop']['protocol-electron-read']
        if not outcome['toolAdvertised'] or not outcome['proofSeen'] or outcome['replies']!=replies+1:raise LocalFailure('Java local_read_file did not return the actual desktop proof')
    try:
        positive(1);checks['electron_real_local_read_rpc_through_java_backend']='passed'
        old_cookie=portal_cookie(browser)
        pending=ChatSse(browser,chats.chat_agent,chats.provider,'protocol-electron-old','protocol-electron-old-'+tag);streams.append(pending);pending.started()
        started=time.monotonic();admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':False})
        electron.wait(lambda s:s.get('closeCode')==1008 and not s.get('connected'),'Idle actual Electron did not close after central disable',timeout=60)
        close_seconds=round(time.monotonic()-started,3);chat_closed=pending.closed(started)
        if close_seconds>60 or browser.request(BASE+'/api/v1/auth/me',headers={'Cookie':'PORTAL_SESSION='+old_cookie})[0]!=401:raise LocalFailure('Actual Electron original portal session survived central disable')
        checks['electron_backend_disable_closes_idle_connection_and_rejects_old_session']='passed'
        admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':True})
        browser.login(19100);browser.login(19101)
        fresh=electron.replace_session(browser)
        if fresh['refreshedIdentity']['centerUserId']!=user or fresh['refreshedIdentity']['userId']!='1' or fresh['legacyTokenUsed']:raise LocalFailure('Electron fresh login changed identity or accepted a legacy token')
        positive(2);checks['electron_fresh_session_reconnects_same_center_identity']='passed'
        baseline=electron.state()['rpcReadCalls'];chats.fixture.desktop_release.set();deadline=time.monotonic()+25
        while time.monotonic()<deadline:
            old=chats.fixture.snapshot()['desktop']['protocol-electron-old']
            if old['proofSeen'] or old['timedOut'] or electron.state()['rpcReadCalls']!=baseline:raise LocalFailure('Old chat work read the newly reconnected Electron desktop or timed out')
            if (old['denied'] and old['finalized']) or old['disconnected']:break
            time.sleep(.1)
        else:raise LocalFailure('Old desktop chat was not explicitly denied or cancelled before tool delivery')
        checks['electron_old_chat_cannot_read_on_fresh_desktop_after_reenable']='passed'
        return {'realJavaBackendUsed':True,'realRendererUsed':True,'fullDesktopMainStarted':False,'bootstrapSessionCameFromProtocolLogin':True,
                'electronVersion':fresh['electronVersion'],'initialIdentity':first['initialIdentity'],'freshIdentity':fresh['refreshedIdentity'],
                'legacyTokenUsed':False,'successfulTickets':fresh['successfulTickets'],'disableClosure':{'seconds':close_seconds,'closeCode':1008,'observedBeforeApplicationApiProbe':True},
                'originalCookieRejected':True,'pendingChatClosure':chat_closed,'freshCookieDifferent':True,'positiveLocalReadCalls':baseline,
                'oldReadCallsDelivered':0,'oldTask':old,'sourceSha256':electron.hashes,'companyLoginVerified':False}
    finally:
        for stream in streams:stream.close()
        electron.close()
