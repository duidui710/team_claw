"""Content-addressed local executables; never launch from Maven's mutable output."""
import hashlib
import os
from pathlib import Path
import shutil
import tempfile
from configure import DEST
from local_control import LocalFailure


def immutable_artifact(source,module):
    source=Path(source)
    with source.open('rb') as stream:digest=hashlib.file_digest(stream,'sha256').hexdigest()
    folder=DEST.parent/'artifacts';folder.mkdir(mode=0o700,exist_ok=True)
    target=folder/f'{module}-{digest}.jar'
    if not target.exists():
        fd,temporary=tempfile.mkstemp(prefix='.artifact-',dir=folder)
        try:
            with os.fdopen(fd,'wb') as output,source.open('rb') as original:
                shutil.copyfileobj(original,output);output.flush();os.fsync(output.fileno());os.fchmod(output.fileno(),0o400)
            os.replace(temporary,target)
        finally:
            if os.path.exists(temporary):os.unlink(temporary)
    with target.open('rb') as stream:
        if hashlib.file_digest(stream,'sha256').hexdigest()!=digest:
            raise LocalFailure('Immutable executable digest mismatch; no service launched')
    return target
