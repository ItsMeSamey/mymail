#!/usr/bin/env python3
"""Prepare Mail's pinned distribution inputs."""
import argparse
import hashlib
from pathlib import Path
import tempfile
import urllib.request

THUNDERBIRD = '2d881297d9005af4d8035d382f078d07aaa0e079'
PREVIEW = 'feature/widget/message-list/src/main/res/drawable-xxhdpi/message_list_widget_preview.png'


def write_atomic(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as stream:
        temporary = Path(stream.name)
        try:
            stream.write(data)
            stream.close()
            temporary.replace(path)
        finally:
            temporary.unlink(missing_ok=True)


class Inputs:
    def __init__(self, cache, offline):
        self.cache = cache
        self.offline = offline

    def read(self, url, checksum, local=()):
        cached = self.cache / checksum
        for path in (*local, cached):
            if path.is_file():
                data = path.read_bytes()
                break
        else:
            if self.offline:
                raise SystemExit(f'Offline build needs {url} in {cached}')
            with urllib.request.urlopen(url, timeout=90) as response:
                data = response.read()
        if hashlib.sha256(data).hexdigest() != checksum:
            raise SystemExit(f'Incorrect SHA-256 for {url}')
        if not cached.exists():
            write_atomic(cached, data)
        return data


def widget(inputs, out):
    url = f'https://raw.githubusercontent.com/thunderbird/thunderbird-android/{THUNDERBIRD}/{PREVIEW}'
    png = inputs.read(url, 'c0b7bec3adcddd5ad917d1c42453d15c79a204f95733c1f54bcdd07616e4d363')
    write_atomic(out / 'drawable-xxhdpi/message_list_widget_preview.png', png)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('kind', choices=['widget'])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--cache', type=Path, required=True)
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    inputs = Inputs(args.cache, args.offline)
    widget(inputs, args.out)
