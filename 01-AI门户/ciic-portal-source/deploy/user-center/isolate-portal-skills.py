#!/usr/bin/env python3
"""Upgrade an existing stopped test portal to its own verified skill workspace."""
import json
from pathlib import Path
import socket
import subprocess
from configure import ROOT, DEST, read_env
from local_control import LocalFailure
from portal_files import copy_skills


def main():
    pid=DEST.parent/'portal.pid'
    if pid.exists() and subprocess.run(['ps','-p',pid.read_text().strip()],stdout=subprocess.DEVNULL).returncode==0:
        raise LocalFailure('The recorded test portal is still running or shutting down; wait for termination first')
    with socket.socket() as sock:
        if sock.connect_ex(('127.0.0.1',18089))==0:raise LocalFailure('Stop the isolated test portal first; the original portal must remain running')
    root=DEST.parent/'portal';manifest_path=root/'snapshot-manifest.json'
    manifest=json.loads(manifest_path.read_text());config=read_env(ROOT/'.env')
    if manifest.get('skillsWorkspaceIsolated'):raise LocalFailure('Skill workspace is already isolated; nothing copied')
    original=Path(config.get('MATECLAW_SKILL_WORKSPACE_ROOT',str(Path.home()/'.mateclaw/skills')))
    if not original.is_absolute():original=ROOT/original
    result=copy_skills(original,root/'skills');manifest.update(skillsWorkspaceIsolated=True,skillCopy=result)
    manifest_path.write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n');manifest_path.chmod(0o600)
    print('Private skill workspace copied and verified; original files unchanged. Files: '+str(result['files']))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as error:raise SystemExit(str(error)) from None
