#!/usr/bin/env python3
"""Explicit local sample admission; does not grant center or portal administration."""
import argparse
import base64
import json
import os
import subprocess
import urllib.parse
import urllib.request
import uuid

from configure import DEST, read_env


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('center_id', type=lambda value: str(uuid.UUID(value)))
    parser.add_argument('--role', choices=('USER', 'ADMIN'), default='USER')
    parser.add_argument('--disable', action='store_true')
    args = parser.parse_args()
    config = read_env(DEST)
    base = config['UC_ISSUER'].rstrip('/')
    if urllib.parse.urlsplit(base).hostname not in ('localhost', '127.0.0.1'):
        raise SystemExit('This helper is limited to the local sample deployment')
    if not args.disable:
        http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        basic = base64.b64encode(('sample-directory:' + config['UC_SAMPLE_DIRECTORY_SECRET']).encode()).decode()
        request = urllib.request.Request(base + '/oauth2/token', data=urllib.parse.urlencode({
            'grant_type': 'client_credentials', 'scope': 'identity.state.read'}).encode(), headers={
            'Authorization': 'Basic ' + basic, 'Content-Type': 'application/x-www-form-urlencoded'})
        with http.open(request, timeout=5) as response:
            token = json.load(response)['access_token']
        request = urllib.request.Request(base + '/api/v1/identity/states:batch', data=json.dumps({'ids': [args.center_id]}).encode(),
                                         headers={'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json'})
        with http.open(request, timeout=5) as response:
            states = json.load(response)
        if not any(row['id'] == args.center_id and row['effective'] for row in states):
            raise SystemExit('The center identity is not currently effective or not visible to this sample application')
    env = os.environ.copy();env['PGPASSWORD'] = config['SAMPLE_DB_PASSWORD']
    command = ['docker', 'exec', '-i', '-e', 'PGPASSWORD', 'ciic-user-center-postgres-1', 'psql', '-v', 'ON_ERROR_STOP=1',
               '-h', '127.0.0.1', '-U', 'identity_sample', '-d', 'identity_sample',
               '-v', 'center_id=' + args.center_id, '-v', 'role=' + args.role, '-v', 'id=' + str(uuid.uuid4())]
    if args.disable:
        sql = "UPDATE sample_user SET enabled=false WHERE center_user_id=:'center_id';\n"
    else:
        sql = """INSERT INTO sample_user(id,center_user_id,role,enabled) VALUES (:'id',:'center_id',:'role',true)
ON CONFLICT(center_user_id) DO UPDATE SET role=EXCLUDED.role,enabled=true;
"""
    subprocess.run(command, env=env, input=sql, text=True, check=True, capture_output=True)
    print('Local sample access ' + ('disabled.' if args.disable else 'enabled with role ' + args.role + '.'))


if __name__ == '__main__':
    main()
