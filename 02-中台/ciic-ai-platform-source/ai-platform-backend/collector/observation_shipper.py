"""Gateway-external file adapter for lightweight observations (no body, no public listener).

A source name denotes one append-only segment. Keep it (including after CRI rename)
until the shipper reports it as retirable. Do not reuse it for a new file.
"""
import argparse
import contextlib
from dataclasses import dataclass
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import time
import urllib.error
import urllib.parse
import urllib.request

if __package__:
    from .native_observation import ID, Observations
else:
    from native_observation import ID, Observations

MAX_LINE = 262144
MAX_PENDING = 100_000
SOURCE_FORMATS = ('access-jsonl','cri-access','mcp-receipt')


class SourceError(RuntimeError):
    pass


@contextlib.contextmanager
def state(root):
    root.mkdir(mode=0o700, parents=True, exist_ok=True)
    if root.is_symlink() or root.stat().st_uid != os.getuid() or root.stat().st_mode & 0o077:
        raise SourceError('shipper state directory must be private')
    with open(root / 'owner.lock', 'a', encoding='ascii') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        with contextlib.closing(sqlite3.connect(root / 'outbox.db', isolation_level=None)) as db:
            db.execute('PRAGMA journal_mode=WAL')
            db.execute('PRAGMA synchronous=FULL')
            db.executescript('''
            CREATE TABLE IF NOT EXISTS position(
              source TEXT PRIMARY KEY, device INTEGER NOT NULL, inode INTEGER NOT NULL,
              offset INTEGER NOT NULL, tail TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS source_manifest(
              source TEXT PRIMARY KEY, final_bytes INTEGER, verified INTEGER NOT NULL DEFAULT 0,
              retired INTEGER NOT NULL DEFAULT 0);
            CREATE TABLE IF NOT EXISTS pending(
              serial INTEGER PRIMARY KEY, event TEXT NOT NULL);
            ''')
            yield db


@contextlib.contextmanager
def atomic(db):
    db.execute('BEGIN IMMEDIATE')
    try:
        yield
        db.execute('COMMIT')
    except BaseException:
        db.execute('ROLLBACK')
        raise


def recent(f, offset):
    f.seek(max(0, offset-4096))
    tail=f.read(min(offset,4096))
    if len(tail)!=min(offset,4096):
        raise SourceError('source truncated')
    return hashlib.sha256(tail).hexdigest()


def line_at_cursor(f, fmt):
    """Return (end, payload), or None for an uncommitted tail, including CRI fragments."""
    accumulated = bytearray()
    consumed = 0
    partial = False
    for _ in range(128):
        line = f.readline(MAX_LINE + 1)
        if len(line)>MAX_LINE:
            raise SourceError('source line exceeds size limit')
        if not line.endswith(b'\n'):
            return None
        consumed += len(line)
        if fmt != 'cri-access':
            return f.tell(), line
        parts = line[:-1].split(b' ', 3)
        if len(parts)!=4 or parts[1] not in (b'stdout', b'stderr') or parts[2] not in (b'P', b'F'):
            raise SourceError('invalid CRI frame')
        _, stream, flag, fragment = parts
        if stream==b'stderr':
            if not partial:
                return f.tell(), None
        else:
            accumulated.extend(fragment)
            partial = flag==b'P'
            if flag==b'F':
                if len(accumulated)>MAX_LINE or consumed>MAX_LINE * 2:
                    raise SourceError('CRI message exceeds size limit')
                return f.tell(), bytes(accumulated)
        if len(accumulated)>MAX_LINE or consumed>MAX_LINE * 2:
            raise SourceError('CRI message exceeds size limit')
    raise SourceError('too many CRI fragments in one record')


def payload(line, fmt):
    if line is None:
        return None
    if fmt!='mcp-receipt' and not line.lstrip().startswith(b'{'):
        return None
    try:
        data=json.loads(line)
    except (ValueError, RecursionError):
        raise SourceError('invalid source JSON') from None
    if not isinstance(data,dict):
        raise SourceError('invalid source record')
    return data


def source_key(gateway, segment, fmt):
    if fmt not in SOURCE_FORMATS or not re.fullmatch(r'[A-Za-z0-9_.-]{1,110}', segment) or not ID.fullmatch(gateway):
        raise SourceError('invalid trusted source identity')
    return f'{gateway}:{fmt}:{segment}'


