#!/usr/bin/env python3
"""Fresh local infrastructure and application boot, without an upstream fixture.

Retains its own database volume and private directories. Stops only processes
and the Compose project created by this run; existing deployments stay live.
This is not a real-company login, fresh-machine build or production acceptance.
"""
import datetime
import hashlib
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from configure import ROOT,DEST,generate
from artifacts import immutable_artifact
from local_control import CenterAdmin,LocalFailure,private_write


def require(value,message):
    if not value:raise LocalFailure(message)


def digest(path):
    with Path(path).open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()


class Http:
    def __init__(self):
        self.http=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPCookieProcessor(CookieJar()))
    def call(self,port,path):
        try:response=self.http.open(f'http://localhost:{port}'+path,timeout=4)
        except urllib.error.HTTPError as error:response=error
        with response:return response.status,response.read().decode(),response.headers


def main():
    import socket
    os.umask(0o077)
    for port in (55433,19104,19105,19106):
        with socket.socket() as sock:
            try:sock.bind(('127.0.0.1',port))
            except OSError:raise LocalFailure(f'Clean-install port {port} is occupied; nothing stopped') from None
    folder=DEST.parent/('clean-install-'+uuid.uuid4().hex[:10]);folder.mkdir(mode=0o700)
    project='ciic-uc-'+folder.name
    config=generate(folder/'.env',{'UC_POSTGRES_PORT':'55433','UC_PORT':'19104','SAMPLE_PORT':'19106',
        'UC_ISSUER':'http://localhost:19104','UC_DB_URL':'jdbc:postgresql://localhost:55433/user_center',
        'UC_PORTAL_REDIRECT_URI':'http://localhost:19105/login/oauth2/code/user-center',
        'UC_SAMPLE_REDIRECT_URI':'http://localhost:19106/login/oauth2/code/user-center',
        'CLEAN_PORTAL_DB_PASSWORD':secrets.token_urlsafe(36)})
    require(generate(folder/'.env')==config,'Configuration generation overwrote existing credentials or endpoints')
    compose=['docker','compose','--project-name',project,'--env-file',str(folder/'.env'),'-f',str(ROOT/'deploy/user-center/compose.yaml')]
    environment={k:v for k,v in os.environ.items() if k in ('PATH','LANG','LC_ALL','TMPDIR','TZ','JAVA_HOME','DOCKER_HOST','DOCKER_CONTEXT') or k.startswith('LC_')}
    java=Path(environment.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    artifacts={'center':immutable_artifact(ROOT/'user-center-server/target/user-center-server-1.8.0.jar','user-center-server'),
               'sample':immutable_artifact(ROOT/'identity-sample-app/target/identity-sample-app-1.8.0.jar','identity-sample-app'),
               'portal':immutable_artifact(DEST.parent/'portal-build/mateclaw-server-1.8.0.jar','mateclaw-server')}
    checks={};processes=[];compose_attempted=False;http=Http()
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'checks':checks,'composeProject':project,
        'artifacts':{k:{'path':str(v.relative_to(ROOT)),'sha256':digest(v)} for k,v in artifacts.items()},
        'freshDatabaseVolume':True,'portalBackupRestored':False,'upstreamFixture':False,
        'companyLoginVerified':False,'productionDeploymentVerified':False,'freshMachineBuildVerified':False,
        'originalPortalModified':False,'verifierSha256':digest(Path(__file__)),
        'configureSha256':digest(ROOT/'deploy/user-center/configure.py'),'composeSha256':digest(ROOT/'deploy/user-center/compose.yaml'),
        'portalProbeSha256':digest(ROOT/'deploy/user-center/tools/CleanPortalProbe.java')}
    def command(args,*,input=None,env=None,log=None):
        result=subprocess.run(args,cwd=ROOT,env={**environment,**(env or {})},input=input,text=True,capture_output=True)
        if log:private_write(folder/log,(result.stdout+'\n'+result.stderr).encode())
        if result.returncode:raise LocalFailure('Clean-install command failed; inspect its private log')
        return result.stdout
    def sql(database,role,password,query):
        return command([*compose,'exec','-T','-e','PGPASSWORD','postgres','psql','-h','127.0.0.1','-U',role,'-d',database,'-qAt','-v','ON_ERROR_STOP=1'],input=query,env={'PGPASSWORD':password}).strip()
    def launch(name,env):
        home=folder/(name+'-home');home.mkdir(mode=0o700);working=folder/name;working.mkdir(mode=0o700,exist_ok=True)
        logfile=folder/(name+'.log');fd=os.open(logfile,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'ab',buffering=0) as output:
            process=subprocess.Popen([str(java),'-Duser.home='+str(home),'-jar',str(artifacts[name])],cwd=working,
                env={**environment,**env,'HOME':str(home)},stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        processes.append((name,process));private_write(folder/(name+'.pid'),str(process.pid).encode())
        return process
    def ready(port,process):
        deadline=time.monotonic()+90
        while time.monotonic()<deadline:
            require(process.poll() is None,'Clean application terminated before readiness; inspect its private log')
            try:
                status,body,unused=http.call(port,'/actuator/health')
                if status==200 and json.loads(body).get('status')=='UP':return
            except (OSError,ValueError):pass
            time.sleep(.3)
        raise LocalFailure('Clean application readiness observation expired; it has not been restarted')
    try:
        compose_attempted=True;command([*compose,'up','-d','--wait'],log='compose-up.log')
        container=json.loads(command([*compose,'ps','--format','json']))
        if isinstance(container,list):container=container[0]
        metadata=json.loads(command(['docker','inspect',container['ID']]))[0]
        require(metadata['Config']['Labels']['com.docker.compose.project']==project,'Fresh PostgreSQL project identity mismatch')
        mounts=[v for v in metadata['Mounts'] if v['Destination']=='/var/lib/postgresql/data'];require(len(mounts)==1 and mounts[0]['Name'].startswith(project+'_'),'Fresh PostgreSQL volume not isolated')
        report['postgres']={'containerId':metadata['Id'],'imageId':metadata['Image'],'volume':mounts[0]['Name'],'hostPort':55433}
        initial={}
        for db,role,password in [('user_center','user_center',config['UC_DB_PASSWORD']),('identity_sample','identity_sample',config['SAMPLE_DB_PASSWORD'])]:
            initial[db]=int(sql(db,role,password,"SELECT count(*) FROM information_schema.tables WHERE table_schema='public';"))
        require(all(v==0 for v in initial.values()),'Fresh databases were not empty before application migrations')
        report['initialPublicTableCounts']=initial;checks['fresh_postgres_roles_databases_and_volume']='passed'
        checks['new_configuration_is_private_and_idempotent']='passed'
        center_env={k:v for k,v in config.items() if k.startswith('UC_') and not k.startswith('UC_FEISHU_') and k!='UC_DB_BOOTSTRAP_PASSWORD'}
        center=launch('center',{**center_env,'SERVER_ADDRESS':'127.0.0.1','SPRING_PROFILES_ACTIVE':'company','UC_FEISHU_ENABLED':'false'})
        ready(19104,center);admin=CenterAdmin(base=config['UC_ISSUER']);admin.config=config;admin.login()
        policy=admin.call('/api/v1/admin/authentication-policy');require(policy=={'mode':'company','upstreamConfigured':False,'configurationCurrent':True,'businessLoginEnabled':False,'generation':1},'Clean center company policy did not fail closed')
        report['companyPolicy']=policy;checks['company_unconfigured_fails_closed']='passed'
        require(http.call(19104,'/.well-known/openid-configuration')[0]==200,'Clean issuer discovery unavailable')
        checks['fresh_center_starts_without_portal']='passed'
        sample=launch('sample',{'SERVER_ADDRESS':'127.0.0.1','UC_ISSUER':config['UC_ISSUER'],'SAMPLE_PORT':'19106',
            'SAMPLE_DB_URL':'jdbc:postgresql://localhost:55433/identity_sample','SAMPLE_DB_USERNAME':'identity_sample',
            'SAMPLE_DB_PASSWORD':config['SAMPLE_DB_PASSWORD'],'SAMPLE_ENCRYPTION_KEY':config['SAMPLE_ENCRYPTION_KEY'],
            'SAMPLE_CLIENT_SECRET':config['UC_SAMPLE_CLIENT_SECRET'],'SAMPLE_DIRECTORY_SECRET':config['UC_SAMPLE_DIRECTORY_SECRET'],'SAMPLE_COOKIE_SECURE':'false'})
        ready(19106,sample);checks['fresh_second_application_starts_without_portal']='passed'
        person=admin.call('/api/v1/admin/test-directory/users',method='POST',data={'source':'test:mdm','code':folder.name,'loginName':'fresh-install-fixture','displayName':'Fresh install fixture','active':True,'deleted':False,'version':1})
        subject=str(uuid.UUID(person['id']));deadline=time.monotonic()+60
        while time.monotonic()<deadline:
            if sql('identity_sample','identity_sample',config['SAMPLE_DB_PASSWORD'],"SELECT count(*) FROM sample_directory WHERE kind='USER' AND id='"+subject+"';")=='1':break
            require(sample.poll() is None,'Clean sample terminated during directory consumption');time.sleep(.5)
        else:raise LocalFailure('Fresh sample did not consume the authorized test person')
        checks['fresh_sample_consumes_center_directory_before_portal_exists']='passed'
        portalroot=folder/'portal';(portalroot/'database').mkdir(parents=True,mode=0o700);(portalroot/'skills').mkdir(mode=0o700)
        require(not (portalroot/'database/portal.mv.db').exists(),'Clean portal database already existed')
        portal=launch('portal',{'SERVER_ADDRESS':'127.0.0.1','SERVER_PORT':'19105','SPRING_PROFILES_ACTIVE':'dev,user-center',
            'SPRING_DATASOURCE_URL':f'jdbc:h2:file:{portalroot}/database/portal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE',
            'SPRING_DATASOURCE_USERNAME':'sa','SPRING_DATASOURCE_PASSWORD':config['CLEAN_PORTAL_DB_PASSWORD'],
            'UC_ISSUER':config['UC_ISSUER'],'PORTAL_IDENTITY_CLIENT_SECRET':config['UC_PORTAL_CLIENT_SECRET'],
            'PORTAL_IDENTITY_DIRECTORY_SECRET':config['UC_PORTAL_DIRECTORY_SECRET'],'PORTAL_IDENTITY_ENCRYPTION_KEY':config['PORTAL_IDENTITY_ENCRYPTION_KEY'],
            'PORTAL_PUBLIC_BASE_URL':'http://localhost:19105','PORTAL_COOKIE_SECURE':'false','MATECLAW_SKILL_WORKSPACE_ROOT':str(portalroot/'skills'),'PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD':'1'})
        ready(19105,portal)
        command([sys.executable,str(ROOT/'deploy/user-center/check-portal.py'),'--base-url','http://localhost:19105','--origin','http://localhost:19105','--output',str(folder/'portal-security.json')],log='portal-security.log')
        checks['fresh_portal_boots_and_preserves_all_12_entry_guards']='passed'
        h2=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))[-1]
        deadline=time.monotonic()+60
        while True:
            portal_state=json.loads(command([str(java),'--class-path',str(h2),str(ROOT/'deploy/user-center/tools/CleanPortalProbe.java'),str(portalroot),subject],env={'INVENTORY_DB_PASSWORD':config['CLEAN_PORTAL_DB_PASSWORD']}))
            if portal_state['directoryConsumed'] and portal_state['expectedPersonPresent']:break
            require(portal.poll() is None and time.monotonic()<deadline,'Fresh portal did not consume the expected scoped test person')
            time.sleep(.5)
        require(portal_state['schemaVersion']==179 and portal_state['mate_user']>=1 and portal_state['mate_workspace']>=1 and portal_state['mate_workspace_member']>=1 and portal_state['mate_center_identity']==0 and portal_state['mate_center_authorized_client']==0,'Fresh portal schema/seed created unexpected identities or was incomplete')
        report['portal']=portal_state;checks['fresh_portal_schema_seed_and_no_invented_company_mapping']='passed'
        checks['fresh_portal_consumes_same_center_directory']='passed'
        for port in [19105,19106]:
            status,body,unused=http.call(port,'/oauth2/authorization/user-center');require(status==200 and '公司统一认证尚未配置' in body,'Fresh application login did not reach the explicit unconfigured company page')
        checks['both_fresh_applications_reach_company_login_boundary']='passed'
        cross=json.loads(sql('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],"SELECT json_build_object('centerToSample',has_database_privilege('user_center','identity_sample','CONNECT'),'sampleToCenter',has_database_privilege('identity_sample','user_center','CONNECT'));"))
        require(not any(cross.values()),'Fresh runtime database privileges overlap');checks['fresh_runtime_cross_database_connect_denied']='passed'
        report['schemaVersions']={db:sql(db,role,password,'SELECT version FROM flyway_schema_history WHERE success=true AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1;')
            for db,role,password in [('user_center','user_center',config['UC_DB_PASSWORD']),('identity_sample','identity_sample',config['SAMPLE_DB_PASSWORD'])]}
        require(report['schemaVersions']=={'user_center':'6','identity_sample':'2'},'Fresh database migration versions differ from the declared delivery')
        report['passed']=True
    except LocalFailure as error:
        report['failure']=str(error);raise
    finally:
        cleanup={}
        for name,process in reversed(processes):
            if process.poll() is None:process.terminate()
        for name,process in reversed(processes):
            try:process.wait(timeout=60)
            except subprocess.TimeoutExpired:pass
            cleanup[name]={'pid':process.pid,'terminated':process.poll() is not None}
        report['cleanup']=cleanup
        if compose_attempted:
            try:command([*compose,'down','--timeout','30'],log='compose-down.log');report['composeStopped']=True
            except LocalFailure:report['composeStopped']=False
        report['databaseVolumeRetained']=True
        report['passed']=report.get('passed',False) and all(v['terminated'] for v in cleanup.values()) and report.get('composeStopped',False)
        private_write(folder/'evidence.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    require(report['passed'],'Fresh-install cleanup incomplete; inspect the retained run')
    print(json.dumps({'passed':True,'checks':len(checks),'companyLoginVerified':False,'evidence':str((folder/'evidence.json').relative_to(ROOT))},ensure_ascii=False))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as error:raise SystemExit(str(error)) from None
