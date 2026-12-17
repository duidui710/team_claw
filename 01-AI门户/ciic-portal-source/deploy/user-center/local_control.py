"""Shared helpers for local acceptance tooling. Secrets never enter argv or printed errors."""
from http.cookiejar import CookieJar
import json
import os
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request
from configure import DEST, read_env


class LocalFailure(RuntimeError):
    pass


class SameOriginRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urllib.parse.urlsplit(req.full_url).netloc != urllib.parse.urlsplit(newurl).netloc:
            raise LocalFailure('Unexpected redirect outside the local service')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class CenterAdmin:
    def __init__(self, base=None, cookies=None):
        self.config=read_env(DEST);self.base=(base or self.config['UC_ISSUER']).rstrip('/')
        parsed=urllib.parse.urlsplit(self.base)
        if parsed.scheme!='http' or parsed.hostname not in ('localhost','127.0.0.1'):
            raise LocalFailure('Acceptance tools are restricted to loopback HTTP')
        self.cookies=cookies if cookies is not None else CookieJar()
        self.http=urllib.request.build_opener(urllib.request.ProxyHandler({}),SameOriginRedirect(),urllib.request.HTTPCookieProcessor(self.cookies))
        self.csrf={}

    def call(self,path,*,method='GET',data=None,form=None,headers=None):
        supplied=dict(headers or {});body=None
        if data is not None:body=json.dumps(data).encode();supplied['Content-Type']='application/json'
        if form is not None:body=urllib.parse.urlencode(form).encode();supplied['Content-Type']='application/x-www-form-urlencoded'
        if method not in ('GET','HEAD','OPTIONS'):supplied={**self.csrf,**supplied}
        try:
            request=urllib.request.Request(self.base+path,data=body,headers=supplied,method=method)
            with self.http.open(request,timeout=8) as response:raw=response.read().decode()
        except urllib.error.HTTPError as error:
            raise LocalFailure(f'Local service rejected {method} {path.split("?")[0]}: HTTP {error.code}') from None
        except (urllib.error.URLError,TimeoutError,OSError):
            raise LocalFailure('Local service is unavailable') from None
        try:return json.loads(raw)
        except json.JSONDecodeError:return raw

    def login(self):
        page=self.call('/login');match=re.search(r'name="_csrf" value="([^"]+)"',page)
        if not match:raise LocalFailure('Administrator login CSRF token missing')
        home=self.call('/center/session',method='POST',form={'_csrf':match.group(1),'username':self.config['UC_ADMIN_USERNAME'],'password':self.config['UC_ADMIN_PASSWORD']})
        self.accept_home(home);return home

    def accept_home(self,home):
        if not isinstance(home,dict) or home.get('identity')!=self.config['UC_ADMIN_USERNAME']:raise LocalFailure('Center administrator session was not accepted')
        self.csrf={home['csrfHeader']:home['csrfToken']}


def pg(database,role,password,sql):
    if not all(re.fullmatch(r'[a-z][a-z0-9_]{0,62}',value) for value in (database,role)):raise LocalFailure('Invalid local database identifier')
    env=os.environ.copy();env['PGPASSWORD']=password
    command=['docker','exec','-i','-e','PGPASSWORD','ciic-user-center-postgres-1','psql','-h','127.0.0.1','-U',role,'-d',database,'-qAt','-v','ON_ERROR_STOP=1']
    result=subprocess.run(command,input=sql,text=True,capture_output=True,env=env)
    if result.returncode:raise LocalFailure('Local database operation failed; no database credentials are printed')
    return result.stdout.strip()


def pg_json(database,role,password,sql):
    raw=pg(database,role,password,sql)
    for line in raw.splitlines():
        if line.startswith(('{','[')):return json.loads(line)
    raise LocalFailure('Expected a local database JSON result')


def private_write(path,data):
    path.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
    fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
    with os.fdopen(fd,'wb') as output:output.write(data)
