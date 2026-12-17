"""Run against an unpacked control archive, never a real cluster."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import os
from unittest.mock import patch

sys.path.insert(0,str(Path.cwd()))
import deploy as d

names=(d.UC,d.PORTAL)
state={}
secret=None
changes=[]
for n in names:
    container={'name':n,'image':d.IMAGES[n]['old'],'imagePullPolicy':'Never','env':[{'name':'UNCHANGED','value':'existing'}]}
    state[n]={'metadata':{'resourceVersion':'10'},'spec':{'replicas':1,'selector':{'matchLabels':{'app':n}},
             'template':{'spec':{'containers':[container],'nodeSelector':{'kubernetes.io/hostname':d.NODE}}}}}
before=copy.deepcopy(state)

def get(*args):
    assert args[0]=='get'
    if args[1]=='secret': return json.dumps(secret) if secret else ''
    if args[1]=='deployment':return json.dumps(state[args[2]])
    assert args[1]=='pods'
    n=args[3].split('=')[1]
    v=d.state(n,state[n])
    return json.dumps({'items':[{'metadata':{},'spec':{'nodeName':d.NODE},'status':{'containerStatuses':[
       {'name':n,'ready':True,'imageID':'containerd://'+d.IMAGES[n][v+'_digest']}]}}]})
def create(cmd,**kw):
    global secret
    assert secret is None and cmd[-3:]==['create','-f','-']
    obj=json.loads(kw['input'])
    secret={'metadata':obj['metadata'],'data':{d.KEY:d.base64.b64encode(obj['stringData'][d.KEY].encode()).decode()}}
    return type('Result',(),{'returncode':0})()

def execute(cmd):
    if cmd[-1]=='verify.py' or 'rollout' in cmd:return
    assert cmd[3]=='patch'
    n=cmd[5]
    changes.append(n)
    change=json.loads(cmd[-1])
    assert change['metadata']==state[n]['metadata']
    patch=change['spec']['template']['spec']['containers'][0]
    container=state[n]['spec']['template']['spec']['containers'][0]
    container['image']=patch['image']
    if patch['env'][0].get('$patch')=='delete':
        container['env'].remove(d.ENV)
    else:container['env']+=patch['env']

with tempfile.TemporaryDirectory() as folder, patch.object(d,'kubectl',get),patch.object(d.subprocess,'run',create),patch.object(d.subprocess,'check_call',execute),patch.object(d,'health'),patch.object(d,'wait_for') as gate:
    os.chdir(folder)
    d.main('preflight')
    assert not changes and not secret
    gate.side_effect=SystemExit('simulate failed scope')
    try:d.main('deploy')
    except SystemExit as e:assert 'simulate' in str(e)
    assert changes==[d.UC]
    gate.side_effect=None
    d.main('deploy')
    d.main('deploy')
    d.main('verify')
    assert changes==list(names)
    d.main('rollback')
    assert state==before and changes==list(names)+list(reversed(names))
    state[d.UC]['spec']['template']['spec']['containers'][0]['image']='unrelated'
    try:d.main('deploy')
    except SystemExit as e:assert 'unexpected image' in str(e)
    else:raise AssertionError('foreign image accepted')
    print('PASS mock preflight, partial rollout, resume, idempotence, rollback, foreign baseline rejection')
