"""Configured mTLS intake and independent durable delivery; no business forwarding."""
import argparse, contextlib, fcntl, hmac, http.server, json, logging, os, pathlib, signal, ssl
import threading, time, urllib.error, urllib.request, re
from urllib.parse import urlsplit
from .raw_batches import RawJournal
from .process_inbox import ProcessInbox, PATH as PROCESS_PATH, RECEIPT as PROCESS_RECEIPT
from .profiles import validate as validate_profiles
from .spool import reject_retired_start
from .shared_storage import archive_lease, require_cephfs, sync_directory

LOG = logging.getLogger('platform.collector.service')

def mounted(path, hex_key=False):
    with pathlib.Path(path).open('rb') as stream:
        data = stream.read(4097)
    value = data.decode('ascii').strip()
    if len(data) > 4096 or not value or any(ord(c) < 33 or ord(c) > 126 for c in value):
        raise ValueError('Invalid mounted credential')
    if hex_key and (len(value) != 64 or len(bytes.fromhex(value)) != 32):
        raise ValueError('Invalid mounted key')
    return value

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

class SecureSink:
    def __init__(self, url, token_file, ca_file):
        parsed = urlsplit(url)
        if parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path != '/internal/v1/call-events':
            raise ValueError('Invalid backend HTTPS event endpoint')
        self.url, self.token_file = url, token_file
        context = ssl.create_default_context(cafile=ca_file)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect(), urllib.request.HTTPSHandler(context=context))
    def __call__(self, event):
        try:
            request = urllib.request.Request(self.url, data=json.dumps(event).encode(), headers={
                'Content-Type': 'application/json', 'X-Collector-Token': mounted(self.token_file)})
            with self.opener.open(request, timeout=3) as response:
                payload = response.read(65537)
                return len(payload) <= 65536 and response.status == 200 and json.loads(payload).get('data', {}).get('persisted') is True
        except urllib.error.HTTPError as error:
            reject_retired_start(error,event)
            return False
        except Exception:
            return False  # Never print response bodies, credentials or original call content.

    def profiles(self):
        request=urllib.request.Request(self.url.rsplit('/',1)[0]+'/capture-profiles',headers={'X-Collector-Token':mounted(self.token_file)})
        with self.opener.open(request,timeout=3) as response:
            data=response.read(524289)
            if response.status!=200 or len(data)>524288:raise ValueError('Invalid profile response')
            return validate_profiles(json.loads(data)['data'])

def configuration(env):
    required = ['CAPTURE_CERT_FILE', 'CAPTURE_PRIVATE_KEY_FILE', 'CAPTURE_CLIENT_CA_FILE',
                'CAPTURE_TOKEN_FILE', 'CAPTURE_SPOOL_KEY_FILE', 'CAPTURE_BACKEND_TOKEN_FILE',
                'CAPTURE_BACKEND_CA_FILE', 'CAPTURE_BACKEND_URL', 'CAPTURE_SPOOL_DIR']
    c = {key: env[key] for key in required}
    for key, value in c.items():
        if key.endswith('_FILE') or key.endswith('_DIR'):
            if not pathlib.Path(value).is_absolute():
                raise ValueError('Mounted paths must be absolute')
    if env.get('CAPTURE_PROFILE_SYNC','false') not in ('true','false'):raise ValueError('Invalid profile synchronization setting')
    shared=env.get('CAPTURE_DURABLE_SHARED','false')
    if shared not in ('true','false'): raise ValueError('Invalid durability mode')
    c['durable_shared']=shared=='true'
    local = env.get('CAPTURE_PROCESS_INBOX_DIR')
    if local:
        inbox_path, archive_path = pathlib.Path(local), pathlib.Path(c['CAPTURE_SPOOL_DIR']).resolve()
        if (not inbox_path.is_absolute() or inbox_path.resolve().is_relative_to(archive_path)
                or archive_path.is_relative_to(inbox_path.resolve())):
            raise ValueError('Process intake needs a separate absolute node-local directory')
    c['process_inbox_dir'] = local
    c['health_dir']=env.get('CAPTURE_HEALTH_DIR',c['CAPTURE_SPOOL_DIR'])
    if not pathlib.Path(c['health_dir']).is_absolute() or c['durable_shared'] and pathlib.Path(c['health_dir']).resolve().is_relative_to(pathlib.Path(c['CAPTURE_SPOOL_DIR']).resolve()):
        raise ValueError('Shared storage needs independent per-pod health state')
    c['profile_sync']=env.get('CAPTURE_PROFILE_SYNC','false')=='true'
    c['port'] = int(env.get('CAPTURE_PORT', '18872'))
    c['host'] = env.get('CAPTURE_BIND_ADDRESS', '0.0.0.0')
    c['max_bytes'] = int(env.get('CAPTURE_MAX_BYTES', '67108864'))
    c['max_events'] = int(env.get('CAPTURE_MAX_EVENTS', '10000'))
    for name, field in [('CAPTURE_OPENAI_INTERFACES', 'usage_interfaces'),
                        ('CAPTURE_OPENAI_CACHE_INTERFACES', 'cache_usage_interfaces')]:
        interfaces = env.get(name, '')
        c[field] = interfaces.split(',') if interfaces else []
        if len(c[field]) > 128 or len(c[field]) != len(set(c[field])) or any(not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]{0,63}', i) for i in c[field]):
            raise ValueError('Invalid explicit OpenAI interface profile')
    if set(c['usage_interfaces']) & set(c['cache_usage_interfaces']):
        raise ValueError('Conflicting usage profiles')
    if not 1 <= c['port'] <= 65535 or not 1 <= c['max_bytes'] <= 1073741824 or not 1 <= c['max_events'] <= 100000:
        raise ValueError('Invalid service bounds')
    return c

