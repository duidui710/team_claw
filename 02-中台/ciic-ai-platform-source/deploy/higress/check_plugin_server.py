#!/usr/bin/env python3
"""Fetch the baseline official WASM files from a deployed Plugin Server and check byte digests."""
import argparse
import hashlib
import http.client
from urllib.parse import urlsplit

from delivery import lock


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('origin', help='internal HTTP(S) origin or approved localhost port-forward')
    origin = urlsplit(parser.parse_args().origin)
    if (origin.scheme not in ('http', 'https') or not origin.hostname or origin.username is not None
            or origin.path not in ('', '/') or origin.query or origin.fragment):
        parser.error('supply an HTTP(S) origin only, without credentials or path')
    connection = http.client.HTTPSConnection if origin.scheme == 'https' else http.client.HTTPConnection
    for path, expected in lock('native-plugins').items():
        conn = connection(origin.hostname, origin.port, timeout=15)
        try:
            conn.request('GET', '/' + path, headers={'Accept-Encoding': 'identity'})
            with conn.getresponse() as response:
                if response.status != 200 or response.read(4) != b'\x00asm':
                    raise ValueError(f'{path}: expected HTTP 200 and a WebAssembly file, got HTTP {response.status}')
                digest = hashlib.sha256(b'\x00asm')
                while chunk := response.read(64 * 1024):
                    digest.update(chunk)
            if digest.hexdigest() != expected:
                raise ValueError(f'{path}: SHA-256 mismatch')
        finally:
            conn.close()
        print(f'{path}: OK')


if __name__ == '__main__':
    main()
