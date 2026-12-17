"""Coordination for a separately provisioned replicated CephFS capture volume."""
import contextlib
import fcntl
import os
import pathlib
import re
import stat


def require_cephfs(directory):
    """Refuse a local volume, even if the deployment requests durable ACKs.

    Pool replication/min_size and failure domains still have to be audited at the
    storage controller and fault tested; the filesystem type isn't that audit.
    """
    location = pathlib.Path(directory).resolve()
    mounts = []
    for line in pathlib.Path('/proc/self/mountinfo').read_text().splitlines():
        left, right = line.split(' - ', 1)
        mount = re.sub(r'\\([0-7]{3})', lambda m: chr(int(m[1], 8)), left.split()[4])
        path = pathlib.Path(mount)
        if location.is_relative_to(path):
            mounts.append((len(path.parts), right.split()[0]))
    if not mounts or max(mounts)[1] != 'ceph':
        raise ValueError('durable capture requires a mounted kernel CephFS volume')


def sync_directory(folder):
    fd = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


@contextlib.contextmanager
def archive_lease(root, *, wait=False):
    # One drainer at a time. Other collectors continue intake using per-queue
    # locks; no intake lock is held over backend network requests.
    name = pathlib.Path(root) / 'service.lock'
    fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            raise ValueError('invalid journal lock')
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | (0 if wait else fcntl.LOCK_NB))
        except BlockingIOError:
            yield False
        else:
            yield True
    finally:
        os.close(fd)
