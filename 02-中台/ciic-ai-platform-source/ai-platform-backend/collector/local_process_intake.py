"""Private Unix-socket adapter for the independent process receiver.

Use a dedicated socket directory shared only with the gateway, and a different
volume for the encrypted inbox. This listener still requires mTLS and the
capture token and only accepts strict process receipts.
"""
import fcntl
import os
import pathlib
import socketserver
import stat
import ssl
import threading

from .service import Handler, Intake


class ProcessSocketHandler(Handler):
    protocol_version = 'HTTP/1.1'

    def reply(self, code, durable=False):
        # On errors there can be an unread request body. Never reuse that stream.
        self.close_connection = self.close_connection or code != 202
        return super().reply(code, durable)


class LocalProcessIntake(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
    daemon_threads = True
    request_queue_size = Intake.request_queue_size
    handle_error = Intake.handle_error

    def __init__(self, path, token_file, context, inbox):
        self.path = pathlib.Path(path)
        parent = self.path.parent.lstat()
        if (context is None or context.verify_mode != ssl.CERT_REQUIRED or not inbox.strict or
                not stat.S_ISDIR(parent.st_mode) or parent.st_uid != os.geteuid() or stat.S_IMODE(parent.st_mode) != 0o700):
            raise ValueError('Strict Unix intake requires mTLS and a dedicated owner-only directory')
        self.c = {'CAPTURE_TOKEN_FILE': str(token_file)}
        self.context = context
        self.process_inbox = inbox
        self.active = threading.BoundedSemaphore(16)
        super().__init__(str(self.path), ProcessSocketHandler, bind_and_activate=False)
        owner = None
        try:
            owner = os.open(str(self.path) + '.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
            fcntl.flock(owner, fcntl.LOCK_EX | fcntl.LOCK_NB)
            self.owner = owner
            owner = None
            # The directory is dedicated, private, and all instances take this
            # lock before binding. Recover its stale socket after SIGKILL.
            try:
                stale = self.path.lstat()
            except FileNotFoundError:
                pass
            else:
                if not stat.S_ISSOCK(stale.st_mode):
                    raise ValueError('Unix intake path is not a socket')
                self.path.unlink()
            self.server_bind()
            self.identity = self.path.lstat()
            self.path.chmod(0o600)
            self.server_activate()
        except BaseException:
            if owner is not None:
                os.close(owner)
            self.server_close()
            raise

    def process_request(self, request, client_address):
        if not self.active.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.active.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            request.settimeout(2)
            with self.context.wrap_socket(request, server_side=True) as secured:
                super().process_request_thread(secured, client_address)
        except OSError:
            self.shutdown_request(request)
        finally:
            self.active.release()

    def server_close(self):
        try:
            super().server_close()
        finally:
            try:
                identity = getattr(self, 'identity', None)
                if identity is not None:
                    self.identity = None
                    try:
                        if os.path.samestat(identity, self.path.lstat()):
                            self.path.unlink()
                    except FileNotFoundError:
                        pass
            finally:
                owner = getattr(self, 'owner', None)
                if owner is not None:
                    self.owner = None
                    os.close(owner)
