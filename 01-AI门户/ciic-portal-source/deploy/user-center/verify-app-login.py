#!/usr/bin/env python3
"""Real center/portal/sample HTTP protocol flow with an explicitly test-only upstream.

Creates new databases and a portal recovery copy. Never qualifies real company authentication.
Build center test-classes first; the launcher is deliberately absent from production artifacts.
"""
import base64
import argparse
import concurrent.futures
import datetime
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
import zipfile
from http.cookiejar import CookieJar
from artifacts import immutable_artifact
from configure import ROOT, DEST, read_env
from local_control import CenterAdmin, LocalFailure, pg, private_write
from portal_control import h2_tool,known_identity_hotfix,retired_identity_candidate
from stream_probe import Streams,WebSocket,cookie_header
from pat_stream_probe import CredentialStreams
from chat_probe import Chats,ChatSse
from electron_joint_probe import ElectronJoint,exercise as exercise_electron
from desktop_main_protocol import DesktopMainProtocol,exercise as exercise_desktop_main


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,*args,**kwargs):return None


class Browser:
    def __init__(self):
        self.cookies=CookieJar()
        self.http=urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect(),urllib.request.HTTPCookieProcessor(self.cookies))
        self.callbacks=[]

    def request(self,url,method='GET',form=None,data=None,headers=None,binary=False):
        parsed=urllib.parse.urlsplit(url)
        if parsed.scheme!='http' or parsed.hostname!='localhost' or parsed.port not in (19098,19100,19101,19102):
            raise LocalFailure('Protocol browser refused an unexpected origin')
        supplied=dict(headers or {});body=None
        if parsed.port==19102:supplied['Host']='localhost:19100' # Two backends behind the same logical origin.
        if form is not None:body=urllib.parse.urlencode(form).encode();supplied['Content-Type']='application/x-www-form-urlencoded'
        if data is not None:body=json.dumps(data).encode();supplied['Content-Type']='application/json'
        request=urllib.request.Request(url,data=body,headers=supplied,method=method)
        try:response=self.http.open(request,timeout=10)
        except urllib.error.HTTPError as error:response=error
        with response:
            body=response.read()
            return response.code,response.headers,body if binary else body.decode()

    def follow(self,url,**kwargs):
        for step in range(15):
            if '/login/oauth2/code/user-center?' in url:self.callbacks.append(url)
            kwargs['headers']={'Accept':'text/html',**kwargs.get('headers',{})}
            status,headers,body=self.request(url,**kwargs);kwargs={}
            if status in (301,302,303,307,308):url=urllib.parse.urljoin(url,headers['Location']);continue
            return url,status,body
        raise LocalFailure('Protocol redirect limit exceeded')

    def login(self,port):
        url,status,body=self.follow(f'http://localhost:{port}/oauth2/authorization/user-center')
        if urllib.parse.urlsplit(url).port==19098 and urllib.parse.urlsplit(url).path=='/login':
            match=re.search(r'name="_csrf" value="([^"]+)"',body)
            if status!=200 or not match:raise LocalFailure('Upstream login form missing')
            url,status,body=self.follow('http://localhost:19098/login/upstream/company',method='POST',form={'_csrf':match.group(1)})
        if status!=200 or urllib.parse.urlsplit(url).port!=port:raise LocalFailure(f'Application {port} login did not finish in its own session')

    def json(self,url,**kwargs):
        status,headers,body=self.request(url,**kwargs)
        if status!=200:raise LocalFailure(f'Application endpoint {urllib.parse.urlsplit(url).path} rejected: HTTP {status}')
        try:return json.loads(body)
        except ValueError:raise LocalFailure('Expected application JSON response') from None


def require(condition,message):
    if not condition:raise LocalFailure(message)


