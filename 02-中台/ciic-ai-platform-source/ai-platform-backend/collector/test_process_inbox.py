import http.client
import os
import pathlib
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

from .process_inbox import ProcessInbox
from .raw_wire import FOUR_VIEWS
from .test_raw_batches import wire

KEY = '12' * 32


def packet(kind='START', body=b''):
    fields = dict(durableCapture=True, captureViews=FOUR_VIEWS)
    if body:
        fields['location'] = 'REQUEST_CLIENT'
    return wire(kind, body, **fields)


class ProcessInboxTest(unittest.TestCase):
    def test_receipt_validates_but_does_not_materialize_body(self):
        with tempfile.TemporaryDirectory() as folder:
            data = packet('RAW_PART', bytes(range(256)) * 128)
            inbox = ProcessInbox(folder, KEY, max_bytes=160000, max_batches=16)
            try:
                with patch('collector.raw_wire.base64.b64encode', side_effect=AssertionError('receipt encoded body')):
                    with self.assertRaises(ValueError):
                        inbox.offer(data[:-1])
                    self.assertTrue(inbox.offer(data))
                got = []
                self.assertEqual(inbox.pump(lambda blob: not got.append(blob)), 1)
                self.assertEqual(got, [data])
            finally:
                inbox.close()

    def test_ack_without_fsync_dedup_and_restart(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            data = packet('RAW_PART', b'no-plaintext-on-disk')
            child = subprocess.Popen([sys.executable, '-c', '''
import os, sys, time
from collector.process_inbox import ProcessInbox
from unittest.mock import patch
with patch('os.fsync', side_effect=AssertionError('fsync on the intake path')):
    disk = ProcessInbox(sys.argv[1], sys.argv[2], max_bytes=160000, max_batches=16)
    assert disk.offer(sys.stdin.buffer.read())
    print('ACK', flush=True)
    time.sleep(120)
''', str(root), KEY], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
            try:
                child.stdin.write(data)
                child.stdin.close()
                self.assertEqual(child.stdout.readline(), b'ACK\n')
            finally:
                child.kill()
                child.wait(timeout=5)
                child.stdout.close()
            files = list(root.glob('*.batch'))
            self.assertEqual(len(files), 1)
            self.assertNotIn(b'no-plaintext-on-disk', files[0].read_bytes())
            inbox = ProcessInbox(root, KEY, max_bytes=160000, max_batches=16)
            try:
                self.assertTrue(inbox.offer(data))
                self.assertEqual(inbox.status()['pendingBatches'], 1)
                self.assertEqual(inbox.pump(lambda _: False), 0)
                got = []
                self.assertEqual(inbox.pump(lambda x: not got.append(x)), 1)
                self.assertEqual(got, [data])
                self.assertEqual(inbox.status()['pendingBytes'], 0)
            finally:
                inbox.close()

    def test_local_http_async_accept_before_handoff_and_sigkill_replay(self):
        with tempfile.TemporaryDirectory() as folder:
            root = pathlib.Path(folder)
            token = 'local-test-token-' * 3
            token_file = root / 'token'
            token_file.write_text(token)
            batch = wire('RAW_PART', b'async-nonplaintext', location='REQUEST_CLIENT')
            # Exercise the real HTTP handler, without a backend/worker. If an
            # intake tries to wait for archive (or fsync), it cannot return 202.
            child = subprocess.Popen([sys.executable, '-u', '-c', """
import pathlib, sys
from unittest.mock import patch
from collector.process_inbox import ProcessInbox
from collector.service import Intake
root=pathlib.Path(sys.argv[1])
with patch('os.fsync', side_effect=AssertionError('fsync in intake')):
    inbox=ProcessInbox(root/'inbox', sys.argv[2], max_bytes=160000, max_batches=16, strict=False)
    with Intake({'host':'127.0.0.1','port':0,'CAPTURE_TOKEN_FILE':str(root/'token')}, None, None) as server:
        server.legacy_http_only=True
        server.legacy_inbox=inbox
        print(server.server_port, flush=True)
        server.serve_forever()
""", str(root), KEY], stdout=subprocess.PIPE)
            try:
                port = int(child.stdout.readline())
                def post(path, headers):
                    conn = http.client.HTTPConnection('127.0.0.1', port, timeout=2)
                    try:
                        conn.request('POST', path, batch, headers)
                        res = conn.getresponse()
                        return res.status, res.getheader('X-Capture-Durability')
                    finally:
                        conn.close()
                self.assertEqual(post('/capture-batch', {}), (403, None))
                self.assertEqual(post('/capture-batch/process', {'X-Capture-Token':token}), (412, None))
                self.assertEqual(post('/capture-batch/durable', {'X-Capture-Token':token}), (412, None))
                self.assertEqual(post('/capture-batch', {'X-Capture-Token':token}), (202, None))
            finally:
                child.kill(); child.wait(timeout=5); child.stdout.close()
            disk = ProcessInbox(root/'inbox', KEY, max_bytes=160000, max_batches=16, strict=False)
            try:
                self.assertEqual(disk.status()['pendingBatches'], 1)
                self.assertEqual(disk.pump(lambda _wire: False), 0)
                self.assertEqual(disk.pump(lambda value: value == batch), 1)
                self.assertEqual(disk.status()['pendingBatches'], 0)
            finally:
                disk.close()

    def test_archive_wait_does_not_block_intake(self):
        with tempfile.TemporaryDirectory() as folder:
            inbox = ProcessInbox(folder, KEY, max_bytes=160000, max_batches=16)
            blocked, release = threading.Event(), threading.Event()
            def wait(_):
                blocked.set()
                return release.wait(5)
            inbox.offer(packet())
            t = threading.Thread(target=inbox.pump, args=(wait,))
            try:
                t.start()
                self.assertTrue(blocked.wait(2))
                with patch.object(os, 'fsync', side_effect=AssertionError('fsync on intake')):
                    self.assertTrue(inbox.offer(packet('RAW_PART', b'while-archive-is-stalled')))
                self.assertEqual(inbox.status()['pendingBatches'], 2)
            finally:
                release.set()
                t.join(2)
                inbox.close()

    def test_wrong_ack_mode_capacity_and_no_second_owner(self):
        with tempfile.TemporaryDirectory() as folder:
            inbox = ProcessInbox(folder, KEY, max_bytes=160000, max_batches=1)
            try:
                with self.assertRaises(BlockingIOError):
                    ProcessInbox(folder, KEY, max_bytes=160000, max_batches=1)
                with self.assertRaises(ValueError):
                    inbox.offer(wire())
                self.assertTrue(inbox.offer(packet()))
                self.assertFalse(inbox.offer(packet('RAW_PART', b'no room')))
                self.assertEqual(inbox.status()['backpressure'], 1)
            finally:
                inbox.close()
