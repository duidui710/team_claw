"""Read-only portal deployment helpers, restricted to this private local environment."""
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import zipfile
from configure import ROOT, DEST, read_env
from local_control import LocalFailure

IDENTITY_HOTFIX_ENTRIES={
    'BOOT-INF/classes/vip/mate/exception/GlobalExceptionHandler.class',
    'BOOT-INF/classes/vip/mate/auth/controller/AuthController.class',
    'BOOT-INF/classes/vip/mate/auth/center/PortalConnectionCredentials.class',
}


def known_identity_hotfix(manifest):
    fix=manifest.get('hotfix',{})
    if fix.get('onlyOneEntryChanged') and fix.get('entry')=='BOOT-INF/classes/vip/mate/exception/GlobalExceptionHandler.class':return True
    entries=fix.get('entries')
    return (fix.get('patchFamily')=='user-center-render-identity-v2' and fix.get('onlyDeclaredEntriesChanged') is True
            and isinstance(entries,dict) and bool(entries) and set(entries)<=IDENTITY_HOTFIX_ENTRIES)


def retired_identity_candidate(sha):
    return not bool(re.fullmatch(r'[a-f0-9]{64}',sha)) or (DEST.parent/('retired-baseline-'+sha+'.json')).exists()


def h2_tool(name,*args,environment=None):
    jars=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))
    if not jars:raise LocalFailure('Resolve the portal H2 driver first')
    classpath=[str(jars[-1])]
    if name in ('PortalBusinessSnapshot.java','PortalSkillDiff.java','ProtocolPortalTokens.java'):
        # Match the portal's actual dependency versions instead of guessing the
        # newest cached Jackson release. No application classes are loaded.
        with zipfile.ZipFile(DEST.parent/'portal-build/mateclaw-server-1.8.0.jar') as artifact:
            names=artifact.namelist()
        for module in ('jackson-core','jackson-annotations','jackson-databind'):
            matches=[Path(entry).name for entry in names if entry.startswith('BOOT-INF/lib/'+module+'-') and entry.endswith('.jar')]
            if len(matches)!=1:raise LocalFailure('Resolve the portal JSON runtime before business reconciliation')
            filename=matches[0];version=filename[len(module)+1:-4]
            dependency=Path.home()/'.m2/repository/com/fasterxml/jackson/core'/module/version/filename
            if not dependency.exists():raise LocalFailure('Portal JSON runtime dependency is missing')
            classpath.append(str(dependency))
    config=read_env(ROOT/'.env');env=os.environ.copy()
    env.update(INVENTORY_DB_USERNAME=config.get('SPRING_DATASOURCE_USERNAME','sa'),
               INVENTORY_DB_PASSWORD=config.get('SPRING_DATASOURCE_PASSWORD',''))
    env.update(environment or {})
    java=Path(env.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    result=subprocess.run([str(java),'--class-path',os.pathsep.join(classpath),str(ROOT/'deploy/user-center/tools'/name),*map(str,args)],
                          env=env,text=True,capture_output=True)
    if result.returncode:raise LocalFailure('Private H2 operation failed: '+name+'; no connection data printed')
    return result.stdout


def probe(root=None):
    return json.loads(h2_tool('PortalDeploymentProbe.java',root or DEST.parent/'portal'))


def baseline():
    active=DEST.parent/'compatible-baseline-active.json'
    manifest=json.loads((active if active.exists() else DEST.parent/'compatible-baseline/manifest.json').read_text())
    if manifest.get('retired'):raise LocalFailure('Preserved compatibility binary is retired; no service has been stopped')
    jar=(ROOT/manifest['artifact']).resolve()
    digest=manifest['sha256']
    if not re.fullmatch(r'[a-f0-9]{64}',digest):raise LocalFailure('Invalid compatibility artifact digest')
    if retired_identity_candidate(digest):raise LocalFailure('Compatibility artifact is permanently retired; historical green evidence cannot restore it')
    expected=(DEST.parent/'compatible-baselines'/digest/'mateclaw-server.jar').resolve()
    if jar!=expected:raise LocalFailure('Compatibility artifact is outside its named immutable directory')
    with jar.open('rb') as stream:
        if hashlib.file_digest(stream,'sha256').hexdigest()!=digest:raise LocalFailure('Compatibility artifact digest mismatch')
    return jar,manifest
