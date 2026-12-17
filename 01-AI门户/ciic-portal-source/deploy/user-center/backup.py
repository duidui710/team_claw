#!/usr/bin/env python3
"""Create consistent local PG archives. Encryption keys remain outside the database backup."""
import base64
import datetime
import hashlib
import json
import os
import subprocess
from configure import DEST, read_env
from local_control import LocalFailure, private_write


def create_backup():
    config=read_env(DEST)
    stamp=datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')
    destination=DEST.parent/'backups'/stamp;destination.mkdir(mode=0o700,parents=True)
    manifest={'format':1,'createdAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),
              'engine':'PostgreSQL 16','databases':{},'keysIncluded':False,
              'requiredKeyFingerprints':{},'restorationVerified':False}
    for database,role,key in [('user_center','user_center','UC_DB_PASSWORD'),('identity_sample','identity_sample','SAMPLE_DB_PASSWORD')]:
        archive=destination/(database+'.dump');env=os.environ.copy();env['PGPASSWORD']=config[key]
        fd=os.open(archive,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
        with os.fdopen(fd,'wb') as output:
            result=subprocess.run(['docker','exec','-e','PGPASSWORD','ciic-user-center-postgres-1','pg_dump','-h','127.0.0.1','-U',role,'-d',database,'--format=custom','--no-owner','--no-acl'],env=env,stdout=output,stderr=subprocess.PIPE)
        if result.returncode:raise LocalFailure('Consistent database backup failed; incomplete archives retained for inspection')
        with archive.open('rb') as stream:digest=hashlib.file_digest(stream,'sha256').hexdigest()
        manifest['databases'][database]={'archive':archive.name,'sha256':digest,'bytes':archive.stat().st_size,'consistentSnapshot':True}
    for key in ('UC_ENCRYPTION_KEY','SAMPLE_ENCRYPTION_KEY','PORTAL_IDENTITY_ENCRYPTION_KEY'):
        manifest['requiredKeyFingerprints'][key]=hashlib.sha256(base64.b64decode(config[key])).hexdigest()
    private_write(destination/'manifest.json',(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n').encode())
    return destination,manifest


def main():
    try:
        path,manifest=create_backup()
        print(json.dumps({'backupDirectory':str(path.relative_to(DEST.parent.parent.parent)),'archives':list(manifest['databases']),'keysIncluded':False,'restorationVerified':False},ensure_ascii=False))
    except LocalFailure as error:raise SystemExit(str(error)) from None


if __name__=='__main__':main()