class Intake(http.server.ThreadingHTTPServer):
    daemon_threads = True
    request_queue_size = 32
    def __init__(self, c, journal, context):
        self.c, self.journal, self.context = c, journal, context
        self.active = threading.BoundedSemaphore(16)
        super().__init__((c['host'], c['port']), Handler)
    def process_request(self, request, address):
        if not self.active.acquire(blocking=False):
            self.shutdown_request(request); return
        try:
            super().process_request(request, address)
        except Exception:
            self.active.release(); raise
    def process_request_thread(self, request, address):
        # Handshakes run in bounded worker threads; a slow client cannot block accept.
        try:
            request.settimeout(2)
            secured = self.context.wrap_socket(request, server_side=True) if self.context else request
            super().process_request_thread(secured, address)
        except Exception:
            self.shutdown_request(request)
        finally:
            self.active.release()
    def handle_error(self, request, address):
        LOG.warning('capture_gap reason=INTAKE_FAILURE')

class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass
    def reply(self, code, durable=False):
        self.send_response(code)
        self.send_header('Content-Length', '0')
        if durable: self.send_header('X-Capture-Durability', PROCESS_RECEIPT if durable == PROCESS_RECEIPT else 'shared-fsync-v1')
        self.end_headers()
    def do_POST(self):
        try:
            if self.path not in ('/capture-batch', '/capture-batch/durable', PROCESS_PATH):
                self.reply(404); return
            if getattr(self.server, 'legacy_http_only', False) and self.path != '/capture-batch':
                self.reply(412); return
            durable=self.path=='/capture-batch/durable'
            process = self.path == PROCESS_PATH
            inbox = getattr(self.server, 'process_inbox', None)
            legacy = getattr(self.server, 'legacy_inbox', None) if self.path == '/capture-batch' else None
            if (process and inbox is None) or (not process and not legacy and (inbox is not None or durable != self.server.c.get('durable_shared',False))):
                self.reply(412); return
            token = mounted(self.server.c['CAPTURE_TOKEN_FILE'])
            if len(self.headers.get_all('X-Capture-Token', [])) != 1 or not hmac.compare_digest(self.headers.get('X-Capture-Token', ''), token):
                self.reply(403); return
            if self.headers.get('Transfer-Encoding') or len(self.headers.get_all('Content-Length', [])) != 1:
                self.reply(400); return
            size = int(self.headers['Content-Length'])
            if not 4 <= size <= 160 * 1024:
                self.reply(413); return
            wire = self.rfile.read(size)
            if len(wire) != size:
                self.reply(400); return
            stored=(inbox if process else (legacy or self.server.journal)).offer(wire)
            self.reply(202 if stored else 503, durable=stored and (PROCESS_RECEIPT if process else durable))
        except (ValueError, TypeError, KeyError, UnicodeError):
            self.reply(400)
        except Exception:
            self.reply(503)

