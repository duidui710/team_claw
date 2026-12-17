"""Independent encrypted, bounded collector spool. It never controls gateway forwarding."""
import contextlib, fcntl, hashlib, json, logging, os, pathlib, time, urllib.request, urllib.error
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

# Well above the gateway's bounded retry window, including lost ACKs and skew.
RECEIPT_SECONDS = 300

LOG=logging.getLogger('platform.collector')

class RetiredNativeCapture(Exception):
    """The backend matched a registered call scope to a replaced route."""

def reject_retired_start(error, event):
    if error.code != 410 or event.get('type') != 'START':
        return
    try:
        with error:
            retired = json.loads(error.read(4096)).get('code') == 'NATIVE_CAPTURE_ROUTE_RETIRED'
    except (ValueError, OSError, AttributeError):
        return
    if retired:
        raise RetiredNativeCapture()

class Spool:
    def __init__(self,path,key,max_bytes=64*1024*1024,max_events=10000):
        self.root=pathlib.Path(path);self.root.mkdir(parents=True,exist_ok=True);os.chmod(self.root,0o700)
        self.aes=AESGCM(bytes.fromhex(key));self.max_bytes=max_bytes;self.max_events=max_events
        self.counters={'accepted':0,'delivered':0,'dropped':0,'retries':0,'corrupt':0,'storage_errors':0}
    @contextlib.contextmanager
    def locked(self):
        with (self.root/'lock').open('a') as f:
            os.chmod(f.name,0o600);fcntl.flock(f,fcntl.LOCK_EX)
            state=self.root/'counters.json'
            before=self.counters.copy()
            try:
                if state.exists():
                    for name,value in json.loads(state.read_text()).items():self.counters[name]=max(self.counters.get(name,0),value)
                before=self.counters.copy()
                yield
            finally:
                try:
                    if before!=self.counters:
                        temporary=self.root/'counters.tmp'
                        fd=os.open(temporary,os.O_WRONLY|os.O_CREAT|os.O_TRUNC,0o600)
                        with os.fdopen(fd,'w') as out:json.dump(self.counters,out);out.flush();os.fsync(out.fileno())
                        os.replace(temporary,state);self.syncdir()
                except OSError:
                    LOG.warning('capture_gap reason=COUNTER_PERSISTENCE_FAILURE')
                fcntl.flock(f,fcntl.LOCK_UN)
    def files(self):return sorted(self.root.glob('*.event'),key=lambda p:p.stat().st_mtime_ns)
    def syncdir(self):
        fd=os.open(self.root,os.O_RDONLY)
        try:os.fsync(fd)
        finally:os.close(fd)
    def seal(self,payload):
        nonce=os.urandom(12);return nonce+self.aes.encrypt(nonce,payload,b'ai-platform-call-spool/v1')
    def unseal(self,data):return self.aes.decrypt(data[:12],data[12:],b'ai-platform-call-spool/v1')
    def offer(self,event):
        return self.offer_many([event])
    def receipt(self, call):
        return self.root/(hashlib.sha256(call.encode()).hexdigest()+'.receipt')
    @staticmethod
    def serialized(event):
        return json.dumps(scrub(event),sort_keys=True,separators=(',',':'),ensure_ascii=False).encode()
    def recover_delivery(self, rows):
        """After a crash mid-unlink, remove only confirmed, matching packets."""
        path=self.receipt(rows[0][1]['meta']['callId'])
        with self.locked():
            if not path.exists():return False
            fingerprints=json.loads(self.unseal(path.read_bytes()))
            self.syncdir()
            for packet_path,event in rows:
                if fingerprints.get(event['eventId'])==hashlib.sha256(self.serialized(event)).hexdigest():
                    packet_path.unlink(missing_ok=True)
                else:
                    LOG.error('capture_gap reason=UNRECONCILED_ARCHIVED_PACKET')
            self.syncdir()
            return True
    def complete_delivery(self, rows):
        """Commit replay fingerprints before deleting any archived raw packet."""
        path=self.receipt(rows[0][1]['meta']['callId'])
        hashes={event['eventId']:hashlib.sha256(self.serialized(event)).hexdigest() for _,event in rows}
        with self.locked():
            active=0
            cutoff=time.time()-RECEIPT_SECONDS
            for old in self.root.glob('*.receipt'):
                if old != path and old.stat().st_mtime<cutoff:old.unlink()
                else:active+=1
            if not path.exists() and active>=self.max_events:
                return False  # Backpressure; never delete without a replay record.
            if path.exists():
                if json.loads(self.unseal(path.read_bytes()))!=hashes:
                    raise ValueError('delivery fingerprint conflict')
            else:
                tmp=self.root/'receipt.tmp';tmp.unlink(missing_ok=True)
                fd=os.open(tmp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
                with os.fdopen(fd,'wb') as out:
                    out.write(self.seal(json.dumps(hashes).encode()));out.flush();os.fsync(out.fileno())
                os.replace(tmp,path)
            self.syncdir()
            for packet_path,_ in rows:packet_path.unlink(missing_ok=True)
            self.syncdir()
            self.counters['delivered']+=len(rows)
            return True
    def offer_many(self,events,*,reserve_events=0,reserve_bytes=0,sync_duplicates=False):
        """Reserve space for the whole batch before acknowledging any new event."""
        try:
            with self.locked():
                new={};receipts={}
                for event in events:
                    raw=self.serialized(event)
                    if sync_duplicates:
                        call=event['meta']['callId']
                        if call not in receipts:
                            receipt=self.receipt(call)
                            receipts[call]=json.loads(self.unseal(receipt.read_bytes())) if receipt.exists() else None
                        archived=receipts[call]
                        if archived is not None:
                            if archived.get(event['eventId'])!=hashlib.sha256(raw).hexdigest():
                                self.counters['dropped']+=len(events)
                                LOG.warning('capture_gap reason=ARCHIVED_EVENT_CONFLICT')
                                return False
                            continue
                    name=hashlib.sha256(event['eventId'].encode()).hexdigest()+'.event'
                    dest=self.root/name
                    previous=new.get(dest)
                    if previous is None and dest.exists():
                        previous=self.unseal(dest.read_bytes())
                    if previous is not None:
                        if previous!=raw:
                            self.counters['dropped']+=len(events)
                            LOG.warning('capture_gap reason=EVENT_CONFLICT')
                            return False
                    else:
                        new[dest]=raw
                if not new:
                    # A process can die after rename but before fsync. A retry
                    # must not ACK a name that was merely visible.
                    if sync_duplicates: self.syncdir()
                    return True
                with os.scandir(self.root) as files:
                    sizes=[p.stat().st_size for p in files if p.name.endswith('.event')]
                # AES-GCM adds a 12-byte nonce and a 16-byte tag to each payload.
                if (len(sizes)+len(new)>self.max_events-reserve_events or any(len(raw)>1048576 for raw in new.values())
                    or sum(sizes)+sum(len(raw)+28 for raw in new.values())>self.max_bytes-reserve_bytes):
                    self.counters['dropped']+=len(new)
                    LOG.warning('capture_gap reason=BUFFER_EXHAUSTED')
                    return False
                # A storage failure may interrupt the writes. A replay with identical event IDs is safe.
                temporary=self.root/'event.tmp'
                try:
                    for dest,raw in new.items():
                        encrypted=self.seal(raw)
                        temporary.unlink(missing_ok=True)
                        fd=os.open(temporary,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
                        with os.fdopen(fd,'wb') as f:
                            f.write(encrypted);f.flush();os.fsync(f.fileno())
                        os.replace(temporary,dest)
                        self.counters['accepted']+=1
                    self.syncdir()
                except OSError:
                    temporary.unlink(missing_ok=True);raise
                return True
        except Exception:
            try:
                with self.locked():self.counters['storage_errors']+=1;self.counters['dropped']+=1
            except Exception:self.counters['storage_errors']+=1;self.counters['dropped']+=1
            LOG.warning('capture_gap reason=LOCAL_STORAGE_FAILURE');return False
    def drain(self,sink,max_batch=100):
        # Failure of one event must not prevent a later START resolving an out-of-order FINAL.
        with self.locked():
            for path in self.files()[:max_batch]:
                try:event=json.loads(self.unseal(path.read_bytes()))
                except Exception:
                    self.counters['corrupt']+=1;LOG.warning('capture_gap reason=CORRUPT_EVENT');continue
                try:ack=sink(event)
                except Exception:ack=False
                if ack:
                    path.unlink();self.syncdir();self.counters['delivered']+=1
                else:self.counters['retries']+=1
    def status(self):
        with self.locked():
            sizes=[p.stat() for p in self.files()]
            return {**self.counters,'pendingEvents':len(sizes),'pendingBytes':sum(p.st_size for p in sizes),
                    'oldestPendingSeconds':max(0,int(time.time()-sizes[0].st_mtime)) if sizes else 0,
                    'maxBytes':self.max_bytes,'maxEvents':self.max_events,'forwardingPolicy':'CONTINUE'}

class HttpSink:
    def __init__(self,url,token,timeout=1):
        self.url=url;self.token=token;self.timeout=timeout
        self.opener=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    def __call__(self,event):
        req=urllib.request.Request(self.url,data=json.dumps(event).encode(),headers={'Content-Type':'application/json','X-Collector-Token':self.token})
        try:
            with self.opener.open(req,timeout=self.timeout) as response:
                payload=json.loads(response.read());return response.status==200 and payload.get('data',{}).get('persisted') is True
        except urllib.error.HTTPError as error:
            reject_retired_start(error,event)
            return False
        except (urllib.error.URLError,TimeoutError,ValueError):return False

def scrub(value,depth=0):
    if depth>24:raise ValueError('nesting limit')
    if isinstance(value,dict):
        return {k:('[REDACTED]' if k.lower().replace('_','').replace('-','') in {'authorization','cookie','setcookie','password','apikey','accesstoken','secret'} else scrub(v,depth+1)) for k,v in value.items()}
    if isinstance(value,list):return [scrub(v,depth+1) for v in value]
    return value
