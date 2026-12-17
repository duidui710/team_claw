#!/usr/bin/env python3
"""Render two owned observer bootstrap resources; no gateway apply or embedded secret."""
import argparse,json,pathlib,re
from urllib.parse import urlsplit

def bundle(c):
    expected={'namespace','managedBy','capturePlugin','artifactUrl','collectorCluster','collectorAuthority'}
    if set(c)!=expected or any(not isinstance(v,str) or not v or '\n' in v for v in c.values()):raise ValueError('Exact non-secret observer settings required')
    for field in ('namespace','managedBy','capturePlugin'):
        if not re.fullmatch(r'[a-z0-9](?:[a-z0-9-]*[a-z0-9])?',c[field]) or len(c[field])>(54 if field=='capturePlugin' else 63):raise ValueError('Invalid observer name')
    u=urlsplit(c['artifactUrl'])
    if u.scheme not in ('http','https') or not u.hostname or u.username or u.password or u.query or u.fragment or not re.fullmatch(r'.*/[a-f0-9]{64}\.wasm',u.path):raise ValueError('Immutable SHA artifact URL required')
    if not re.fullmatch(r'outbound\|[1-9][0-9]{0,4}\|\|[a-z0-9.-]+',c['collectorCluster']) or int(c['collectorCluster'].split('|')[1])>65535:raise ValueError('Invalid explicit collector cluster')
    if not re.fullmatch(r'[a-z0-9.-]+(?::[1-9][0-9]{0,4})?',c['collectorAuthority']):raise ValueError('Invalid collector authority')
    config={'four_views':True,'routes':{},'capabilities':{},'revisions':{},'consumers':{},'request_body_limits':{},'response_body_limits':{},'collector_cluster':c['collectorCluster'],'collector_authority':c['collectorAuthority']}
    digest=u.path.rsplit('/',1)[-1][:-5];items=[]
    for role,phase,priority in [('client','AUTHN',2000),('upstream','STATS',-100)]:
        cfg=dict(config,**({'capture_role':'upstream','accept_signed_scope':True} if role=='upstream' else {}))
        items.append({'apiVersion':'extensions.higress.io/v1alpha1','kind':'WasmPlugin','metadata':{'name':c['capturePlugin']+('-upstream' if role=='upstream' else ''),'namespace':c['namespace'],'labels':{'platform.ciic.com/managed-by':c['managedBy']}},'spec':{'url':c['artifactUrl'],'sha256':digest,'phase':phase,'priority':priority,'failStrategy':'FAIL_OPEN','defaultConfigDisable':False,'defaultConfig':cfg,'vmConfig':{'env':[{'name':'PLATFORM_CAPTURE_KEY','valueFrom':'HOST'}]}}})
    return {'apiVersion':'v1','kind':'List','items':items}
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('settings',type=pathlib.Path);p.add_argument('--output',type=pathlib.Path);args=p.parse_args()
    try:out=bundle(json.loads(args.settings.read_text()))
    except Exception:raise SystemExit('Invalid non-secret four-view observer settings') from None
    encoded=json.dumps(out,indent=2)+'\n'
    if args.output:args.output.write_text(encoded);print('Observer bootstrap declarations written; not applied')
    else:print(encoded)
if __name__=='__main__':main()
