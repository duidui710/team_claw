"""Build the self-contained installer for the test control node."""

import argparse
import base64
import gzip
import hashlib
import io
import os
from pathlib import Path
import tarfile
import tempfile
import textwrap


FILES = ("stage.sh", "CheckCenterSchema.java", "workload.yaml", "mount-db-files.py")

WRAPPER = """#!/usr/bin/env bash
set -euo pipefail
umask 077
mode=${1:-start}
if [[ $# -gt 1 ]]; then echo "Usage: bash uc-start.sh [start|check|verify]" >&2; exit 2; fi
case "$mode" in
    start|check|verify) ;;
    *) echo "Usage: bash uc-start.sh [start|check|verify]" >&2; exit 2 ;;
esac
work=$(mktemp -d /tmp/uc-test-install.XXXXXX)
trap 'rm -rf -- "$work"' EXIT
cd "$work"
base64 -d >payload.tgz <<'UC_ARCHIVE_END'
@PAYLOAD@
UC_ARCHIVE_END
printf '%s  payload.tgz\\n' '@CHECKSUM@' | sha256sum -c -
tar -xzf payload.tgz
bash ./stage.sh "$mode"
"""


def build_wrapper(source_dir: Path) -> str:
    archive = io.BytesIO()
    with tarfile.open(fileobj=archive, mode="w", format=tarfile.USTAR_FORMAT) as tar:
        for name in FILES:
            content = (source_dir / name).read_bytes()
            info = tarfile.TarInfo(name)
            info.size = len(content)
            info.mode = 0o600
            tar.addfile(info, io.BytesIO(content))
    compressed = gzip.compress(archive.getvalue(), mtime=0)
    payload = base64.b64encode(compressed).decode("ascii")
    return WRAPPER.replace("@PAYLOAD@", textwrap.fill(payload, width=76)).replace(
        "@CHECKSUM@", hashlib.sha256(compressed).hexdigest()
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="destination path for uc-start.sh")
    output = parser.parse_args().output
    wrapper = build_wrapper(Path(__file__).resolve().parent)
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="ascii", newline="\n", dir=output.parent, delete=False
    ) as temporary:
        temporary_path = Path(temporary.name)
        try:
            temporary.write(wrapper)
            temporary.flush()
            os.chmod(temporary_path, 0o700)
            os.replace(temporary_path, output)
        finally:
            temporary_path.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
