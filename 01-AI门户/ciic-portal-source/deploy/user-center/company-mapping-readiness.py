#!/usr/bin/env python3
"""Prepare/review company mapping inputs. Never writes identity mappings.

Structural review cannot verify company authentication provenance or authorize
an account transfer. Missing company evidence always remains an explicit gate.
"""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import re
import uuid
from configure import ROOT,DEST,read_env
from local_control import CenterAdmin,LocalFailure,private_write
from portal_control import h2_tool,probe

FORMAT='company-portal-mapping-review-v1'


def digest(value):
    return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()).hexdigest()


def subjects(snapshot):
    result={}
    for user in snapshot['users']:
        local=user['id'];members=[row for row in snapshot['memberships'] if row['user_id']==local]
        workspaces={row['workspace_id'] for row in members}
        owned=[row for row in snapshot['workspaces'] if row['owner_id']==local or row['id'] in workspaces]
        mapped=[row for row in snapshot['mappings'] if row['user_id']==local]
        result[local]={'user':user,'memberships':members,'workspaces':owned,'mappings':mapped,
                       'expectedPortalIdentitySha256':digest({'user':user,'memberships':members,'workspaces':owned,'mappings':mapped})}
    return result


def draft(snapshot,instance):
    return {'format':FORMAT,'portalInstanceId':instance,'portalSnapshotSha256':digest(snapshot),
            'reviewer':None,'approvalReference':None,
            'mappings':[{'portalUserId':local,'expectedPortalIdentitySha256':item['expectedPortalIdentitySha256'],
                         'centerUserId':None,'companyEvidenceReference':None,
                         'admitted':bool(item['user']['enabled'])}
                        for local,item in subjects(snapshot).items() if item['user']['deleted']=='0']}


