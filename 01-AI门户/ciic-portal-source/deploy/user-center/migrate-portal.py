#!/usr/bin/env python3
"""Review/idempotently migrate confirmed Feishu bindings into the local center and isolated portal copy."""
import argparse
import hashlib
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.parse
import urllib.request
import uuid
from configure import ROOT, DEST, read_env


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--apply',action='store_true',help='Apply the reviewed bindings to local test services only')
    args=parser.parse_args();config=read_env(DEST);old=read_env(ROOT/'.env')
    if config.get('UC_AUTHENTICATION_MODE','company')!='feishu-lab':
        raise SystemExit('This historical Feishu migration is unavailable in company mode; confirmed company identity mapping is still required')
    base=config['UC_ISSUER'].rstrip('/')
    if urllib.parse.urlsplit(base).hostname not in ('localhost','127.0.0.1'):raise SystemExit('Migration helper is limited to loopback development')
    if not old.get('SSO_FEISHU_APP_ID') or old['SSO_FEISHU_APP_ID']!=config.get('UC_FEISHU_APP_ID'):raise SystemExit('The original and center Feishu app IDs differ; review the identity domain before importing')
    summary=json.loads((DEST.parent/'portal-inventory-summary.json').read_text())
    inventory_path=ROOT/summary['privateInventory'];inventory=json.loads(inventory_path.read_text())
    if hashlib.sha256(inventory_path.read_bytes()).hexdigest()!=summary['sha256']:raise SystemExit('Inventory digest changed; re-run the read-only inventory')
    users={row['id']:row for row in inventory['users']};groups={};conflicts=[];external_owners={}
    for binding in inventory['externalBindings']:
        if binding['deleted']!='0':continue
        if binding['provider']!='feishu':conflicts.append('unsupported_provider');continue
        owner=binding['user_id'];external=binding['external_id']
        if owner not in users or users[owner]['deleted']!='0':conflicts.append('binding_owner_missing');continue
        if external in external_owners and external_owners[external]!=owner:conflicts.append('external_identity_has_multiple_owners');continue
        external_owners[external]=owner;groups.setdefault(owner,[]).append(binding)
    plan=[]
    for owner,bindings in sorted(groups.items()):
        user=users[owner];domain='feishu-app:'+config['UC_FEISHU_APP_ID']
        proof={'sourceInstance':config['PORTAL_INSTANCE_ID'],'sourceUserId':owner,'identityDomain':domain,
               'bindings':sorted([{'externalId':row['external_id'],'unionId':row['union_id']} for row in bindings],key=lambda row:row['externalId'])}
        digest=hashlib.sha256(json.dumps(proof,sort_keys=True,separators=(',',':')).encode()).hexdigest()
        active=user['enabled'] is True or str(user['enabled']).lower()=='true'
        plan.append({**proof,'evidenceHash':digest,'displayName':user['nickname'] or user['username'],'active':active})
    report={'mode':'apply' if args.apply else 'dry-run','confirmedBindingGroups':len(plan),'conflicts':conflicts,
            'preserves':['portal user IDs','legacy usernames','local enabled restrictions','workspace IDs and memberships','portal roles'],
            'originalPortalModified':False,'realFeishuLoginVerified':False}
    if conflicts:print(json.dumps(report,ensure_ascii=False));raise SystemExit('Conflicts require explicit review; nothing imported')
    if not args.apply:print(json.dumps(report,ensure_ascii=False));return
    if not plan:raise SystemExit('No confirmed Feishu bindings to migrate')
    http=urllib.request.build_opener(urllib.request.ProxyHandler({}),urllib.request.HTTPCookieProcessor(CookieJar()))
    def call(path,form=None,data=None,headers=None):
        headers=dict(headers or {});body=None
        if form is not None:body=urllib.parse.urlencode(form).encode();headers['Content-Type']='application/x-www-form-urlencoded'
        if data is not None:body=json.dumps(data).encode();headers['Content-Type']='application/json'
        try:
            with http.open(urllib.request.Request(base+path,data=body,headers=headers),timeout=8) as response:raw=response.read().decode()
        except Exception:raise SystemExit('Center migration request failed; no credentials or upstream identity fields are printed') from None
        try:return json.loads(raw)
        except json.JSONDecodeError:return raw
    login=call('/login');match=re.search(r'name="_csrf" value="([^"]+)"',login)
    if not match:raise SystemExit('Center login CSRF token missing')
    home=call('/center/session',form={'_csrf':match.group(1),'username':config['UC_ADMIN_USERNAME'],'password':config['UC_ADMIN_PASSWORD']})
    if not isinstance(home,dict) or home.get('identity')!=config['UC_ADMIN_USERNAME']:raise SystemExit('Center administrator login failed')
    csrf={home['csrfHeader']:home['csrfToken']};mappings=[]
    for item in plan:
        result=call('/api/v1/admin/migration/portal-bindings',data=item,headers=csrf)
        center=str(uuid.UUID(result['id']))
        if result.get('category')!='TEST':raise SystemExit('Unexpected center identity category; review before portal mapping')
        mappings.append({'centerId':center,'portalUserId':item['sourceUserId'],'admitted':item['active'],'evidenceHash':item['evidenceHash']})
    path=DEST.parent/'portal'/'confirmed-mappings.tsv';fd=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
    with os.fdopen(fd,'w') as stream:stream.writelines(f"{row['centerId']}\t{row['portalUserId']}\t{str(row['admitted']).lower()}\n" for row in mappings)
    env=os.environ.copy();env.update(INVENTORY_DB_USERNAME=old.get('SPRING_DATASOURCE_USERNAME','sa'),INVENTORY_DB_PASSWORD=old.get('SPRING_DATASOURCE_PASSWORD',''))
    jars=sorted((Path.home()/'.m2/repository/com/h2database/h2').glob('*/h2-*.jar'))
    java=Path(os.environ.get('JAVA_HOME','/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'))/'bin/java'
    command=[str(java),'--class-path',str(jars[-1]),str(ROOT/'deploy/user-center/tools/ApplyPortalMappings.java'),str(DEST.parent/'portal'),str(path)]
    applied=subprocess.run(command,cwd=ROOT,env=env,text=True,capture_output=True)
    if applied.returncode:
        fd=os.open(DEST.parent/'portal'/'mapping-error.log',os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
        with os.fdopen(fd,'w') as stream:stream.write(applied.stderr)
        raise SystemExit('Center import is retained idempotently; portal mapping failed. Inspect private diagnostic and retry after repair')
    report.update(mappings=mappings,portalMappingCommitted=True)
    output=DEST.parent/'portal-migration.json';output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({**report,'mappings':[{'portalUserId':row['portalUserId'],'centerId':row['centerId'],'admitted':row['admitted']} for row in mappings]},ensure_ascii=False))


if __name__=='__main__':main()
