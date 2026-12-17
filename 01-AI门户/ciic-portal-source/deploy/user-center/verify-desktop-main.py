#!/usr/bin/env python3
"""Run the built remote desktop main/preload/splash against the local company-mode portal."""
import hashlib
import argparse
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import urllib.request
from datetime import datetime, timezone
from configure import ROOT, DEST
from local_control import LocalFailure, private_write


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--visible', action='store_true', help='Show the isolated application and require screenshots of all five pages')
    args = parser.parse_args()
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    for port in (18089, 19090):
        with http.open(f'http://localhost:{port}/actuator/health', timeout=6) as response:
            if json.load(response).get('status') != 'UP':
                raise LocalFailure('Local company-mode services must already be healthy')
    with http.open('http://localhost:5175/api/v1/auth/config', timeout=6) as response:
        if json.load(response).get('data', {}).get('mode') != 'user-center':
            raise LocalFailure('The configured public portal frontend must use user-center mode')
    desktop = ROOT / 'mateclaw-desktop'
    required = ['dist-electron/main/index.js', 'dist-electron/preload/index.js', 'dist/index.html']
    if not all((desktop / name).is_file() for name in required):
        raise LocalFailure('Build the desktop application before running this acceptance')
    root = DEST.parent / ('desktop-main-' + secrets.token_hex(5))
    root.mkdir(mode=0o700)
    for name in ('profile', 'app-data', 'home', 'application'):
        (root / name).mkdir(mode=0o700)
    application = root / 'application'
    hashes = {}
    for folder in ('dist', 'dist-electron', 'build'):
        source = desktop / folder
        if not source.is_dir():
            continue
        shutil.copytree(source, application / folder)
        for path in (application / folder).rglob('*'):
            if path.is_file():
                hashes[str(path.relative_to(application))] = digest(path)
                path.chmod(0o400)
    shutil.copyfile(desktop / 'package.json', application / 'package.json')
    (application / 'node_modules').symlink_to(desktop / 'node_modules', target_is_directory=True)
    package = (desktop / 'node_modules/electron').resolve()
    binary = package / 'dist' / (package / 'path.txt').read_text().strip()
    builders = list((desktop / 'node_modules/.pnpm').glob('esbuild@*/node_modules/esbuild/lib/main.js'))
    if len(builders) != 1:
        raise LocalFailure('Desktop esbuild dependency is ambiguous')
    source = ROOT / 'deploy/user-center/tools/DesktopMainAcceptance.ts'
    wrapper = root / 'acceptance.cjs'
    source_hashes = {'observerSourceSha256': digest(source), 'verifierSourceSha256': digest(Path(__file__))}
    snapshots = root / 'probe-sources'
    snapshots.mkdir(mode=0o700)
    for path in (source, Path(__file__)):
        private_write(snapshots / path.name, path.read_bytes())
    script = "require(process.argv[1]).buildSync({entryPoints:[process.argv[2]],outfile:process.argv[3],bundle:true,platform:'node',format:'cjs',external:['electron'],target:'node22'})"
    built = subprocess.run(['node', '-e', script, str(builders[0]), str(source), str(wrapper)], capture_output=True, text=True)
    private_write(root / 'build.log', (built.stdout + '\n' + built.stderr).encode())
    if built.returncode:
        raise LocalFailure('Acceptance observer build failed; inspect its private build log')
    env = {k: v for k, v in os.environ.items() if k in ('PATH', 'TMPDIR', 'LANG', 'LC_ALL', 'TZ', 'DISPLAY', 'XAUTHORITY') or k.startswith('LC_')}
    env.update(HOME=str(root / 'home'), DESKTOP_MAIN_ACCEPTANCE_ROOT=str(root))
    if args.visible:
        env['DESKTOP_MAIN_ACCEPTANCE_VISIBLE'] = '1'
    process = None
    try:
        fd = os.open(root / 'electron.log', os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, 'ab', buffering=0) as output:
            process = subprocess.Popen([str(binary), str(wrapper)], cwd=root, env=env, stdin=subprocess.DEVNULL,
                                       stdout=output, stderr=subprocess.STDOUT, start_new_session=True)
        private_write(root / 'electron.pid', str(process.pid).encode())
        try:
            process.wait(timeout=150)
        except subprocess.TimeoutExpired:
            raise LocalFailure('Owned desktop observation expired; no replacement was launched') from None
    finally:
        if process and process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=30)
            except subprocess.TimeoutExpired:
                raise LocalFailure('Owned desktop is still stopping; no replacement was launched') from None
    raw = root / 'application-result.json'
    result = json.loads(raw.read_text()) if raw.exists() else {'passed': False, 'checks': {}, 'failure': 'Application did not produce an observation'}
    result.update(checkedAt=datetime.now(timezone.utc).isoformat(), processExited=process.poll() is not None,
                  processExitCode=process.returncode, pid=process.pid, applicationBundleSha256=hashes,
                  electronBinarySha256=digest(binary), **source_hashes, observerBundleSha256=digest(wrapper),
                  screenshots={path.name: digest(path) for path in root.glob('*.png')}, companyLoginVerified=False,
                  electronFullApplicationVerified=False, goalComplete=False)
    private_write(root / 'evidence.json', (json.dumps(result, ensure_ascii=False, indent=2) + '\n').encode())
    print(json.dumps({'evidence': str((root / 'evidence.json').relative_to(ROOT)), 'checks': len(result['checks']),
                      'passed': result['passed'], 'processExited': result['processExited'], 'companyLoginVerified': False}))
    if not result['passed']:
        raise LocalFailure(result.get('failure', 'Built desktop main acceptance failed'))


if __name__ == '__main__':
    try:
        main()
    except (LocalFailure, OSError, ValueError) as error:
        raise SystemExit(str(error)) from None
