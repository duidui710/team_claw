#!/usr/bin/env python3
"""Exercise the preserved center-aware binary on the upgraded isolated portal DB."""
import datetime
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import urllib.request

from configure import ROOT, DEST, read_env
from local_control import LocalFailure, private_write
from portal_control import baseline as selected_baseline, h2_tool


def execute(script, *args):
    result=subprocess.run([sys.executable, str(ROOT/'deploy/user-center'/script), *args],
                          cwd=ROOT, text=True, capture_output=True)
    if result.returncode:
        raise LocalFailure(f'{script} failed; inspect its private deployment logs')
    return result.stdout


def probe():
    jars=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))
    if not jars:raise LocalFailure('Resolve the portal H2 driver first')
    config=read_env(ROOT/'.env');env=os.environ.copy()
    env.update(INVENTORY_DB_USERNAME=config.get('SPRING_DATASOURCE_USERNAME','sa'),
               INVENTORY_DB_PASSWORD=config.get('SPRING_DATASOURCE_PASSWORD',''))
    java=Path(env.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    result=subprocess.run([str(java),'--class-path',str(jars[-1]),
                           str(ROOT/'deploy/user-center/tools/PortalDeploymentProbe.java'),str(DEST.parent/'portal')],
                          env=env,text=True,capture_output=True)
    if result.returncode:raise LocalFailure('Isolated portal read-only reconciliation failed')
    return json.loads(result.stdout)


def wait_ready():
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    pid=int((DEST.parent/'portal.pid').read_text())
    for unused in range(60):
        if subprocess.run(['ps','-p',str(pid)],stdout=subprocess.DEVNULL).returncode:
            raise LocalFailure('The launched portal terminated; inspect portal.log')
        try:
            with http.open('http://localhost:18089/api/v1/auth/config',timeout=1) as response:
                if json.loads(response.read())['data']['mode']=='user-center':return
        except (OSError,ValueError,KeyError):pass
        time.sleep(.5)
    raise LocalFailure('Portal readiness not confirmed; process is retained for inspection')


def security():
    execute('check-portal.py')
    return json.loads((DEST.parent/'portal-runtime-security.json').read_text())


def business():return json.loads(h2_tool('PortalBusinessSnapshot.java',DEST.parent/'portal'))


def main():
    baseline,manifest=selected_baseline()
    with (DEST.parent/'portal-build/mateclaw-server-1.8.0.jar').open('rb') as artifact:
        current_sha=hashlib.file_digest(artifact,'sha256').hexdigest()
    if current_sha==manifest['sha256']:
        raise LocalFailure('Current and baseline binaries are identical; this cannot prove a version rollback')
    pid=int((DEST.parent/'portal.pid').read_text())
    command=subprocess.run(['ps','-p',str(pid),'-o','args='],capture_output=True,text=True).stdout.strip()
    if '-jar '+str(DEST.parent/'artifacts'/('mateclaw-server-'+current_sha+'.jar')) not in command:
        raise LocalFailure('The current built artifact is not the recorded deployed portal; nothing stopped')
    before=probe()
    if before['schemaVersion']<=manifest['portalSchemaVersion'] or not before['directoryConsumed']:
        raise LocalFailure('Start a newer-schema isolated portal and confirm directory consumption before testing backward compatibility')
    current_security=security()
    before_business=business()
    phases={'upgradedCurrent':{'database':before,'security':current_security,'business':before_business}}
    switched=False
    try:
        execute('stop.py','portal')
        switched=True
        execute('run.py','portal','--detach','--compatible-baseline')
        wait_ready()
        previous=probe();old_security=security()
        previous_business=business()
        if previous['schemaVersion']!=before['schemaVersion'] or previous['businessDigest']!=before['businessDigest']:
            raise LocalFailure('Compatibility binary changed reconciled business identities or permissions')
        if previous_business['businessSha256']!=before_business['businessSha256']:
            raise LocalFailure('Compatibility binary changed noncredential business tables; no automatic database reversal attempted')
        phases['compatibleOnCurrentSchema']={'database':previous,'security':old_security,'business':previous_business}
        print('Compatibility binary started on the upgraded schema; security and business reconciliation passed.',flush=True)
    finally:
        # Only stop and restart the recorded isolated portal. Never touch the
        # original portal, upstream, database volume or another application's port.
        if switched:
            execute('stop.py','portal')
            execute('run.py','portal','--detach');wait_ready()
    after=probe();after_business=business();phases['returnedCurrent']={'database':after,'security':security(),'business':after_business}
    if after['businessDigest']!=before['businessDigest'] or not after['directoryConsumed']:
        raise LocalFailure('Returning to the current binary did not preserve business data and directory visibility')
    if after_business['businessSha256']!=before_business['businessSha256']:
        raise LocalFailure('Returning to the current binary changed noncredential business tables')
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),
            'compatibleBaselineSha256':manifest['sha256'],'phases':phases,
            'currentArtifactSha256':current_sha,'baselineSchemaVersion':manifest['portalSchemaVersion'],
            'checks':{'compatible_binary_on_upgraded_schema':'passed',
                      'legacy_authentication_stays_disabled':'passed',
                      'users_workspaces_memberships_mappings_unchanged':'passed',
                      'all_noncredential_business_tables_unchanged':'passed',
                      'returned_to_current_binary':'passed'},
            'originalPortalModified':False,'companyLoginVerified':False,
            'authenticatedSessionsAcrossRollbackVerified':False,'databaseDowngradePerformed':False}
    evidence=DEST.parent/('portal-rollback-'+datetime.datetime.now().strftime('%Y%m%d-%H%M%S')+'.json')
    private_write(evidence,(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    latest=DEST.parent/'latest-portal-rollback.json'
    temporary=latest.with_suffix('.tmp');temporary.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n');temporary.chmod(0o600);os.replace(temporary,latest)
    manifest.update(rollbackVerified=True,verifiedAgainstSchema=before['schemaVersion'],verifiedAt=report['checkedAt'])
    active=DEST.parent/'compatible-baseline-active.json';temporary=active.with_suffix('.tmp')
    temporary.write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n');temporary.chmod(0o600);os.replace(temporary,active)
    print('Compatible rollback and return verified; evidence: '+str(evidence.relative_to(ROOT)))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,KeyError,ValueError) as error:
        print('Rollback verification incomplete: '+str(error),file=sys.stderr);sys.exit(1)
