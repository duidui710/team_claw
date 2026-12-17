#!/usr/bin/env python3
# Generate exact data/spec restoration including removal of keys added by this release.
import json,subprocess
from pathlib import Path
root=Path('../backup'); k=['kubectl','-n','mateclaw']
for kind,name,filename,field in [('configmap','mateclaw-config','portal-configmap.json','data'),('deployment','mateclaw-server','portal-deployment.json','spec')]:
 old=json.loads((root/filename).read_text())[field]
 current=json.loads(subprocess.check_output(k+['get',kind,name,'-o','json']))[field]
 def restore(a,b):
  if not isinstance(a,dict) or not isinstance(b,dict):return a
  return {**{key:None for key in b if key not in a},**{key:restore(value,b.get(key)) for key,value in a.items()}}
 Path('rollback-'+kind+'.json').write_text(json.dumps({field:restore(old,current)},indent=2))
print('Rollback patches created; review before applying. Database compatibility must be assessed separately.')
