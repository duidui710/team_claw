#!/usr/bin/env python3
"""Quiescent H2 + files backup, restore into new staging roots, refuse unexplained business differences."""
import base64
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
import zipfile
from configure import ROOT, DEST, read_env
from local_control import LocalFailure, private_write
from portal_control import h2_tool, probe


def execute(script,*args):
    result=subprocess.run([sys.executable,str(ROOT/'deploy/user-center'/script),*map(str,args)],capture_output=True,text=True)
    if result.returncode:raise LocalFailure(script+' failed; source deployment and backups are retained')
    return result.stdout


def digest(path):
    with path.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()


def business(root):return json.loads(h2_tool('PortalBusinessSnapshot.java',root))


def reconcile(expected,actual):
    different=[table for table in sorted(set(expected['tables'])|set(actual['tables']))
               if expected['tables'].get(table)!=actual['tables'].get(table)]
    if different:raise LocalFailure('Unexplained business differences; automatic promotion refused. Tables: '+', '.join(different))


def ready(port,process=None):
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for unused in range(90):
        if process is not None and process.poll() is not None:raise LocalFailure('Restored portal terminated; inspect its private log')
        try:
            with http.open(f'http://localhost:{port}/api/v1/auth/config',timeout=1) as response:
                if json.load(response)['data']['mode']=='user-center':return
        except (OSError,ValueError,KeyError):pass
        time.sleep(.3)
    raise LocalFailure('Portal readiness not confirmed; no automatic re-launch on observation timeout')


def preserve_files(source,destination):
    result={}
    for name in ('data','workspaces','skills'):
        base=source/name
        if base.is_symlink():raise LocalFailure('Top-level backup directory is a symlink; review its ownership first')
        if not base.exists():continue
        for path in sorted(base.rglob('*')):
            if path.is_symlink():raise LocalFailure('Filesystem backup contains a symlink; review its ownership before restoring')
            relative=path.relative_to(source);target=destination/relative
            if path.is_dir():target.mkdir(mode=0o700,parents=True,exist_ok=True)
            elif path.is_file():
                target.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
                with path.open('rb') as original,target.open('xb') as output:
                    import shutil
                    shutil.copyfileobj(original,output)
                target.chmod(0o600)
                sha=digest(target)
                if digest(path)!=sha:raise LocalFailure('A file changed during the quiescent backup')
                result[str(relative)]={'sha256':sha,'bytes':target.stat().st_size}
            else:raise LocalFailure('Unsupported filesystem node in the backup')
    return result


def restore(folder,manifest):
    target=DEST.parent/('portal-recovery-'+uuid.uuid4().hex[:10]);target.mkdir(mode=0o700)
    database=target/'database';database.mkdir(mode=0o700)
    archive=folder/manifest['database']['archive']
    if digest(archive)!=manifest['database']['sha256']:raise LocalFailure('H2 archive digest mismatch')
    with zipfile.ZipFile(archive) as contents:
        entries=[entry for entry in contents.infolist() if entry.filename.endswith('.mv.db')]
        if len(entries)!=1:raise LocalFailure('Unexpected H2 backup structure')
        with contents.open(entries[0]) as original,(database/'portal.mv.db').open('xb') as output:
            import shutil
            shutil.copyfileobj(original,output)
    (database/'portal.mv.db').chmod(0o600)
    for name,metadata in manifest['files'].items():
        relative=Path(name)
        if relative.is_absolute() or '..' in relative.parts or relative.parts[0] not in ('data','workspaces','skills'):
            raise LocalFailure('Unexpected backup file path')
        original=folder/'files'/relative
        if original.is_symlink() or digest(original)!=metadata['sha256']:raise LocalFailure('Backup file digest mismatch')
        target_file=target/relative;target_file.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
        with original.open('rb') as source,target_file.open('xb') as output:
            import shutil
            shutil.copyfileobj(source,output)
        target_file.chmod(0o600)
        if digest(target_file)!=metadata['sha256']:raise LocalFailure('Restored file digest mismatch')
    h2_tool('IsolatePortalCopy.java',target)
    return target