def review(document,snapshot,instance):
    errors=[];people=subjects(snapshot);local_seen=set();center_seen=set()
    def issue(code,row=None):errors.append({'code':code,**({'row':row} if row is not None else {})})
    if not isinstance(document,dict):return [{'code':'review_must_be_object'}]
    if set(document)!={'format','portalInstanceId','portalSnapshotSha256','reviewer','approvalReference','mappings'}:
        issue('unexpected_or_missing_review_fields')
    if document.get('format')!=FORMAT:issue('review_format_mismatch')
    if document.get('portalInstanceId')!=instance:issue('portal_instance_mismatch')
    if document.get('portalSnapshotSha256')!=digest(snapshot):issue('portal_snapshot_changed')
    for field in ('reviewer','approvalReference'):
        if not isinstance(document.get(field),str) or not document[field].strip():issue(field+'_required')
    rows=document.get('mappings')
    if not isinstance(rows,list) or not rows:issue('explicit_mapping_rows_required');return errors
    for index,row in enumerate(rows,1):
        if not isinstance(row,dict) or set(row)!={'portalUserId','expectedPortalIdentitySha256','centerUserId','companyEvidenceReference','admitted'}:
            issue('unexpected_or_missing_mapping_fields',index);continue
        local=row['portalUserId'];center=row['centerUserId']
        if not isinstance(local,str) or not re.fullmatch(r'[1-9][0-9]{0,18}',local):issue('invalid_portal_user_id',index);continue
        if local in local_seen:issue('duplicate_portal_user_id',index)
        local_seen.add(local)
        try:
            if not isinstance(center,str) or str(uuid.UUID(center))!=center:raise ValueError()
        except ValueError:issue('canonical_center_uuid_required',index);continue
        if center in center_seen:issue('duplicate_center_user_id',index)
        center_seen.add(center)
        item=people.get(local)
        if item is None or item['user']['deleted']!='0':issue('portal_user_missing_or_deleted',index);continue
        if row['expectedPortalIdentitySha256']!=item['expectedPortalIdentitySha256']:issue('portal_identity_baseline_changed',index)
        if type(row['admitted']) is not bool:issue('explicit_admitted_boolean_required',index)
        if row['admitted'] and not item['user']['enabled']:issue('disabled_local_user_cannot_be_admitted',index)
        active_workspaces={workspace['id'] for workspace in item['workspaces'] if workspace['deleted']=='0'}
        if not any(member['deleted']=='0' and member['workspace_id'] in active_workspaces for member in item['memberships']):
            issue('active_workspace_membership_missing',index)
        if not isinstance(row['companyEvidenceReference'],str) or not row['companyEvidenceReference'].strip():issue('company_evidence_reference_required',index)
        for mapping in snapshot['mappings']:
            if mapping['center_user_id']==center or mapping['user_id']==local:
                if mapping['center_user_id']!=center or mapping['user_id']!=local:issue('existing_mapping_conflict',index)
                elif not mapping['initialized'] or mapping['admitted']!=row['admitted']:issue('existing_mapping_state_requires_separate_review',index)
    return errors


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--portal-root',type=Path,default=DEST.parent/'portal')
    parser.add_argument('--review',type=Path,help='Structurally inspect an explicit review document; this does not authorize application')
    args=parser.parse_args();config=read_env(DEST)
    before=probe(args.portal_root);snapshot=json.loads(h2_tool('PortalMappingInventory.java',args.portal_root));after=probe(args.portal_root)
    if before['businessDigest']!=after['businessDigest']:raise LocalFailure('Identity baseline changed during inventory; rerun before reviewing')
    policy=None;policy_error=None
    try:
        admin=CenterAdmin();admin.login();policy=admin.call('/api/v1/admin/authentication-policy')
    except LocalFailure:policy_error='company_authentication_policy_unavailable'
    template=draft(snapshot,config['PORTAL_INSTANCE_ID']);problems=[]
    if args.review:
        try:document=json.loads(args.review.read_text());problems=review(document,snapshot,config['PORTAL_INSTANCE_ID'])
        except (json.JSONDecodeError,UnicodeError):raise LocalFailure('Review document is not valid UTF-8 JSON') from None
    else:document=None
    blockers=['company_identity_provenance_and_trusted_correspondence_not_verified']
    if policy_error:blockers.append(policy_error)
    elif not (policy.get('mode')=='company' and policy.get('upstreamConfigured') and policy.get('configurationCurrent') and policy.get('businessLoginEnabled')):
        blockers.append('company_authentication_not_configured_or_current')
    if document is None:blockers.append('human_review_document_missing')
    if problems:blockers.append('review_document_has_conflicts')
    folder=DEST.parent/('company-mapping-preflight-'+uuid.uuid4().hex[:10]);folder.mkdir(mode=0o700)
    for name,value in [('portal-identity-snapshot.json',snapshot),('review-template.json',template)]:
        private_write(folder/name,(json.dumps(value,ensure_ascii=False,indent=2)+'\n').encode())
    if document is not None:private_write(folder/'submitted-review.json',(json.dumps(document,ensure_ascii=False,indent=2)+'\n').encode())
    report={'checkedAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'readOnly':True,
            'portalRoot':str(args.portal_root.resolve().relative_to(ROOT)),'portalInstanceId':config['PORTAL_INSTANCE_ID'],
            'portalSnapshotSha256':digest(snapshot),'counts':{key:len(value) for key,value in snapshot.items()},
            'companyPolicy':policy,'reviewProvided':document is not None,'structuralReviewValid':document is not None and not problems,
            'reviewProblems':problems,'blockers':blockers,'existingMappingsRequireCompanyProvenanceReview':len(snapshot['mappings']),
            'identityBaselineUnchanged':True,'mappingApplied':False,'companyLoginVerified':False,'formalMappingReady':False,
            'toolSha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'inventoryToolSha256':hashlib.sha256((ROOT/'deploy/user-center/tools/PortalMappingInventory.java').read_bytes()).hexdigest()}
    private_write(folder/'report.json',(json.dumps(report,ensure_ascii=False,indent=2)+'\n').encode())
    print(json.dumps({'report':str((folder/'report.json').relative_to(ROOT)),'counts':report['counts'],
                      'structuralReviewValid':report['structuralReviewValid'],'blockers':blockers,'mappingApplied':False},ensure_ascii=False))


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError) as error:raise SystemExit(str(error)) from None
