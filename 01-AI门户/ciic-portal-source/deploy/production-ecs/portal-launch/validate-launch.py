"""Offline checks only; never contacts the production cluster."""
import ast
import hashlib
import subprocess
from pathlib import Path
import yaml

root = Path(__file__).resolve().parents[3]
out = root / '.deploy/portal-launch-20261026'
subprocess.run(['bash', '-n', str(out / 'start-portal.sh')], check=True)
for line in (out / 'PORTAL-LAUNCH-SHA256SUMS').read_text().splitlines():
    digest, name = line.split('  ')
    assert hashlib.sha256((out / name).read_bytes()).hexdigest() == digest
pv, pvc = list(yaml.safe_load_all((out / 'portal-storage.yaml').read_text()))
deploy = yaml.safe_load((out / 'portal-deployment.yaml').read_text())
service = yaml.safe_load((out / 'portal-service.yaml').read_text())
assert pv['spec']['persistentVolumeReclaimPolicy'] == 'Retain'
assert pv['spec']['local']['path'] == '/data/mateclaw-prod'
assert pvc['spec']['volumeName'] == pv['metadata']['name']
assert pv['spec']['claimRef']['name'] == pvc['metadata']['name']
assert pv['spec']['capacity']['storage'] == pvc['spec']['resources']['requests']['storage']
assert deploy['spec']['replicas'] == 1 and deploy['spec']['strategy']['type'] == 'Recreate'
spec = deploy['spec']['template']['spec']
assert spec['nodeSelector']['kubernetes.io/hostname'] == 'mateclaw-prod-worker1'
assert spec['automountServiceAccountToken'] is False
assert spec['securityContext']['runAsUser'] == 10001
assert all(c['imagePullPolicy'] == 'Never' for c in spec['containers'] + spec['initContainers'])
assert len({c['image'] for c in spec['containers'] + spec['initContainers']}) == 1
ast.parse(spec['initContainers'][0]['args'][0])
app = spec['containers'][0]
assert any(v['name'] == 'db-ca' and v['mountPath'] == '/db-ca' and v['readOnly'] for v in app['volumeMounts'])
assert {v['name'] for v in spec['volumes']} == {'data', 'db-ca', 'browser-shm'}
for probe in ('startupProbe', 'readinessProbe', 'livenessProbe'):
    assert app[probe]['httpGet']['path'].startswith('/portal/actuator/health')
assert service['spec']['selector'] == deploy['spec']['selector']['matchLabels']
assert service['spec']['ports'][0]['nodePort'] == 30080
assert all(r['metadata']['namespace'] == 'mateclaw' for r in (pvc, deploy, service))
print('PORTAL_LAUNCH_VALIDATION_PASS: shell, LF checksums, YAML, local PV, selectors, CA, probes and init Python')