def collect(db, adapter, gateway, segment, path, fmt, *, batch=256, final_bytes=None):
    key=source_key(gateway,segment,fmt)
    rows=events=0
    with os.fdopen(os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK),'rb') as f, atomic(db):
        st=os.fstat(f.fileno())
        if not stat.S_ISREG(st.st_mode):
            raise SourceError('source must be a regular file')
        if final_bytes is not None and st.st_size!=final_bytes:
            raise SourceError('sealed source does not match its declared size')
        previously=db.execute('SELECT device,inode,offset,tail FROM position WHERE source=?',(key,)).fetchone()
        offset=previously[2] if previously else 0
        tail=recent(f,offset)
        if previously and previously!=(st.st_dev,st.st_ino,offset,tail):
            raise SourceError('source segment changed; refusing to advance cursor')
        room=MAX_PENDING-db.execute('SELECT COUNT(*) FROM pending').fetchone()[0]
        end=offset
        while rows<batch and events<room:
            record=line_at_cursor(f,fmt)
            if record is None:
                if final_bytes is not None and end!=final_bytes:
                    raise SourceError('sealed source has an incomplete final record')
                break  # Wait for the writer without advancing the checkpoint.
            next_end,line=record
            if final_bytes is not None and next_end>final_bytes:
                raise SourceError('sealed source grew during collection')
            item=payload(line,fmt)
            if item is not None:
                fact=adapter.event(gateway,item,f'{segment}:{end}',source='MCP_TOOL' if fmt=='mcp-receipt' else 'ACCESS')
                if fact is not None:
                    db.execute('INSERT INTO pending(event) VALUES(?)',(json.dumps(fact,separators=(',',':')),))
                    events+=1
            end=next_end
            rows+=1
        if end!=offset:
            db.execute('''INSERT INTO position VALUES(?,?,?,?,?)
                ON CONFLICT(source) DO UPDATE SET offset=excluded.offset,tail=excluded.tail''',
                       (key,st.st_dev,st.st_ino,end,recent(f,end)))
        if final_bytes is not None and end==final_bytes:
            if os.fstat(f.fileno()).st_size!=final_bytes:
                raise SourceError('sealed source grew during collection')
            db.execute('UPDATE source_manifest SET verified=1 WHERE source=? AND final_bytes=?',(key,final_bytes))
    return rows,events,end


class DeliveryUnavailable(SourceError):
    """Safe to retry; queued facts and source checkpoints remain intact."""


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def destination(url):
    parsed=urllib.parse.urlsplit(url)
    if (parsed.scheme not in ('https','http') or not parsed.hostname or parsed.username is not None or parsed.password is not None
            or parsed.path not in ('','/') or parsed.query or parsed.fragment
            or parsed.scheme=='http' and parsed.hostname not in ('127.0.0.1','::1')):
        raise SourceError('destination must be HTTPS or loopback HTTP without a path')
    return url.rstrip('/')+'/internal/v1/call-events'


def deliver(db, endpoint, token, *, batch=256, opener=None):
    if len(token)<24 or not re.fullmatch(r'[!-~]+',token):
        raise SourceError('invalid collector credential')
    opener=opener or urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    sent=0
    for seq, record in db.execute('SELECT serial,event FROM pending ORDER BY serial LIMIT ?',(batch,)).fetchall():
        req=urllib.request.Request(endpoint,data=record.encode(),headers={'Content-Type':'application/json','X-Collector-Token':token})
        try:
            with opener.open(req, timeout=5) as response:
                body=json.loads(response.read(8193))
                if response.status!=200 or not isinstance(body,dict) or not isinstance(ack:=body.get('data'),dict) or ack.get('persisted') is not True or type(ack.get('duplicate')) is not bool:
                    raise SourceError('receiver did not confirm durable persistence')
        except urllib.error.HTTPError as exc:
            exc.close()
            cls=DeliveryUnavailable if exc.code in (408,429) or exc.code>=500 else SourceError
            raise cls(f'receiver HTTP {exc.code}; event retained') from None
        except OSError:
            raise DeliveryUnavailable('delivery interrupted; event retained') from None
        except (ValueError,RecursionError):
            raise SourceError('receiver returned invalid acknowledgement; event retained') from None
        db.execute('DELETE FROM pending WHERE serial=?',(seq,))
        sent+=1
    return sent


@dataclass(frozen=True)
class Source:
    gateway: str
    segment: str
    input: Path
    format: str
    final_bytes: int | None = None

    def key(self):
        return source_key(self.gateway,self.segment,self.format)


