"""Bounded capture wire protocol shared by the collector and fault fixtures."""
import base64, hashlib, json, re, struct

FOUR_VIEWS = 'FOUR_VIEWS_V1'
CLIENT_VIEWS = [('REQUEST_CLIENT','request'),('RESPONSE_CLIENT','response')]
UPSTREAM_VIEWS = [('REQUEST_UPSTREAM','requestUpstream'),('RESPONSE_UPSTREAM','responseUpstream')]

def identity(meta):
    return hashlib.sha256(':'.join(str(meta.get(k,'')) for k in ('callId','type','location','sequence')).encode()).hexdigest()

def validate_request_context(data):
    if not 0<len(data)<=65536:raise ValueError('request context bound')
    value=json.loads(data)
    if not isinstance(value,dict) or set(value)!={'version','method','scheme','authority','target','url'} or type(value['version']) is not int or value['version']!=1 or value['method']!='GET' or value['scheme'] not in ('http','https'):raise ValueError('request context fields')
    if any(not isinstance(value[k],str) for k in ('authority','target','url')) or not 1<=len(value['authority'].encode())<=512 or len(value['target'].encode())>32768 or not value['target'].startswith('/') or any(c in value['authority']+value['target'] for c in ('\r','\n','\x00')) or value['url']!=value['scheme']+'://'+value['authority']+value['target']:raise ValueError('request target bound')
    return value

