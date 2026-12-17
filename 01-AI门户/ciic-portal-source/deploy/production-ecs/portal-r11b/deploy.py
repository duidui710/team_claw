"""R11b portal-only offline rollout. Python 3.6+, stdlib only. No raw credentials in argv, output or backups."""
import base64
import datetime
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import urllib.request as url

UC, PORTAL = 'user-center-server', 'mateclaw-server'
BASE = 'https://ai-prod.ciic.com'
NODE = 'mateclaw-prod-worker1'
IMAGES = json.loads(Path('images.json').read_text())
K = ['kubectl','-n','mateclaw']

def require(ok, why):
    if not ok:
        raise SystemExit('STOP: '+why)

def kubectl(*args):
    return subprocess.check_output(K+list(args)).decode().strip()

def deployment(name):
    return json.loads(kubectl('get','deployment',name,'-o','json'))

def state(name, obj):
    spec = obj['spec']['template']['spec']
    c, = [x for x in spec['containers'] if x['name']==name]
    require(spec.get('nodeSelector',{}).get('kubernetes.io/hostname')==NODE and
            c.get('imagePullPolicy')=='Never',name+' worker or pull policy differs')
    match = [k for k in ('old','new') if c['image']==IMAGES[name][k]]
    require(len(match)==1,name+' unexpected image')
    current = match[0]
    return current

def check_running(name, obj, version):
    selector = obj['spec']['selector']
    require(not selector.get('matchExpressions') and selector.get('matchLabels'), 'unexpected selector')
    labels = ','.join(k+'='+v for k,v in selector['matchLabels'].items())
    pods = json.loads(kubectl('get','pods','-l',labels,'-o','json'))['items']
    live = [pod for pod in pods if not pod['metadata'].get('deletionTimestamp')]
    require(len(live)==obj['spec'].get('replicas',1)>0,name+' pod count differs')
    for pod in live:
        require(pod['spec'].get('nodeName')==NODE,name+' unexpected node')
        containers=pod['status'].get('containerStatuses',[])
        c, = [c for c in containers if c['name']==name]
        require(c.get('ready'),name+' not ready')
        image_id=c.get('imageID','').split('@')[-1].split('://')[-1]
        require(image_id in (IMAGES[name][version+'_digest'],IMAGES[name][version+'_config']),
                name+' unexpected runtime digest '+image_id)
        print('PASS',name,version,image_id,flush=True)

class NoRedirect(url.HTTPRedirectHandler):
    def redirect_request(self,*args):
        return None
opener=url.build_opener(NoRedirect())

def read(req):
    with opener.open(req,timeout=15) as resp:
        return json.load(resp)

def wait_for(name, check):
    for attempt in range(10):
        try:
            if check():
                print('PASS '+name,flush=True)
                return
        except Exception as exc:
            print('Retry '+name+' '+type(exc).__name__,flush=True)
        if attempt<9: time.sleep(3)
    raise SystemExit('STOP: '+name+' failed. Inspect service and use rollback if necessary.')

def health(name):
    path,port=('/ucenter',30090) if name==UC else ('/portal',30080)
    for origin in ('http://10.13.7.214:'+str(port), BASE):
        uri=origin+path+'/actuator/health'
        wait_for(uri,lambda:read(uri).get('status')=='UP')

def apply(name, obj, target):
    c={'name':name,'image':IMAGES[name][target]}
    patch={'metadata':{'resourceVersion':obj['metadata']['resourceVersion']},
           'spec':{'template':{'spec':{'containers':[c]}}}}
    subprocess.check_call(K+['patch','deployment',name,'--type=strategic','-p',json.dumps(patch)])
    subprocess.check_call(K+['rollout','status','deployment/'+name,'--timeout=5m'])

def main(action):
    require(action in ('preflight','deploy','verify','rollback'),'usage: bash deploy.sh [preflight|deploy|verify|rollback]')
    os.umask(0o077)
    rollback=action=='rollback'
    order=(PORTAL,)
    deployments={n:deployment(n) for n in order}
    versions={n:state(n,deployments[n]) for n in order}
    if not rollback:
        for n in order: check_running(n,deployments[n],versions[n])
    if action=='preflight': return
    if action=='verify': require(all(v=='new' for v in versions.values()),'portal R11b image required for verification')
    target='old' if rollback else 'new'
    if any(v!=target for v in versions.values()):
        backup=Path('backup')/(datetime.datetime.now().strftime('%Y%m%d-%H%M%S-%f')+'-'+str(os.getpid()))
        backup.mkdir(parents=True)
        for n in order: (backup/(n+'.json')).write_text(json.dumps(deployments[n]))
        print('Backup:',backup,flush=True)

    for name in order:
        if versions[name]!=target:
            fresh=deployment(name)
            require(fresh['spec']==deployments[name]['spec'],name+' changed concurrently')
            apply(name,fresh,target)
        current=deployment(name)
        require(state(name,current)==target,name+' unexpected rollout result')
        check_running(name,current,target)
        health(name)
    if not rollback:
        subprocess.check_call([sys.executable,'verify.py'])
    print('PASS '+action+'; check administrator and ordinary account access in browser.')

if __name__=='__main__':
    main(sys.argv[1] if len(sys.argv)>1 else 'deploy')
