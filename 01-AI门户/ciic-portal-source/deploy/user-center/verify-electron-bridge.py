#!/usr/bin/env python3
"""Run actual desktop bridge modules in an isolated Electron process and local peer."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import uuid
from configure import ROOT,DEST
from local_control import LocalFailure,private_write


def main():
    os.umask(0o077)
    desktop=ROOT/'mateclaw-desktop';package=(desktop/'node_modules/electron').resolve()
    if not (package/'path.txt').exists():raise LocalFailure('Install the repository-pinned Electron runtime first')
    binary=package/'dist'/(package/'path.txt').read_text().strip()
    if not binary.exists():raise LocalFailure('The pinned Electron executable is missing')
    builders=list((desktop/'node_modules/.pnpm').glob('esbuild@*/node_modules/esbuild/lib/main.js'))
    if len(builders)!=1:raise LocalFailure('Resolve the desktop esbuild dependency unambiguously first')
    folder=DEST.parent/('electron-bridge-'+uuid.uuid4().hex[:10]);folder.mkdir(mode=0o700)
    for name in ['allowed','denied','profile','home']:(folder/name).mkdir(mode=0o700)
    private_write(folder/'allowed/proof.txt',('private-electron-fixture-'+secrets.token_hex(20)+'\n').encode())
    private_write(folder/'denied/proof.txt',b'private denied fixture\n')
    source=ROOT/'deploy/user-center/tools/ElectronBridgeAcceptance.ts';bundle=folder/'bridge-acceptance.cjs'
    script="require(process.argv[1]).buildSync({entryPoints:[process.argv[2]],outfile:process.argv[3],bundle:true,platform:'node',format:'cjs',external:['electron'],nodePaths:[process.argv[4]],target:'node22'})"
    build=subprocess.run(['node','-e',script,str(builders[0]),str(source),str(bundle),str(desktop/'node_modules')],cwd=ROOT,text=True,capture_output=True)
    private_write(folder/'build.log',(build.stdout+'\n'+build.stderr).encode())
    if build.returncode:raise LocalFailure('Desktop acceptance bundle failed; inspect its private build log')
    environment={k:v for k,v in os.environ.items() if k in ('PATH','TMPDIR','LANG','LC_ALL','TZ','DISPLAY','XAUTHORITY') or k.startswith('LC_')}
    environment.update(HOME=str(folder/'home'),BRIDGE_ACCEPTANCE_ROOT=str(folder))
    with (folder/'electron.log').open('wb') as output:
        process=subprocess.Popen([str(binary),str(bundle)],cwd=folder,env=environment,stdin=subprocess.DEVNULL,stdout=output,stderr=subprocess.STDOUT,start_new_session=True)
        private_write(folder/'electron.pid',str(process.pid).encode())
        try:process.wait(timeout=45)
        except subprocess.TimeoutExpired:
            process.terminate()
            try:process.wait(timeout=15)
            except subprocess.TimeoutExpired:raise LocalFailure('Owned Electron process is still stopping; do not restart it') from None
            raise LocalFailure('Electron acceptance timed out and was terminated; inspect its private log') from None
    evidence=folder/'evidence.json'
    if not evidence.exists():raise LocalFailure('Electron exited without acceptance evidence; inspect its private log')
    result=json.loads(evidence.read_text())
    hashes={str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in [source,
        desktop/'electron/main/localBridge.ts',desktop/'electron/main/localToolsApproval.ts',desktop/'electron/main/localToolsExecutor.ts',desktop/'electron/main/localToolsConfig.ts']}
    private_write(folder/'source-hashes.json',(json.dumps(hashes,indent=2)+'\n').encode())
    print(json.dumps({'passed':result['passed'],'checks':result['checks'],'electronExitCode':process.returncode,'evidence':str(evidence.relative_to(ROOT))},ensure_ascii=False))
    if process.returncode or not result['passed']:raise LocalFailure('Electron bridge acceptance failed; private evidence retained')


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError) as error:raise SystemExit(str(error)) from None