def module(name):
    spec=importlib.util.spec_from_file_location(name.replace('-','_'),ROOT/'deploy/user-center'/f'{name}.py')
    loaded=importlib.util.module_from_spec(spec);spec.loader.exec_module(loaded);return loaded


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--portal-candidate',help='SHA-256 of a private declared compatibility hotfix; never changes the active deployment')
    parser.add_argument('--with-electron',action='store_true',help='Run the actual isolated renderer/desktop bridge against Java')
    parser.add_argument('--with-desktop-main',action='store_true',help='Run the actual built desktop main/preload against Java')
    args=parser.parse_args()
    if args.with_electron and args.with_desktop_main:parser.error('Run renderer and built-main acceptance separately to retain independent tool controls')
    os.umask(0o077)
    for port in (19098,19100,19101,19102,19103):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
            try:sock.bind(('127.0.0.1',port))
            except OSError:raise LocalFailure(f'Protocol port {port} is occupied; existing processes were not stopped') from None
    config=read_env(DEST);tag=uuid.uuid4().hex[:10];root=DEST.parent/('protocol-'+tag);root.mkdir(mode=0o700)
    db='uc_protocol_'+tag;sampledb='sample_protocol_'+tag
    environment={k:v for k,v in os.environ.items() if k in ('PATH','LANG','LC_ALL','TMPDIR','TZ','JAVA_HOME') or k.startswith('LC_')}
    java=Path(environment.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    generated={name:secrets.token_urlsafe(36) for name in ('UC_PORTAL_CLIENT_SECRET','UC_PORTAL_DIRECTORY_SECRET','UC_SAMPLE_CLIENT_SECRET','UC_SAMPLE_DIRECTORY_SECRET','UC_ADMIN_PASSWORD')}
    generated.update({name:base64.b64encode(secrets.token_bytes(32)).decode() for name in ('UC_ENCRYPTION_KEY','SAMPLE_ENCRYPTION_KEY','PORTAL_IDENTITY_ENCRYPTION_KEY')})
    generated.update(UC_ADMIN_USERNAME='protocol-admin',UC_ISSUER='http://localhost:19098')
    private_write(root/'config.json',json.dumps(generated).encode())
    classes=ROOT/'user-center-server/target/test-classes/vip/mate/identityverification'
    require((classes/'ProtocolFixtureCenter.class').exists(),'Compile center test-classes before protocol acceptance')
    harness=root/'harness-classes/vip/mate/identityverification';harness.mkdir(mode=0o700,parents=True)
    for source in classes.glob('ProtocolFixtureCenter*.class'):shutil.copyfile(source,harness/source.name)
    centerjar=immutable_artifact(ROOT/'user-center-server/target/user-center-server-1.8.0.jar','user-center-server')
    samplejar=immutable_artifact(ROOT/'identity-sample-app/target/identity-sample-app-1.8.0.jar','identity-sample-app')
    portal_source=DEST.parent/'portal-build/mateclaw-server-1.8.0.jar'
    if args.portal_candidate:
        require(bool(re.fullmatch(r'[a-f0-9]{64}',args.portal_candidate)),'Invalid portal candidate digest')
        folder=DEST.parent/'compatible-baselines'/args.portal_candidate
        candidate=json.loads((folder/'manifest.json').read_text())
        portal_source=folder/'mateclaw-server.jar'
        require(candidate['sha256']==args.portal_candidate and not candidate.get('retired') and not retired_identity_candidate(args.portal_candidate) and known_identity_hotfix(candidate) and candidate['portalSchemaVersion']==178,
                'Candidate is not a declared V178 compatibility hotfix')
        require(hashlib.sha256(portal_source.read_bytes()).hexdigest()==args.portal_candidate,'Portal candidate digest mismatch')
    portaljar=immutable_artifact(portal_source,'mateclaw-server')
    with zipfile.ZipFile(centerjar) as jar:
        require('org/springframework/boot/loader/launch/PropertiesLauncher.class' in jar.namelist(),'Boot extra-classpath launcher unavailable')
        require(not any('ProtocolFixtureCenter' in name for name in jar.namelist()),'Test fixture leaked into production artifact')
    for database,role in ((db,'user_center'),(sampledb,'identity_sample')):
        pg('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],f'CREATE DATABASE {database} OWNER {role};\nREVOKE CONNECT ON DATABASE {database} FROM PUBLIC;\nGRANT CONNECT ON DATABASE {database} TO {role};\n')
    processes=[];streams=None;replica_streams=None;chats=None;electron=None;credential_streams=[];checks={};evidence={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'upstreamFixture':True,'companyLoginVerified':False,'originalPortalModified':False,'databases':[db,sampledb],'checks':checks,
        'artifacts':{name:str(path.relative_to(ROOT)) for name,path in (('center',centerjar),('portal',portaljar),('sample',samplejar))},
        'verifierSha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
        'streamProbeSha256':hashlib.sha256((ROOT/'deploy/user-center/stream_probe.py').read_bytes()).hexdigest(),
        'patStreamProbeSha256':hashlib.sha256((ROOT/'deploy/user-center/pat_stream_probe.py').read_bytes()).hexdigest(),
        'chatProbeSha256':hashlib.sha256((ROOT/'deploy/user-center/chat_probe.py').read_bytes()).hexdigest(),
        'tokenFixtureSha256':hashlib.sha256((ROOT/'deploy/user-center/tools/ProtocolPortalTokens.java').read_bytes()).hexdigest(),
        'renderRoleFixtureSha256':hashlib.sha256((ROOT/'deploy/user-center/tools/ProtocolRenderRole.java').read_bytes()).hexdigest(),
        'fixtureClassSha256':{path.name:hashlib.sha256(path.read_bytes()).hexdigest() for path in harness.glob('*.class')}}

    def launch(name,command,extra,cwd=root):
        env={**environment,**extra};home=root/(name+'-home');home.mkdir(mode=0o700);env['HOME']=str(home)
        log=root/(name+'.log');fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'ab',buffering=0) as output:
            process=subprocess.Popen([str(java),'-Duser.home='+str(home),*command],cwd=cwd,env=env,stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        processes.append((name,process));private_write(root/(name+'.pid'),str(process.pid).encode());return process

    def wait_for(predicate,process,message):
        deadline=time.monotonic()+60
        while time.monotonic()<deadline:
            if process.poll() is not None:raise LocalFailure(message+'; process exited, inspect its private log')
            try:
                if predicate():return
            except (OSError,ValueError,KeyError):pass
            time.sleep(.25)
        raise LocalFailure(message+'; observation expired without restarting it')

    def start_center(name):
        boot=uuid.uuid4().hex[:10]
        process=launch(name,['-Dloader.main=vip.mate.identityverification.ProtocolFixtureCenter','-Dloader.path='+str(root/'harness-classes'),'-cp',str(centerjar),'org.springframework.boot.loader.launch.PropertiesLauncher'],{
            **generated,'UC_PROTOCOL_FIXTURE_ENABLED':'local-only','UC_PROTOCOL_FIXTURE_TAG':tag,'UC_PROTOCOL_FIXTURE_ROOT':str(root),
            'UC_PROTOCOL_FIXTURE_BOOT':boot,
            'UC_PORT':'19098','SERVER_ADDRESS':'127.0.0.1','UC_DB_URL':f'jdbc:postgresql://localhost:55432/{db}',
            'UC_DB_USERNAME':'user_center','UC_DB_PASSWORD':config['UC_DB_PASSWORD'],'UC_COOKIE_SECURE':'false',
            'UC_PORTAL_REDIRECT_URI':'http://localhost:19100/login/oauth2/code/user-center','UC_SAMPLE_REDIRECT_URI':'http://localhost:19101/login/oauth2/code/user-center'})
        wait_for(lambda:(root/('ready-'+boot)).exists(),process,'Fixture center not ready')
        return process

    def stop_center(process):
        process.terminate()
        try:process.wait(timeout=20)
        except subprocess.TimeoutExpired:raise LocalFailure('Fixture center is still stopping; no replacement started') from None

    try:
        center=start_center('center')
        fixture=json.loads((root/'fixture.json').read_text());user=fixture['centerUserId']
        evidence['fixture']=fixture
        recovery=module('verify-portal-recovery');latest=json.loads((DEST.parent/'latest-portal-recovery.json').read_text());folder=ROOT/latest['backupDirectory']
        portalroot=recovery.restore(folder,json.loads((folder/'manifest.json').read_text()))
        evidence['portalCopy']=str(portalroot.relative_to(ROOT))
        h2_tool('PrepareRecoveredPortal.java',portalroot,'clear-credentials')
        h2_tool('PrepareProtocolPortal.java',portalroot,user,'1')
        source=read_env(ROOT/'.env')
        portal_environment={
            'SERVER_PORT':'19100','SERVER_ADDRESS':'127.0.0.1','SPRING_PROFILES_ACTIVE':'dev,user-center',
            'SPRING_DATASOURCE_URL':f'jdbc:h2:file:{portalroot}/database/portal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE',
            'SPRING_DATASOURCE_USERNAME':source.get('SPRING_DATASOURCE_USERNAME','sa'),'SPRING_DATASOURCE_PASSWORD':source.get('SPRING_DATASOURCE_PASSWORD',''),
            'UC_ISSUER':generated['UC_ISSUER'],'PORTAL_IDENTITY_CLIENT_SECRET':generated['UC_PORTAL_CLIENT_SECRET'],
            'PORTAL_IDENTITY_DIRECTORY_SECRET':generated['UC_PORTAL_DIRECTORY_SECRET'],'PORTAL_IDENTITY_ENCRYPTION_KEY':generated['PORTAL_IDENTITY_ENCRYPTION_KEY'],
            'PORTAL_PUBLIC_BASE_URL':'http://localhost:19100','PORTAL_COOKIE_SECURE':'false','MATECLAW_SKILL_WORKSPACE_ROOT':str(portalroot/'skills')}
        portal_environment['PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD']='1'
        browser_cache=Path(os.environ.get('PLAYWRIGHT_BROWSERS_PATH',str(Path.home()/'Library/Caches/ms-playwright'))).expanduser().resolve()
        if browser_cache.is_dir():portal_environment['PLAYWRIGHT_BROWSERS_PATH']=str(browser_cache)
        portal=launch('portal',['-jar',str(portaljar)],portal_environment,portalroot)
        browser=Browser()
        wait_for(lambda:browser.request('http://localhost:19100/api/v1/auth/config')[0]==200,portal,'Protocol portal not ready')
        replica=launch('portal-replica',['-jar',str(portaljar)],{**portal_environment,'SERVER_PORT':'19102'},portalroot)
        wait_for(lambda:browser.request('http://localhost:19102/api/v1/auth/config')[0]==200,replica,'Protocol portal replica not ready')
        evidence['portalNodes']={'ports':[19100,19102],'logicalOrigin':'http://localhost:19100','sharedDatabase':True,'sharedSessionKey':True,'productionLoadBalancerVerified':False}
        sample=launch('sample',['-jar',str(samplejar)],{'SERVER_ADDRESS':'127.0.0.1','SAMPLE_PORT':'19101',
            'UC_ISSUER':generated['UC_ISSUER'],'SAMPLE_DB_URL':f'jdbc:postgresql://localhost:55432/{sampledb}',
            'SAMPLE_DB_USERNAME':'identity_sample','SAMPLE_DB_PASSWORD':config['SAMPLE_DB_PASSWORD'],
            'SAMPLE_CLIENT_SECRET':generated['UC_SAMPLE_CLIENT_SECRET'],'SAMPLE_DIRECTORY_SECRET':generated['UC_SAMPLE_DIRECTORY_SECRET'],
            'SAMPLE_ENCRYPTION_KEY':generated['SAMPLE_ENCRYPTION_KEY'],'SAMPLE_COOKIE_SECURE':'false','SAMPLE_ALLOWED_USERS':user+'=USER'})
        wait_for(lambda:browser.request('http://localhost:19101/login')[0]==200,sample,'Protocol sample not ready')
        browser.login(19100);portalme=browser.json('http://localhost:19100/api/v1/auth/me')['data']
        require(portalme['centerUserId']==user and portalme['userId']=='1' and portalme['role']=='admin','Portal changed legacy ID or role during real callback')
        checks['portal_authorization_code_userinfo_and_legacy_session']='passed'
        browser.login(19101);sampleme=browser.json('http://localhost:19101/api/me')
        require(sampleme['centerUserId']==user and sampleme['role']=='USER','Sample did not reuse center identity with its own role')
        checks['second_application_same_center_id_own_session']='passed'
        require(browser.request('http://localhost:19100/api/v1/auth/users')[0]==200 and browser.request('http://localhost:19101/api/admin/overview')[0]==403,'Application admin role crossed the boundary')
        checks['portal_admin_does_not_become_sample_admin']='passed'
        for port,path,wrapped in ((19100,'/api/v1/identity/users',True),(19101,'/api/directory/users',False)):
            result=browser.json(f'http://localhost:{port}{path}');result=result['data'] if wrapped else result
            require(fixture['directoryPersonId'] in json.dumps(result) and user in json.dumps(result),'Application directory user projection missing')
        for port,path,wrapped in ((19100,'/api/v1/identity/organizations',True),(19101,'/api/directory/orgs',False)):
            result=browser.json(f'http://localhost:{port}{path}');result=result['data'] if wrapped else result
            require(fixture['organizationId'] in json.dumps(result),'Application organization projection missing')
        checks['both_applications_read_scoped_people_and_organizations']='passed'
        # A callback is one-use even when the browser still has a valid local session.
        callback=browser.callbacks[0]
        replay=browser.follow(callback)
        replay_query=urllib.parse.parse_qs(urllib.parse.urlsplit(replay[0]).query)
        require(replay_query.get('identityError')==['access_failed'] or replay[1]>=400,'Portal accepted a replayed authorization callback')
        checks['authorization_callback_replay_rejected']='passed'
        # Re-login after the intentional callback error before minting a real PAT.
        browser.login(19100)
        csrf=browser.json('http://localhost:19100/api/v1/auth/csrf')['data']
        pat=browser.json('http://localhost:19100/api/v1/auth/tokens',method='POST',data={'name':'Protocol acceptance fixture','scopes':'*'},headers={csrf['headerName']:csrf['token'],'Origin':'http://localhost:19100'})['data']['plaintext']
        patbrowser=Browser()
        require(patbrowser.request('http://localhost:19100/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})[0]==200,'Fresh inherited-epoch PAT was rejected')
        checks['pat_minted_from_real_portal_session']='passed'
        require(browser.json('http://localhost:19102/api/v1/auth/me')['data']==browser.json('http://localhost:19100/api/v1/auth/me')['data']
                and patbrowser.request('http://localhost:19102/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})[0]==200,'Shared session or PAT did not work on the other process')
        checks['two_portal_processes_share_original_cookie_identity_and_pat']='passed'
        pat_identities={str(port):patbrowser.json(f'http://localhost:{port}/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})['data'] for port in (19100,19102)}
        require(all(value==browser.json('http://localhost:19100/api/v1/auth/me')['data'] for value in pat_identities.values()),'PAT identity output did not match the original Cookie identity')
        evidence['patReportedCenterIds']={node:value['centerUserId'] for node,value in pat_identities.items()}
        checks['pat_identity_endpoint_reports_same_center_user_as_cookie_on_both_nodes']='passed'
        token_env={'PROTOCOL_PORTAL_ENCRYPTION_KEY':generated['PORTAL_IDENTITY_ENCRYPTION_KEY']}
        before_tokens=json.loads(h2_tool('ProtocolPortalTokens.java',portalroot,'expire-access',user,environment=token_env))
        before_count=int((root/'refresh-count').read_text())
        refresh_start=threading.Barrier(2)
        def refresh_from_node(port):
            refresh_start.wait(timeout=5)
            return browser.json(f'http://localhost:{port}/api/v1/auth/me')['data']
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            responses=list(pool.map(refresh_from_node,(19100,19102)))
        after_tokens=json.loads(h2_tool('ProtocolPortalTokens.java',portalroot,'inspect',user,environment=token_env))
        exchanges=int((root/'refresh-count').read_text())-before_count
        require(all(item['centerUserId']==user for item in responses) and exchanges==1
                and before_tokens['refreshSha256']!=after_tokens['refreshSha256'] and before_tokens['accessSha256']!=after_tokens['accessSha256'],
                'Concurrent portal processes did not serialize exactly one real refresh exchange')
        evidence['concurrentPortalRefresh']={'successfulRequests':len(responses),'refreshEndpointRequests':exchanges,'refreshTokenChanged':True,'accessTokenChanged':True,'expiryChangedInTestCopyOnly':True}
        checks['two_portal_processes_serialize_one_actual_refresh_exchange']='passed'
        csrf=browser.json('http://localhost:19100/api/v1/auth/csrf')['data']
        race_ticket=browser.json('http://localhost:19100/api/v1/identity/connection-tickets',method='POST',data={'purpose':'talk'},headers={csrf['headerName']:csrf['token'],'Origin':'http://localhost:19100'})['data']['ticket']
        ticket_start=threading.Barrier(2)
        def consume_on_node(port):
            ticket_start.wait(timeout=5)
            return WebSocket(browser,'talk',race_ticket,port=port)
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            sockets=list(pool.map(consume_on_node,(19100,19102)))
        statuses=[item.status for item in sockets]
        for item in sockets:item.close()
        require(sorted(statuses)==[101,401],'Shared ticket was consumed successfully by more than one process')
        evidence['crossNodeTicketRaceStatuses']=statuses;checks['two_portal_processes_consume_one_ticket_exactly_once']='passed'
        chats=Chats(browser,portalroot,tag,pat)
        checks['actual_chat_sse_executes_positive_read_tool_and_streams_model_chunks']='passed'
        checks['actual_get_chat_executes_positive_read_tool_and_holds_model_requests']='passed'
        checks['actual_pat_post_and_get_chat_execute_positive_read_tools_on_both_nodes']='passed'
        streams=Streams(browser,pat,tag)
        replica_streams=Streams(browser,pat,tag+'-replica',port=19102)
        checks['real_talk_desktop_and_wiki_sse_accept_authenticated_credentials']='passed'
        checks['talk_and_desktop_used_tickets_cannot_be_replayed']='passed'
        checks['ticket_purpose_origin_session_mismatch_rejected_without_consuming_valid_ticket']='passed'
        admin=CenterAdmin(base=generated['UC_ISSUER']);admin.config=generated;admin.login()
        old_portal_cookie=cookie_header(browser,'/api/v1/auth/me')
        require('PORTAL_SESSION=' in old_portal_cookie,'Original portal Cookie must be captured before revocation')
        evidence['sameOriginalCookieExplicitlyReplayedToBothNodes']=True
        started=time.monotonic();admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':False})
        # Observe idle stream closure before making any new authenticated
        # application request, so an API guard cannot trigger it for the probe.
        evidence['streamDisableDenial']=streams.revoked(started)
        evidence['replicaStreamDisableDenial']=replica_streams.revoked(started)
        evidence['chatStreamDisableDenial']=chats.revoked(started)
        checks['actual_model_generating_chat_sse_closes_on_both_nodes_after_disable']='passed'
        evidence['getChatDisableDenial']=chats.get_revoked(started)
        checks['actual_pending_get_chat_closes_on_both_nodes_after_disable']='passed'
        evidence['patChatStreamDisableDenial']=chats.pat_revoked(started)
        checks['actual_pat_chat_sse_closes_on_both_nodes_after_disable']='passed'
        evidence['patGetChatDisableDenial']=chats.pat_get_revoked(started)
        checks['actual_pat_get_chat_closes_on_both_nodes_after_disable']='passed'
        evidence['idleStreamClosureObservedBeforeApplicationApiProbes']=True
        checks['idle_talk_desktop_and_cookie_pat_sse_close_within_60s']='passed'
        streams.close();streams=None;replica_streams.close();replica_streams=None
        checks['both_portal_processes_close_their_own_idle_streams_within_60s']='passed'
        pending={'portal':lambda:browser.request('http://localhost:19100/api/v1/auth/me',headers={'Cookie':old_portal_cookie})[0],
                 'sample':lambda:browser.request('http://localhost:19101/api/me')[0],
                 'pat':lambda:patbrowser.request('http://localhost:19100/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})[0],
                 'replica-cookie':lambda:browser.request('http://localhost:19102/api/v1/auth/me',headers={'Cookie':old_portal_cookie})[0],
                 'replica-pat':lambda:patbrowser.request('http://localhost:19102/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})[0]}
        denied={}
        while pending and time.monotonic()-started<60:
            for name,probe in list(pending.items()):
                status=probe()
                if status in (401,403,302):denied[name]={'seconds':round(time.monotonic()-started,3),'status':status};del pending[name]
            if pending:time.sleep(.25)
        require(not pending,'Central disable did not reject all credentials within 60 seconds')
        evidence['disableDenial']=denied;checks['central_disable_revokes_both_sessions_and_pat_within_60s']='passed'
        checks['central_disable_rejects_cookie_and_pat_on_both_portal_processes']='passed'
        admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':True})
        require(browser.request('http://localhost:19100/api/v1/auth/me',headers={'Cookie':old_portal_cookie})[0]!=200
                and browser.request('http://localhost:19102/api/v1/auth/me',headers={'Cookie':old_portal_cookie})[0]!=200
                and browser.request('http://localhost:19101/api/me')[0]!=200
                and patbrowser.request('http://localhost:19100/api/v1/auth/me',headers={'Authorization':'Bearer '+pat})[0]!=200,'Re-enable revived stale credentials')
        checks['reenable_does_not_restore_old_credentials']='passed'
        browser.login(19100);browser.login(19101)
        require(browser.json('http://localhost:19100/api/v1/auth/me')['data']['centerUserId']==user and browser.json('http://localhost:19101/api/me')['centerUserId']==user,'Fresh login after re-enable failed')
        checks['fresh_login_after_reenable_keeps_same_center_identity']='passed'
        evidence['oldChatDelegationOutcome']=chats.release_old_tools()
        checks['old_chat_work_cannot_read_fixture_after_reenable']='passed'
        checks['old_get_chat_work_cannot_read_fixture_after_reenable']='passed'
        checks['old_pat_chat_work_cannot_read_fixture_after_reenable']='passed'
        # Reuse the same model fixture only after all earlier responses ended.
        # This second phase keeps the central identity effective throughout.
        csrf=browser.json('http://localhost:19100/api/v1/auth/csrf')['data']
        token_headers={csrf['headerName']:csrf['token'],'Origin':'http://localhost:19100'}
        def mint_pat(label):return browser.json('http://localhost:19100/api/v1/auth/tokens',method='POST',data={'name':label,'scopes':'*'},headers=token_headers)['data']
        target_pat=mint_pat('Single PAT revocation target');other_pat=mint_pat('Single PAT surviving credential')
        before_user=next(item for item in admin.call('/api/v1/admin/users') if str(item['id'])==user)
        chats.begin_single_pat_revoke(browser,target_pat['plaintext'],tag)
        target_streams={};cookie_controls={};other_pat_controls={}
        for port in (19100,19102):
            for group,requester,credential,desktop in (
                    (cookie_controls,browser,None,False),
                    (other_pat_controls,Browser(),other_pat['plaintext'],False),
                    (target_streams,Browser(),target_pat['plaintext'],True)):
                item=CredentialStreams(requester,tag+'-'+str(port),port,credential,desktop=desktop)
                credential_streams.append(item);group[str(port)]=item
        positive_until=time.monotonic()+2
        while time.monotonic()<positive_until:
            for item in credential_streams:item.require_open()
            time.sleep(.1)
        checks['pat_tickets_open_talk_desktop_and_wiki_without_cookie_on_both_nodes']='passed'
        surviving_cookie=cookie_header(browser,'/api/v1/auth/me');chats.require_cookie_work_open()
        for item in target_streams.values():item.reserve_tickets()
        revoke_started=time.monotonic()
        browser.json('http://localhost:19100/api/v1/auth/tokens/'+str(target_pat['id']),method='DELETE',headers=token_headers)
        single={'post':chats.pat_revoked(revoke_started),'get':chats.pat_get_revoked(revoke_started)}
        evidence['singlePatRevocation']=single
        chats.require_cookie_work_open()
        checks['single_pat_revoke_closes_pat_post_and_get_on_both_nodes']='passed'
        idle={'denial':{node:item.revoked(revoke_started) for node,item in target_streams.items()},
              'transport':{node:item.transport() for node,item in target_streams.items()},
              'controlsBeforeApplicationApiProbes':{'cookie':{node:item.require_open() for node,item in cookie_controls.items()},
                                                    'otherPat':{node:item.require_open() for node,item in other_pat_controls.items()}},
              'closureObservedBeforeApplicationApiProbes':True}
        single['idleStreams']=idle
        checks['single_pat_revoke_closes_idle_talk_desktop_wiki_on_both_nodes']='passed'
        checks['single_pat_revoke_preserves_cookie_and_other_pat_idle_streams']='passed'
        idle['reservedTickets']={node:item.reject_reserved_tickets() for node,item in target_streams.items()}
        idle['newTicketStatuses']={str(port):patbrowser.request(f'http://localhost:{port}/api/v1/identity/connection-tickets',method='POST',data={'purpose':'talk'},headers={'Authorization':'Bearer '+target_pat['plaintext']})[0] for port in (19100,19102)}
        require(all(status in (401,403) for status in idle['newTicketStatuses'].values()),'Revoked PAT ticket request did not return an authentication or CSRF denial')
        checks['single_pat_revoke_rejects_unused_tickets_before_expiry_and_new_ticket_requests']='passed'
        # Only one desktop registration per username/node is supported. Check
        # surviving PAT and Cookie desktop in sequence after target closure.
        idle['survivingDesktopRegistrations']={}
        for node,item in other_pat_controls.items():
            item.open_socket('desktop');item.require_open()
            idle['survivingDesktopRegistrations'][node]={'otherPat':True};item.close()
        for node,item in cookie_controls.items():
            item.open_socket('desktop');item.require_open()
            idle['survivingDesktopRegistrations'][node]['cookie']=True;item.close()
        for item in target_streams.values():item.close()
        checks['surviving_credentials_can_register_desktop_after_pat_revocation']='passed'
        single['idleStreams']=idle
        statuses={}
        for port in (19100,19102):
            endpoint=f'http://localhost:{port}/api/v1/auth/me'
            statuses[str(port)]={'cookie':browser.request(endpoint,headers={'Cookie':surviving_cookie})[0],
                    'otherPat':patbrowser.request(endpoint,headers={'Authorization':'Bearer '+other_pat['plaintext']})[0],
                    'revokedPat':patbrowser.request(endpoint,headers={'Authorization':'Bearer '+target_pat['plaintext']})[0]}
        require(all(x=={'cookie':200,'otherPat':200,'revokedPat':401} for x in statuses.values()),'Single PAT revocation affected another credential or failed to revoke the target')
        after_user=next(item for item in admin.call('/api/v1/admin/users') if str(item['id'])==user)
        require(before_user==after_user and before_user['active'] and cookie_header(browser,'/api/v1/auth/me')==surviving_cookie,'Single PAT revocation changed central identity or the original Cookie')
        single.update(apiStatuses=statuses,centerIdentityUnchanged=True,centerCredentialEpoch=before_user['credential_epoch'],originalCookiePreserved=True)
        checks['single_pat_revoke_preserves_cookie_other_pat_and_center_identity']='passed'
        replacement=mint_pat('Replacement after individual PAT revocation')
        for port in (19100,19102):
            endpoint=f'http://localhost:{port}/api/v1/auth/me'
            require(patbrowser.request(endpoint,headers={'Authorization':'Bearer '+replacement['plaintext']})[0]==200 and
                    patbrowser.request(endpoint,headers={'Authorization':'Bearer '+target_pat['plaintext']})[0]==401,'Minting another PAT restored the revoked credential')
        single['replacementDidNotRestoreOldPat']=True
        checks['replacement_pat_does_not_restore_individually_revoked_pat']='passed'
        single['tools']=chats.finish_single_pat_revoke()
        checks['single_pat_old_tools_denied_while_cookie_tools_still_read']='passed'
        evidence['singlePatRevocation']=single
        if args.with_electron:
            chats.scenario='real-electron-joint'
            electron=ElectronJoint(root,browser,user);processes.append(('electron',electron.process))
            evidence['electronJoint']=exercise_electron(electron,browser,admin,chats,tag,user,checks)
        if args.with_desktop_main:
            chats.scenario='real-desktop-main-joint'
            electron=DesktopMainProtocol(root,browser,user);processes.append(('desktop-main',electron.process))
            evidence['desktopMainJoint']=exercise_desktop_main(electron,browser,admin,chats,tag,user,checks)
        # Render real pages as a deliberately non-global-admin caller in the
        # private copy. The role is restored even if capture fails.
        demoted=False;screenshot_clients=[]
        try:
            h2_tool('ProtocolRenderRole.java',portalroot,user,'user');demoted=True
            actor=browser.json('http://localhost:19100/api/v1/auth/me')['data']
            require(actor['userId']=='1' and actor['role']=='user' and actor['centerUserId']==user,'The screenshot caller did not retain its actual identity and reduced role')
            require(browser.request('http://localhost:19100/api/v1/models/catalog')[0]==403,'The non-admin screenshot caller still had a global administration capability')
            before_sessions=json.loads(h2_tool('ProtocolRenderRole.java',portalroot,user,'count'))['sessions']
            captures={};anonymous=Browser();chats.scenario='real-screenshot'
            for model in chats.fixture.screen_paths:
                stream=ChatSse(browser,chats.chat_agent,chats.provider,model,model+'-'+tag)
                screenshot_clients.append(stream);stream.started(control=True)
                result=chats.fixture.snapshot()['screenshots'][model]
                require(result['toolAdvertised'] and result['filePath'] and not result['failed'],'The actual screenshot tool did not produce a protected image')
                path=result['filePath'];status,headers,png=browser.request('http://localhost:19100'+path,binary=True)
                require(status==200 and headers.get_content_type()=='image/png' and png[:8]==b'\x89PNG\r\n\x1a\n','Screenshot download was not an actual PNG')
                require(anonymous.request('http://localhost:19100'+path,binary=True)[0]==401,'An anonymous requester could download the screenshot')
                image_path=root/(model+'.png');private_write(image_path,png)
                captures[model]={'pagePath':chats.fixture.screen_paths[model],'generatedPath':path,'image':str(image_path.relative_to(ROOT)),
                                 'sha256':hashlib.sha256(png).hexdigest(),'bytes':len(png),'anonymousStatus':401,'pngWidth':int.from_bytes(png[16:20],'big'),'pngHeight':int.from_bytes(png[20:24],'big')}
            after_sessions=json.loads(h2_tool('ProtocolRenderRole.java',portalroot,user,'count'))['sessions']
            require(before_sessions==after_sessions,'Temporary render sessions were not removed after capture')
            evidence['realScreenshots']={'caller':actor,'captures':captures,'temporarySessionsRemoved':True,'sessionCountScope':'caller-principal','sessionsBefore':before_sessions,'sessionsAfter':after_sessions,'visualContentCheckedByScript':False}
            checks['real_non_admin_screenshot_tool_produces_pngs_and_protects_downloads']='passed'
            checks['real_screenshot_render_sessions_removed_after_capture']='passed'
        finally:
            for stream in screenshot_clients:stream.close()
            if demoted:
                h2_tool('ProtocolRenderRole.java',portalroot,user,'admin')
                require(browser.json('http://localhost:19100/api/v1/auth/me')['data']['role']=='admin','Fixture role was not restored')
        chats.close();chats=None
        csrf=browser.json('http://localhost:19100/api/v1/auth/csrf')['data']
        faultpat=browser.json('http://localhost:19100/api/v1/auth/tokens',method='POST',data={'name':'Fault acceptance fixture','scopes':'*'},headers={csrf['headerName']:csrf['token'],'Origin':'http://localhost:19100'})['data']['plaintext']
        fault_portal_cookie=cookie_header(browser,'/api/v1/auth/me')
        require('PORTAL_SESSION=' in fault_portal_cookie,'Original portal Cookie must be captured before outage')
        probes={'portal':lambda:browser.request('http://localhost:19100/api/v1/auth/me',headers={'Cookie':fault_portal_cookie})[0],
                'sample':lambda:browser.request('http://localhost:19101/api/me')[0],
                'pat':lambda:patbrowser.request('http://localhost:19100/api/v1/auth/me',headers={'Authorization':'Bearer '+faultpat})[0],
                'replica-cookie':lambda:browser.request('http://localhost:19102/api/v1/auth/me',headers={'Cookie':fault_portal_cookie})[0],
                'replica-pat':lambda:patbrowser.request('http://localhost:19102/api/v1/auth/me',headers={'Authorization':'Bearer '+faultpat})[0]}
        require(all(probe()==200 for probe in probes.values()),'Fault test must begin with three valid credentials')
        def app_cookies():return {cookie.name:cookie.value for cookie in browser.cookies if cookie.name in ('PORTAL_SESSION','IDENTITY_SAMPLE_SESSION')}
        before=app_cookies();require(len(before)==2,'Both application session cookies are required')
        policy_before=admin.call('/api/v1/admin/authentication-policy')
        started=time.monotonic();stop_center(center);pending=dict(probes);unavailable={}
        while pending and time.monotonic()-started<35:
            for name,probe in list(pending.items()):
                status=probe()
                require(status in (200,503),'Center outage destroyed a valid credential or produced an unexpected response')
                if status==503:unavailable[name]={'seconds':round(time.monotonic()-started,3),'status':status};del pending[name]
            if pending:time.sleep(.25)
        require(not pending and app_cookies()==before,'Outage did not fail closed while preserving application cookies')
        evidence['outageDenial']=unavailable
        checks['center_outage_returns_503_after_fixed_cache_without_logging_out']='passed'
        center=start_center('center-recovered')
        require(admin.call('/api/v1/admin/authentication-policy')==policy_before,'Same-configuration restart changed the authentication policy')
        require(all(probe()==200 for probe in probes.values()) and app_cookies()==before,'Recovery did not accept the original sessions and PAT')
        require(browser.json('http://localhost:19100/api/v1/auth/me')['data']['centerUserId']==user and browser.json('http://localhost:19101/api/me')['centerUserId']==user,'Recovery changed application identity')
        checks['same_database_restart_restores_original_sessions_pat_and_identity']='passed'
        checks['both_portal_processes_preserve_sessions_through_center_outage']='passed'
        # Commit revocation immediately before a second outage. The restart
        # fixture must preserve it, including when the account is already re-enabled.
        admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':False})
        admin.call('/api/v1/admin/users/'+user+'/status',method='PATCH',data={'active':True})
        stop_center(center)
        center=start_center('center-after-revocation')
        require(admin.call('/api/v1/admin/authentication-policy')==policy_before,'Restart changed policy generation instead of preserving revocation')
        started=time.monotonic();pending=dict(probes);after_restart={}
        while pending and time.monotonic()-started<60:
            for name,probe in list(pending.items()):
                status=probe()
                if status in (401,403,302):after_restart[name]={'seconds':round(time.monotonic()-started,3),'status':status};del pending[name]
            if pending:time.sleep(.25)
        require(not pending,'Restart or fixture seeding revived a revoked credential')
        evidence['revocationAfterRestartDenial']=after_restart
        checks['revocation_committed_before_outage_survives_restart_and_reenable']='passed'
        browser.login(19100);browser.login(19101)
        require(browser.json('http://localhost:19100/api/v1/auth/me')['data']['centerUserId']==user and browser.json('http://localhost:19101/api/me')['centerUserId']==user,'Fresh login after revocation and restart failed')
        checks['fresh_login_after_center_restart_and_revocation']='passed'
        # Use the real administrator HTTP session to manage a new, independent
        # service client. Existing portal/sample registrations are never rotated.
        managed_id='protocol-service-'+tag
        created=admin.call('/api/v1/admin/applications',method='POST',data={'clientId':managed_id,'name':'Protocol service fixture','kind':'SERVICE','redirectUris':[],'scopes':['directory.read']})
        issued_secret=created['clientSecret'];service_http=Browser()
        def service_grant(secret):
            basic=base64.b64encode((managed_id+':'+secret).encode()).decode()
            return service_http.request('http://localhost:19098/oauth2/token',method='POST',form={'grant_type':'client_credentials','scope':'directory.read'},headers={'Authorization':'Basic '+basic})
        def service_access(secret):
            status,headers,body=service_grant(secret);require(status==200,'Managed service client could not obtain its own grant');return json.loads(body)['access_token']
        def directory_access(token):return service_http.request('http://localhost:19098/api/v1/directory/users',headers={'Authorization':'Bearer '+token})
        access=service_access(issued_secret);status,headers,body=directory_access(access)
        require(status==200 and user not in body and fixture['directoryPersonId'] not in body,'New service client inherited directory data without a scope policy')
        admin.call('/api/v1/admin/applications/'+managed_id+'/directory-policy',method='PUT',data={'sources':['test:mdm'],'fields':['id','displayName']})
        status,headers,body=directory_access(access)
        require(status==200 and fixture['directoryPersonId'] in body and user not in body,'Managed client directory policy did not restrict sources')
        checks['admin_http_creates_client_with_empty_then_explicit_directory_scope']='passed'
        rotated=admin.call('/api/v1/admin/applications/'+managed_id+'/secret:rotate',method='POST',data={'expectedVersion':1})
        current_secret=rotated['clientSecret'];require(service_grant(issued_secret)[0]==401 and directory_access(access)[0]==401,'Rotation did not revoke old secret and grant')
        next_access=service_access(current_secret)
        checks['admin_http_rotation_revokes_old_secret_and_grant_new_secret_works']='passed'
        try:
            admin.call('/api/v1/admin/applications/'+managed_id+'/secret:rotate',method='POST',data={'expectedVersion':1})
        except LocalFailure as error:require('HTTP 409' in str(error),'Stale version returned an unexpected error')
        else:raise LocalFailure('Stale administrator version overwrote managed credentials')
        checks['admin_http_stale_version_conflict']='passed'
        admin.call('/api/v1/admin/applications/'+managed_id,method='PUT',data={'expectedVersion':2,'name':'Edited protocol service fixture','redirectUris':[],'scopes':['directory.read']})
        require(directory_access(next_access)[0]==401,'Configuration edit did not invalidate prior grants')
        admin.call('/api/v1/admin/applications/'+managed_id+'/status',method='PATCH',data={'expectedVersion':3,'enabled':False})
        require(service_grant(current_secret)[0]==401,'Disabled managed client still obtained a grant')
        admin.call('/api/v1/admin/applications/'+managed_id+'/status',method='PATCH',data={'expectedVersion':4,'enabled':True})
        require(directory_access(next_access)[0]==401 and service_access(current_secret),'Re-enable restored old grants or prevented a fresh grant')
        checks['admin_http_edit_disable_reenable_preserves_revocation']='passed'
        listing=json.dumps(admin.call('/api/v1/admin/applications'));audit=json.dumps(admin.call('/api/v1/admin/audit'))
        require(all(value not in listing+audit for value in (issued_secret,current_secret,'{bcrypt}')) and 'clientSecret' not in listing,'Client listing or audit disclosed credential material')
        require(all(action in audit for action in ('application.created','application.secret.rotated','application.disabled','application.enabled')),'Managed client actions lack audit evidence')
        checks['admin_http_client_metadata_and_audit_exclude_secrets']='passed'
        evidence['passed']=True
    except LocalFailure as error:
        evidence['failure']=str(error)
        raise
    finally:
        if electron is not None:
            try:
                electron.close()
            except LocalFailure as error:
                # A failed desktop shutdown must not prevent the enclosing test
                # services from being reaped and recorded below.
                evidence['desktopCleanupFailure']=str(error)
        if chats is not None:
            evidence['chatFixtureScenario']=chats.scenario
            evidence['chatFixtureDiagnostics']=chats.fixture.snapshot() if chats.fixture is not None else {}
            evidence['getChatDiagnostics']={node:stream.diagnostics() for node,stream in chats.get_streams.items()}
            evidence['patGetChatDiagnostics']={node:stream.diagnostics() for node,stream in chats.pat_get_streams.items()}
            chats.close()
        if streams is not None:streams.close()
        if replica_streams is not None:replica_streams.close()
        for item in credential_streams:item.close()
        cleanup={}
        for name,process in reversed(processes):
            if process.poll() is None:process.terminate()
        for name,process in reversed(processes):
            try:process.wait(timeout=60)
            except subprocess.TimeoutExpired:pass
            cleanup[name]={'pid':process.pid,'terminated':process.poll() is not None}
        evidence['cleanup']=cleanup
        evidence['passed']=evidence.get('passed',False) and all(item['terminated'] for item in cleanup.values())
        private_write(root/'evidence.json',json.dumps(evidence,ensure_ascii=False,indent=2).encode())
    require(evidence['passed'],'Owned protocol process cleanup incomplete; inspect private evidence')
    print(json.dumps({'passed':True,'checks':len(checks),'companyLoginVerified':False,'evidence':str((root/'evidence.json').relative_to(ROOT))},ensure_ascii=False))


if __name__=='__main__':
    try:main()
    except LocalFailure as error:raise SystemExit(str(error))
