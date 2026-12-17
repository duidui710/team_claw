"""Qualification of the optional actual-renderer/Java desktop observations."""
import hashlib
from pathlib import Path
from configure import ROOT
from local_control import LocalFailure

ELECTRON_CHECKS=(
    'electron_real_renderer_uses_portal_session_and_actual_ticket',
    'electron_real_local_read_rpc_through_java_backend',
    'electron_backend_disable_closes_idle_connection_and_rejects_old_session',
    'electron_fresh_session_reconnects_same_center_identity',
    'electron_old_chat_cannot_read_on_fresh_desktop_after_reenable')


def qualify_electron(result):
    if not all(result['checks'].get(name)=='passed' for name in ELECTRON_CHECKS):raise LocalFailure('Actual Electron/Java checks are incomplete')
    value=result['electronJoint'];center=result['fixture']['centerUserId']
    if not value['realJavaBackendUsed'] or not value['realRendererUsed'] or not value['bootstrapSessionCameFromProtocolLogin'] or value['legacyTokenUsed']:
        raise LocalFailure('The desktop proof did not use a real renderer/session/ticket path')
    for name in ['initialIdentity','freshIdentity']:
        actor=value[name]
        if actor.get('centerUserId')!=center or actor.get('userId')!='1' or actor.get('role')!='admin':raise LocalFailure('Electron identity did not match the declared portal fixture')
    close=value['disableClosure']
    if not 0<=close['seconds']<=60 or close['closeCode']!=1008 or not close['observedBeforeApplicationApiProbe']:
        raise LocalFailure('Actual idle Electron did not demonstrate independent timely policy closure')
    chat=value['pendingChatClosure']
    if not 0<=chat['seconds']<=60 or not chat['modelChunkObserved'] or chat['credentialTransport']!={'bearerSupplied':False,'cookieSupplied':True,'csrfSupplied':True}:
        raise LocalFailure('The pending desktop chat lacks original Cookie/CSRF stream evidence')
    if not value['originalCookieRejected'] or not value['freshCookieDifferent'] or value['successfulTickets']<2 or value['positiveLocalReadCalls']!=2 or value['oldReadCallsDelivered']!=0:
        raise LocalFailure('Actual desktop read/reconnect controls are incomplete')
    old=value['oldTask']
    if not old['started'] or old['proofSeen'] or old['timedOut'] or not ((old['denied'] and old['finalized']) or old['disconnected']):
        raise LocalFailure('Old desktop work was neither explicitly denied nor disconnected before delivery')
    expected={'deploy/user-center/tools/ElectronJointAcceptance.ts','deploy/user-center/electron_joint_probe.py',
              *(f'mateclaw-desktop/electron/main/{name}.ts' for name in ['rendererIdentity','localBridge','localToolsApproval','localToolsExecutor','localToolsConfig'])}
    if set(value['sourceSha256'])!=expected:raise LocalFailure('Desktop source provenance is incomplete')
    for name,sha in value['sourceSha256'].items():
        if hashlib.sha256((ROOT/name).read_bytes()).hexdigest()!=sha:raise LocalFailure('Desktop source changed since this exact acceptance run')
    if not result['cleanup'].get('electron',{}).get('terminated'):raise LocalFailure('The owned Electron process has not exited')
    return True
