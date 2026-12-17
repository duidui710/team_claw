import pathlib
import socket
import ssl
import tempfile
import unittest
from types import SimpleNamespace

from collector.local_process_intake import LocalProcessIntake


class LocalProcessIntakeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix='capture-', dir='/tmp')
        self.addCleanup(directory.cleanup)
        self.path = pathlib.Path(directory.name) / 'ingress.sock'
        self.ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.ctx.verify_mode = ssl.CERT_REQUIRED

    def listener(self):
        return LocalProcessIntake(self.path, 'unused', self.ctx, SimpleNamespace(strict=True))

    def test_pick_up_stale_socket_but_do_not_displace_running_owner(self):
        with socket.socket(socket.AF_UNIX) as raw:
            raw.bind(str(self.path))
        with self.listener():
            self.assertEqual(0o600, self.path.stat().st_mode & 0o777)
            inode = self.path.stat().st_ino
            with self.assertRaises(BlockingIOError):
                self.listener()
            self.assertEqual(inode, self.path.stat().st_ino)
        self.assertFalse(self.path.exists())
        with self.listener():
            self.assertTrue(self.path.exists())

    def test_refuse_wide_permissions_or_non_socket(self):
        self.path.parent.chmod(0o755)
        with self.assertRaises(ValueError):
            self.listener()
        self.path.parent.chmod(0o700)
        self.path.symlink_to(self.path.parent / 'never-created')
        with self.assertRaises(ValueError):
            self.listener()
        self.assertTrue(self.path.is_symlink())
        self.path.unlink()
        self.ctx.verify_mode = ssl.CERT_NONE
        with self.assertRaises(ValueError):
            self.listener()
