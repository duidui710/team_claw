"""Local structural validation; never contacts Kubernetes or the database."""
from pathlib import Path
import hashlib
import subprocess
import yaml

folder = Path(__file__).resolve().parents[3] / '.deploy/portal-db-ca-fix-20261026'
subprocess.run(['bash', '-n', str(folder / 'apply-db-ca.sh')], check=True)
for line in (folder / 'DB-CA-SHA256SUMS').read_text().splitlines():
    digest, name = line.split('  ')
    assert hashlib.sha256((folder / name).read_bytes()).hexdigest() == digest
job = yaml.safe_load((folder / 'db-login-ca-job.yaml').read_text())
spec = job['spec']['template']['spec']
assert {v['name'] for v in spec['volumes']} == {'probe', 'tmp', 'db-ca'}
container = spec['containers'][0]
assert any(v['mountPath'] == '/db-ca' and v['readOnly'] for v in container['volumeMounts'])
assert spec['automountServiceAccountToken'] is False
assert container['securityContext']['readOnlyRootFilesystem'] is True
assert container['args'][0].endswith("'DbPreflightCa'])\n")
assert {env['name'] for env in container['env']} == {'DB_JDBC_URL', 'DB_USERNAME', 'DB_PASSWORD'}
assert job['metadata']['namespace'] == 'mateclaw'
print('PACKAGE_VALIDATION_PASS: shell syntax, checksums, YAML, CA mount and credential scope')
