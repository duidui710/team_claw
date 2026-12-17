#!/usr/bin/env python3
"""Create local-only credentials without printing or overwriting existing values."""
import base64
import os
from pathlib import Path
import secrets
import shlex
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[2]
DEST = ROOT / '.runtime' / 'user-center' / '.env'


def read_env(path):
    values = {}
    if not path.exists():
        return values
    for line in path.read_text().splitlines():
        text = line.strip()
        if not text or text.startswith('#') or '=' not in text:
            continue
        key, raw = text.split('=', 1)
        value = shlex.split(raw, comments=False)
        values[key.strip()] = value[0] if value else ''
    return values


def generate(destination=DEST, overrides=None):
    destination=Path(destination)
    destination.parent.mkdir(parents=True, exist_ok=True)
    config = read_env(destination)
    defaults = {
        'UC_DB_BOOTSTRAP_PASSWORD': secrets.token_urlsafe(36),
        'UC_DB_URL': 'jdbc:postgresql://localhost:55432/user_center',
        'UC_DB_USERNAME': 'user_center',
        'UC_DB_PASSWORD': secrets.token_urlsafe(36),
        'SAMPLE_DB_PASSWORD': secrets.token_urlsafe(36),
        'SAMPLE_ENCRYPTION_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
        'PORTAL_IDENTITY_ENCRYPTION_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
        'PORTAL_INSTANCE_ID': str(uuid.uuid4()),
        'UC_ENCRYPTION_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
        'UC_ADMIN_USERNAME': 'center-admin',
        'UC_ADMIN_PASSWORD': secrets.token_urlsafe(32),
        'UC_PORTAL_CLIENT_SECRET': secrets.token_urlsafe(36),
        'UC_PORTAL_DIRECTORY_SECRET': secrets.token_urlsafe(36),
        # The isolated test portal runs on 18089 (run.py SERVER_PORT), while the
        # application.yml default targets the canonical portal port 18088.
        'UC_PORTAL_REDIRECT_URI': 'http://localhost:18089/login/oauth2/code/user-center',
        'UC_SAMPLE_CLIENT_SECRET': secrets.token_urlsafe(36),
        'UC_SAMPLE_DIRECTORY_SECRET': secrets.token_urlsafe(36),
        'UC_ISSUER': 'http://localhost:19090',
        'UC_PORTAL_LOGOUT_REDIRECT': 'http://localhost:5175/login',
        'UC_COOKIE_SECURE': 'false',  # Loopback HTTP development only.
        'UC_AUTHENTICATION_MODE': 'company',
        'UC_MDM_ENABLED': 'true',
        'UC_MDM_API_KEY': secrets.token_urlsafe(36),
        'UC_MDM_REQUIRE_VERSION': 'false',
        'UC_FEISHU_ENABLED': 'false',
        'UC_FEISHU_APP_ID': '',
        'UC_FEISHU_APP_SECRET': '',
        'UC_FEISHU_REDIRECT_URI': 'http://localhost:19090/login/upstream/feishu/callback',
        'UC_COMPANY_ENABLED': 'false',
        'UC_COMPANY_BASE_URL': '',
        'UC_COMPANY_CLIENT_ID': '',
        'UC_COMPANY_CLIENT_SECRET': '',
        'UC_COMPANY_REDIRECT_URI': 'http://localhost:19090/login/upstream/company/callback',
        'UC_COMPANY_IDENTITY_DOMAIN': '',
    }
    defaults.update(overrides or {})
    for key, value in defaults.items():
        config.setdefault(key, value)
    fd, temporary = tempfile.mkstemp(prefix='.env-', dir=destination.parent)
    try:
        with os.fdopen(fd, 'w') as output:
            output.write('# Local development credentials; never commit or share.\n')
            output.writelines(f'{key}={shlex.quote(value)}\n' for key, value in config.items())
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, destination)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    return config


def main():
    generate()
    print('Local user-center configuration ready: .runtime/user-center/.env (0600).')
    print('Existing values preserved; credentials are not printed.')


if __name__ == '__main__':
    main()
