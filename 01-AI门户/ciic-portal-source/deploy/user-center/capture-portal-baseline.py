#!/usr/bin/env python3
"""Preserve the tested, currently deployed center-aware binary as a rollback candidate."""
import datetime
import hashlib
import json
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from configure import ROOT, DEST
from local_control import LocalFailure, private_write
from portal_control import probe


def digest(path):
    with path.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()


def main():
    built=DEST.parent/'portal-build/mateclaw-server-1.8.0.jar';sha=digest(built)
    pid=int((DEST.parent/'portal.pid').read_text())
    command=subprocess.run(['ps','-p',str(pid),'-o','args='],capture_output=True,text=True).stdout.strip()
    if '-jar '+str(DEST.parent/'artifacts'/('mateclaw-server-'+sha+'.jar')) not in command:
        raise LocalFailure('The built binary is not the recorded running immutable portal; nothing captured')
    subprocess.run([sys.executable,str(ROOT/'deploy/user-center/check-portal.py')],check=True,stdout=subprocess.DEVNULL)
    reports={}
    for suite,required in [('PortalIdentityIntegrationTest','generatedDownloadsCannotOutliveIdentityByUsingAnAnonymousOrLegacyTokenUrl'),
                           ('PortalWorkspaceInitializationTest','passwordlessUserAndActualWorkspaceRollbackThenConcurrentRetry')]:
        path=DEST.parent/'portal-build/surefire-reports'/('TEST-vip.mate.auth.center.'+suite+'.xml')
        tree=ET.parse(path).getroot()
        if int(tree.attrib.get('failures','0')) or int(tree.attrib.get('errors','0')) or not any(case.attrib.get('name')==required for case in tree.findall('testcase')):
            raise LocalFailure('Required identity/workspace test evidence is missing or failing')
        reports[suite]={'tests':int(tree.attrib['tests']),'xmlSha256':digest(path)}
    state=probe();folder=DEST.parent/'compatible-baselines'/sha;folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    jar=folder/'mateclaw-server.jar'
    if not jar.exists():
        with built.open('rb') as source,jar.open('xb') as output:shutil.copyfileobj(source,output)
        jar.chmod(0o400)
    if digest(jar)!=sha:raise LocalFailure('Existing preserved artifact does not match its digest')
    manifest={'createdAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'artifact':str(jar.relative_to(ROOT)),
              'sha256':sha,'portalSchemaVersion':state['schemaVersion'],'identityModeRequired':'user-center',
              'retired':False,'rollbackVerified':False,'companyLoginVerified':False,'testEvidence':reports,
              'securityHttpChecks':12,'originalLocalModeIsNotARollbackTarget':True}
    historical=folder/'manifest.json'
    if not historical.exists():private_write(historical,(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n').encode())
    active=DEST.parent/'compatible-baseline-active.json';temporary=active.with_suffix('.tmp')
    temporary.write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n');temporary.chmod(0o600);os.replace(temporary,active)
    print('Tested current binary preserved as a candidate; a different upgraded binary is required for rollback verification.')


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError,subprocess.CalledProcessError) as error:raise SystemExit(str(error)) from None
