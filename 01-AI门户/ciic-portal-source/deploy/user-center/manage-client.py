#!/usr/bin/env python3
"""Local administrator workflow. Newly issued secrets go only to a private file."""
import argparse
import json
import os
from pathlib import Path
import re
import uuid
from configure import DEST, ROOT
from local_control import CenterAdmin, LocalFailure


def main():
    os.umask(0o077)
    parser=argparse.ArgumentParser(description=__doc__)
    sub=parser.add_subparsers(dest='operation',required=True)
    sub.add_parser('list')
    for name in ('get','create','edit','status','rotate'):
        command=sub.add_parser(name)
        if name!='create':command.add_argument('client_id')
        if name in ('create','edit'):command.add_argument('--request',type=Path,required=True,help='JSON metadata/request file; contains no client secret')
        if name in ('status','rotate'):command.add_argument('--version',type=int,required=True)
        if name=='status':command.add_argument('--enabled',choices=('true','false'),required=True)
    args=parser.parse_args();path='/api/v1/admin/applications';data=None;method='GET';secret_file=None
    if args.operation!='list' and args.operation!='create':
        if not re.fullmatch(r'[a-z][a-z0-9-]{2,63}',args.client_id):raise LocalFailure('Invalid registered client ID')
        path+='/'+args.client_id
    if args.operation in ('create','edit'):
        if args.request.stat().st_size>65536:raise LocalFailure('Application metadata request is too large')
        data=json.loads(args.request.read_text())
        if not isinstance(data,dict) or any(key in data for key in ('clientSecret','secret','password')):raise LocalFailure('Request file must contain application metadata only')
        method='POST' if args.operation=='create' else 'PUT'
    elif args.operation=='status':path+='/status';method='PATCH';data={'expectedVersion':args.version,'enabled':args.enabled=='true'}
    elif args.operation=='rotate':path+='/secret:rotate';method='POST';data={'expectedVersion':args.version}
    if args.operation in ('create','rotate'):
        folder=DEST.parent/'client-credentials'
        if folder.is_symlink():raise LocalFailure('Private credential directory must not be a symlink')
        folder.mkdir(mode=0o700,exist_ok=True);folder.chmod(0o700)
        secret_file=folder/(uuid.uuid4().hex+'.json')
        # Reserve a writable private destination before changing server state.
        fd=os.open(secret_file,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600);os.close(fd)
    try:
        admin=CenterAdmin();admin.login();result=admin.call(path,method=method,data=data)
        if secret_file is not None:
            if not isinstance(result,dict) or not isinstance(result.get('clientSecret'),str):raise LocalFailure('Application did not return the expected one-time credential')
            with secret_file.open('w') as output:
                json.dump(result,output,ensure_ascii=False,indent=2);output.flush();os.fsync(output.fileno())
            print(json.dumps({'application':result['application'],'credentialFile':str(secret_file.relative_to(ROOT))},ensure_ascii=False,indent=2))
        else:print(json.dumps(result,ensure_ascii=False,indent=2))
    except Exception:
        # An empty reservation is safe to remove. A nonempty credential file is
        # retained even if reporting its path was interrupted.
        if secret_file is not None and secret_file.exists() and secret_file.stat().st_size==0:secret_file.unlink()
        raise


if __name__=='__main__':
    try:main()
    except LocalFailure as error:raise SystemExit(str(error))
    except (ValueError,OSError):raise SystemExit('Client management failed; inspect the current registration before retrying. No credentials printed.')
