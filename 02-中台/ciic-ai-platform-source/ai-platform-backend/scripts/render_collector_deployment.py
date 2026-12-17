#!/usr/bin/env python3
"""Collector declarations for legacy and isolated shared-durable intake. Nothing is applied."""
import argparse, json, pathlib, re
from urllib.parse import urlsplit

def bundle(c):
    expected = {'namespace','image','secretName','backendCaConfigMap','backendEventUrl','storageClass'}
    optional={'openaiInterfaces','openaiCacheInterfaces','profileSync','durableSharedClaim'}
    shared='durableSharedClaim' in c
    if shared:
        expected.remove('storageClass')
        expected.add('durableSharedClaim')
        optional.remove('durableSharedClaim')
        optional.update({'durableMaxBytes','durableMaxEvents'})
    if set(c)-optional != expected or not all(isinstance(c[k],str) and c[k] for k in expected) or any('.invalid' in v or 'REPLACE' in v for v in c.values() if isinstance(v,str)):
        raise ValueError('Replace non-secret settings placeholders')
    profiles={}
    if type(c.get('profileSync',False)) is not bool:raise ValueError('Invalid profile synchronization setting')
    for name in ['openaiInterfaces','openaiCacheInterfaces']:
        interfaces=c.get(name,[])
        if not isinstance(interfaces,list) or len(interfaces)>128 or any(not isinstance(i,str) or not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]{0,63}',i) for i in interfaces) or len(interfaces)!=len(set(interfaces)):
            raise ValueError('Invalid explicit OpenAI interface profiles')
        profiles[name]=interfaces
    if set(profiles['openaiInterfaces']) & set(profiles['openaiCacheInterfaces']):
        raise ValueError('Conflicting usage profiles')
    for field in expected - {'image','backendEventUrl'}:
        if not re.fullmatch(r'[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?',c[field]) or len(c[field])>63 or '..' in c[field]:
            raise ValueError('Invalid resource name')
    if '.' in c['namespace'] or not re.fullmatch(r'[A-Za-z0-9._:/-]+@sha256:[a-f0-9]{64}', c['image']):
        raise ValueError('Invalid namespace or immutable image')
    u=urlsplit(c['backendEventUrl'])
    if u.scheme!='https' or not u.hostname or u.username or u.password or u.query or u.fragment or u.path!='/internal/v1/call-events':
        raise ValueError('Explicit HTTPS event endpoint required')
    ns=c['namespace']; legacy='ai-platform-collector'; name=legacy+'-durable' if shared else legacy
    if shared:
        for value, low, high in ((c.get('durableMaxBytes',256*1024*1024), 128*1024*1024, 1024*1024*1024),
                                 (c.get('durableMaxEvents',10000), 5000, 100000)):
            if type(value) is not int or not low <= value <= high:
                raise ValueError('Invalid durable spool limit')
    if shared and c['durableSharedClaim'] in {legacy, name}:
        raise ValueError('Supply a dedicated pre-provisioned CephFS claim')
    labels={'app.kubernetes.io/name':name}
    def obj(api,kind,**body):
        return dict(apiVersion=api,kind=kind,metadata={'name':name,'namespace':ns},**body)
    env={
        'CAPTURE_PROFILE_SYNC':'true' if c.get('profileSync',False) else 'false',
        'CAPTURE_CERT_FILE':'/var/run/capture/tls.crt','CAPTURE_PRIVATE_KEY_FILE':'/var/run/capture/tls.key',
        'CAPTURE_CLIENT_CA_FILE':'/var/run/capture/client-ca.crt','CAPTURE_TOKEN_FILE':'/var/run/capture/capture-token',
        'CAPTURE_SPOOL_KEY_FILE':'/var/run/capture/spool-key','CAPTURE_BACKEND_TOKEN_FILE':'/var/run/capture/backend-token',
        'CAPTURE_BACKEND_CA_FILE':'/var/run/backend-ca/ca.crt','CAPTURE_BACKEND_URL':c['backendEventUrl'],
        # Create an owned child directory inside the fsGroup-writable PVC mount.
        'CAPTURE_SPOOL_DIR':'/var/lib/capture/state','CAPTURE_PORT':'18872','CAPTURE_MAX_BYTES':'67108864','CAPTURE_MAX_EVENTS':'10000'}
    if shared:
        env['CAPTURE_MAX_BYTES']=str(c.get('durableMaxBytes',256*1024*1024))
        env['CAPTURE_MAX_EVENTS']=str(c.get('durableMaxEvents',10000))
    for profile_name,env_name in [('openaiInterfaces','CAPTURE_OPENAI_INTERFACES'),('openaiCacheInterfaces','CAPTURE_OPENAI_CACHE_INTERFACES')]:
        if profiles[profile_name]: env[env_name]=','.join(profiles[profile_name])
    probe={'exec':{'command':['python','-m','collector.service','--healthcheck']},'timeoutSeconds':3,'periodSeconds':5,'failureThreshold':3}
    manifest={'apiVersion':'v1','kind':'List','items':[
        obj('v1','Service',spec={'selector':labels,'ports':[{'name':'capture-tls','port':18872,'targetPort':'capture-tls'}]}),
        obj('apps/v1','Deployment',spec={'replicas':1,'strategy':{'type':'Recreate'},'selector':{'matchLabels':labels},
            'template':{'metadata':{'labels':labels},'spec':{'automountServiceAccountToken':False,'terminationGracePeriodSeconds':30,
            'securityContext':{'runAsNonRoot':True,'runAsUser':10001,'runAsGroup':10001,'fsGroup':10001,'seccompProfile':{'type':'RuntimeDefault'}},
            'containers':[{'name':'collector','image':c['image'],'ports':[{'name':'capture-tls','containerPort':18872}],
                'env':[{'name':k,'value':v} for k,v in env.items()],
                'securityContext':{'readOnlyRootFilesystem':True,'allowPrivilegeEscalation':False,'capabilities':{'drop':['ALL']}},
                'resources':{'requests':{'cpu':'100m','memory':'128Mi'},'limits':{'cpu':'1','memory':'512Mi'}},
                'startupProbe':dict(probe,failureThreshold=12),'livenessProbe':dict(probe,failureThreshold=6),'readinessProbe':probe,
                'volumeMounts':[{'name':'spool','mountPath':'/var/lib/capture'},
                    {'name':'identity','mountPath':'/var/run/capture','readOnly':True},
                    {'name':'backend-ca','mountPath':'/var/run/backend-ca','readOnly':True}]}],
            'volumes':[{'name':'spool','persistentVolumeClaim':{'claimName':name}},
                       {'name':'identity','secret':{'secretName':c['secretName'],'defaultMode':288}},
                       {'name':'backend-ca','configMap':{'name':c['backendCaConfigMap']}}]}}})]}

    if shared:
        # Do not create or mutate the legacy PVC, Deployment or Service. The
        # caller supplies a claim on audited, independently replicated CephFS.
        service,deployment=manifest['items']
        deployment['spec'].update(replicas=2, minReadySeconds=5, strategy={
            'type':'RollingUpdate','rollingUpdate':{'maxSurge':0,'maxUnavailable':1}})
        pod=deployment['spec']['template']['spec']
        pod['affinity']={'podAntiAffinity':{'requiredDuringSchedulingIgnoredDuringExecution':[
            {'topologyKey':'kubernetes.io/hostname','labelSelector':{'matchLabels':labels}}]}}
        pod['volumes'][0]['persistentVolumeClaim']['claimName']=c['durableSharedClaim']
        pod['volumes'].append({'name':'pod-health','emptyDir':{}})
        container=pod['containers'][0]
        container['env'] += [{'name':'CAPTURE_DURABLE_SHARED','value':'true'},
                             {'name':'CAPTURE_HEALTH_DIR','value':'/var/run/capture-health'}]
        container['volumeMounts'].append({'name':'pod-health','mountPath':'/var/run/capture-health'})
        manifest['items']=[service,deployment,obj('policy/v1','PodDisruptionBudget',
            spec={'minAvailable':1,'selector':{'matchLabels':labels}})]
    else:
        manifest['items'].insert(0,obj('v1','PersistentVolumeClaim',spec={
            'accessModes':['ReadWriteOnce'],'storageClassName':c['storageClass'],
            'resources':{'requests':{'storage':'1Gi'}}}))
    return manifest

def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('settings',type=pathlib.Path);parser.add_argument('--output',type=pathlib.Path)
    args=parser.parse_args()
    try: data=bundle(json.loads(args.settings.read_text()))
    except Exception: raise SystemExit('Invalid collector settings; check names, fixed image and HTTPS endpoint') from None
    if args.output: args.output.write_text(json.dumps(data,indent=2)+'\n');print('Collector declarations written; not applied')
    else: print(json.dumps(data,indent=2))
if __name__=='__main__':main()
