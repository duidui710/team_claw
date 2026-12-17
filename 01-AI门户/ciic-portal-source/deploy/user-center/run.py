#!/usr/bin/env python3
"""Start one service with only its own configuration; no credentials on argv."""
import os
from pathlib import Path
import shutil
import sys
import argparse
import socket
import subprocess
import hashlib
import json
import tempfile
import xml.etree.ElementTree as ET
from artifacts import immutable_artifact

from configure import ROOT, DEST, read_env


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('service', choices=('center', 'sample', 'portal'))
    parser.add_argument('--detach', action='store_true', help='Keep the service running across interrupted chats')
    parser.add_argument('--compatible-baseline', action='store_true', help='Portal only: run the preserved center-aware compatibility build')
    args = parser.parse_args()
    if not DEST.exists():
        raise SystemExit('Run python3 deploy/user-center/configure.py first')
    config = read_env(DEST)
    service = args.service
    if args.compatible_baseline and service != 'portal':
        raise SystemExit('--compatible-baseline applies only to the isolated portal')
    env = {k: v for k, v in os.environ.items() if not k.startswith(('UC_', 'SAMPLE_', 'SSO_', 'SPRING_DATASOURCE_', 'SPRING_SECURITY_'))}
    if service == 'center':
        env.update({k: v for k, v in config.items() if k.startswith('UC_') and k != 'UC_DB_BOOTSTRAP_PASSWORD'})
        mode=config.get('UC_AUTHENTICATION_MODE','company')
        if mode not in ('company','feishu-lab'):
            raise SystemExit('UC_AUTHENTICATION_MODE must be company or the explicit historical feishu-lab mode')
        env['SPRING_PROFILES_ACTIVE']=mode
        if mode=='company':
            for key in list(env):
                if key.startswith('UC_FEISHU_'): del env[key]
            env['UC_FEISHU_ENABLED']='false'
        module = 'user-center-server'
    elif service == 'sample':
        env.update({
            'UC_ISSUER': config['UC_ISSUER'],
            'SAMPLE_DB_PASSWORD': config['SAMPLE_DB_PASSWORD'],
            'SAMPLE_ENCRYPTION_KEY': config['SAMPLE_ENCRYPTION_KEY'],
            'SAMPLE_CLIENT_SECRET': config['UC_SAMPLE_CLIENT_SECRET'],
            'SAMPLE_DIRECTORY_SECRET': config['UC_SAMPLE_DIRECTORY_SECRET'],
            'SAMPLE_COOKIE_SECURE': config.get('UC_COOKIE_SECURE', 'true'),
            'SAMPLE_ALLOWED_USERS': config.get('SAMPLE_ALLOWED_USERS', ''),
        })
        module = 'identity-sample-app'
    else:
        database = DEST.parent / 'portal' / 'database' / 'portal'
        if not database.with_suffix('.mv.db').exists():
            raise SystemExit('Prepare the consistent isolated portal copy first')
        manifest_path=database.parent.parent/'snapshot-manifest.json'
        if not manifest_path.exists() or not json.loads(manifest_path.read_text()).get('testCopyIsolated'):
            raise SystemExit('The test copy has no verified isolation record; refuse to start copied channels, tasks or providers')
        if not json.loads(manifest_path.read_text()).get('skillsWorkspaceIsolated') or not (database.parent.parent/'skills').is_dir():
            raise SystemExit('Isolate the test portal skill workspace first; refuse to reuse the original user-home skill directory')
        source = read_env(ROOT / '.env')
        env.update({
            'SERVER_PORT': '18089', 'SPRING_PROFILES_ACTIVE': 'dev,user-center',
            'SPRING_DATASOURCE_URL': f'jdbc:h2:file:{database};MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;AUTO_SERVER=TRUE;IFEXISTS=TRUE',
            'SPRING_DATASOURCE_USERNAME': source.get('SPRING_DATASOURCE_USERNAME', 'sa'),
            'SPRING_DATASOURCE_PASSWORD': source.get('SPRING_DATASOURCE_PASSWORD', ''),
            'UC_ISSUER': config['UC_ISSUER'],
            'PORTAL_IDENTITY_CLIENT_SECRET': config['UC_PORTAL_CLIENT_SECRET'],
            'PORTAL_IDENTITY_DIRECTORY_SECRET': config['UC_PORTAL_DIRECTORY_SECRET'],
            'PORTAL_IDENTITY_ENCRYPTION_KEY': config['PORTAL_IDENTITY_ENCRYPTION_KEY'],
            'PORTAL_PUBLIC_BASE_URL': 'http://localhost:5175', 'PORTAL_COOKIE_SECURE': 'false',
            'MATECLAW_SKILL_WORKSPACE_ROOT':str(database.parent.parent/'skills'),
        })
        # Browser binaries are an explicit portal deployment prerequisite;
        # do not download unrelated engines during a screenshot request.
        for name in ('PLAYWRIGHT_BROWSERS_PATH','PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD'):
            if name in config:env[name]=config[name]
        env.setdefault('PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD','1')
        module = 'mateclaw-server'
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    version = ET.parse(ROOT / 'pom.xml').findtext('m:properties/m:revision', namespaces=ns)
    jar = ROOT / module / 'target' / f'{module}-{version}.jar'
    if service == 'portal':
        jar = DEST.parent / 'portal-build' / f'{module}-{version}.jar'
        if args.compatible_baseline:
            from portal_control import baseline
            jar,manifest=baseline()
    if not jar.exists():
        raise SystemExit(f'Build the executable first: mvn -pl :{module} -am ' + ('-Puser-center-development ' if service == 'portal' else '') + 'verify')
    # Never run from Maven's mutable output: a later repackage can replace a
    # running Boot loader's nested JARs. Every process gets an immutable artifact.
    jar=immutable_artifact(jar,module)
    java_home = env.get('JAVA_HOME')
    if not java_home and Path('/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home/bin/java').exists():
        java_home = '/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'
    java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
    if not java:
        raise SystemExit('Java 21 is required; set JAVA_HOME')
    if java_home:
        env['JAVA_HOME'] = java_home
    pid_path=DEST.parent/f'{service}.pid'
    if pid_path.exists():
        old_pid=int(pid_path.read_text())
        old_command=subprocess.run(['ps','-p',str(old_pid),'-o','args='],capture_output=True,text=True).stdout.strip()
        if old_command:
            raise SystemExit('The recorded service is still running or shutting down; inspect it and wait for termination before launching another instance')
    port = int(env.get('UC_PORT', '19090')) if service == 'center' else (int(env.get('SAMPLE_PORT', '19091')) if service == 'sample' else 18089)
    try:
        with socket.create_connection(('127.0.0.1',port),timeout=.5):
            raise SystemExit(f'Port {port} is already in use; inspect the existing service before starting')
    except OSError:pass
    working = DEST.parent / 'portal' if service == 'portal' else ROOT
    os.chdir(working)
    if args.detach:
        log_path = DEST.parent / f'{service}.log'
        fd = os.open(log_path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, 'ab', buffering=0) as log:
            process = subprocess.Popen([java, '-jar', str(jar)], cwd=working, env=env,
                                       stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                                       start_new_session=True)
        pid_path.write_text(str(process.pid) + '\n')
        print(f'{service} launched as PID {process.pid}; inspect health and {log_path.relative_to(ROOT)}')
        return
    pid_path.write_text(str(os.getpid())+'\n')
    os.execve(java, [java, '-jar', str(jar)], env)


if __name__ == '__main__':
    main()
