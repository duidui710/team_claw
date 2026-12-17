#!/usr/bin/env python3
"""Restore archives into new local DBs and replay later revocation state; never overwrite a live DB."""
import base64
import copy
import datetime
import hashlib
import json
import os
from pathlib import Path
import signal
import socket
import subprocess
import time
import urllib.request
import uuid
from http.cookiejar import CookieJar
from backup import create_backup
from artifacts import immutable_artifact
from configure import ROOT, DEST, read_env
from local_control import CenterAdmin, LocalFailure, pg, pg_json, private_write


def free_port(port):
    with socket.socket() as sock:
        try:sock.bind(('127.0.0.1',port))
        except OSError:raise LocalFailure(f'Acceptance port {port} is occupied; no existing process will be stopped') from None


def launch(module,environment,working,log):
    java=Path(os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    jar=ROOT/module/'target'/f'{module}-1.8.0.jar'
    if not jar.exists():raise LocalFailure('Build center and sample executable artifacts before recovery verification')
    jar=immutable_artifact(jar,module)
    inherited={k:v for k,v in os.environ.items() if k in ('PATH','HOME','LANG','LC_ALL','TMPDIR','TZ','JAVA_HOME') or k.startswith('LC_')}
    inherited.update(environment)
    fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'ab',buffering=0) as output:
        return subprocess.Popen([str(java),'-jar',str(jar)],cwd=working,env=inherited,stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)


def health(port,process):
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for unused in range(100):
        if process.poll() is not None:raise LocalFailure('Isolated recovery service stopped; inspect its private log')
        try:
            with http.open(f'http://localhost:{port}/actuator/health',timeout=1) as response:
                if json.load(response).get('status')=='UP':return
        except (OSError,ValueError):pass
        time.sleep(.2)
    raise LocalFailure('Isolated recovery service did not become ready')


