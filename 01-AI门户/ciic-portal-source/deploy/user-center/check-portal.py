#!/usr/bin/env python3
"""Read-only security smoke checks against the isolated portal, not company-login acceptance."""
from http.cookiejar import CookieJar
import argparse
import datetime
import json
import os
from pathlib import Path
import urllib.parse
import urllib.error
import urllib.request
from configure import DEST


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--base-url',default='http://localhost:18089')
    parser.add_argument('--origin',default='http://localhost:5175')
    parser.add_argument('--output',type=Path,default=DEST.parent/'portal-runtime-security.json')
    args=parser.parse_args();base=args.base_url.rstrip('/')
    for value in (base,args.origin):
        parsed=urllib.parse.urlsplit(value)
        if parsed.scheme!='http' or parsed.hostname not in ('localhost','127.0.0.1') or parsed.username or parsed.password or parsed.path:
            raise SystemExit('HTTP smoke checks are restricted to explicit local service origins')
    output=args.output.resolve()
    if not output.is_relative_to(DEST.parent.resolve()) or output.suffix!='.json':
        raise SystemExit('Evidence must remain a JSON file in the private runtime directory')
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPCookieProcessor(CookieJar()))
    def call(path,method='GET',headers=None):
        try:
            with http.open(urllib.request.Request(base+path,method=method,headers=headers or {},data=b'' if method=='POST' else None),timeout=5) as response:
                return response.status,response.read().decode(),response.headers
        except urllib.error.HTTPError as error:return error.code,error.read().decode(),error.headers
    status,body,headers=call('/api/v1/auth/config')
    if status!=200 or json.loads(body)['data']['mode']!='user-center':raise SystemExit('The target is not the isolated user-center portal; no further checks performed')
    checks={}
    for name,path,method,request_headers,expected in [
        ('legacy_password_login_off','/api/v1/auth/login','POST',{},410),
        ('legacy_upstream_entry_off','/api/v1/auth/sso/providers','GET',{},410),
        ('legacy_setup_off','/api/v1/setup/status','GET',{},410),
        ('old_jwt_not_accepted','/api/v1/auth/me','GET',{'Authorization':'Bearer old.invalid.jwt'},401),
        ('unknown_pat_not_accepted','/api/v1/auth/me','GET',{'Authorization':'Bearer mc_unknown'},401),
        ('generated_file_requires_identity','/api/v1/files/generated/acceptance-missing','GET',{},401),
        ('generated_file_query_token_not_accepted','/api/v1/files/generated/acceptance-missing?token=old.invalid.jwt','GET',{},401),
        ('logout_requires_csrf','/logout','POST',{},403),
        ('legacy_get_stream_requires_csrf','/api/v1/agents/1/chat/stream?message=fixture','GET',{},403),
        ('cross_origin_csrf_read_blocked','/api/v1/auth/csrf','GET',{'Origin':'https://unexpected.example'},403),
    ]:
        actual,raw,response_headers=call(path,method,request_headers)
        if actual!=expected:raise SystemExit(f'{name}: HTTP {actual}, expected {expected}')
        checks[name]='passed'
    ws={'Origin':args.origin,'Upgrade':'websocket','Connection':'Upgrade','Sec-WebSocket-Version':'13','Sec-WebSocket-Key':'bG9jYWwtZml4dHVyZS0wMQ=='}
    for purpose in ('talk','desktop'):
        actual,raw,response_headers=call('/api/v1/'+purpose+'/ws?token=old.invalid.jwt',headers=ws)
        if actual!=401:raise SystemExit(f'{purpose} WebSocket accepted a legacy or missing ticket: HTTP {actual}')
        checks[purpose+'_requires_its_own_ticket']='passed'
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'baseUrl':base,'checks':checks,'companyLoginVerified':False,'authenticatedLongConnectionTimingVerified':False}
    fd=os.open(output,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
    with os.fdopen(fd,'w') as stream:stream.write(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(report,ensure_ascii=False))


if __name__=='__main__':main()