def _scan(wire):
    if not 4 <= len(wire) <= 160*1024: raise ValueError('wire bound')
    n=struct.unpack('>I',wire[:4])[0]
    if not 1 <= n <= 16*1024: raise ValueError('metadata bound')
    rows=json.loads(wire[4:4+n]); offset=4+n; result=[]
    if not isinstance(rows,list) or not 1 <= len(rows) <= 16: raise ValueError('batch bound')
    allowed={'size','callId','type','applicationId','capabilityId','revisionId','routeRevisionId','interfaceId','startedAt','sessionId','location','mediaType','sequence','status','httpStatus','requestChunks','responseChunks','requestBytes','responseBytes','gap','responseCacheStatus','source','userId','upstreamCluster','responseCodeDetails','upstreamAttempts','requestContextExpected','mcpResponseSessionId','captureViews','requestUpstreamChunks','responseUpstreamChunks','requestUpstreamBytes','responseUpstreamBytes','upstreamCaptureExpected','localReplyNoUpstream','durationMs','firstBodyMs','responseChunkMs','durableCapture'}
    for m in rows:
        if not isinstance(m,dict) or set(m)-allowed: raise ValueError('metadata fields')
        if not re.fullmatch(r'call[_-][a-f0-9]{32}' if m.get('source')=='TRIAL' else r'call_[a-f0-9]{32}',m.get('callId','')): raise ValueError('call identity')
        if m.get('type') not in ('START','IDENTITY','RAW_PART','REQUEST_CONTEXT','FINAL','UPSTREAM_FINAL'): raise ValueError('packet type')
        if not isinstance(m.get('size'),int) or not 0 <= m['size'] <= 65536: raise ValueError('part bound')
        if not isinstance(m.get('sequence'),int) or not 0 <= m['sequence'] < 1024: raise ValueError('sequence bound')
        if m.get('source','FORMAL') not in ('FORMAL','TRIAL') or (m.get('source')=='TRIAL' and (m.get('applicationId') is not None or m.get('type')=='IDENTITY' or not isinstance(m.get('userId'),str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}',m['userId']))) or (m.get('source','FORMAL')=='FORMAL' and m.get('userId') is not None): raise ValueError('trial source bound')
        for k in ('applicationId','capabilityId','revisionId','routeRevisionId','interfaceId'):
            if m.get(k) is not None and not re.fullmatch(r'[A-Za-z0-9_-]{1,64}',m[k]): raise ValueError('scope bound')
        if not isinstance(m.get('startedAt'),str) or len(m['startedAt'])>40 or len(m.get('sessionId',''))>128: raise ValueError('context bound')
        if 'durableCapture' in m and (m['durableCapture'] is not True or m.get('captureViews')!=FOUR_VIEWS):raise ValueError('durable capture declaration')
        if 'captureViews' in m and m['captureViews'] != FOUR_VIEWS:raise ValueError('capture views declaration')
        if 'upstreamCaptureExpected' in m and (type(m['upstreamCaptureExpected']) is not bool or m.get('captureViews')!=FOUR_VIEWS):raise ValueError('upstream observer declaration')
        if 'localReplyNoUpstream' in m and (m['type']!='FINAL' or m['localReplyNoUpstream'] is not True or m.get('captureViews')!=FOUR_VIEWS or m.get('upstreamCaptureExpected') is not True or not isinstance(m.get('responseCodeDetails'),str)):raise ValueError('local reply declaration')
        if m['type']=='UPSTREAM_FINAL' and (m.get('captureViews')!=FOUR_VIEWS or m.get('upstreamCaptureExpected') is not True):raise ValueError('unexpected upstream final')
        if 'requestContextExpected' in m and type(m['requestContextExpected']) is not bool:raise ValueError('request context declaration')
        if m['type'] in ('RAW_PART','REQUEST_CONTEXT'):
            if m.get('location') not in tuple(v for v,_ in CLIENT_VIEWS+UPSTREAM_VIEWS): raise ValueError('view bound')
            if m.get('location') in ('REQUEST_UPSTREAM','RESPONSE_UPSTREAM') and m.get('captureViews')!=FOUR_VIEWS:raise ValueError('undeclared upstream view')
            if not isinstance(m.get('mediaType',''),str) or len(m.get('mediaType',''))>256: raise ValueError('media bound')
        elif m['size'] != 0: raise ValueError('unexpected body')
        for k in ('requestChunks','responseChunks','requestBytes','responseBytes'):
            if not isinstance(m.get(k),int) or not 0 <= m[k] <= (1024 if 'Chunks' in k else 64*1024*1024): raise ValueError('manifest bound')
        for k in ('requestUpstreamChunks','responseUpstreamChunks','requestUpstreamBytes','responseUpstreamBytes'):
            if k in m and (m.get('captureViews')!=FOUR_VIEWS or type(m[k]) is not int or not 0<=m[k]<=(1024 if 'Chunks' in k else 64*1024*1024)):raise ValueError('upstream manifest bound')
            if m['type'] in ('FINAL','UPSTREAM_FINAL') and m.get('captureViews')==FOUR_VIEWS and k not in m:raise ValueError('upstream manifest required')
        if m['type'] in ('FINAL','UPSTREAM_FINAL') and (m.get('status') not in ('SUCCEEDED','UPSTREAM_ERROR','DENIED','CANCELLED','INCOMPLETE') or not isinstance(m.get('gap'),bool)): raise ValueError('final bound')
        if 'responseCacheStatus' in m and (m['type']!='FINAL' or m['responseCacheStatus'] not in ('HIT','UNCONFIRMED') or m.get('httpStatus')!=200 or m.get('status')=='DENIED'): raise ValueError('cache fact bound')
        if 'mcpResponseSessionId' in m and (m['type']!='FINAL' or m.get('source','FORMAL')!='FORMAL' or type(m.get('httpStatus')) is not int or not 200<=m['httpStatus']<300 or not isinstance(m['mcpResponseSessionId'],str) or not re.fullmatch(r'[!-~]{1,128}',m['mcpResponseSessionId'])):raise ValueError('MCP response session bound')
        for k in ('upstreamCluster','responseCodeDetails'):
            if k in m and (m['type']!='FINAL' or not isinstance(m[k],str) or len(m[k])>256 or any(ord(c)<32 for c in m[k])): raise ValueError('upstream fact bound')
        if 'upstreamAttempts' in m and (m['type']!='FINAL' or type(m['upstreamAttempts']) is not int or not 0<=m['upstreamAttempts']<=16): raise ValueError('upstream attempts bound')
        if 'durationMs' in m and (m['type']!='FINAL' or type(m['durationMs']) is not int or not 0<=m['durationMs']<=86_400_000):
            raise ValueError('call duration bound')
        if 'firstBodyMs' in m and (type(m['firstBodyMs']) is not int or not 0<=m['firstBodyMs']<=m.get('durationMs',-1)):
            raise ValueError('first response bound')
        if 'responseChunkMs' in m:
            media = m.get('mediaType','')
            if (m['type'] != 'RAW_PART' or m.get('location') != 'RESPONSE_CLIENT' or m['size'] == 0
                or not isinstance(media,str) or media.split(';',1)[0].strip().lower() != 'text/event-stream'
                or type(m['responseChunkMs']) is not int or not 0 <= m['responseChunkMs'] <= 86_400_000):
                raise ValueError('response chunk timing bound')
        if offset+m['size']>len(wire): raise ValueError('short wire')
        if m['type']=='REQUEST_CONTEXT':
            if m['sequence']!=0 or m.get('location')!='REQUEST_CLIENT' or m.get('mediaType')!='application/json':raise ValueError('request context descriptor')
            validate_request_context(wire[offset:offset+m['size']])
        result.append((m, offset))
        offset += m['size']
    if offset != len(wire): raise ValueError('trailing wire')
    return result



def validate(wire):
    """Validate the complete batch without encoding or hashing body events."""
    return [meta for meta, _ in _scan(wire)]


def decode(wire):
    """Materialize events for the background archive and compatibility intake."""
    body = memoryview(wire)
    return [{'eventId': identity(meta), 'meta': meta,
             'dataBase64': base64.b64encode(body[offset:offset+meta['size']]).decode()}
            for meta, offset in _scan(wire)]