def launch(root,jar,config):
    source=read_env(ROOT/'.env');env={k:v for k,v in os.environ.items() if k in ('PATH','LANG','LC_ALL','TMPDIR','TZ','JAVA_HOME') or k.startswith('LC_')}
    home=root/'home';home.mkdir(mode=0o700);env['HOME']=str(home)
    env.update(SERVER_PORT='19094',SPRING_PROFILES_ACTIVE='dev,user-center',
               SPRING_DATASOURCE_URL=f'jdbc:h2:file:{root}/database/portal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE',
               SPRING_DATASOURCE_USERNAME=source.get('SPRING_DATASOURCE_USERNAME','sa'),SPRING_DATASOURCE_PASSWORD=source.get('SPRING_DATASOURCE_PASSWORD',''),
               UC_ISSUER=config['UC_ISSUER'],PORTAL_IDENTITY_CLIENT_SECRET=config['UC_PORTAL_CLIENT_SECRET'],
               PORTAL_IDENTITY_DIRECTORY_SECRET=config['UC_PORTAL_DIRECTORY_SECRET'],PORTAL_IDENTITY_ENCRYPTION_KEY=config['PORTAL_IDENTITY_ENCRYPTION_KEY'],
               PORTAL_PUBLIC_BASE_URL='http://localhost:19094',PORTAL_COOKIE_SECURE='false')
    env['MATECLAW_SKILL_WORKSPACE_ROOT']=str(root/'skills')
    java=Path(env.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    log=root/'recovery.log';fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'ab',buffering=0) as output:
        return subprocess.Popen([str(java),'-Duser.home='+str(home),'-jar',str(jar)],cwd=root,env=env,
                                stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)


