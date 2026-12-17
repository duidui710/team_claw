#!/usr/bin/env python3
"""Run independent HTTPS containers on new databases; no corporate-login claim."""
import datetime
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import time
import urllib.parse
import uuid
from configure import ROOT, DEST, read_env
from local_control import LocalFailure, pg, pg_json, private_write


def checked(command, *, env=None, input=None):
    result=subprocess.run(command,env=env,input=input,text=True,capture_output=True)
    if result.returncode:raise LocalFailure('Acceptance command failed: '+Path(command[0]).name+'; credentials are not printed')
    return result.stdout


def certificates(folder, password):
    env=os.environ.copy();env['UC_TLS_STORE_PASSWORD']=password
    def openssl(*args):return checked(['openssl',*map(str,args)],env=env)
    openssl('req','-x509','-newkey','rsa:3072','-nodes','-days','2','-subj','/CN=User Center Local Acceptance CA',
            '-addext','basicConstraints=critical,CA:TRUE','-addext','keyUsage=critical,keyCertSign,cRLSign',
            '-keyout',folder/'ca.key','-out',folder/'ca.crt')
    for service,domain in [('center','user-center.test'),('sample','identity-sample.test')]:
        openssl('req','-new','-newkey','rsa:3072','-nodes','-subj','/CN='+domain,
                '-keyout',folder/(service+'.key'),'-out',folder/(service+'.csr'))
        extension=folder/(service+'.ext')
        extension.write_text('basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\n'
                             'extendedKeyUsage=serverAuth\nsubjectAltName=DNS:'+domain+'\n')
        openssl('x509','-req','-in',folder/(service+'.csr'),'-CA',folder/'ca.crt','-CAkey',folder/'ca.key',
                '-CAcreateserial','-days','2','-extfile',extension,'-out',folder/(service+'.crt'))
        openssl('pkcs12','-export','-name','server','-inkey',folder/(service+'.key'),'-in',folder/(service+'.crt'),
                '-certfile',folder/'ca.crt','-out',folder/(service+'.p12'),'-passout','env:UC_TLS_STORE_PASSWORD')
        # Parent directory is 0700. Only this individual read-only file is
        # mounted, allowing the container's unrelated UID 10001 to read it.
        (folder/(service+'.p12')).chmod(0o444)
    java=Path(os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/keytool'
    # Public certificates only; changeit protects integrity, not secret key material.
    checked([str(java),'-importcert','-noprompt','-alias','acceptance-ca','-file',str(folder/'ca.crt'),
             '-keystore',str(folder/'truststore.jks'),'-storetype','JKS','-storepass','changeit'])
    (folder/'truststore.jks').chmod(0o444)


class Https:
    def __init__(self,folder):
        self.folder=folder;self.cookies=folder/'cookies';self.cookies.touch(mode=0o600)
    def call(self,service,path,method='GET',data=None,form=None,headers=None,trust=True):
        domain,port=('user-center.test',19096) if service=='center' else ('identity-sample.test',19097)
        command=['curl','--silent','--show-error','--noproxy','*','--max-time','5',
                 '--resolve',f'{domain}:{port}:127.0.0.1','--request',method,
                 '--cookie',str(self.cookies),'--cookie-jar',str(self.cookies),
                 '--write-out','\n%{http_code}',f'https://{domain}:{port}'+path]
        if trust:command+=['--cacert',str(self.folder/'ca.crt')]
        body=None
        if data is not None:
            body=json.dumps(data);command+=['--header','Content-Type: application/json','--data-binary','@-']
        if form is not None:
            body=urllib.parse.urlencode(form);command+=['--header','Content-Type: application/x-www-form-urlencoded','--data-binary','@-']
        for key,value in (headers or {}).items():command+=['--header',key+': '+value]
        result=subprocess.run(command,input=body,text=True,capture_output=True)
        if not trust:return result.returncode
        if result.returncode:raise LocalFailure('HTTPS request failed with certificate verification enabled')
        raw,status=result.stdout.rsplit('\n',1)
        return int(status),raw
    def ready(self,service,container):
        for unused in range(90):
            if checked(['docker','inspect','--format','{{.State.Running}}',container]).strip()!='true':
                raise LocalFailure('Acceptance container terminated; it has not been mistaken for a readiness timeout')
            try:
                status,body=self.call(service,'/actuator/health')
                if status==200 and json.loads(body).get('status')=='UP':return
            except (LocalFailure,ValueError):pass
            time.sleep(.3)
        raise LocalFailure('Container readiness not confirmed; inspect the private acceptance logs')


def launch(name,alias,port,image,environment,folder,tls_service,network):
    env=os.environ.copy();env.update(environment)
    command=['docker','run','--detach','--name',name,'--label','ciic.acceptance='+folder.name,
             '--network',network,'--network-alias',alias,'--publish',f'127.0.0.1:{port}:{port}',
             '--read-only','--tmpfs','/tmp:rw,nosuid,size=64m','--cap-drop','ALL',
             '--security-opt','no-new-privileges','--memory','768m','--pids-limit','256',
             '--mount',f'type=bind,source={folder/(tls_service+".p12")},target=/run/tls/server.p12,readonly',
             '--mount',f'type=bind,source={folder/"truststore.jks"},target=/run/tls/truststore.jks,readonly']
    for key in environment:command+=['--env',key]
    checked(command+[image],env=env)


def main():
    os.umask(0o077)
    config=read_env(DEST)
    if config['UC_DB_URL']!='jdbc:postgresql://localhost:55432/user_center':
        raise LocalFailure('Image acceptance is restricted to the named local database deployment')
    for port in (19096,19097):
        with socket.socket() as sock:
            try:sock.bind(('127.0.0.1',port))
            except OSError:raise LocalFailure(f'Port {port} is occupied; no existing service will be stopped') from None
    images=json.loads((DEST.parent/'image-build.json').read_text())['images']
    run='image-'+uuid.uuid4().hex[:10];folder=DEST.parent/run;folder.mkdir(mode=0o700)
    password=secrets.token_urlsafe(32);certificates(folder,password);https=Https(folder)
    database_center='uc_'+run.replace('-','_');database_sample='sample_'+run.replace('-','_')
    for database,role in [(database_center,'user_center'),(database_sample,'identity_sample')]:
        pg('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],
           f'CREATE DATABASE {database} OWNER {role};REVOKE CONNECT ON DATABASE {database} FROM PUBLIC;GRANT CONNECT ON DATABASE {database} TO {role};')
    names=[];portal_stopped=False
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'checks':{},
            'databases':[database_center,database_sample],'images':images,'localCertificatesOnly':True,
            'companyLoginVerified':False,'originalPortalModified':False,'productionDeploymentVerified':False}
    try:
        network='ciic-user-center_default'
        ssl={'SERVER_SSL_ENABLED':'true','SERVER_SSL_KEY_STORE':'file:/run/tls/server.p12',
             'SERVER_SSL_KEY_STORE_TYPE':'PKCS12','SERVER_SSL_KEY_STORE_PASSWORD':password,
             'JAVA_TOOL_OPTIONS':'-Djavax.net.ssl.trustStore=/run/tls/truststore.jks -Djavax.net.ssl.trustStorePassword=changeit'}
        center_env={k:v for k,v in config.items() if k.startswith('UC_') and not k.startswith('UC_FEISHU_') and k!='UC_DB_BOOTSTRAP_PASSWORD'}
        center_env.update(ssl,SPRING_PROFILES_ACTIVE='company',UC_FEISHU_ENABLED='false',UC_COOKIE_SECURE='true',UC_PORT='19096',
                          UC_ISSUER='https://user-center.test:19096',UC_DB_URL='jdbc:postgresql://postgres:5432/'+database_center,
                          UC_DB_USERNAME='user_center',UC_SAMPLE_REDIRECT_URI='https://identity-sample.test:19097/login/oauth2/code/user-center')
        center_name='ciic-uc-'+run;names.append(center_name)
        launch(center_name,'user-center.test',19096,images['user-center-server']['id'],center_env,folder,'center',network)
        https.ready('center',center_name)
        status,raw=https.call('center','/.well-known/openid-configuration')
        if status!=200 or json.loads(raw)['issuer']!='https://user-center.test:19096':raise LocalFailure('HTTPS issuer metadata mismatch')
        if https.call('center','/actuator/health',trust=False)!=60:raise LocalFailure('Untrusted local CA was not rejected')
        status,page=https.call('center','/login')
        if status!=200 or '公司统一认证尚未配置' not in page or 'href="/login/upstream/feishu"' in page:
            raise LocalFailure('Company-only login boundary is not enforced in the image')
        csrf=re.search(r'name="_csrf" value="([^"]+)"',page)
        if not csrf:raise LocalFailure('Administrator CSRF token missing')
        status,raw=https.call('center','/center/session',method='POST',form={'_csrf':csrf.group(1),'username':config['UC_ADMIN_USERNAME'],'password':config['UC_ADMIN_PASSWORD']})
        if status!=302:raise LocalFailure('HTTPS administrator login was rejected')
        status,raw=https.call('center','/');home=json.loads(raw)
        if status!=200 or home.get('identity')!=config['UC_ADMIN_USERNAME']:raise LocalFailure('HTTPS administrator identity mismatch')
        headers={home['csrfHeader']:home['csrfToken']}
        status,raw=https.call('center','/api/v1/admin/authentication-policy');policy=json.loads(raw)
        if status!=200 or policy.get('mode')!='company' or policy.get('businessLoginEnabled') is not False or policy.get('upstreamConfigured') is not False or not policy.get('configurationCurrent'):
            raise LocalFailure('HTTPS company authentication policy does not match the unconfigured acceptance environment')
        status,raw=https.call('center','/userinfo')
        if status!=401:raise LocalFailure('Anonymous UserInfo was not rejected')
        report['checks']['company_authentication_policy_generation']='passed'
        report['checks']['userinfo_requires_access_bearer']='passed'
        fixture={'source':'test:mdm','code':run,'loginName':'container-fixture','displayName':'Container fixture',
                 'active':True,'deleted':False,'version':1}
        status,raw=https.call('center','/api/v1/admin/test-directory/users',method='POST',data=fixture,headers=headers)
        if status!=200:raise LocalFailure('Test directory fixture was rejected')
        subject=str(uuid.UUID(json.loads(raw)['id']))
        sample_env={**ssl,'UC_ISSUER':'https://user-center.test:19096','SAMPLE_PORT':'19097',
                    'SAMPLE_DB_URL':'jdbc:postgresql://postgres:5432/'+database_sample,'SAMPLE_DB_USERNAME':'identity_sample',
                    'SAMPLE_DB_PASSWORD':config['SAMPLE_DB_PASSWORD'],'SAMPLE_ENCRYPTION_KEY':config['SAMPLE_ENCRYPTION_KEY'],
                    'SAMPLE_CLIENT_SECRET':config['UC_SAMPLE_CLIENT_SECRET'],'SAMPLE_DIRECTORY_SECRET':config['UC_SAMPLE_DIRECTORY_SECRET'],
                    'SAMPLE_COOKIE_SECURE':'true'}
        sample_name='ciic-sample-'+run;names.append(sample_name)
        launch(sample_name,'identity-sample.test',19097,images['identity-sample-app']['id'],sample_env,folder,'sample',network)
        https.ready('sample',sample_name)
        def consumed(version):
            for unused in range(90):
                state=pg_json(database_sample,'identity_sample',config['SAMPLE_DB_PASSWORD'],
                    "SELECT json_build_object('cursor',(SELECT cursor FROM sample_sync_state WHERE id=1),'error',(SELECT last_error FROM sample_sync_state WHERE id=1),'version',(SELECT version FROM sample_directory WHERE kind='USER' AND id='"+subject+"'));")
                if state['cursor'] and state['error'] is None and state['version']==version:return
                time.sleep(.3)
            raise LocalFailure('Independent sample did not consume the expected directory version over verified HTTPS')
        consumed(1)
        report['checks'].update({'both_independent_images_boot_without_root':'passed','private_databases_migrate_from_empty':'passed',
                                'verified_https_between_containers':'passed','untrusted_ca_rejected':'passed',
                                'company_only_login_boundary':'passed','sample_consumes_scoped_directory':'passed'})
        print('Independent HTTPS images and directory consumption passed.',flush=True)
        # Exercise the isolated portal's absence. The original portal at 18088
        # is neither stopped nor used by these new center/sample databases.
        checked([sys.executable,str(ROOT/'deploy/user-center/stop.py'),'portal']);portal_stopped=True
        with socket.socket() as sock:
            if sock.connect_ex(('127.0.0.1',18089))==0:raise LocalFailure('Isolated portal is still accepting connections')
        fixture.update(version=2,displayName='Updated while isolated portal is offline')
        status,raw=https.call('center','/api/v1/admin/test-directory/users',method='POST',data=fixture,headers=headers)
        if status!=200:raise LocalFailure('Directory update with isolated portal offline was rejected')
        consumed(2);report['checks']['directory_update_with_isolated_portal_offline']='passed'
        privileges=pg_json('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],
             f"SELECT json_build_object('centerToSample',has_database_privilege('user_center','{database_sample}','CONNECT'),'sampleToCenter',has_database_privilege('identity_sample','{database_center}','CONNECT'));")
        if any(privileges.values()):raise LocalFailure('Container database runtime privileges overlap')
        report['checks']['runtime_cross_database_access_denied']='passed'
        report['containers']={}
        for name in names:
            metadata=json.loads(checked(['docker','inspect',name]))[0]
            if metadata['Config']['User']!='10001:10001' or not metadata['HostConfig']['ReadonlyRootfs']:
                raise LocalFailure('Container isolation configuration did not apply')
            report['containers'][name]={'imageId':metadata['Image'],'user':metadata['Config']['User'],
                                       'readOnlyRootFilesystem':True,'networkMode':metadata['HostConfig']['NetworkMode']}
        report['verified']=True
    finally:
        if portal_stopped:
            checked([sys.executable,str(ROOT/'deploy/user-center/run.py'),'portal','--detach'])
        for name in reversed(names):
            result=subprocess.run(['docker','logs',name],text=True,capture_output=True)
            private_write(folder/(name+'.log'),(result.stdout+result.stderr).encode())
            subprocess.run(['docker','stop','--time','20',name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            subprocess.run(['docker','rm',name],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    private_write(folder/'evidence.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    latest=DEST.parent/'latest-image-evidence.json';latest.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');latest.chmod(0o600)
    print('HTTPS container acceptance passed; evidence: '+str((folder/'evidence.json').relative_to(ROOT)))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as error:
        print('Image acceptance incomplete: '+str(error),file=sys.stderr);sys.exit(1)
