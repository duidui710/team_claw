#!/usr/bin/env python3
"""Create an isolated, recoverable portal test database; preserve the running portal."""
import datetime
import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import zipfile
from configure import ROOT, DEST, read_env
from portal_files import copy_skills


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--destination',type=Path,help='Optional new .runtime/user-center/portal-preflight-<10 hex> test copy')
    parser.add_argument('--skip-skills',action='store_true',help='Use an empty isolated skill directory for database-only reconciliation')
    args=parser.parse_args()
    config=read_env(ROOT/'.env');url=config.get('SPRING_DATASOURCE_URL','')
    if not url.startswith('jdbc:h2:file:') or 'AUTO_SERVER=TRUE' not in url.upper():raise SystemExit('Expected the existing AUTO_SERVER H2 deployment')
    if 'IFEXISTS=' not in url.upper():url+=';IFEXISTS=TRUE'
    test=args.destination.resolve() if args.destination else DEST.parent/'portal'
    if test.parent.resolve()!=DEST.parent.resolve() or not (test.name=='portal' or re.fullmatch(r'portal-preflight-[a-f0-9]{10}',test.name)):
        raise SystemExit('Destination must be a named private portal test copy, never the original deployment')
    test.mkdir(mode=0o700,exist_ok=True);test.chmod(0o700)
    database=test/'database';database.mkdir(mode=0o700,exist_ok=True)
    target=database/'portal.mv.db'
    if target.exists():raise SystemExit('Portal test database already exists; preserve it and inspect its manifest before replacing')
    backup=test/('original-'+datetime.datetime.now().strftime('%Y%m%d-%H%M%S')+'.zip')
    java=Path(os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    jars=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))
    if not jars:raise SystemExit('Build the portal to resolve its H2 driver first')
    env=os.environ.copy();env.update(INVENTORY_DB_URL=url,INVENTORY_DB_USERNAME=config.get('SPRING_DATASOURCE_USERNAME','sa'),INVENTORY_DB_PASSWORD=config.get('SPRING_DATASOURCE_PASSWORD',''))
    result=subprocess.run([str(java),'--class-path',str(jars[-1]),str(ROOT/'deploy/user-center/tools/PortalSnapshot.java'),str(backup)],cwd=ROOT,env=env,capture_output=True,text=True)
    if result.returncode:
        log=test/'snapshot-error.log';fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
        with os.fdopen(fd,'w') as stream:stream.write(result.stderr)
        raise SystemExit('Snapshot failed; inspect the private diagnostic')
    backup.chmod(0o600)
    with zipfile.ZipFile(backup) as archive:
        entries=[entry for entry in archive.infolist() if entry.filename.endswith('.mv.db')]
        if len(entries)!=1:raise SystemExit('Unexpected H2 archive structure; retained backup for inspection')
        # Read a named archive entry, never extract untrusted paths.
        fd=os.open(target,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'wb') as stream,archive.open(entries[0]) as source:
            import shutil
            shutil.copyfileobj(source,stream)
    manifest={'createdAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'method':'H2 BACKUP TO (online consistent snapshot)',
              'backupSha256':hashlib.sha256(backup.read_bytes()).hexdigest(),'backup':str(backup.relative_to(ROOT)),
              'restoredCopy':str(target.relative_to(ROOT)),'originalPortalModified':False,'authenticationMigrationApplied':False}
    isolated=subprocess.run([str(java),'--class-path',str(jars[-1]),str(ROOT/'deploy/user-center/tools/IsolatePortalCopy.java'),str(test)],
                            cwd=ROOT,env=env,capture_output=True,text=True)
    if isolated.returncode:
        log=test/'isolation-error.log';fd=os.open(log,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
        with os.fdopen(fd,'w') as stream:stream.write(isolated.stderr)
        raise SystemExit('Test copy retained but not safe to start; inspect its private isolation diagnostic before retrying')
    manifest['testCopyIsolated']=True
    original_skills=Path(config.get('MATECLAW_SKILL_WORKSPACE_ROOT',str(Path.home()/'.mateclaw/skills')))
    if not original_skills.is_absolute():original_skills=ROOT/original_skills
    if args.skip_skills:
        (test/'skills').mkdir(mode=0o700,exist_ok=True)
        manifest['skillCopy']={'skipped':True,'reason':'database-only reconciliation does not execute copied skills'}
    else:
        manifest['skillCopy']=copy_skills(original_skills,test/'skills')
    manifest['skillsWorkspaceIsolated']=True
    (test/'snapshot-manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(manifest,ensure_ascii=False))


if __name__=='__main__':main()
