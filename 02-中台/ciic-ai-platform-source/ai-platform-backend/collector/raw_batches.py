"""Trusted synthetic gateway intake -> encrypted journal -> existing record API.

No business forwarding control. HTTP caller must be authenticated before offer.
Production requires authenticated TLS; plain HTTP is only for local fixtures.
"""
import base64, hashlib, json, os, pathlib, re, tempfile, time
from .raw_wire import CLIENT_VIEWS, UPSTREAM_VIEWS, FOUR_VIEWS, decode, identity, validate_request_context
from .spool import Spool, RetiredNativeCapture, LOG

STALLED_SECONDS = 3600
# Allow terminal packets to overtake data and give the gateway its retry window.
PREFIX_IDLE_SECONDS = 180
PUBLICATION_CHECK = 'platform-publication-capture-check'


def publication_check(meta):
    return meta.get('source') == 'TRIAL' and meta.get('userId') == PUBLICATION_CHECK

class RawJournal:
    def __init__(self,path,key,usage_interfaces=(),cache_usage_interfaces=(),profile_rules=None,*,durable_shared=False,**bounds):
        self.usage_interfaces=frozenset(usage_interfaces)
        self.cache_usage_interfaces=frozenset(cache_usage_interfaces)
        if self.usage_interfaces & self.cache_usage_interfaces:
            raise ValueError("Conflicting usage profiles")
        self.profile_rules=profile_rules
        self.durable_shared=durable_shared
        # Archive leader only. Losing this cache is harmless: event IDs replay
        # idempotently, and encrypted raw packets remain the source of truth.
        self._prefix_acks={}
        self.spool=Spool(path,key,**bounds)
        pending=self.spool.root/'pending-profiles'
        self.pending_profiles=None
        if durable_shared and pending.is_dir():
            raise ValueError("durable intake needs a separate journal")
        if not durable_shared and (profile_rules is not None or pending.is_dir()):
            self.pending_profiles=Spool(pending,key,max_events=min(1024,self.spool.max_events),
                                        max_bytes=min(8*1024*1024,self.spool.max_bytes))
    def offer(self,wire):
        packets=decode(wire)  # Validate complete batch before any acknowledgement.
        if any(p['meta'].get('durableCapture', False) != self.durable_shared for p in packets):
            raise ValueError('capture acknowledgement mode mismatch')
        if self.durable_shared:
            # All replicas deduplicate in the same namespace, even if their
            # asynchronously refreshed profile caches differ.
            return self.store(self.spool, packets, sync_duplicates=True)
        profiles=self.profile_rules
        if profiles is None or self.pending_profiles is None:
            return self.store(self.spool,packets)
        known,pending=[],[]
        for packet in packets:
            meta=packet['meta']
            target=known if publication_check(meta) or (meta.get('interfaceId'),meta.get('revisionId')) in profiles else pending
            target.append(packet)
        # A full pending-profile queue cannot block known revisions, even in a mixed batch.
        known_stored=not known or self.store(self.spool,known)
        pending_stored=not pending or self.store(self.pending_profiles,pending)
        return known_stored and pending_stored

    @staticmethod
    def store(spool,packets,*,sync_duplicates=False):
        if any(packet['meta']['type'] not in ('START','IDENTITY','FINAL','UPSTREAM_FINAL') for packet in packets):
            return spool.offer_many(packets,reserve_events=min(64,spool.max_events//8),
                                    reserve_bytes=min(256*1024,spool.max_bytes//8),sync_duplicates=sync_duplicates)
        return spool.offer_many(packets,sync_duplicates=sync_duplicates)

    def queues(self):
        return (self.spool,self.pending_profiles) if self.pending_profiles is not None else (self.spool,)

    def status(self):
        result=self.spool.status()
        if self.durable_shared: result['forwardingPolicy']='WAIT_FOR_SHARED_FSYNC'
        if self.pending_profiles is not None:
            pending=self.pending_profiles.status()
            result['pendingProfiles'] = pending
            for key in ('pendingEvents','pendingBytes','accepted','delivered','dropped','retries','corrupt',
                        'storage_errors','heldEvents','retiredRouteCalls'):
                if key in pending:
                    result[key]=result.get(key,0)+pending[key]
        return result

    def park(self, spool, paths):
        if not paths:
            return
        # Retain original encrypted packets outside the active queue for recovery.
        with spool.locked():
            holding = self.spool.root.parent / 'held'
            holding.mkdir(mode=0o700, exist_ok=True)
            directory = pathlib.Path(tempfile.mkdtemp(dir=holding, prefix='packets-'))
            count = 0
            for path in paths:
                try:
                    path.rename(directory / path.name)
                    count += 1
                except FileNotFoundError:
                    pass
            for folder in (directory, holding, holding.parent, spool.root):
                fd = os.open(folder, os.O_RDONLY)
                try:
                    os.fsync(fd)
                finally:
                    os.close(fd)
            spool.counters['heldEvents'] = spool.counters.get('heldEvents', 0) + count

    def drain(self,sink,max_calls=8):
        # Snapshot encrypted filenames only; never hold intake lock over network IO.
        queues={spool.root:spool for spool in self.queues()}
        paths=[]
        for spool in queues.values():
            with spool.locked(): paths.extend(spool.files())
        groups={}
        for path in paths:
            spool=queues[path.parent]
            try:
                p=json.loads(spool.unseal(path.read_bytes()));groups.setdefault(p['meta']['callId'],[]).append((path,p))
            except FileNotFoundError: continue
            except Exception:
                with spool.locked(): spool.counters['corrupt']+=1
        self._prefix_acks = {cid: events for cid, events in self._prefix_acks.items() if cid in groups}
        completed=0
        held=[]
        now=time.time()
        cutoff=now-STALLED_SECONDS
        profiles=self.profile_rules
        def hold_if_idle(rows):
            # Strict packets are already acknowledged. Keep even old or
            # retired prefixes in the indexed, capacity-limited journal so
            # a late terminal packet or a repaired profile can still join.
            # The legacy holding directory is not read by this drainer.
            if not self.durable_shared and all(p.stat().st_mtime < cutoff for p,_ in rows):
                held.extend(p for p,_ in rows)
        for cid,rows in groups.items():
            if completed>=max_calls: break
            try:
                if self.durable_shared and self.spool.recover_delivery(rows):
                    continue
                idle=all(p.stat().st_mtime < now-PREFIX_IDLE_SECONDS for p,_ in rows)
                events=events_for(rows,self.usage_interfaces,self.cache_usage_interfaces,profiles,
                                  recover_prefix=idle or self.durable_shared, prefix_idle=idle)
                if not events:
                    if not self.durable_shared: hold_if_idle(rows)
                    continue
                complete=any(e['type']=='FINAL' for e in events)
                try:
                    if self.durable_shared and not complete:
                        acknowledged = self._prefix_acks.setdefault(cid,set())
                        def archive(event):
                            key = event['eventId']
                            if key in acknowledged: return True
                            if not sink(event): return False
                            acknowledged.add(key)
                            return True
                    else:
                        archive = sink
                    # Publication witnesses never enter user history or send probe bodies.
                    delivery=(e for e in events if e['type']=='START') if publication_check(events[0]) else events
                    if not all(archive(e) for e in delivery):
                        with self.spool.locked(): self.spool.counters['retries']+=1
                        continue
                    counter='delivered'
                except RetiredNativeCapture:
                    if self.durable_shared:
                        hold_if_idle(rows)
                        continue
                    counter='dropped'
                if not complete:
                    hold_if_idle(rows)
                    continue
                completed+=1
                if self.durable_shared:
                    self._prefix_acks.pop(cid,None)
                    if not self.spool.complete_delivery(rows):
                        LOG.warning('capture_gap reason=REPLAY_RECEIPT_CAPACITY')
                    continue
                for root,spool in queues.items():
                    delivered=[path for path,_ in rows if path.parent==root]
                    if delivered:
                        with spool.locked():
                            for path in delivered: path.unlink(missing_ok=True)
                            spool.syncdir();spool.counters[counter]+=len(delivered)
                if counter=='dropped':
                    with self.spool.locked():
                        self.spool.counters['retiredRouteCalls']=self.spool.counters.get('retiredRouteCalls',0)+1
                    LOG.warning('capture_gap reason=NATIVE_CAPTURE_ROUTE_RETIRED')
            except Exception:
                # Bodies and credentials must never appear in diagnostic output.
                with self.spool.locked(): self.spool.counters['retries']+=1
        for root,spool in queues.items():
            self.park(spool,[path for path in held if path.parent==root])

def part_media(packet):
    candidate=packet['meta'].get('mediaType','').split(';',1)[0].strip().lower()
    return candidate if re.fullmatch(r'[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+',candidate) else 'application/octet-stream'

def body_part(packet,content_id,location,media,data=None):
    if data is None: data=base64.b64decode(packet['dataBase64'],validate=True)
    return {'contentId':content_id,'kind':'BODY','location':location,'mediaType':media,
            'sequence':packet['meta']['sequence'],'dataBase64':packet['dataBase64'],
            'sha256':hashlib.sha256(data).hexdigest(),'privacyApplied':False}

def events_for(rows,usage_interfaces=(),cache_usage_interfaces=(),profile_rules=None,*,recover_prefix=False,prefix_idle=True):
    # A retry may arrive after profile sync and find the first copy in the pending queue.
    unique={}
    for _,packet in rows:
        key=identity(packet['meta'])
        if unique.setdefault(key,packet)!=packet: raise ValueError('conflicting packet')
    packets=list(unique.values());starts=[p['meta'] for p in packets if p['meta']['type']=='START'];finals=[p['meta'] for p in packets if p['meta']['type']=='FINAL']
    if not starts: return []
    start=starts[0];call=start['callId']
    profile_key=(start.get('interfaceId'),start.get('revisionId'))
    witness=publication_check(start)
    if not witness and profile_rules is not None and profile_key not in profile_rules:return []  # Keep unknown new versions encrypted until synchronization.
    scopes={(p['meta'].get('applicationId')) for p in packets if p['meta'].get('applicationId')}
    if len(scopes)>1: raise ValueError('conflicting ownership')
    app=next(iter(scopes),None)
    for p in packets:
        if any(p['meta'].get(k)!=start.get(k) for k in ('callId','capabilityId','revisionId','interfaceId','startedAt','sessionId','userId','captureViews','upstreamCaptureExpected','durableCapture')) or p['meta'].get('source','FORMAL')!=start.get('source','FORMAL'): raise ValueError('conflicting context')
    trial=start.get('source')=='TRIAL'
    if trial and app: raise ValueError('trial app conflict')
    native=(profile_rules is not None and profile_key in profile_rules
            and bool(re.fullmatch(r'nativeiface_[a-f0-9]{32}',start.get('interfaceId') or ''))
            and bool(re.fullmatch(r'native_revision_[a-f0-9]{32}',start.get('revisionId') or ''))
            and bool(re.fullmatch(r'(?:nativecap_|gatewaycap-)[a-f0-9]{32}',start.get('capabilityId') or '')))
    common={'schemaVersion':4,'contentPolicy':'FULL_ORIGINAL','callId':call,'source':'TRIAL' if trial else 'FORMAL','capabilityId':start.get('capabilityId'),'metadata':{'configurationRevisionId':start.get('revisionId')},'interfaceId':start.get('interfaceId'),'startedAt':start['startedAt'],'sessionId':start.get('sessionId')}
    if start.get('durableCapture'): common['metadata']['durableCapture']=True
    if trial: common.update(userId=start['userId']);common['metadata']['revisionId']=start.get('revisionId')
    def event(kind,scope,tag,**fields):
        return {**common,'type':kind,'applicationId':scope,'eventId':hashlib.sha256((call+':'+tag).encode()).hexdigest(),**fields}
    events=[event('START',start.get('applicationId'),'start')]
    if witness:
        # Do not wait for the candidate profile (it is published only after this receipt).
        # Probe bytes are never needed for the receipt; keep the wire group intact
        # until its final markers and bodies have been assembled by the usual rules.
        profile_rules=None
    if app and not start.get('applicationId'): events.append(event('IDENTITY',app,'identity'))
    def awaiting_parts():
        if not recover_prefix:
            return events
        # A prefix is a recoverable view, not FINAL. Keep the original packet set
        # for late retransmission and never infer HTTP status or usage from it.
        prefixes=[]
        for location,content_id in (('REQUEST_CLIENT','request'),('RESPONSE_CLIENT','response'),
                                    ('REQUEST_UPSTREAM','request-upstream'),('RESPONSE_UPSTREAM','response-upstream')):
            chunks={p['meta']['sequence']:p for p in packets if p['meta']['type']=='RAW_PART' and p['meta']['location']==location}
            media=None
            for seq in range(len(chunks)):
                if seq not in chunks: break
                p=chunks[seq]
                candidate=part_media(p)
                if media is not None and media!=candidate: break
                media=candidate
                part=body_part(p,content_id,location,media)
                prefixes.append(event('BODY_PART',app,'prefix:'+str(common.get('sessionId'))+':'+str(app)+':'+content_id+':'+str(seq),part=part))
        if not prefixes or not prefix_idle:
            return events+prefixes
        state = 'CAPTURE_PREFIX' if start.get('durableCapture') and not finals else 'ARCHIVE_GAP'
        return events+prefixes+[event(state,app,('durable-prefix:' if state=='CAPTURE_PREFIX' else 'archive-gap:')+str(common.get('sessionId'))+':'+str(app))]
    if not finals: return awaiting_parts()

    final=finals[0];manifests=[];parts=[]
    upstream_finals=[p['meta'] for p in packets if p['meta']['type']=='UPSTREAM_FINAL']
    if len(upstream_finals)>1:raise ValueError('upstream final conflict')
    separate=start.get('upstreamCaptureExpected',False)
    if separate!=final.get('upstreamCaptureExpected',False) or (upstream_finals and not separate):raise ValueError('upstream observer conflict')
    local_without_upstream=separate and final.get('localReplyNoUpstream') is True
    if local_without_upstream and (upstream_finals or any(p['meta'].get('location') in ('REQUEST_UPSTREAM','RESPONSE_UPSTREAM') for p in packets)):raise ValueError('local reply conflicts with actual upstream')
    cache_without_upstream=separate and final.get('responseCacheStatus') in ('HIT','UNCONFIRMED') and not upstream_finals
    if separate and upstream_finals and final.get('responseCacheStatus')=='HIT':raise ValueError('cache hit conflicts with actual upstream')
    if separate and not upstream_finals and not final['gap'] and not cache_without_upstream and not local_without_upstream:return awaiting_parts()
    upstream_final=upstream_finals[0] if upstream_finals else None
    if app and not trial and not start.get('sessionId') and final.get('mcpResponseSessionId'):
        sid=final['mcpResponseSessionId']
        events.append(event('MCP_SESSION',app,'mcp-response-session',sessionId=sid,httpStatus=final.get('httpStatus')))
        common['sessionId']=sid
    four_views=start.get('captureViews')==FOUR_VIEWS
    usage_location='RESPONSE_UPSTREAM' if four_views else 'RESPONSE_CLIENT'
    profile=profile_rules.get(profile_key,0) if profile_rules is not None else None
    has_usage_scope=bool(app or trial or native and profile)
    has_usage_profile=(isinstance(profile,int) and profile>0 if profile_rules is not None
                       else start.get('interfaceId') in set(usage_interfaces) | set(cache_usage_interfaces))
    from .usage import MAX_RESPONSE_BYTES, stream_output_timing
    measure_stream=(has_usage_scope and (has_usage_profile or profile=='OPENAI_RESPONSES') and 'durationMs' in final
                    and final['status']=='SUCCEEDED' and not final['gap'] and not final.get('responseCacheStatus')
                    and final['responseBytes']<=MAX_RESPONSE_BYTES)
    timed_parts=[]
    for location,prefix in CLIENT_VIEWS+(UPSTREAM_VIEWS if four_views else []):
        content_id={'requestUpstream':'request-upstream','responseUpstream':'response-upstream'}.get(prefix,prefix)
        chunks={p['meta']['sequence']:p for p in packets if p['meta']['type']=='RAW_PART' and p['meta']['location']==location}
        manifest=upstream_final if separate and location in ('REQUEST_UPSTREAM','RESPONSE_UPSTREAM') else final
        if manifest is None:
            if chunks:return awaiting_parts()
            continue
        count=manifest[prefix+'Chunks'];size=manifest[prefix+'Bytes']
        if set(chunks)!=set(range(count)): return awaiting_parts()
        digest=hashlib.sha256();actual=0;media=None
        for i in range(count):
            p=chunks[i];data=base64.b64decode(p['dataBase64'],validate=True);digest.update(data);actual+=len(data)
            candidate=part_media(p)
            if media is not None and candidate!=media: raise ValueError('media conflict')
            media=candidate
            if measure_stream and location=='RESPONSE_CLIENT' and media=='text/event-stream':
                timed_parts.append((data,p['meta'].get('responseChunkMs')))
            part=body_part(p,content_id,location,media,data)
            parts.append(event('BODY_PART',app,content_id+':'+str(i),part=part))
        if actual!=size: raise ValueError('byte mismatch')
        if count: manifests.append({'contentId':content_id,'kind':'BODY','location':location,'mediaType':media,'chunkCount':count,'byteCount':actual,'sha256':digest.hexdigest()})
    contexts=[p for p in packets if p['meta']['type']=='REQUEST_CONTEXT']
    expected=start.get('requestContextExpected',False)
    if final.get('requestContextExpected',False)!=expected or (contexts and not expected) or len(contexts)>1:raise ValueError('request context conflict')
    if expected and not contexts and not final['gap']:return awaiting_parts()
    if sum(m['byteCount'] for m in manifests)>64*1024*1024:raise ValueError('call content bound')
    if contexts:
        raw=base64.b64decode(contexts[0]['dataBase64'],validate=True);validate_request_context(raw);sha=hashlib.sha256(raw).hexdigest()
        descriptor={'contentId':'request-context','kind':'ATTACHMENT','location':'REQUEST_CLIENT','mediaType':'application/json'}
        parts.append(event('BODY_PART',app,'request-context:0',part={**descriptor,'sequence':0,'dataBase64':contexts[0]['dataBase64'],'sha256':sha,'privacyApplied':False}))
        manifests.append({**descriptor,'chunkCount':1,'byteCount':len(raw),'sha256':sha})
    status=final['status']
    if not trial and not app and not native and status not in ('DENIED','INCOMPLETE'): status='INCOMPLETE'
    capture='PARTIAL' if (cache_without_upstream and final.get('responseCacheStatus')=='UNCONFIRMED') or final['gap'] or (upstream_final and upstream_final['gap']) or status in ('CANCELLED','INCOMPLETE') else ('COMPLETE' if manifests else 'MISSING')
    fields={'metadata':{'configurationRevisionId':start.get('revisionId'),'revisionId':final.get('routeRevisionId')},'status':status,'httpStatus':final.get('httpStatus') or None,'captureState':capture}
    for k in ('upstreamCluster','responseCodeDetails','upstreamAttempts','durationMs','firstBodyMs'):
        if k in final: fields['metadata'][k]=final[k]
    if 'durationMs' in final and capture in ('COMPLETE','MISSING') and status in ('SUCCEEDED','UPSTREAM_ERROR','DENIED'):
        fields['metadata']['responseBytes']=final['responseBytes']
    if timed_parts and capture=='COMPLETE':
        fields['metadata'].update(stream_output_timing(timed_parts,final['durationMs']))
    if trial:
        if final.get('routeRevisionId') not in (None,start.get('revisionId')): raise ValueError('trial revision conflict')
        fields['metadata']['revisionId']=start.get('revisionId')
    if manifests: fields['partManifest']=manifests
    result=events+parts+[event('FINAL',app,'final',**fields)]
    if has_usage_scope and final.get('responseCacheStatus')=='HIT':
        result.append(event('USAGE',app,'usage:response-cache-v1',schemaVersion=5,metadata=fields['metadata'],usage={'state':'MODEL_NOT_CALLED','protocol':'GATEWAY_RESPONSE_CACHE_V1','extractorVersion':1,'responseCacheStatus':'HIT','inputTokens':None,'outputTokens':None,'totalTokens':None}))
    elif has_usage_scope and final.get('responseCacheStatus')=='UNCONFIRMED':
        from .usage import extract
        version = profile if has_usage_profile and profile is not None else (2 if start.get('interfaceId') in cache_usage_interfaces else 1)
        result.append(event('USAGE',app,'usage:response-cache-unconfirmed-v'+str(version),schemaVersion=5,metadata=fields['metadata'],usage=extract([],version)))
    elif has_usage_scope and has_usage_profile:
        from .usage import extract
        version = profile if profile is not None else (2 if start.get('interfaceId') in cache_usage_interfaces else 1)
        result.append(event('USAGE',app,'usage:openai-chat-v'+str(version),schemaVersion=5,
                            metadata=fields['metadata'],usage=extract(parts if capture!='PARTIAL' else [], version, location=usage_location)))
    elif has_usage_scope and isinstance(profile,str) and capture!='PARTIAL' and status in ('SUCCEEDED','UPSTREAM_ERROR'):
        from .contract_usage import extract
        result.append(event('USAGE',app,'usage:interface-v1',schemaVersion=5,
                            metadata=fields['metadata'],usage=extract(profile,parts,final,usage_location)))
    return result
