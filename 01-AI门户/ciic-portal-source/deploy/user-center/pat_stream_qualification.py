"""Qualification of recorded PAT idle-stream observations; no network calls."""
from local_control import LocalFailure


IDLE_PAT_CHECKS=(
    'pat_tickets_open_talk_desktop_and_wiki_without_cookie_on_both_nodes',
    'single_pat_revoke_closes_idle_talk_desktop_wiki_on_both_nodes',
    'single_pat_revoke_preserves_cookie_and_other_pat_idle_streams',
    'single_pat_revoke_rejects_unused_tickets_before_expiry_and_new_ticket_requests',
    'surviving_credentials_can_register_desktop_after_pat_revocation')


def qualify_idle_pat(result):
    """Validate observed states, deadlines and transports before qualification."""
    if not all(result['checks'].get(name)=='passed' for name in IDLE_PAT_CHECKS):
        raise LocalFailure('Individual PAT idle-stream checks are incomplete')
    value=result['singlePatRevocation']['idleStreams'];nodes={'19100','19102'}
    expected_transport={'ticketMint':{'bearerSupplied':True,'cookieSupplied':False,'csrfSupplied':False},
                        'webSocketUpgrade':{'oneUseTicketSupplied':True,'bearerSupplied':False,'cookieSupplied':False},
                        'wiki':{'bearerSupplied':True,'cookieSupplied':False}}
    if set(value['denial'])!=nodes or set(value['transport'])!=nodes or not value['closureObservedBeforeApplicationApiProbes']:
        raise LocalFailure('Idle PAT closure was not independently observed on both nodes')
    for node in nodes:
        if value['transport'][node]!=expected_transport:raise LocalFailure('PAT idle streams used an unexpected credential transport')
        denial=value['denial'][node]
        if set(denial)!={'talk','desktop','wiki'}:raise LocalFailure('PAT idle channel coverage is incomplete')
        for name,item in denial.items():
            if not 0<=item['seconds']<=60 or (name!='wiki' and item['closeCode']!=1008):
                raise LocalFailure('PAT idle stream did not close with its required deadline/status')
    controls=value['controlsBeforeApplicationApiProbes']
    if set(controls)!={'cookie','otherPat'}:raise LocalFailure('Independent surviving credential controls are missing')
    for group in controls.values():
        if set(group)!=nodes or any(item!={'talk':True,'wiki':True} for item in group.values()):
            raise LocalFailure('Valid credential idle controls did not survive PAT revocation')
    if set(value['reservedTickets'])!=nodes or set(value['newTicketStatuses'])!=nodes or set(value['survivingDesktopRegistrations'])!=nodes:
        raise LocalFailure('Post-revocation ticket or desktop evidence is incomplete')
    for node in nodes:
        tickets=value['reservedTickets'][node]
        if set(tickets)!={'talk','desktop'} or any(x['status']!=401 or not 0<=x['ageSeconds']<29 or x['withinOriginal30SecondLifetime'] is not True for x in tickets.values()):
            raise LocalFailure('Unused PAT tickets were not rejected before their original expiry')
        if value['newTicketStatuses'][node] not in (401,403) or value['survivingDesktopRegistrations'][node]!={'otherPat':True,'cookie':True}:
            raise LocalFailure('New ticket denial or surviving desktop registration failed')
    return True
