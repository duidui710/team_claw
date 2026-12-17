#!/usr/bin/env python3
"""Verify a current one-time client credential, then update only its local consumer setting."""
import argparse
import base64
import fcntl
import json
import os
from pathlib import Path
import shlex
import stat
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import uuid
from configure import DEST,ROOT,read_env
from local_control import CenterAdmin,LocalFailure,SameOriginRedirect,private_write

CLIENTS={'portal-web':('UC_PORTAL_CLIENT_SECRET','portal'),'portal-directory':('UC_PORTAL_DIRECTORY_SECRET','portal'),
         'identity-sample':('UC_SAMPLE_CLIENT_SECRET','sample'),'sample-directory':('UC_SAMPLE_DIRECTORY_SECRET','sample')}


def main():
    os.umask(0o077);parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('credential_file',type=Path);args=parser.parse_args()
    file=args.credential_file
    if file.is_symlink() or file.resolve().parent!=(DEST.parent/'client-credentials').resolve():raise LocalFailure('Use a credential file created in the private client-credentials directory')
    if file.stat().st_uid!=os.getuid() or stat.S_IMODE(file.stat().st_mode)!=0o600 or file.stat().st_size>65536:raise LocalFailure('Credential file must be owned by the current user and have mode 0600')
    issued=json.loads(file.read_text());application=issued['application'];client=application['clientId'];secret=issued['clientSecret']
    if client not in CLIENTS or not isinstance(secret,str) or len(secret)<32:raise LocalFailure('This helper only configures the four built-in local consumers')
    admin=CenterAdmin();admin.login();current=admin.call('/api/v1/admin/applications/'+client)
    if not current['enabled'] or current['version']!=application['version']:raise LocalFailure('Credential file is stale or its client is disabled; read the current registration before retrying')
    # Introspection authenticates both LOGIN and SERVICE clients without minting
    # a business grant. The random nonexistent token must return active:false.
    basic=base64.b64encode((client+':'+secret).encode()).decode()
    request=urllib.request.Request(admin.base+'/oauth2/introspect',data=urllib.parse.urlencode({'token':'local-verification-'+uuid.uuid4().hex}).encode(),
            headers={'Authorization':'Basic '+basic,'Content-Type':'application/x-www-form-urlencoded'},method='POST')
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}),SameOriginRedirect())
    try:
        with http.open(request,timeout=8) as response:result=json.load(response)
    except (OSError,urllib.error.URLError):raise LocalFailure('Credential verification failed; local configuration was not changed') from None
    if result.get('active') is not False:raise LocalFailure('Unexpected credential verification result')
    key,service=CLIENTS[client]
    with (DEST.parent/'config.lock').open('a') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX);config=read_env(DEST)
        if config.get(key)!=secret:
            private_write(DEST.parent/('credential-config-before-'+uuid.uuid4().hex+'.env'),DEST.read_bytes())
            config[key]=secret;fd,temporary=tempfile.mkstemp(prefix='.env-client-',dir=DEST.parent)
            try:
                with os.fdopen(fd,'w') as output:
                    output.write('# Local development credentials; never commit or share.\n');output.writelines(f'{name}={shlex.quote(value)}\n' for name,value in config.items());output.flush();os.fsync(output.fileno())
                os.replace(temporary,DEST)
            finally:
                if os.path.exists(temporary):os.unlink(temporary)
    print(json.dumps({'clientId':client,'configuration':str(DEST.relative_to(ROOT)),'restartService':service,'secretPrinted':False}))


if __name__=='__main__':
    try:main()
    except LocalFailure as error:raise SystemExit(str(error))
    except (OSError,ValueError,KeyError,TypeError):raise SystemExit('Credential file could not be applied; no credential material printed.')