def run(c, *, local_sink=None, local_async_dir=None, legacy_local_http=False):
    # Only the desktop launcher can preserve the already-deployed local HTTP
    # collector address. Production CLI has no option for plaintext intake.
    context = None
    if legacy_local_http:
        if local_sink is None or local_async_dir is None or c['durable_shared'] or c['port'] != 18973 or c.get('process_inbox_dir'):
            raise ValueError('Plaintext compatibility is restricted to the local desktop asynchronous collector')
    else:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(c['CAPTURE_CERT_FILE'], c['CAPTURE_PRIVATE_KEY_FILE'])
        context.load_verify_locations(c['CAPTURE_CLIENT_CA_FILE']); context.verify_mode = ssl.CERT_REQUIRED
    mounted(c['CAPTURE_TOKEN_FILE']); mounted(c['CAPTURE_BACKEND_TOKEN_FILE'])
    sink = local_sink if local_sink is not None else SecureSink(c['CAPTURE_BACKEND_URL'], c['CAPTURE_BACKEND_TOKEN_FILE'], c['CAPTURE_BACKEND_CA_FILE'])
    root = pathlib.Path(c['CAPTURE_SPOOL_DIR'])
    health = pathlib.Path(c['health_dir'])
    shared = c['durable_shared']
    process_dir = c.get('process_inbox_dir')
    if shared:
        require_cephfs(root)
    root.mkdir(parents=True, exist_ok=True); os.chmod(root, 0o700)
    health.mkdir(parents=True, exist_ok=True); os.chmod(health, 0o700)
    owner = None
    if not shared:
        owner = (root / 'service.lock').open('a'); os.chmod(owner.name, 0o600)
        fcntl.flock(owner, fcntl.LOCK_EX | fcntl.LOCK_NB)
    journal = RawJournal(root / 'packets', mounted(c['CAPTURE_SPOOL_KEY_FILE'], True), usage_interfaces=c['usage_interfaces'], cache_usage_interfaces=c['cache_usage_interfaces'], max_bytes=c['max_bytes'], max_events=c['max_events'], profile_rules={} if c['profile_sync'] else None, durable_shared=shared or bool(process_dir))
    if shared:
        sync_directory(root)
        sync_directory(root.parent)
    profile_status={'enabled':c['profile_sync'],'state':'AWAITING_SYNC' if c['profile_sync'] else 'STATIC','failures':0,'loadedProfiles':0}
    server = Intake(c, journal, context); stop = threading.Event()
    server.legacy_http_only = legacy_local_http
    inbox = None
    if process_dir:
        inbox = ProcessInbox(process_dir, mounted(c['CAPTURE_SPOOL_KEY_FILE'], True),
                             max_bytes=c['max_bytes'], max_batches=c['max_events'])
        server.process_inbox = inbox
    legacy, legacy_journal = None, None
    if local_async_dir is not None:
        if local_sink is None or shared or not (inbox or legacy_local_http):
            raise ValueError('The non-blocking migration endpoint is local-only')
        local_root = pathlib.Path(local_async_dir)
        key = mounted(c['CAPTURE_SPOOL_KEY_FILE'], True)
        legacy = ProcessInbox(local_root/'inbox', key, max_bytes=c['max_bytes'], max_batches=c['max_events'], strict=False)
        legacy_journal = RawJournal(local_root/'archive', key, max_bytes=c['max_bytes'], max_events=c['max_events'], profile_rules={})
        server.legacy_inbox = legacy
    def handoff():
        while not stop.is_set():
            wake = (legacy if legacy_local_http else inbox).changed
            wake.clear()
            try:
                moved = inbox.pump(journal.offer) if inbox else 0
                if legacy:
                    moved += legacy.pump(legacy_journal.offer)
                if moved:
                    continue
            except Exception:
                LOG.warning('capture_gap reason=PROCESS_INBOX_HANDOFF_FAILURE')
            wake.wait(.2)
    mover = threading.Thread(target=handoff, daemon=True) if inbox or legacy else None
    if mover:
        mover.start()
    def delivery():
        next_sync=0
        while not stop.is_set():
            if c['profile_sync'] and time.monotonic()>=next_sync:
                next_sync=time.monotonic()+15
                try:
                    rules=sink.profiles()
                    if any(k in rules and v!=rules[k] for k,v in journal.profile_rules.items()):raise ValueError('Immutable profile changed')
                    journal.profile_rules=rules
                    if legacy_journal:
                        legacy_journal.profile_rules=rules
                    profile_status.update(state='SYNCED',loadedProfiles=len(rules))
                except Exception:
                    profile_status.update(state='SYNC_FAILED',failures=profile_status['failures']+1)
                    LOG.warning('capture_gap reason=PROFILE_SYNC_FAILURE')

            try:
                with (archive_lease(root) if shared else contextlib.nullcontext(True)) as owns_archive:
                    if owns_archive:
                        journal.drain(sink, max_calls=1)
                        if legacy_journal:
                            legacy_journal.drain(sink, max_calls=8)
            except Exception:
                LOG.warning('capture_gap reason=DELIVERY_FAILURE')
            stop.wait(.5)
    worker = threading.Thread(target=delivery, daemon=True); worker.start()
    def heartbeat():
        last_warn = None
        while not stop.is_set():
            try:
                status = {**journal.status(), 'processId': os.getpid(), 'time': time.time(), 'workerAlive': worker.is_alive(), 'profileSync':dict(profile_status)}
                if inbox:
                    status['processInbox'] = inbox.status()
                if mover:
                    status['workerAlive'] &= mover.is_alive()
                if legacy:
                    status['asyncInbox'] = legacy.status()
                    status['asyncArchive'] = legacy_journal.status()
                if shared or inbox or legacy:
                    status['highWater'] = (status['pendingEvents'] * 5 >= status['maxEvents'] * 4 or
                                           status['pendingBytes'] * 5 >= status['maxBytes'] * 4 or bool(inbox and (
                                           status['processInbox']['pendingBytes'] * 5 >= inbox.max_bytes * 4 or
                                           status['processInbox']['pendingBatches'] * 5 >= inbox.max_batches * 4)) or bool(legacy and (
                                           status['asyncInbox']['pendingBytes'] * 5 >= legacy.max_bytes * 4 or
                                           status['asyncInbox']['pendingBatches'] * 5 >= legacy.max_batches * 4 or
                                           status['asyncArchive']['pendingEvents'] * 5 >= legacy_journal.spool.max_events * 4 or
                                           status['asyncArchive']['pendingBytes'] * 5 >= legacy_journal.spool.max_bytes * 4)))
                    if status['highWater'] and (last_warn is None or time.monotonic() - last_warn >= 60):
                        LOG.warning('capture_capacity reason=DURABLE_JOURNAL_HIGH_WATER')
                        last_warn = time.monotonic()
                temporary = health / 'health.tmp'
                with os.fdopen(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), 'w') as out:
                    json.dump(status, out)
                os.replace(temporary, health / 'health.json')
            except Exception:
                LOG.warning('capture_gap reason=HEALTH_FAILURE')
            stop.wait(1)
    monitor = threading.Thread(target=heartbeat, daemon=True); monitor.start()
    def shutdown(*args):
        stop.set()
        threading.Thread(target=server.shutdown, daemon=True).start()
    signal.signal(signal.SIGTERM, shutdown); signal.signal(signal.SIGINT, shutdown)
    try:
        server.serve_forever(poll_interval=.2)
    finally:
        stop.set(); server.server_close(); worker.join(timeout=10); monitor.join(timeout=2)
        (health / 'health.json').unlink(missing_ok=True)
        if mover: mover.join(timeout=2)
        if inbox: inbox.close()
        if legacy: legacy.close()
        if owner is not None: owner.close()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--healthcheck', action='store_true')
    args = parser.parse_args()
    try:
        if args.healthcheck:
            data = json.loads((pathlib.Path(os.environ.get('CAPTURE_HEALTH_DIR') or os.environ['CAPTURE_SPOOL_DIR']) / 'health.json').read_text())
            os.kill(int(data['processId']), 0)
            return 0 if 0 <= time.time() - data['time'] < 10 and data['workerAlive'] else 1
        run(configuration(os.environ)); return 0
    except Exception:
        LOG.error('collector_start_or_health_failed')
        return 1

if __name__ == '__main__':
    raise SystemExit(main())
