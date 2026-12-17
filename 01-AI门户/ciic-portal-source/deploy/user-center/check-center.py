#!/usr/bin/env python3
"""Exercise the real local center; evidence excludes passwords, tokens and cookies."""
import base64
from datetime import datetime
from http.cookiejar import LWPCookieJar
import json
from pathlib import Path
import re
import os
import argparse
import urllib.error
import urllib.parse
import urllib.request
from zoneinfo import ZoneInfo

from configure import ROOT, DEST, read_env


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--expect-session', action='store_true', help='Require an existing encrypted JDBC session to survive restart')
    parser.add_argument('--expect-key', help='Require the same public key ID after restart')
    args = parser.parse_args()
    config = read_env(DEST)
    base = config['UC_ISSUER'].rstrip('/')
    if urllib.parse.urlsplit(base).hostname not in ('localhost', '127.0.0.1'):
        raise SystemExit('This fixture-writing smoke check is limited to loopback development')
    cookie_path = ROOT / '.runtime' / 'user-center' / 'smoke.cookies'
    cookies = LWPCookieJar(str(cookie_path))
    if args.expect_session:
        cookies.load(ignore_discard=True)
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(cookies))
    evidence = {'time': datetime.now(ZoneInfo('Asia/Shanghai')).isoformat(), 'checks': {}}

    def call(path, *, method='GET', data=None, form=None, headers=None, expected=200):
        headers = dict(headers or {})
        body = None
        if data is not None:
            body = json.dumps(data).encode(); headers['Content-Type'] = 'application/json'
        if form is not None:
            body = urllib.parse.urlencode(form).encode(); headers['Content-Type'] = 'application/x-www-form-urlencoded'
        req = urllib.request.Request(base + path, data=body, headers=headers, method=method)
        try:
            with http.open(req, timeout=6) as response:
                status, raw = response.status, response.read().decode()
        except urllib.error.HTTPError as error:
            status, raw = error.code, error.read().decode()
        if status != expected:
            raise AssertionError(f'{method} {path.split("?")[0]} returned {status}, expected {expected}')
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return raw

    def basic(client, secret):
        return 'Basic ' + base64.b64encode(f'{client}:{secret}'.encode()).decode()

    assert call('/actuator/health')['status'] == 'UP'
    discovery = call('/.well-known/openid-configuration')
    assert discovery['issuer'] == base
    jwks = call('/oauth2/jwks')
    assert jwks['keys'] and all('d' not in key for key in jwks['keys'])
    evidence['publicKeyIds'] = [key['kid'] for key in jwks['keys']]
    if args.expect_key:
        assert args.expect_key in evidence['publicKeyIds'], 'Signing key changed across restart'
        evidence['checks']['signing_key_restart'] = 'passed'
    evidence['checks']['discovery_and_public_keys'] = 'passed'

    if args.expect_session:
        home = call('/')
        assert isinstance(home, dict), 'JDBC session did not survive restart'
        evidence['checks']['encrypted_jdbc_session_restart'] = 'passed'
    else:
        login = call('/login')
        match = re.search(r'name="_csrf" value="([^"]+)"', login)
        assert match, 'Login page lacks CSRF protection'
        home = call('/center/session', method='POST', form={
            '_csrf': match.group(1), 'username': config['UC_ADMIN_USERNAME'], 'password': config['UC_ADMIN_PASSWORD']})
    assert home['identity'] == config['UC_ADMIN_USERNAME']
    csrf = {home['csrfHeader']: home['csrfToken']}
    evidence['checks']['separate_center_administrator'] = 'passed'

    person = {
        'source': 'test:mdm', 'code': 'local-smoke-person', 'loginName': 'local-smoke-person',
        'displayName': '本地验证人员', 'email': None, 'companyCode': None, 'departmentCode': None,
        'active': True, 'deleted': False, 'version': 1,
    }
    created = call('/api/v1/admin/test-directory/users', method='POST', data=person, headers=csrf)
    user_id = created['id']
    call(f'/api/v1/admin/users/{user_id}/status', method='PATCH', data={'active': True}, headers=csrf)
    duplicate = call('/api/v1/admin/test-directory/users', method='POST', data=person, headers=csrf)
    assert duplicate['outcome'] == 'DUPLICATE' and duplicate['id'] == user_id
    evidence['checks']['repeatable_test_import'] = 'passed'

    # A separately authenticated service application reads the directory.
    client_auth = {'Authorization': basic('portal-directory', config['UC_PORTAL_DIRECTORY_SECRET'])}
    grant = call('/oauth2/token', method='POST', headers=client_auth,
                 form={'grant_type': 'client_credentials', 'scope': 'directory.read identity.state.read changes.read'})
    token = grant['access_token']
    bearer = {'Authorization': 'Bearer ' + token}
    state = call('/api/v1/identity/states:batch', method='POST', data={'ids': [user_id]}, headers=bearer)[0]
    assert state['effective'] is True
    epoch = state['credentialEpoch']
    users = call('/api/v1/directory/users/batch', method='POST', data={'ids': [user_id]}, headers=bearer)
    assert users[0]['id'] == user_id and 'email' not in users[0]
    evidence['checks']['service_scopes_and_field_allowlist'] = 'passed'
    snapshot = call('/api/v1/directory/snapshot', headers=bearer)
    call(f'/api/v1/admin/users/{user_id}/status', method='PATCH', data={'active': False}, headers=csrf)
    disabled = call('/api/v1/identity/states:batch', method='POST', data={'ids': [user_id]}, headers=bearer)[0]
    assert disabled['effective'] is False and disabled['credentialEpoch'] > epoch
    call(f'/api/v1/admin/users/{user_id}/status', method='PATCH', data={'active': True}, headers=csrf)
    restored = call('/api/v1/identity/states:batch', method='POST', data={'ids': [user_id]}, headers=bearer)[0]
    assert restored['effective'] is True and restored['credentialEpoch'] == disabled['credentialEpoch']
    changes = call('/api/v1/changes?' + urllib.parse.urlencode({'cursor': snapshot['cursor']}), headers=bearer)
    assert any(row['entityId'] == user_id for row in changes['records'])
    evidence['checks']['lifecycle_epoch_and_incremental_events'] = 'passed'

    own = call('/oauth2/introspect', method='POST', headers=client_auth, form={'token': token})
    assert own['active'] is True
    foreign = {'Authorization': basic('sample-directory', config['UC_SAMPLE_DIRECTORY_SECRET'])}
    call('/oauth2/introspect', method='POST', headers=foreign, form={'token': token}, expected=400)
    call('/oauth2/revoke', method='POST', headers=foreign, form={'token': token}, expected=400)
    call(f'/api/v1/admin/users/{user_id}/status', method='PATCH', data={'active': False}, expected=403)
    evidence['checks']['client_ownership_and_management_csrf'] = 'passed'
    evidence['limitations'] = ['Real company authentication and business login to both applications are not verified by this check.']
    output = ROOT / '.runtime' / 'user-center' / 'center-smoke.json'
    output.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n')
    fd = os.open(cookie_path, os.O_WRONLY | os.O_CREAT, 0o600)
    os.fchmod(fd, 0o600); os.close(fd)
    cookies.save(ignore_discard=True)
    print(json.dumps(evidence, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
