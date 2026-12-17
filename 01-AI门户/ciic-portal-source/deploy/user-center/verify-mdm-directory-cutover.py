#!/usr/bin/env python3
"""Isolated MDM -> user center -> portal projection acceptance using saved sample messages."""
import argparse, datetime, hashlib, json, os, secrets, shutil, socket, subprocess, sys, time, urllib.error, urllib.request, uuid
from pathlib import Path
from configure import ROOT, DEST, generate, read_env
from local_control import LocalFailure, private_write

PORTS=(55434,19120,18120)
ORG_SOURCE=ROOT/'.runtime/mdm-test-org-active.json'
PERSON_SOURCE=ROOT/'.runtime/mdm-test-person-aligned.json'

def require(value,message):
    if not value:raise LocalFailure(message)
def sha(path):
    with Path(path).open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def command(args,folder,*,env=None,input=None,log=None):
    result=subprocess.run(args,cwd=ROOT,env={**os.environ,**(env or {})},input=input,text=True,capture_output=True)
    if log:private_write(folder/log,(result.stdout+'\n'+result.stderr).encode())
    if result.returncode:raise LocalFailure(f'Command failed; inspect {log or "acceptance log"}')
    return result.stdout.strip()
def ready(port,process):
    deadline=time.monotonic()+120
    while time.monotonic()<deadline:
        require(process.poll() is None,f'Process on {port} exited before readiness')
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{port}/actuator/health',timeout=3) as r:
                if r.status==200 and json.load(r).get('status')=='UP':return
        except (OSError,ValueError):pass
        time.sleep(.4)
    raise LocalFailure(f'Readiness timed out on {port}')
def post(url,payload,key=None):
    headers={'Content-Type':'application/json'}
    if key:headers['X-MDM-API-Key']=key
    request=urllib.request.Request(url,data=json.dumps(payload,ensure_ascii=False).encode(),headers=headers,method='POST')
    try:
        with urllib.request.urlopen(request,timeout=15) as r:return r.status,json.load(r)
    except urllib.error.HTTPError as e:
        try:body=json.loads(e.read().decode())
        except Exception:body={}
        return e.code,body
