import base64
import json
import os
import pathlib
import select
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

from .raw_batches import RawJournal
from .shared_storage import archive_lease, require_cephfs
from .test_raw_batches import wire
from .raw_wire import FOUR_VIEWS
from scripts.render_collector_deployment import bundle


class SharedDurabilityTest(unittest.TestCase):
    def test_writer_death_after_persist_before_reply(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            packets = root / 'packets'
            program = '''
import pathlib, signal, sys
from collector.raw_batches import RawJournal
from collector.shared_storage import archive_lease
from collector.test_raw_batches import wire
from collector.raw_wire import FOUR_VIEWS
root = pathlib.Path(sys.argv[1])
with archive_lease(root) as acquired:
    assert acquired
    journal = RawJournal(root/'packets', '1'*64, durable_shared=True)
    assert journal.offer(wire(durableCapture=True, captureViews=FOUR_VIEWS))
    assert journal.offer(wire('RAW_PART', b'fixture-before-reply', location='REQUEST_CLIENT', durableCapture=True, captureViews=FOUR_VIEWS))
    print('written', flush=True)
    signal.pause()
'''
            proc = subprocess.Popen([sys.executable, '-c', program, tmp], stdout=subprocess.PIPE)
            try:
                self.assertTrue(select.select([proc.stdout], [], [], 10)[0])
                self.assertEqual(proc.stdout.readline(), b'written\n')
                with archive_lease(root) as acquired:
                    self.assertFalse(acquired)
                # Intake does not need the archive lease to retry on a live writer.
                second = RawJournal(packets, '1'*64, durable_shared=True)
                self.assertTrue(second.offer(wire(durableCapture=True, captureViews=FOUR_VIEWS)))
            finally:
                if proc.poll() is None:
                    proc.kill()
                proc.wait(timeout=5)
                proc.stdout.close()
            with archive_lease(root) as acquired:
                self.assertTrue(acquired)
                self.assertTrue(second.offer(wire('RAW_PART', b'fixture-before-reply', location='REQUEST_CLIENT', durableCapture=True, captureViews=FOUR_VIEWS)))
                self.assertFalse(second.offer(wire('RAW_PART', b'conflicting-fixture', location='REQUEST_CLIENT', durableCapture=True, captureViews=FOUR_VIEWS)))
                stored = [json.loads(second.spool.unseal(p.read_bytes())) for p in second.spool.files()]
                self.assertEqual(len(stored), 2)
                self.assertEqual([base64.b64decode(p['dataBase64']) for p in stored if p['meta']['type']=='RAW_PART'], [b'fixture-before-reply'])

    def test_lost_reply_after_archiving_does_not_requeue_or_change_usage(self):
        with tempfile.TemporaryDirectory() as tmp:
            journal = RawJournal(tmp, '1'*64, durable_shared=True)
            fields = dict(durableCapture=True, captureViews=FOUR_VIEWS)
            start = wire(**fields)
            part = wire('RAW_PART', b'fixture-delivered', location='REQUEST_CLIENT', **fields)
            final = wire('FINAL', status='DENIED', httpStatus=401, gap=False, requestChunks=1,
                         requestBytes=len(b'fixture-delivered'), requestUpstreamChunks=0, requestUpstreamBytes=0,
                         responseUpstreamChunks=0, responseUpstreamBytes=0, **fields)
            for packet in (start, part, final): self.assertTrue(journal.offer(packet))
            seen=[]
            journal.drain(lambda event: seen.append(event['type']) or True)
            self.assertEqual(seen, ['START', 'BODY_PART', 'FINAL'])
            restarted = RawJournal(tmp, '1'*64, durable_shared=True)
            self.assertEqual(restarted.status()['pendingEvents'], 0)
            for packet in (part, final, start): self.assertTrue(restarted.offer(packet))
            self.assertFalse(restarted.offer(wire('RAW_PART', b'wrong-replay', location='REQUEST_CLIENT', **fields)))
            restarted.drain(lambda _: self.fail('already archived packets were offered again'))
            self.assertEqual(restarted.status()['pendingEvents'], 0)

    def test_stalled_prefix_survives_restart_and_joins_late_terminal(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / 'packets'
            journal = RawJournal(path, '1'*64, durable_shared=True)
            fields = dict(durableCapture=True, captureViews=FOUR_VIEWS)
            data = b'old-committed-request'
            for packet in (wire(**fields), wire('RAW_PART', data, location='REQUEST_CLIENT', **fields)):
                self.assertTrue(journal.offer(packet))
            for item in journal.spool.files():
                old = time.time()-7200
                os.utime(item, (old, old))
            events = []
            journal.drain(lambda event: events.append(event) or True)
            self.assertEqual([e['type'] for e in events], ['START', 'BODY_PART', 'CAPTURE_PREFIX'])
            self.assertEqual(base64.b64decode(events[1]['part']['dataBase64']), data)
            self.assertEqual(journal.status()['pendingEvents'], 2)
            self.assertFalse((path.parent / 'held').exists())
            restarted = RawJournal(path, '1'*64, durable_shared=True)
            self.assertTrue(restarted.offer(wire('FINAL', status='DENIED', httpStatus=401, gap=False,
                requestChunks=1, requestBytes=len(data), requestUpstreamChunks=0, requestUpstreamBytes=0,
                responseUpstreamChunks=0, responseUpstreamBytes=0, **fields)))
            events.clear()
            restarted.drain(lambda event: events.append(event) or True)
            self.assertEqual([e['type'] for e in events], ['START', 'BODY_PART', 'FINAL'])
            self.assertEqual(base64.b64decode(events[1]['part']['dataBase64']), data)
            self.assertEqual(restarted.status()['pendingEvents'], 0)

    def test_active_stream_reports_only_new_fragments_and_never_a_terminal(self):
        with tempfile.TemporaryDirectory() as tmp:
            journal = RawJournal(tmp, '1'*64, durable_shared=True)
            fields = dict(durableCapture=True, captureViews=FOUR_VIEWS)
            self.assertTrue(journal.offer(wire(**fields)))
            self.assertTrue(journal.offer(wire('RAW_PART', b'one', location='RESPONSE_CLIENT', **fields)))
            events=[]
            sink=lambda event: events.append(event) or True
            journal.drain(sink)
            journal.drain(sink)
            self.assertEqual([e['type'] for e in events], ['START','BODY_PART'])
            self.assertTrue(journal.offer(wire('RAW_PART', b'two', location='RESPONSE_CLIENT', sequence=1, **fields)))
            journal.drain(sink)
            self.assertEqual([e['type'] for e in events], ['START','BODY_PART','BODY_PART'])
            self.assertEqual(base64.b64decode(events[-1]['part']['dataBase64']), b'two')
            self.assertEqual(journal.status()['pendingEvents'], 3)

    def test_recover_interrupted_raw_cleanup_after_delivery_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            journal = RawJournal(tmp, '1'*64, durable_shared=True)
            fields = dict(durableCapture=True, captureViews=FOUR_VIEWS)
            packets = (wire(**fields), wire('FINAL', status='DENIED', httpStatus=401, gap=False,
                       requestUpstreamChunks=0, requestUpstreamBytes=0, responseUpstreamChunks=0,
                       responseUpstreamBytes=0, **fields))
            for packet in packets: self.assertTrue(journal.offer(packet))
            real_unlink = pathlib.Path.unlink
            unlinks = 0
            def interrupted(path, *args, **kwargs):
                nonlocal unlinks
                if path.suffix == '.event':
                    unlinks += 1
                    if unlinks == 2: raise OSError('test interruption between unlinks')
                return real_unlink(path, *args, **kwargs)
            with patch.object(pathlib.Path, 'unlink', interrupted):
                journal.drain(lambda _: True)
            self.assertEqual(journal.status()['pendingEvents'], 1)
            restarted = RawJournal(tmp, '1'*64, durable_shared=True)
            restarted.drain(lambda _: self.fail('receipt already proves delivery'))
            self.assertEqual(restarted.status()['pendingEvents'], 0)
            for packet in packets: self.assertTrue(restarted.offer(packet))
            self.assertEqual(restarted.status()['pendingEvents'], 0)

    def test_strict_spool_does_not_accept_legacy_packet(self):
        with tempfile.TemporaryDirectory() as tmp:
            journal = RawJournal(tmp, '1'*64, durable_shared=True)
            with self.assertRaisesRegex(ValueError, 'mode mismatch'):
                journal.offer(wire())
            self.assertEqual(journal.status()['pendingEvents'], 0)

    def test_mount_type_is_checked_and_nested_local_mount_rejected(self):
        mountinfo = ('10 1 0:7 / / rw - overlay overlay rw\n'
                     '11 10 0:8 / /var/lib/capture rw - ceph ceph rw\n'
                     '12 11 0:9 / /var/lib/capture/local rw - tmpfs tmpfs rw\n')
        with patch('pathlib.Path.read_text', return_value=mountinfo), patch('pathlib.Path.resolve', autospec=True, side_effect=lambda p:p):
            require_cephfs('/var/lib/capture/state')
            with self.assertRaisesRegex(ValueError, 'CephFS'):
                require_cephfs('/var/lib/capture/local/state')

    def test_strict_deployment_does_not_mutate_legacy_resources(self):
        common = {'namespace':'higress-system','image':'registry/collector@sha256:'+'a'*64,
                  'secretName':'collector-identity','backendCaConfigMap':'backend-ca',
                  'backendEventUrl':'https://backend.example/internal/v1/call-events'}
        legacy = bundle(common | {'storageClass':'hostpath'})['items']
        durable = bundle(common | {'durableSharedClaim':'approved-cephfs-capture'})['items']
        self.assertFalse({o['metadata']['name'] for o in legacy} & {o['metadata']['name'] for o in durable})
        items = {o['kind']:o for o in durable}
        self.assertNotIn('PersistentVolumeClaim', items)
        self.assertEqual(items['PodDisruptionBudget']['spec']['minAvailable'], 1)
        deployment = items['Deployment']['spec']
        self.assertEqual(deployment['replicas'], 2)
        pod = deployment['template']['spec']
        self.assertIn('requiredDuringSchedulingIgnoredDuringExecution', pod['affinity']['podAntiAffinity'])
        self.assertEqual(pod['volumes'][0]['persistentVolumeClaim']['claimName'], 'approved-cephfs-capture')
        self.assertIn({'name':'CAPTURE_DURABLE_SHARED','value':'true'}, pod['containers'][0]['env'])
        with self.assertRaises(ValueError):
            bundle(common | {'durableSharedClaim':'ai-platform-collector'})
