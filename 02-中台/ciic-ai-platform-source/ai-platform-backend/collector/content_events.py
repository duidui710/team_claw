"""Local fixture serializer; privacy processing precedes encoding. Not a native gateway streaming producer."""
import base64,copy,hashlib,json
from .spool import scrub
CHUNK_BYTES=65536

def event_id(call,kind,content='',sequence=''):
    return hashlib.sha256(f'{call}:{kind}:{content}:{sequence}'.encode()).hexdigest()

def parts(start,content_id,value,*,kind='BODY',location='REQUEST_CLIENT',media_type='application/json',privacy_applied=False,chunk_bytes=CHUNK_BYTES):
    if chunk_bytes<1 or chunk_bytes>CHUNK_BYTES:raise ValueError('chunk size out of range')
    if isinstance(value,(dict,list)):
        raw=json.dumps(scrub(value),ensure_ascii=False,separators=(',',':')).encode();privacy_applied=True
    elif isinstance(value,bytes):raw=value
    elif isinstance(value,str):raw=value.encode()
    else:raise ValueError('unsupported content')
    if not privacy_applied:raise ValueError('raw/text contents require explicit upstream privacy processing')
    if len(raw)>64*1024*1024:raise ValueError('local content limit')
    chunks=[raw[i:i+chunk_bytes] for i in range(0,len(raw),chunk_bytes)] or [b'']
    if len(chunks)>1024:raise ValueError('chunk count limit')
    manifest={'contentId':content_id,'kind':kind,'location':location,'mediaType':media_type,'chunkCount':len(chunks),'byteCount':len(raw),'sha256':hashlib.sha256(raw).hexdigest()}
    events=[]
    for sequence,data in enumerate(chunks):
        e=scrub(copy.deepcopy(start));e.update(type='BODY_PART',schemaVersion=2,eventId=event_id(start['callId'],'part',content_id,sequence))
        e['part']={'contentId':content_id,'kind':kind,'location':location,'mediaType':media_type,'sequence':sequence,'dataBase64':base64.b64encode(data).decode(),'sha256':hashlib.sha256(data).hexdigest(),'privacyApplied':True}
        events.append(e)
    return events,manifest

def final(start,manifests,*,status='SUCCEEDED',http_status=200,capture_state='COMPLETE'):
    e=scrub(copy.deepcopy(start));e.update(type='FINAL',schemaVersion=2,eventId=event_id(start['callId'],'final'),status=status,httpStatus=http_status,captureState=capture_state,partManifest=manifests);return e