def sources_from_file(path):
    rows=json.loads(path.read_text())
    if not isinstance(rows,list) or len(rows)>1024:
        raise SourceError('invalid source manifest')
    sources=[];keys=set();paths=set()
    required={'gateway','segment','input','format'}
    for row in rows:
        if not isinstance(row,dict) or not required<=row.keys() or row.keys()-required-{'final_bytes'} or not all(isinstance(row[k],str) for k in required):
            raise SourceError('invalid source manifest entry')
        size=row.get('final_bytes')
        if 'final_bytes' in row and (type(size) is not int or not 0<=size<2**63):
            raise SourceError('invalid sealed source size')
        source=Source(row['gateway'],row['segment'],Path(row['input']),row['format'],size)
        key=source.key()
        if key in keys or not source.input.is_absolute() or '..' in source.input.parts or source.input in paths:
            raise SourceError('source identities and absolute paths must be unique')
        keys.add(key);paths.add(source.input);sources.append(source)
    return sources


def reconcile_manifest(db, sources):
    """Refuse unacknowledged removals and reuse, even across shipper restarts.

    The owner may remove a sealed segment once its cursor is in the local durable
    outbox. It need not wait for delivery; never remove the shipper's outbox.
    """
    desired={source.key():source.final_bytes for source in sources}
    if len(desired)!=len(sources):
        raise SourceError('duplicate source identities')
    with atomic(db):
        previous={key:(size,verified) for key,size,verified in db.execute('''
            SELECT source,final_bytes,verified FROM source_manifest WHERE retired=0''')}
        for key,(_,verified) in previous.items():
            if key not in desired:
                if not verified:
                    raise SourceError('manifest removed a source before its final checkpoint')
                db.execute('UPDATE source_manifest SET retired=1 WHERE source=?',(key,))
        for key,size in desired.items():
            if key not in previous:
                n=db.execute('INSERT OR IGNORE INTO source_manifest(source,final_bytes) VALUES(?,?)',(key,size)).rowcount
                if not n:
                    raise SourceError('retired source identity cannot be reused')
            elif previous[key][0] is not None and previous[key][0]!=size:
                raise SourceError('manifest changed a sealed source')
            elif size is not None:
                db.execute('UPDATE source_manifest SET final_bytes=? WHERE source=?',(size,key))


def main():
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--bindings',type=Path,required=True)
    cli.add_argument('--state-dir',type=Path,required=True)
    cli.add_argument('--manifest',type=Path,help='Trusted catalog of current and rotated segments; re-read on each pass')
    cli.add_argument('--gateway')
    cli.add_argument('--segment')
    cli.add_argument('--input',type=Path)
    cli.add_argument('--format',choices=SOURCE_FORMATS)
    cli.add_argument('--backend',required=True)
    cli.add_argument('--follow',action='store_true')
    args=cli.parse_args()
    single=(args.gateway,args.segment,args.input,args.format)
    if args.manifest and any(single) or not args.manifest and not all(single):
        cli.error('specify a source manifest or all four single-source arguments')
    try:
        adapter=Observations.from_config(json.loads(args.bindings.read_text()))
        token=os.environ.get('PLATFORM_COLLECTOR_TOKEN','')
        endpoint=destination(args.backend)
        retry=.5
        last_offsets=None
        with state(args.state_dir) as db:
            while True:
                sources=sources_from_file(args.manifest) if args.manifest else [Source(*single)]
                if args.manifest:
                    reconcile_manifest(db,sources)
                rows=events=0;offsets=[]
                for source in sources:
                    n, count, offset=collect(db,adapter,source.gateway,source.segment,source.input,source.format,final_bytes=source.final_bytes)
                    rows+=n;events+=count
                    offsets.append(dict(gateway=source.gateway,segment=source.segment,format=source.format,offset=offset,
                                        retirable=source.final_bytes==offset))
                try:
                    sent=deliver(db,endpoint,token)
                except DeliveryUnavailable:
                    if not args.follow:
                        raise
                    print(json.dumps(dict(state='DELIVERY_RETRY',offsets=offsets,retrySeconds=retry,
                                          pending=db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])),flush=True)
                    time.sleep(retry);retry=min(retry*2,15)
                    continue
                retry=.5
                if rows or sent or offsets!=last_offsets or not args.follow:
                    print(json.dumps(dict(state='READY',read=rows,stored=events,delivered=sent,offsets=offsets,
                                          pending=db.execute('SELECT COUNT(*) FROM pending').fetchone()[0])),flush=True)
                last_offsets=offsets
                if not rows and not sent:
                    if not args.follow:
                        return
                    time.sleep(.5)
    except (OSError,sqlite3.Error,ValueError,TypeError,SourceError) as exc:
        cli.exit(1,(str(exc) if isinstance(exc,SourceError) else 'observation shipper failed; check source and state')+'\n')


if __name__=='__main__':
    main()
