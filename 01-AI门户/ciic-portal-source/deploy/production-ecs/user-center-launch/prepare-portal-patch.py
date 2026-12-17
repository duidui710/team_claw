#!/usr/bin/env python3
# Read-only cluster inspection, writes a reviewable patch; does not deploy.
import json, subprocess
from pathlib import Path
k=['kubectl','-n','mateclaw']
d=json.loads(subprocess.check_output(k+['get','deploy','mateclaw-server','-o','json']))
c=next(x for x in d['spec']['template']['spec']['containers'] if x['name']=='mateclaw-server')
mounts=[m['mountPath'] for m in c.get('volumeMounts',[])]
if '/app' in mounts or '/app/app.jar' in mounts: raise SystemExit('STOP: production JAR is masked; inspect the mount before release')
refs=c.get('envFrom',[])
if not any(x.get('secretRef',{}).get('name')=='mateclaw-identity-secrets' for x in refs): refs.append({'secretRef':{'name':'mateclaw-identity-secrets'}})
# envFrom is an atomic list: explicitly preserve every existing entry.
patch={'spec':{'template':{'spec':{'containers':[{'name':'mateclaw-server','image':'docker.io/mateclaw/mateclaw-server:1.8.0-prod-20261210-r3','imagePullPolicy':'Never','envFrom':refs}]}}}}
Path('portal-image-env-patch.json').write_text(json.dumps(patch,indent=2))
print('Generated portal-image-env-patch.json; existing envFrom preserved')
