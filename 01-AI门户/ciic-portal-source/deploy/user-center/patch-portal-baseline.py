#!/usr/bin/env python3
"""Build a constrained identity hotfix of the retained V178 binary; qualify before selection.

The original binary stays immutable. This is an explicit binary hotfix, not a
reconstruction of the old source tree or a database downgrade.
"""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import zipfile
import xml.etree.ElementTree as ET
from configure import ROOT, DEST
from local_control import LocalFailure, private_write
from portal_control import IDENTITY_HOTFIX_ENTRIES,known_identity_hotfix,retired_identity_candidate
from pat_stream_qualification import IDLE_PAT_CHECKS,qualify_idle_pat
from electron_joint_qualification import ELECTRON_CHECKS,qualify_electron

SOURCES={entry:ROOT/'mateclaw-server/src/main/java'/(entry.removeprefix('BOOT-INF/classes/').removesuffix('.class')+'.java') for entry in IDENTITY_HOTFIX_ENTRIES}


def digest(path):
    with path.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()


def saved(sha):
    if not re.fullmatch(r'[a-f0-9]{64}',sha):raise LocalFailure('Expected a SHA-256 artifact identity')
    folder=DEST.parent/'compatible-baselines'/sha
    jar=folder/'mateclaw-server.jar';manifest=json.loads((folder/'manifest.json').read_text())
    if manifest['sha256']!=sha or digest(jar)!=sha:raise LocalFailure('Compatibility artifact digest mismatch')
    return jar,manifest