def normalize():
    org=json.loads(ORG_SOURCE.read_text());person=json.loads(PERSON_SOURCE.read_text())
    for item in org['items']:
        data=item['zzjgzsj'];data['sys_status']={'启用':'QYZT-QY','停用':'QYZT-TY'}.get(data['sys_status'],data['sys_status'])
    for item in person['items']:
        data=item['ryzsj'];data['emp_status']={'试用':'0145100303'}.get(data['emp_status'],data['emp_status']);data['sys_delete']={'否':'00900','是':'00901'}.get(data['sys_delete'],data['sys_delete'])
    return org,person

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--existing-portal-snapshot',action='store_true',help='project into an online-consistent isolated copy of the current portal')
    args=parser.parse_args()
    os.umask(0o077)
    for port in PORTS:
        with socket.socket() as s:
            try:s.bind(('127.0.0.1',port))
            except OSError:raise LocalFailure(f'Isolated acceptance port {port} is occupied') from None
    folder=DEST.parent/('mdm-cutover-'+uuid.uuid4().hex[:10]);folder.mkdir(mode=0o700)
    existing_config=read_env(ROOT/'.env') if args.existing_portal_snapshot else {}
    portal_password=existing_config.get('SPRING_DATASOURCE_PASSWORD','') if args.existing_portal_snapshot else secrets.token_urlsafe(36)
    config=generate(folder/'.env',{'UC_POSTGRES_PORT':'55434','UC_PORT':'19120','UC_ISSUER':'http://localhost:19120','UC_DB_URL':'jdbc:postgresql://localhost:55434/user_center','UC_PORTAL_REDIRECT_URI':'http://localhost:18120/login/oauth2/code/user-center','UC_MDM_ENABLED':'true','UC_MDM_REQUIRE_VERSION':'true','CLEAN_PORTAL_DB_PASSWORD':portal_password})
    org,person=normalize();private_write(folder/'organizations.normalized.json',(json.dumps(org,ensure_ascii=False,indent=2)+'\n').encode());private_write(folder/'people.normalized.json',(json.dumps(person,ensure_ascii=False,indent=2)+'\n').encode())
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'passed':False,'checks':{},'sourceFiles':{'organizations':{'path':str(ORG_SOURCE.relative_to(ROOT)),'sha256':sha(ORG_SOURCE)},'people':{'path':str(PERSON_SOURCE.relative_to(ROOT)),'sha256':sha(PERSON_SOURCE)}},'normalization':{'orgStatus':{'启用':'QYZT-QY','停用':'QYZT-TY'},'personStatus':{'试用':'0145100303'},'deleteFlag':{'否':'00900','是':'00901'}},'processes':{},'productionData':False,'versionStrictMode':True,'existingPortalSnapshot':args.existing_portal_snapshot}
    project='ciic-'+folder.name;compose=['docker','compose','--project-name',project,'--env-file',str(folder/'.env'),'-f',str(ROOT/'deploy/user-center/compose.yaml')]
    java=Path(os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java';processes=[];compose_up=False
    try:
        command(['mvn','-B','-ntp','-pl','user-center-server,mateclaw-server','-am','-DskipTests','compile'],folder,env={'JAVA_HOME':str(java.parent.parent),'PATH':str(java.parent)+':'+os.environ['PATH']},log='compile.log')
        # dependency:build-classpath resolves reactor dependencies from the local
        # repository, so install only the two small shared libraries. This does
        # not rebuild or replace the JAR used by the existing center process.
        command(['mvn','-B','-ntp','-pl','identity-client,mateclaw-plugin-api','-am','-DskipTests','install'],folder,env={'JAVA_HOME':str(java.parent.parent),'PATH':str(java.parent)+':'+os.environ['PATH']},log='shared-libraries-install.log')
        center_cp=folder/'center.classpath';portal_cp=folder/'portal.classpath'
        command(['mvn','-q','-pl','user-center-server','dependency:build-classpath','-Dmdep.outputFile='+str(center_cp)],folder,env={'JAVA_HOME':str(java.parent.parent)},log='center-classpath.log')
        command(['mvn','-q','-pl','mateclaw-server','dependency:build-classpath','-Dmdep.outputFile='+str(portal_cp)],folder,env={'JAVA_HOME':str(java.parent.parent)},log='portal-classpath.log')
        compose_up=True;command([*compose,'up','-d','--wait'],folder,log='compose-up.log')
        def launch(name,main,classpath,env):
            work=folder/name;work.mkdir(mode=0o700,exist_ok=True);home=folder/(name+'-home');home.mkdir(mode=0o700);log=folder/(name+'.log');fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
            cp=str(ROOT/classpath/'target/classes')+':'+Path(folder/(name+'.classpath')).read_text().strip()
            with os.fdopen(fd,'ab',buffering=0) as out:p=subprocess.Popen([str(java),'-Duser.home='+str(home),'-cp',cp,main],cwd=work,env={**os.environ,**env,'HOME':str(home)},stdin=subprocess.DEVNULL,stdout=out,stderr=subprocess.STDOUT,start_new_session=True)
            processes.append((name,p));report['processes'][name]={'pid':p.pid,'log':str(log.relative_to(ROOT))};return p
        center_env={k:v for k,v in config.items() if k.startswith('UC_') and k!='UC_DB_BOOTSTRAP_PASSWORD'}
        center=launch('center','vip.mate.usercenter.UserCenterApplication',Path('user-center-server'),{**center_env,'SERVER_ADDRESS':'127.0.0.1','SPRING_PROFILES_ACTIVE':'company','UC_FEISHU_ENABLED':'false'})
        ready(19120,center);report['checks']['isolated_center_started']='passed'
        status,_=post('http://127.0.0.1:19120/api/v1/integrations/mdm/organizations',org)
        require(status==401,'MDM endpoint accepted a request without its API key');report['checks']['api_key_required']='passed'
        for label,payload,path in [('organizations',org,'organizations'),('people',person,'persons')]:
            status,body=post('http://127.0.0.1:19120/api/v1/integrations/mdm/'+path,payload,config['UC_MDM_API_KEY'])
            private_write(folder/(label+'-response.json'),(json.dumps(body,ensure_ascii=False,indent=2)+'\n').encode())
            require(status==200 and body.get('overallStatus')=='1' and len(body.get('items',[]))==5,label+' first load failed')
            report['checks'][label+'_first_load']='passed'
            status,retry=post('http://127.0.0.1:19120/api/v1/integrations/mdm/'+path,payload,config['UC_MDM_API_KEY'])
            require(status==200 and all(x.get('message')=='DUPLICATE' for x in retry.get('items',[])),label+' retry was not idempotent')
            report['checks'][label+'_idempotent_retry']='passed'
        portalroot=folder/'portal';(portalroot/'database').mkdir(parents=True,mode=0o700);(portalroot/'skills').mkdir(mode=0o700)
        if args.existing_portal_snapshot:
            preflight=DEST.parent/('portal-preflight-'+uuid.uuid4().hex[:10])
            command([sys.executable,str(ROOT/'deploy/user-center/prepare-portal-copy.py'),'--destination',str(preflight),'--skip-skills'],folder,log='portal-snapshot.log')
            shutil.copy2(preflight/'database/portal.mv.db',portalroot/'database/portal.mv.db')
            report['portalSnapshot']={'path':str(preflight.relative_to(ROOT)),'manifest':json.loads((preflight/'snapshot-manifest.json').read_text())}
        h2=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))[-1]
        def probe():return json.loads(command([str(java),'--class-path',str(h2),str(ROOT/'deploy/user-center/tools/MdmCutoverProbe.java'),str(folder)],folder,env={'INVENTORY_DB_PASSWORD':config['CLEAN_PORTAL_DB_PASSWORD']}))
        baseline=probe() if args.existing_portal_snapshot else None
        if baseline:report['portalBaseline']=baseline
        portal=launch('portal','vip.mate.MateClawApplication',Path('mateclaw-server'),{'SERVER_ADDRESS':'127.0.0.1','SERVER_PORT':'18120','SPRING_PROFILES_ACTIVE':'dev,user-center','SPRING_DATASOURCE_URL':f'jdbc:h2:file:{portalroot}/database/portal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE','SPRING_DATASOURCE_USERNAME':'sa','SPRING_DATASOURCE_PASSWORD':config['CLEAN_PORTAL_DB_PASSWORD'],'UC_ISSUER':config['UC_ISSUER'],'PORTAL_IDENTITY_CLIENT_SECRET':config['UC_PORTAL_CLIENT_SECRET'],'PORTAL_IDENTITY_DIRECTORY_SECRET':config['UC_PORTAL_DIRECTORY_SECRET'],'PORTAL_IDENTITY_ENCRYPTION_KEY':config['PORTAL_IDENTITY_ENCRYPTION_KEY'],'PORTAL_PUBLIC_BASE_URL':'http://localhost:18120','PORTAL_COOKIE_SECURE':'false','MATECLAW_SKILL_WORKSPACE_ROOT':str(portalroot/'skills'),'PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD':'1'})
        ready(18120,portal);report['checks']['isolated_portal_started']='passed'
        deadline=time.monotonic()+75
        while time.monotonic()<deadline:
            state=probe()
            if state['directoryOrganizations']==5 and state['directoryPeople']==5 and state['projectedOrganizations']==5 and state['projectedPeople']==5 and state['centerMappings']==5 and state['activeOrganizationMemberships']==5:break
            require(portal.poll() is None,'Portal exited during directory projection');time.sleep(.7)
        else:raise LocalFailure('Portal directory projection did not converge')
        report['initialPortalReconciliation']=state;require(state['duplicateUsernames']==0 and state['unmappedProjectedPeople']==0,'Initial portal reconciliation contains conflicts');report['checks']['initial_projection_and_reconciliation']='passed'
        if baseline:
            require(state['legacyUsers']==baseline['legacyUsers'] and state['legacyWorkspaces']==baseline['legacyWorkspaces'],'Existing portal users or workspaces changed during projection')
            require(state['totalUsers']==baseline['totalUsers']+5 and state['totalWorkspaces']==baseline['totalWorkspaces']+5 and state['totalMemberships']==baseline['totalMemberships']+5,'Projected totals do not reconcile with the portal baseline')
            report['checks']['existing_portal_data_preserved_and_reconciled']='passed'
        transfer=json.loads(json.dumps(person));transfer['batchId']='accept-transfer-002';moved=transfer['items'][0]['ryzsj'];moved['company']=org['items'][1]['zzjgzsj']['CODE'];moved['VERSION']=2;transfer['items']=[transfer['items'][0]]
        status,body=post('http://127.0.0.1:19120/api/v1/integrations/mdm/persons',transfer,config['UC_MDM_API_KEY']);require(status==200 and body['overallStatus']=='1','Transfer update failed')
        disabled=json.loads(json.dumps(person));disabled['batchId']='accept-disable-002';left=disabled['items'][1]['ryzsj'];left['sys_delete']='00901';left['VERSION']=2;disabled['items']=[disabled['items'][1]]
        status,body=post('http://127.0.0.1:19120/api/v1/integrations/mdm/persons',disabled,config['UC_MDM_API_KEY']);require(status==200 and body['overallStatus']=='1','Disable update failed')
        deadline=time.monotonic()+45
        while time.monotonic()<deadline:
            final=probe();people={x['username']:x for x in final['people']}
            if people.get(moved['username'],{}).get('orgCode')==moved['company'] and people.get(left['username'],{}).get('enabled') is False and final['activeOrganizationMemberships']==4:break
            time.sleep(.7)
        else:raise LocalFailure('Transfer/disable projection did not converge')
        report['finalPortalReconciliation']=final;report['checks']['transfer_revokes_old_membership_and_joins_new']='passed';report['checks']['deleted_person_is_disabled_and_removed_from_membership']='passed'
        bad=json.loads(json.dumps(person));bad['batchId']='accept-unknown-status';bad['items']=[bad['items'][2]];bad['items'][0]['ryzsj']['VERSION']=2;bad['items'][0]['ryzsj']['emp_status']='UNKNOWN'
        status,body=post('http://127.0.0.1:19120/api/v1/integrations/mdm/persons',bad,config['UC_MDM_API_KEY']);require(status==200 and body['overallStatus']=='0','Unknown status was accepted');report['checks']['unknown_status_rejected']='passed'
        # Source samples intentionally contain only five company orgs, not their parents/departments.
        report['fixtureCoverage']={'organizations':5,'people':5,'missingParentOrganizations':5,'missingDepartmentOrganizations':5,'reason':'saved sample is a partial slice; company references are complete'}
        report['passed']=True
    finally:
        for _,p in reversed(processes):
            if p.poll() is None:p.terminate()
        for name,p in reversed(processes):
            try:p.wait(timeout=45)
            except subprocess.TimeoutExpired:p.kill();p.wait(timeout=10)
            report['processes'][name]['terminated']=p.poll() is not None
        if compose_up:
            try:command([*compose,'down','--timeout','30'],folder,log='compose-down.log');report['composeStopped']=True
            except Exception:report['composeStopped']=False
        report['databaseVolumeRetained']=True;report['passed']=report.get('passed',False) and report.get('composeStopped',False) and all(x.get('terminated') for x in report['processes'].values())
        private_write(folder/'evidence.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    require(report['passed'],'Acceptance failed; inspect private evidence and logs')
    print(json.dumps({'passed':True,'checks':len(report['checks']),'evidence':str((folder/'evidence.json').relative_to(ROOT)),'fixtureCoverage':report['fixtureCoverage']},ensure_ascii=False))

if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as e:raise SystemExit(str(e)) from None
