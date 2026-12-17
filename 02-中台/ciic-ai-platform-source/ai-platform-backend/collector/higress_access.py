"""Metadata-only adapter for a controlled, single-application isolated route.
Not a production identity adapter: shared routes require verified consumer identity.
"""
import hashlib,json

def terminal_status(row):
    # A disconnected SSE can have HTTP 200: flags determine cancellation first.
    flags=set(str(row.get('response_flags','-')).split(','))
    code=int(row['response_code'])
    if 'DC' in flags:return 'CANCELLED'
    if code==0:return 'INCOMPLETE'
    if flags-{'-',''}:return 'UPSTREAM_ERROR'
    if code in (401,403):return 'DENIED'
    return 'SUCCEEDED' if 200<=code<400 else 'UPSTREAM_ERROR'

def fixture_events(row,pod_uid,app):
    if row.get('route_name')!='platform-availability-review':return []
    identity=hashlib.sha256((pod_uid+json.dumps(row,sort_keys=True)).encode()).hexdigest()[:40]
    base={'callId':'call_'+identity,'applicationId':app,'capabilityId':'availability-fixture','interfaceId':'availability-fixture','source':'FORMAL','externalRequestId':row['request_id'],'startedAt':row['start_time'],'metadata':{'protocol':row['protocol'],'durationMs':int(row['duration'])}}
    return [{**base,'eventId':'start_'+identity,'type':'START'},
            {**base,'eventId':'final_'+identity,'type':'FINAL','status':terminal_status(row),'httpStatus':int(row['response_code']),'captureState':'MISSING'}]
