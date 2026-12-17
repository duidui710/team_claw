"""Read-only filesystem inventory and verified copies for private portal staging."""
import hashlib
from pathlib import Path
import shutil
import tempfile
from local_control import LocalFailure


def inventory(root):
    if root.is_symlink():raise LocalFailure('Skill workspace source is a symlink; review it before copying')
    result={}
    if not root.exists():return result
    for path in sorted(root.rglob('*')):
        if path.is_symlink():raise LocalFailure('Skill workspace contains a symlink; no automatic copy attempted')
        if path.is_file():
            with path.open('rb') as stream:sha=hashlib.file_digest(stream,'sha256').hexdigest()
            result[str(path.relative_to(root))]={'sha256':sha,'bytes':path.stat().st_size}
        elif not path.is_dir():raise LocalFailure('Unsupported filesystem node in skill workspace')
    return result


def copy_skills(source,destination):
    source=Path(source).absolute();destination=Path(destination)
    if destination.exists():raise LocalFailure('Private skill workspace already exists; it will not be overwritten')
    before=inventory(source)
    temporary=Path(tempfile.mkdtemp(prefix='.skills-copy-',dir=destination.parent))
    try:
        for name,metadata in before.items():
            target=temporary/name;target.parent.mkdir(mode=0o700,parents=True,exist_ok=True)
            with (source/name).open('rb') as original,target.open('xb') as output:shutil.copyfileobj(original,output)
            target.chmod(0o600)
        if inventory(source)!=before or inventory(temporary)!=before:
            raise LocalFailure('Skill workspace changed during copying; no private workspace activated')
        temporary.rename(destination)
    finally:
        if temporary.exists():shutil.rmtree(temporary)
    return {'files':len(before),'sourceDirectoryExisted':source.exists(),'verifiedHashes':True}
