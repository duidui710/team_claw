#!/usr/bin/env python3
"""Local experimental sidecar. Reads isolated gateway access-log JSON from stdin.
Usage: kubectl logs -n himarket-review POD --tail=-1 -f | python3 collector/run_fixture.py POD_UID
Only synthetic single-application route mapping is enabled; never deploy this identity mapping.
"""
import json,pathlib,signal,sys,threading,time,logging
from spool import Spool,HttpSink
from higress_access import fixture_events
logging.basicConfig(level=logging.WARNING,format='%(message)s')
ROOT=pathlib.Path(__file__).resolve().parents[1]
if len(sys.argv)!=2:raise SystemExit('isolated gateway pod UID required')
C=json.loads((ROOT/'runtime/credentials.json').read_text());app=json.loads((ROOT/'runtime/availability-fixture.json').read_text())['applicationId']
spool=Spool(ROOT/'runtime/fixture-collector',C['vaultKey']);sink=HttpSink('http://127.0.0.1:18091/internal/v1/call-events',C['collectorToken'])
stop=threading.Event()
def drain():
    while not stop.is_set():
        try:spool.drain(sink,max_batch=20)
        except Exception:logging.warning('capture_gap reason=COLLECTOR_DRAIN_FAILURE')
        stop.wait(1)
thread=threading.Thread(target=drain,daemon=True);thread.start()
signal.signal(signal.SIGTERM,lambda *_:sys.exit(0))
try:
    for line in sys.stdin:
        try:row=json.loads(line)
        except ValueError:continue
        try:
            for event in fixture_events(row,sys.argv[1],app):spool.offer(event)
        except Exception:logging.warning('capture_gap reason=SOURCE_NORMALIZATION_FAILURE')
finally:stop.set();thread.join(timeout=2)