def main():
    os.umask(0o077);config=read_env(DEST);source=DEST.parent/'portal'
    with socket.socket() as sock:
        try:sock.bind(('127.0.0.1',19094))
        except OSError:raise LocalFailure('Recovery port 19094 is occupied; no process will be stopped') from None
    pid=int((DEST.parent/'portal.pid').read_text())
    command=subprocess.run(['ps','-p',str(pid),'-o','args='],capture_output=True,text=True).stdout.strip()
    jar=Path(command.split(' -jar ',1)[1]) if ' -jar ' in command else Path('/')
    if jar.parent!=DEST.parent/'artifacts' or not re.fullmatch(r'mateclaw-server-[a-f0-9]{64}\.jar',jar.name):
        raise LocalFailure('Recorded source portal is not running its own immutable artifact')
    stamp=datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')
    folder=DEST.parent/'backups'/('portal-'+stamp);folder.mkdir(mode=0o700,parents=True)
    stopped=False;process=None
    fixture=source/'workspaces'/('.recovery-fixture-'+uuid.uuid4().hex+'.bin')
    fixture_bytes=b'User-center isolated recovery verification\n'+bytes(range(256))*1024
    fixture_sha=hashlib.sha256(fixture_bytes).hexdigest()
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'backupDirectory':str(folder.relative_to(ROOT)),
            'checks':{},'companyLoginVerified':False,'originalPortalModified':False,
            'liveDatabaseOverwritten':False,'promotionPerformed':False,'authenticatedCompanySessionRestored':False,
            'ownedFilesystemFixture':True}
    try:
        private_write(fixture,fixture_bytes)
        execute('stop.py','portal');stopped=True
        expected=business(source);state=probe(source)
        archive=folder/'portal.zip'
        url=f'jdbc:h2:file:{source}/database/portal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE'
        h2_tool('PortalSnapshot.java',archive,environment={'INVENTORY_DB_URL':url});archive.chmod(0o600)
        files=preserve_files(source,folder/'files')
        manifest={'format':1,'quiescent':True,'schemaVersion':state['schemaVersion'],'artifactSha256':digest(jar),
                  'database':{'archive':archive.name,'sha256':digest(archive)},'files':files,
                  'businessSnapshot':expected,'identityEncryptionKeyIncluded':False,
                  'portalKeyFingerprint':hashlib.sha256(base64.b64decode(config['PORTAL_IDENTITY_ENCRYPTION_KEY'])).hexdigest()}
        private_write(folder/'manifest.json',(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n').encode())
        execute('run.py','portal','--detach');stopped=False;ready(18089)
        reconcile(expected,business(source))
        negative=restore(folder,manifest);h2_tool('PrepareRecoveredPortal.java',negative,'change-role-fixture')
        try:reconcile(expected,business(negative))
        except LocalFailure:report['checks']['unexplained_business_role_difference_refused']='passed'
        else:raise LocalFailure('Business reconciliation failed to detect the modified staging role')
        recovered=restore(folder,manifest);reconcile(expected,business(recovered))
        report['checks']['all_noncredential_business_tables_restored']='passed'
        report['checks']['filesystem_archive_hashes_restored']='passed'
        report['recoveryDirectory']=str(recovered.relative_to(ROOT));report['businessTableCount']=len(expected['tables']);report['restoredFileCount']=len(files)
        token='mc_'+secrets.token_urlsafe(36)
        h2_tool('PrepareRecoveredPortal.java',recovered,'seed-credential-fixtures',environment={'RECOVERY_FIXTURE_PAT':token})
        h2_tool('PrepareRecoveredPortal.java',recovered,'clear-credentials')
        reconcile(expected,business(recovered))
        report['checks']['old_sessions_clients_pat_tickets_revoked']='passed'
        process=launch(recovered,jar,config);ready(19094,process)
        private_write(recovered/'recovery.pid',(str(process.pid)+'\n').encode())
        report['recoveryPid']=process.pid
        execute('check-portal.py','--base-url','http://localhost:19094','--origin','http://localhost:19094','--output',recovered/'runtime-security.json')
        http=urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            http.open(urllib.request.Request('http://localhost:19094/api/v1/auth/me',headers={'Authorization':'Bearer '+token}),timeout=4)
        except urllib.error.HTTPError as error:
            if error.code!=401:raise LocalFailure('Recovered credential fixture was not denied with HTTP 401')
        else:raise LocalFailure('Recovered old PAT was accepted')
        report['checks']['restored_old_pat_http_rejected']='passed'
        for unused in range(60):
            current=probe(recovered)
            if current['directoryConsumed']:break
            if process.poll() is not None:raise LocalFailure('Restored portal terminated during directory recovery')
            time.sleep(.3)
        else:raise LocalFailure('Restored portal did not establish a fresh scoped directory baseline')
        reconcile(expected,business(recovered));reconcile(expected,business(source))
        report['checks']['restored_process_security_and_directory_rebuild']='passed'
        report['checks']['source_business_data_unchanged']='passed'
        report['restorationVerified']=True
    finally:
        if stopped:execute('run.py','portal','--detach')
        if fixture.exists():
            if digest(fixture)==fixture_sha:fixture.unlink()
            else:print('Owned filesystem fixture changed; retained rather than overwriting unexpected data.',file=sys.stderr)
        if process is not None and process.poll() is None:
            process.send_signal(signal.SIGTERM)
            try:process.wait(timeout=30)
            except subprocess.TimeoutExpired:print('Recovery process is still shutting down; no forced kill or second process started.',file=sys.stderr)
    report['recoveryProcessStopped']=process is None or process.poll() is not None
    private_write(folder/'recovery-evidence.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    latest=DEST.parent/'latest-portal-recovery.json';latest.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');latest.chmod(0o600)
    print('Portal H2 and filesystem recovery passed; private evidence: '+str((folder/'recovery-evidence.json').relative_to(ROOT)))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as error:
        print('Portal recovery incomplete: '+str(error),file=sys.stderr);sys.exit(1)
