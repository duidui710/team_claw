"""Shared release locks and safe site inputs (stdlib only)."""
import hashlib
import json
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent
BUNDLES = HERE.parent.parent / 'artifacts' / 'higress'


def lock(name):
    return json.loads((HERE / (name + '.lock.json')).read_text(encoding='utf-8'))


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def sha256(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def check_bundle(entry):
    path = BUNDLES / entry['file']
    if sha256(path) != entry['sha256']:
        raise ValueError(f'Archive checksum mismatch: {path}')
    return path


def registry(value):
    if not re.fullmatch(r'[a-z0-9]+(?:[.-][a-z0-9]+)*(?::[0-9]{1,5})?(?:/[a-z0-9]+(?:[._-][a-z0-9]+)*)*', value):
        raise ValueError('Registry must be host[:port][/project], without scheme, userinfo or trailing slash')
    return value


def dns_label(value):
    if not re.fullmatch(r'[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?', value):
        raise ValueError(f'Expected a Kubernetes DNS label, got {value!r}')
    return value