def restore(archive,database,role,password,config):
    pg('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],f'CREATE DATABASE {database} OWNER {role};\nREVOKE CONNECT ON DATABASE {database} FROM PUBLIC;\nGRANT CONNECT ON DATABASE {database} TO {role};\n')
    environment=os.environ.copy();environment['PGPASSWORD']=password
    with archive.open('rb') as source:
        result=subprocess.run(['docker','exec','-i','-e','PGPASSWORD','ciic-user-center-postgres-1','pg_restore','-h','127.0.0.1','-U',role,'-d',database,'--no-owner','--no-acl','--exit-on-error'],stdin=source,env=environment,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    if result.returncode:raise LocalFailure('Restore into the new isolated database failed; no live database was overwritten')


def main():
    config=read_env(DEST)
    if config['UC_DB_URL'] not in ('jdbc:postgresql://localhost:55432/user_center','jdbc:postgresql://127.0.0.1:55432/user_center'):
        raise LocalFailure('Recovery acceptance is restricted to the named local deployment')
    free_port(19092);free_port(19093)
    admin=CenterAdmin();admin.login();public=admin.call('/oauth2/jwks')
    fixture=admin.call('/api/v1/admin/test-directory/users',method='POST',data={
        'source':'test:mdm','code':'recovery-'+uuid.uuid4().hex,'loginName':'local-recovery-fixture',
        'displayName':'本地恢复验证人员','email':None,'companyCode':None,'departmentCode':None,'active':True,'deleted':False,'version':1})
    subject=str(uuid.UUID(fixture['id']))
    directory,manifest=create_backup();prefix='restore_'+uuid.uuid4().hex[:10]
    center_db='uc_'+prefix;sample_db='sample_'+prefix
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'backupDirectory':str(directory.relative_to(ROOT)),
            'restoreDatabases':[center_db,sample_db],'checks':{},'companyLoginVerified':False,
            'originalPortalModified':False,'liveDatabasesOverwritten':False,'promotionPerformed':False}
    processes=[]
    try:
        for database,role,password,key in [(center_db,'user_center',config['UC_DB_PASSWORD'],'user_center'),(sample_db,'identity_sample',config['SAMPLE_DB_PASSWORD'],'identity_sample')]:
            archive=directory/manifest['databases'][key]['archive']
            with archive.open('rb') as stream:actual=hashlib.file_digest(stream,'sha256').hexdigest()
            if actual!=manifest['databases'][key]['sha256']:raise LocalFailure('Backup archive digest mismatch')
            restore(archive,database,role,password,config)
        report['checks']['both_consistent_archives_restore']='passed'
        for key in manifest['requiredKeyFingerprints']:
            if hashlib.sha256(base64.b64decode(config[key])).hexdigest()!=manifest['requiredKeyFingerprints'][key]:raise LocalFailure('The original encryption key is required for recovery')
        before=pg_json(center_db,'user_center',config['UC_DB_PASSWORD'],f"SELECT json_build_object('head',(SELECT value FROM uc_change_clock WHERE id=1),'epoch',credential_epoch,'active',active) FROM uc_user WHERE id='{subject}';")
        admin.call('/api/v1/admin/users/'+subject+'/status',method='PATCH',data={'active':False})
        latest=admin.call('/api/v1/admin/users/'+subject+'/status',method='PATCH',data={'active':True})
        if int(latest['credentialEpoch'])<=int(before['epoch']):raise LocalFailure('Recovery fixture did not create a later credential revocation')
        sql=f"""BEGIN ISOLATION LEVEL REPEATABLE READ;
SELECT json_build_object(
'head',(SELECT value FROM uc_change_clock WHERE id=1),
'changes',(SELECT COALESCE(json_agg(row_to_json(c) ORDER BY cursor),'[]'::json) FROM uc_change c WHERE cursor>{int(before['head'])}),
'state',(SELECT row_to_json(u) FROM (SELECT id,active,deleted,locked,state_version,credential_epoch FROM uc_user WHERE id='{subject}') u));
COMMIT;
"""
        journal=pg_json('user_center','user_center',config['UC_DB_PASSWORD'],sql)
        for event in journal['changes']:
            if event['entity_id']!=subject or event['entity_type']!='USER' or event['change_type'] not in ('ENABLED','DISABLED'):
                raise LocalFailure('Unexplained business changes followed the snapshot; automatic replay/promotion refused')
        if not journal['changes']:raise LocalFailure('Later revocation journal is missing')
        private_write(directory/'revocation-journal.json',(json.dumps(journal,ensure_ascii=False,indent=2)+'\n').encode())
        # Quote a JSON literal, then cast into typed fields. No connection/password data enters SQL or argv.
        payload=json.dumps(journal,separators=(',',':')).replace("'","''")
        replay=f"""BEGIN;
SELECT id FROM uc_change_clock WHERE id=1 FOR UPDATE;
WITH s AS (SELECT ('{payload}'::jsonb)->'state' AS value)
UPDATE uc_user u SET active=(s.value->>'active')::boolean,deleted=(s.value->>'deleted')::boolean,
locked=(s.value->>'locked')::boolean,state_version=(s.value->>'state_version')::bigint,
credential_epoch=GREATEST(u.credential_epoch,(s.value->>'credential_epoch')::bigint),updated_at=CURRENT_TIMESTAMP
FROM s WHERE u.id=s.value->>'id' AND u.state_version<=(s.value->>'state_version')::bigint;
INSERT INTO uc_change(cursor,event_id,entity_type,entity_id,entity_version,source_system,change_type,created_at)
SELECT (e->>'cursor')::bigint,e->>'event_id',e->>'entity_type',e->>'entity_id',(e->>'entity_version')::bigint,
e->>'source_system',e->>'change_type',(e->>'created_at')::timestamptz FROM jsonb_array_elements(('{payload}'::jsonb)->'changes') e
ON CONFLICT(cursor) DO NOTHING;
UPDATE uc_change_clock SET value=GREATEST(value,{int(journal['head'])}) WHERE id=1;
COMMIT;
"""
        pg(center_db,'user_center',config['UC_DB_PASSWORD'],replay)
        recovered=pg_json(center_db,'user_center',config['UC_DB_PASSWORD'],f"SELECT json_build_object('epoch',credential_epoch,'active',active,'version',state_version) FROM uc_user WHERE id='{subject}';")
        if recovered['epoch']!=latest['credentialEpoch'] or not recovered['active']:raise LocalFailure('The restored state lost the latest revocation epoch')
        report['checks']['latest_disable_reenable_epoch_replayed']='passed'
        report['revocationEpochs']={'backup':before['epoch'],'latest':latest['credentialEpoch'],'recovered':recovered['epoch']}
        center_env={k:v for k,v in config.items() if k.startswith('UC_') and not k.startswith('UC_FEISHU_') and k!='UC_DB_BOOTSTRAP_PASSWORD'}
        center_env.update(UC_DB_URL='jdbc:postgresql://localhost:55432/'+center_db,UC_DB_USERNAME='user_center',UC_PORT='19092',UC_ISSUER='http://localhost:19092',UC_FEISHU_ENABLED='false',SPRING_PROFILES_ACTIVE='company',UC_SAMPLE_REDIRECT_URI='http://localhost:19093/login/oauth2/code/user-center')
        center=launch('user-center-server',center_env,directory,directory/'center-restore.log');processes.append(center);health(19092,center)
        restored_cookies=CookieJar()
        for cookie in admin.cookies:restored_cookies.set_cookie(copy.copy(cookie))
        restored=CenterAdmin('http://localhost:19092',cookies=restored_cookies)
        restored.accept_home(restored.call('/'))
        report['checks']['encrypted_center_admin_session_survives_restore']='passed'
        if {key['kid'] for key in restored.call('/oauth2/jwks')['keys']}!={key['kid'] for key in public['keys']}:raise LocalFailure('Signing identity changed after restore')
        report['checks']['encrypted_signing_key_retained']='passed'
        sample_env={'UC_ISSUER':'http://localhost:19092','SAMPLE_PORT':'19093','SAMPLE_DB_URL':'jdbc:postgresql://localhost:55432/'+sample_db,
                    'SAMPLE_DB_USERNAME':'identity_sample','SAMPLE_DB_PASSWORD':config['SAMPLE_DB_PASSWORD'],'SAMPLE_ENCRYPTION_KEY':config['SAMPLE_ENCRYPTION_KEY'],
                    'SAMPLE_CLIENT_SECRET':config['UC_SAMPLE_CLIENT_SECRET'],'SAMPLE_DIRECTORY_SECRET':config['UC_SAMPLE_DIRECTORY_SECRET'],'SAMPLE_COOKIE_SECURE':'false'}
        sample=launch('identity-sample-app',sample_env,directory,directory/'sample-restore.log');processes.append(sample);health(19093,sample)
        for unused in range(40):
            consumed=pg_json(sample_db,'identity_sample',config['SAMPLE_DB_PASSWORD'],"SELECT json_build_object('cursor',cursor,'error',last_error) FROM sample_sync_state WHERE id=1;")
            if consumed['cursor'] and consumed['error'] is None and int(consumed['cursor'].split(':')[1])>=int(journal['head']):break
            time.sleep(.2)
        else:raise LocalFailure('Restored sample did not resume scoped directory consumption')
        report['checks']['independent_sample_resumes_directory_consumption']='passed'
        # Cross-database runtime privileges remain isolated after restoration.
        privileges=pg_json('postgres','uc_bootstrap',config['UC_DB_BOOTSTRAP_PASSWORD'],f"SELECT json_build_object('sampleCanReadCenter',has_database_privilege('identity_sample','{center_db}','CONNECT'),'centerCanReadSample',has_database_privilege('user_center','{sample_db}','CONNECT'));")
        if any(privileges.values()):raise LocalFailure('Restored runtime database access is not isolated')
        report['checks']['restored_database_connection_isolation']='passed'
        report['restorationVerified']=True
        private_write(directory/'recovery-evidence.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
        (DEST.parent/'latest-recovery-evidence.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
        print(json.dumps(report,ensure_ascii=False))
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.send_signal(signal.SIGTERM)
                try:process.wait(timeout=8)
                except subprocess.TimeoutExpired:pass


if __name__=='__main__':
    try:main()
    except LocalFailure as error:raise SystemExit(str(error)) from None
