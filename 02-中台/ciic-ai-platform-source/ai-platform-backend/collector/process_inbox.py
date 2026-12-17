"""Encrypted landing queue: acknowledged data survives process exits, not node loss.

The intake lock is never held over archive I/O. The spool must be on a
node-local volume that outlives the collector process (not a container layer).
"""
from collections import OrderedDict
from itertools import islice

import fcntl
import hashlib
import os
import pathlib
import threading
import time

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from .raw_wire import validate

RECEIPT = 'process-journal-v1'
PATH = '/capture-batch/process'
AAD = b'ai-platform-capture-process-inbox/v1'


class ProcessInbox:
    def __init__(self, root, key, *, max_bytes, max_batches, strict=True):
        self.strict = strict
        self.root = pathlib.Path(root)
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chmod(self.root, 0o700)
        self._owner = (self.root / 'owner.lock').open('a')
        os.chmod(self._owner.name, 0o600)
        try:
            fcntl.flock(self._owner, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.aes = AESGCM(bytes.fromhex(key))
            self.lock = threading.Lock()
            self.changed = threading.Event()
            self.max_bytes, self.max_batches = max_bytes, max_batches
            (self.root / 'writing').unlink(missing_ok=True)
            files = sorted(self.root.glob('*.batch'), key=lambda p: p.stat().st_mtime_ns)
            self.pending = OrderedDict((p.stem, p.stat().st_size) for p in files)
            self.bytes = sum(self.pending.values())
            self.accepted = self.handed_off = self.backpressure = self.errors = 0
        except BaseException:
            self._owner.close()
            raise

    def close(self):
        self._owner.close()

    def offer(self, wire):
        return self._offer(wire)

    def _offer(self, wire, record=None):
        # Optional timings used only by the isolated performance fixture.
        now = time.perf_counter_ns
        started = now() if record else 0
        packets = validate(wire)
        if not packets or any(bool(p.get('durableCapture')) != self.strict for p in packets):
            raise ValueError('process acknowledgement mode mismatch')
        validated = now() if record else 0
        digest = hashlib.sha256(wire).hexdigest()
        size = len(wire) + 28
        nonce = os.urandom(12)
        sealed = nonce + self.aes.encrypt(nonce, wire, AAD + digest.encode('ascii'))
        data = any(p['type'] not in ('START', 'IDENTITY', 'FINAL', 'UPSTREAM_FINAL') for p in packets)
        batches_limit = self.max_batches - (min(64, self.max_batches // 8) if data else 0)
        bytes_limit = self.max_bytes - (min(1024 * 1024, self.max_bytes // 8) if data else 0)
        lock_start = now() if record else 0
        with self.lock:
            locked = now() if record else 0
            if digest in self.pending:
                return True
            if len(self.pending) >= batches_limit or self.bytes + size > bytes_limit:
                self.backpressure += 1
                return False
            temp = self.root / 'writing'
            try:
                fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
                with os.fdopen(fd, 'wb') as file:
                    file.write(sealed)
                # The closed file and its published name now belong to the OS,
                # not either process. This is deliberately *not* a disk ACK.
                os.replace(temp, self.root / (digest + '.batch'))
            except OSError:
                self.errors += 1
                temp.unlink(missing_ok=True)
                return False
            published = now() if record else 0
            self.pending[digest] = size
            self.bytes += size
            self.accepted += 1
            self.changed.set()
        if record:
            record({'validation': validated-started, 'seal_and_limits': lock_start-validated,
                    'lock_wait': locked-lock_start, 'file_publish': published-locked,
                    'offer': now()-started})
        return True

    def read_batch(self, digest):
        data = (self.root / (digest + '.batch')).read_bytes()
        return self.aes.decrypt(data[:12], data[12:], AAD + digest.encode('ascii'))

    def pump(self, target, limit=64):
        """Single background worker; a failed handoff must not unlink the source."""
        with self.lock:
            first = list(islice(self.pending, limit))
        accepted = 0
        for digest in first:
            src = self.root / (digest + '.batch')
            try:
                wire = self.read_batch(digest)
                copied = target(wire)
            except Exception:
                with self.lock:
                    self.errors += 1
                copied = False
            if not copied:
                # Retain the original, but let later terminal packets and
                # unrelated calls progress through archive backpressure.
                with self.lock:
                    self.pending.move_to_end(digest)
                continue
            with self.lock:
                src.unlink()
                self.bytes -= self.pending.pop(digest)
                self.handed_off += 1
            accepted += 1
        return accepted

    def status(self):
        with self.lock:
            oldest = next(iter(self.pending), None)
            oldest_seconds = max(0, time.time() - (self.root / (oldest + '.batch')).stat().st_mtime) if oldest else 0
            return dict(mode=RECEIPT if self.strict else 'async-process-inbox-v1', pendingBatches=len(self.pending), pendingBytes=self.bytes,
                        maxBatches=self.max_batches, maxBytes=self.max_bytes, oldestSeconds=round(oldest_seconds, 3),
                        accepted=self.accepted, handedOff=self.handed_off, backpressure=self.backpressure,
                        storageErrors=self.errors)