def build():
    active=json.loads((DEST.parent/'compatible-baseline-active.json').read_text())
    if not active.get('retired') or active.get('portalSchemaVersion')!=178:
        raise LocalFailure('Only the explicitly retired V178 candidate can receive this hotfix')
    base,unused=saved(active['sha256'])
    current=DEST.parent/'portal-build/mateclaw-server-1.8.0.jar';current_sha=digest(current)
    protocol=json.loads((DEST.parent/'latest-app-login-evidence.json').read_text())
    if not protocol.get('passed') or not protocol.get('getChatDisableDenial') or not protocol['artifacts']['portal'].endswith('-'+current_sha+'.jar'):
        raise LocalFailure('The donor build needs passing real GET chat protocol evidence')
    if any(x.get('responseStatus')!=401 for x in protocol['getChatDisableDenial'].values()):
        raise LocalFailure('The donor build has not demonstrated GET revocation HTTP 401')
    fd,name=tempfile.mkstemp(prefix='.baseline-hotfix-',suffix='.jar',dir=DEST.parent);os.close(fd);temporary=Path(name)
    try:
        with zipfile.ZipFile(base) as old,zipfile.ZipFile(current) as donor:
            names=old.namelist()
            # Boot's empty BOOT.SF marker is not a cryptographic signature.
            signed=[n for n in names if re.search(r'^META-INF/[^/]+\.(SF|RSA|DSA)$',n,re.I)
                    and not (n=='META-INF/BOOT.SF' and old.read(n)==b'')]
            if len(names)!=len(set(names)) or signed:
                raise LocalFailure('Duplicate or signed JAR entries cannot be patched by this local tool')
            libraries={n for n in names if n.startswith('BOOT-INF/lib/') and not n.endswith('/')}
            other={n for n in donor.namelist() if n.startswith('BOOT-INF/lib/') and not n.endswith('/')}
            if libraries!=other or any(old.read(n)!=donor.read(n) for n in libraries):
                raise LocalFailure('The donor and baseline dependency libraries differ; do not reuse compiled bytecode')
            for type_name in ('common/result/R','exception/MateClawException','i18n/I18nService','skill/lifecycle/ConfirmRequiredException',
                              'auth/service/AuthService','auth/service/UserProvisioningService','auth/center/PortalOidcUser',
                              'auth/center/PortalRenderPrincipal','auth/pat/PersonalAccessTokenEntity','auth/center/PortalConnectionCredentials$Credential',
                              'auth/center/PortalMappings','auth/center/PortalIdentityState'):
                entry='BOOT-INF/classes/vip/mate/'+type_name+'.class'
                if old.read(entry)!=donor.read(entry):raise LocalFailure('An identity-patch application dependency changed')
            replacements={entry:donor.read(entry) for entry in sorted(IDENTITY_HOTFIX_ENTRIES) if old.read(entry)!=donor.read(entry)}
            if not replacements:raise LocalFailure('No declared identity hotfix exists in the donor')
            for entry,replacement in replacements.items():
                compiled=DEST.parent/'portal-build/classes'/entry.removeprefix('BOOT-INF/classes/')
                if compiled.read_bytes()!=replacement:raise LocalFailure('Compiled identity class and donor artifact do not match')
            reports={}
            for suite,test_name in [('PortalAuthMeIdentityTest','renderSessionKeepsCallerCenterIdAndLocalRole'),
                                    ('PortalIdentityIntegrationTest','delegatedRenderingCannotFollowAReusedUsernameAndRespectsLocalDisable')]:
                report=DEST.parent/'portal-build/surefire-reports'/('TEST-vip.mate.auth.center.'+suite+'.xml');tree=ET.parse(report).getroot()
                if any(int(tree.attrib.get(k,0)) for k in ('failures','errors','skipped')) or not any(x.get('name')==test_name for x in tree.findall('testcase')):
                    raise LocalFailure('Required identity/rendering regression evidence is missing or failing')
                reports[suite]={'sha256':digest(report),'tests':int(tree.attrib['tests'])}
            if protocol['checks'].get('pat_identity_endpoint_reports_same_center_user_as_cookie_on_both_nodes')!='passed':
                raise LocalFailure('The donor must report the same center ID for real Cookie and PAT requests')
            with zipfile.ZipFile(temporary,'w') as output:
                output.comment=old.comment
                for item in old.infolist():
                    if item.filename in replacements:output.writestr(item,replacements[item.filename])
                    else:
                        with old.open(item) as source,output.open(item,'w') as target:shutil.copyfileobj(source,target)
        with zipfile.ZipFile(base) as old,zipfile.ZipFile(temporary) as new:
            changed=[n for n in old.namelist() if old.read(n)!=new.read(n)]
            if old.namelist()!=new.namelist() or set(changed)!=set(replacements):
                raise LocalFailure('Hotfix changed something outside the declared identity classes')
            if any('/V179__' in n for n in new.namelist()):raise LocalFailure('Hotfix accidentally upgraded the baseline migrations')
        sha=digest(temporary);folder=DEST.parent/'compatible-baselines'/sha;folder.mkdir(mode=0o700,parents=True,exist_ok=True)
        target=folder/'mateclaw-server.jar'
        if target.exists():
            if digest(target)!=sha:raise LocalFailure('Existing hotfix artifact has changed')
        else:temporary.chmod(0o400);os.replace(temporary,target)
        manifest={'createdAt':datetime.datetime.now(datetime.timezone.utc).isoformat(),'artifact':str(target.relative_to(ROOT)),
                  'sha256':sha,'portalSchemaVersion':178,'identityModeRequired':'user-center','retired':False,'rollbackVerified':False,
                  'companyLoginVerified':False,'originalLocalModeIsNotARollbackTarget':True,
                  'hotfix':{'baseSha256':active['sha256'],'donorSha256':current_sha,'patchFamily':'user-center-render-identity-v2',
                            'entries':{entry:{'classSha256':hashlib.sha256(value).hexdigest(),'sourceSha256':digest(SOURCES[entry]),'sourceFile':SOURCES[entry].name} for entry,value in replacements.items()},
                            'builderSha256':digest(Path(__file__)),'identicalDependencyLibraries':True,'onlyDeclaredEntriesChanged':True,'regressionEvidence':reports}}
        if not (folder/'manifest.json').exists():
            private_write(folder/'manifest.json',(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n').encode())
            for entry in replacements:private_write(folder/SOURCES[entry].name,SOURCES[entry].read_bytes())
            private_write(folder/'patch-portal-baseline.py',Path(__file__).read_bytes())
        retirement=DEST.parent/('retired-baseline-'+active['sha256']+'.json')
        if not retirement.exists():private_write(retirement,(json.dumps(active,ensure_ascii=False,indent=2)+'\n').encode())
        print(json.dumps({'candidateSha256':sha,'selected':False,'schemaVersion':178,'changedEntries':sorted(replacements)},ensure_ascii=False))
    finally:
        if temporary.exists():temporary.unlink()


def select(sha,evidence_path):
    if retired_identity_candidate(sha):raise LocalFailure('This artifact is permanently retired; historical green evidence cannot restore it')
    jar,manifest=saved(sha);path=evidence_path.resolve()
    if path.name!='evidence.json' or not re.fullmatch(r'protocol-[a-f0-9]{10}',path.parent.name) or path.parent.parent!=DEST.parent.resolve():
        raise LocalFailure('Qualification needs private protocol evidence from this deployment')
    result=json.loads(path.read_text())
    required=('actual_pending_get_chat_closes_on_both_nodes_after_disable','old_get_chat_work_cannot_read_fixture_after_reenable',
              'actual_model_generating_chat_sse_closes_on_both_nodes_after_disable','old_chat_work_cannot_read_fixture_after_reenable')
    if not result.get('passed') or not result['artifacts']['portal'].endswith('-'+sha+'.jar') or not all(result['checks'].get(k)=='passed' for k in required):
        raise LocalFailure('The protocol result did not verify this exact candidate')
    get_results=result['getChatDisableDenial']
    if set(get_results)!={'19100','19102'} or not all(x.get('responseStatus')==401 and 0<=x['seconds']<=60 for x in get_results.values()):
        raise LocalFailure('GET revocation did not return HTTP 401 within its deadline')
    outcomes=result['oldChatDelegationOutcome']['holdOutcomes']
    expected={'protocol-hold-19100','protocol-hold-19102','protocol-get-hold-19100','protocol-get-hold-19102'}
    pat_check='actual_pat_post_and_get_chat_execute_positive_read_tools_on_both_nodes'
    transport={'bearerSupplied':True,'cookieSupplied':False,'csrfSupplied':False}
    if pat_check in result['checks']:
        if not all(result['checks'].get(k)=='passed' for k in (pat_check,'actual_pat_chat_sse_closes_on_both_nodes_after_disable',
                       'actual_pat_get_chat_closes_on_both_nodes_after_disable','old_pat_chat_work_cannot_read_fixture_after_reenable')):
            raise LocalFailure('PAT protocol coverage is incomplete')
        for field in ('patChatStreamDisableDenial','patGetChatDisableDenial'):
            values=result[field]
            if set(values)!={'19100','19102'} or not all(0<=x['seconds']<=60 and x.get('credentialTransport')==transport for x in values.values()):
                raise LocalFailure('PAT connections need independent Bearer-only evidence on both nodes')
        if not all(x.get('responseStatus')==401 for x in result['patGetChatDisableDenial'].values()):
            raise LocalFailure('Pending PAT GET requests did not return HTTP 401')
        expected.update(f'protocol-{kind}hold-{port}' for kind in ('pat-','pat-get-') for port in (19100,19102))
    if set(outcomes)!=expected or not all(x['started'] and x['denied'] and not x['proofSeen'] and not x['timedOut'] for x in outcomes.values()):
        raise LocalFailure('Each old task must demonstrate tool denial, not an assumed cancellation')
    single_check='single_pat_revoke_closes_pat_post_and_get_on_both_nodes'
    if single_check in result['checks']:
        required_single=(single_check,'single_pat_revoke_preserves_cookie_other_pat_and_center_identity',
                         'replacement_pat_does_not_restore_individually_revoked_pat','single_pat_old_tools_denied_while_cookie_tools_still_read')
        if not all(result['checks'].get(k)=='passed' for k in required_single):raise LocalFailure('Individual PAT revocation checks are incomplete')
        single=result['singlePatRevocation']
        for field in ('post','get'):
            values=single[field]
            if set(values)!={'19100','19102'} or not all(0<=x['seconds']<=60 and x['credentialTransport']==transport for x in values.values()):
                raise LocalFailure('Individual PAT connections lack independent Bearer evidence')
        if not all(x['responseStatus']==401 for x in single['get'].values()):raise LocalFailure('Individually revoked GET requests must return 401')
        if not single.get('centerIdentityUnchanged') or not single.get('originalCookiePreserved') or not single.get('replacementDidNotRestoreOldPat'):
            raise LocalFailure('Individual PAT revocation changed another identity or revived the old token')
        if set(single['apiStatuses'])!={'19100','19102'} or not all(x=={'cookie':200,'otherPat':200,'revokedPat':401} for x in single['apiStatuses'].values()):
            raise LocalFailure('Other valid credentials did not survive the individual revocation')
        tools=single['tools']
        if len(tools['targetPatPositiveControls'])!=4 or not all(tools['targetPatPositiveControls'].values()):
            raise LocalFailure('The exact revoked PAT needs normal tool controls on both nodes')
        if len(tools['revokedPatTasks'])!=4 or not all(x['denied'] and not x['proofSeen'] and x['finalized'] for x in tools['revokedPatTasks'].values()):
            raise LocalFailure('Individually revoked PAT work did not deny tools')
        if len(tools['validCookieTasks'])!=4 or not all(x['proofSeen'] and not x['denied'] and x['finalized'] for x in tools['validCookieTasks'].values()):
            raise LocalFailure('Valid Cookie work could not still execute its tools')
    idle_pat=any(name in result['checks'] for name in IDLE_PAT_CHECKS)
    if idle_pat:qualify_idle_pat(result)
    electron_joint=any(name in result['checks'] for name in ELECTRON_CHECKS)
    if electron_joint:qualify_electron(result)
    if not all(x['terminated'] for x in result['cleanup'].values()):raise LocalFailure('Protocol services have not all stopped')
    if not known_identity_hotfix(manifest):raise LocalFailure('Candidate is not a declared identity compatibility hotfix')
    if manifest.get('hotfix',{}).get('patchFamily')=='user-center-render-identity-v2':
        for name in ('pat_identity_endpoint_reports_same_center_user_as_cookie_on_both_nodes',
                     'real_non_admin_screenshot_tool_produces_pngs_and_protects_downloads','real_screenshot_render_sessions_removed_after_capture'):
            if result['checks'].get(name)!='passed':raise LocalFailure('Identity/rendering patch qualification is incomplete')
        center=result['fixture']['centerUserId'];shots=result['realScreenshots'];actor=shots['caller']
        if actor.get('centerUserId')!=center or actor.get('userId')!='1' or actor.get('role')!='user':
            raise LocalFailure('Screenshots did not use the expected non-admin fixture identity')
        if set(result['patReportedCenterIds'])!={'19100','19102'} or any(x!=center for x in result['patReportedCenterIds'].values()):
            raise LocalFailure('PAT identity output did not preserve the center ID')
        if not shots.get('temporarySessionsRemoved') or shots['sessionsBefore']!=shots['sessionsAfter']:
            raise LocalFailure('Temporary screenshot sessions were not removed')
        visual_path=path.parent/'screenshot-visual-audit.json';visual=json.loads(visual_path.read_text())
        visual_checks=('authenticatedPortalVisible','identityShowsExpectedCenterId','identityShowsUserRoleAndLocalId',
                       'readOnlyGuardVisible','globalAdminDeniedVisible')
        if visual.get('protocolEvidenceSha256')!=digest(path) or not all(visual.get('checks',{}).get(k) is True for k in visual_checks):
            raise LocalFailure('The actual screenshot pixels still need a separate visual audit')
        expected_captures={'protocol-screenshot-ui','protocol-screenshot-identity','protocol-screenshot-readonly','protocol-screenshot-admin-denied'}
        if set(shots['captures'])!=expected_captures:raise LocalFailure('Screenshot page coverage is incomplete')
        for key,value in shots['captures'].items():
            image=(ROOT/value['image']).resolve()
            if image.parent!=path.parent or image.name!=key+'.png' or digest(image)!=value['sha256'] or visual['imageSha256'].get(key)!=value['sha256']:
                raise LocalFailure('Screenshot file, digest and visual audit do not match')
            if value['anonymousStatus']!=401 or value['pngWidth']!=2880 or value['pngHeight']!=1800:
                raise LocalFailure('The actual screenshot download evidence is incomplete')
    index=DEST.parent/'compatible-baseline-active.json'
    previous_rollback={}
    if index.exists():
        selected=json.loads(index.read_text())
        if selected.get('sha256')==sha and selected.get('protocolEvidenceSha256')==digest(path) and not selected.get('retired'):
            print('The same protocol-qualified candidate is already selected; existing rollback evidence preserved.')
            return
        if selected.get('sha256')==sha and selected.get('patChatRevocationVerified') and pat_check not in result['checks'] and not selected.get('retired'):
            print('The selected candidate already has PAT coverage; older evidence did not downgrade its qualification.')
            return
        if selected.get('sha256')==sha and selected.get('singlePatRevocationVerified') and single_check not in result['checks'] and not selected.get('retired'):
            print('The selected candidate already has individual PAT revocation coverage; older evidence did not downgrade it.')
            return
        if selected.get('sha256')==sha and selected.get('singlePatIdleStreamsVerified') and not idle_pat and not selected.get('retired'):
            print('The selected candidate already has idle PAT stream coverage; older evidence did not downgrade it.')
            return
        if selected.get('sha256')==sha and selected.get('electronJointVerified') and not electron_joint and not selected.get('retired'):
            print('The selected candidate already has actual Electron/Java coverage; older evidence did not downgrade it.')
            return
        if selected.get('sha256')==sha and selected.get('rollbackVerified') and not selected.get('retired'):
            # More protocol cases do not invalidate a completed schema
            # rehearsal of the exact same immutable binary.
            previous_rollback={k:selected[k] for k in ('rollbackVerified','verifiedAgainstSchema','verifiedAt') if k in selected}
    manifest.update(protocolEvidence=str(path.relative_to(ROOT)),protocolEvidenceSha256=digest(path),getChatRevocationStatusVerified=True,
                    protocolChecks=len(result['checks']),patChatRevocationVerified=pat_check in result['checks'],
                    singlePatRevocationVerified=single_check in result['checks'],singlePatIdleStreamsVerified=idle_pat,electronJointVerified=electron_joint,retired=False,rollbackVerified=False)
    if idle_pat:manifest['idlePatQualificationSha256']=digest(Path(__file__).with_name('pat_stream_qualification.py'))
    if electron_joint:manifest['electronJointQualificationSha256']=digest(Path(__file__).with_name('electron_joint_qualification.py'))
    manifest.update(previous_rollback)
    temporary=index.with_suffix('.tmp')
    temporary.write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n');temporary.chmod(0o600);os.replace(temporary,index)
    print('Expanded protocol qualification saved; prior rollback evidence for the unchanged binary retained.' if previous_rollback else
          'Protocol-qualified hotfix selected for the separate schema rollback rehearsal; rollback is not yet verified.')


def main():
    parser=argparse.ArgumentParser();sub=parser.add_subparsers(dest='command',required=True)
    sub.add_parser('build');activation=sub.add_parser('select');activation.add_argument('sha');activation.add_argument('evidence',type=Path)
    args=parser.parse_args()
    if args.command=='build':build()
    else:select(args.sha,args.evidence)


if __name__=='__main__':
    try:main()
    except (LocalFailure,OSError,ValueError,KeyError) as error:raise SystemExit(str(error)) from None
