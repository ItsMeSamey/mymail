#!/usr/bin/env python3
"""Prepare Mail's pinned widget artwork and native distribution notices."""
import argparse
from collections import defaultdict
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import sys
import tarfile
import tempfile
import tomllib
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
RENDERER = ROOT / 'native/mail-renderer'
THUNDERBIRD = '2d881297d9005af4d8035d382f078d07aaa0e079'
PREVIEW = 'feature/widget/message-list/src/main/res/drawable-xxhdpi/message_list_widget_preview.png'
LEGAL = re.compile(r'^(?:licen[cs]es?|copying|notices?|copyright|unlicense|patents|authors)(?:[-_. ].*)?$', re.I)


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


def registry_notice(row, inputs, cargo_home):
    name, version = row['name'], row['version']
    archive = f'{name}-{version}.crate'
    url = f'https://static.crates.io/crates/{name}/{archive}'
    content = inputs.read(url, row['checksum'], sorted((cargo_home / 'registry/cache').glob('*/' + archive)))
    prefix = f'{name}-{version}/'
    with tarfile.open(fileobj=io.BytesIO(content), mode='r:gz') as tar:
        manifest = tomllib.loads(tar.extractfile(prefix + 'Cargo.toml').read().decode())['package']
        declared = manifest.get('license-file')
        files = {}
        for entry in tar:
            if not entry.isfile() or not entry.name.startswith(prefix):
                continue
            path = PurePosixPath(entry.name.removeprefix(prefix))
            if (str(path) == declared or LEGAL.fullmatch(path.name) or
                    any(part.casefold() in ('licenses', 'licences') for part in path.parts[:-1])):
                files[str(path)] = tar.extractfile(entry).read()
        if declared and declared not in files:
            raise SystemExit(f'{archive} lacks its declared {declared}')
    return manifest, url, files


def runtime_notices(inputs, index, groups, toolchain):
    # The four qualified Android link jobs use build-std plus r27d CRT, builtins and unwind.
    sources = json.loads((RENDERER / 'runtime-notices.json').read_text())
    if sources['rustToolchain'] != toolchain:
        raise SystemExit('Refresh the renderer runtime notices for ' + toolchain)
    registry = []
    for name, project in sources['projects'].items():
        index.append(f"{name} | {project['source']}")
        for path, entry in project['files'].items():
            data = inputs.read(project['source'] + path, entry['sha256'])
            extract = entry.get('extract', 'text')
            if extract == 'stdLock':
                selected = sources['standardLibraryRegistryPackages']
                for crate in tomllib.loads(data.decode())['package']:
                    if selected.get(crate['name']) == crate['version']:
                        registry.append(crate)
                if len(registry) != len(selected):
                    raise SystemExit('Pinned Rust source lock lacks a renderer runtime crate')
                continue
            if extract == 'cCopyright':
                data = re.match(rb'(?:\s*/\*.*?\*/)+', data, re.S)[0]
            elif extract == 'rustCopyright':
                data = re.search(rb'^// Copyright[^\n]*(?:\n//[^\n]*)*', data, re.M)[0]
            elif extract != 'text':
                raise SystemExit('Unknown license extraction ' + extract)
            if extract != 'text' and b'copyright' not in data.lower():
                raise SystemExit('Missing upstream copyright block: ' + path)
            groups[data].append(f'{name} / {path}')
    return registry


def notices(inputs, out):
    sys.path.insert(0, str(RENDERER))
    from build import TOOLCHAIN
    from prepare import SHA256 as stylo_checksum

    lock = tomllib.loads((RENDERER / 'Cargo.lock').read_text())['package']
    cargo_home = Path(os.environ.get('CARGO_HOME', Path.home() / '.cargo'))
    groups = defaultdict(list)
    index = ['Mail native HTML renderer and its locked dependencies',
             'Sources: native/mail-renderer and its vendor/stylo.patch.', '']
    mpl = (RENDERER / 'vendor/LICENSE-MPL-2.0').read_bytes()
    for filename in ('LICENSE-APACHE', 'LICENSE-MIT', 'vendor/LICENSE-MPL-2.0'):
        groups[(RENDERER / filename).read_bytes()].append('Mail renderer / ' + filename)
    packages = {}
    for row in lock + runtime_notices(inputs, index, groups, TOOLCHAIN):
        if row['name'] == 'blitz-android-host' and 'source' not in row:
            continue
        if row['name'] == 'stylo' and 'source' not in row:
            # prepare.py verifies this published crate before applying Mail's patch.
            row = dict(row, checksum=stylo_checksum)
        elif row.get('source') != 'registry+https://github.com/rust-lang/crates.io-index':
            raise SystemExit(f'Unrecognized renderer dependency source for {row["name"]}')
        packages[row['name'], row['version']] = registry_notice(row, inputs, cargo_home)

    for (name, version), (manifest, url, files) in packages.items():
        label = f'{name} {version}'
        license_id = manifest.get('license') or manifest['license-file']
        index.append(f"{label} | {license_id} | {url} | {', '.join(manifest.get('authors', []))}")
        has_grant = any(
            len(path.parts) == 1 and path.name.lower().startswith(('licen', 'copying', 'copyright', 'unlicense'))
            for path in map(PurePosixPath, files)
        )
        if not has_grant and not manifest.get('license-file'):
            if license_id == 'MPL-2.0':
                files['declared MPL-2.0'] = mpl
            elif (name, version) == ('jni-sys-macros', '0.4.1'):
                for filename in ('LICENSE-MIT', 'LICENSE-APACHE'):
                    files['jni-sys project / ' + filename] = packages['jni-sys', '0.4.1'][2][filename]
            elif (name, version) == ('void', '1.0.2'):
                # The 1.0.2 manifest declares MIT. Its project later supplied the full text.
                source = 'https://raw.githubusercontent.com/reem/rust-void/ea5a2526d7a81ff45960525b62a3dbfd34c1703c/LICENSE-MIT'
                files['rust-void project / LICENSE-MIT'] = inputs.read(source,
                    'cdc52ff9219a75ecc314567c862e31a369afe276ee75884f4211cf8cbacd2667')
            else:
                raise SystemExit(f'No license text for {label} ({license_id})')
        for filename, data in sorted(files.items()):
            groups[data].append(f'{label} / {filename}')

    existing = {}
    assets = ROOT / 'app/src/main/assets'
    for path in sorted((assets / 'legal').rglob('*')):
        if path.is_file():
            existing.setdefault(hashlib.sha256(path.read_bytes()).digest(), path.relative_to(assets))
    sections = ['\n'.join(index).encode()]
    for data, labels in groups.items():
        packaged = existing.get(hashlib.sha256(data).digest())
        sections.extend(('\n'.join(labels).encode(), f'See assets/{packaged}'.encode() if packaged else data))
    write_atomic(out / 'legal/mail-renderer-NOTICES.txt', b'\n\n'.join(sections) + b'\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('kind', choices=['widget', 'notices'])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--cache', type=Path, required=True)
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()
    inputs = Inputs(args.cache, args.offline)
    if args.kind == 'widget':
        widget(inputs, args.out)
    else:
        notices(inputs, args.out)
