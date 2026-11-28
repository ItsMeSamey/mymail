"""Verify the four target-owned ABI entries needed by this separately optimized test runner."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys
import re
import subprocess
from collections import Counter, defaultdict
import zipfile

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def dex_members(b):
    """Read DEX string, type, prototype, method and class-data tables from one classes*.dex."""

    def word(pos):
        return struct.unpack_from('<I', b, pos)[0]

    def short(pos):
        return struct.unpack_from('<H', b, pos)[0]

    def leb(pos):
        value = shift = 0
        while True:
            n = b[pos]
            pos += 1
            value |= (n & 127) << shift
            if n < 128:
                return (value, pos)
            shift += 7

    def string(pos):
        _, pos = leb(pos)
        return b[pos:b.index(0, pos)].decode('utf-8', 'surrogateescape')
    # DEX header pairs below are table sizes and absolute offsets (DEX 035–040).
    strings = [string(word(word(60) + i * 4)) for i in range(word(56))]
    types = [strings[word(word(68) + i * 4)] for i in range(word(64))]

    def args(pos):
        return ''.join((types[short(pos + 4 + 2 * i)] for i in range(word(pos)))) if pos else ''
    protos = []
    for i in range(word(72)):
        pos = word(76) + 12 * i
        protos.append('(' + args(word(pos + 8)) + ')' + types[word(pos + 4)])
    methods = []
    for i in range(word(88)):
        pos = word(92) + 8 * i
        methods.append((types[short(pos)], strings[word(pos + 4)], protos[short(pos + 2)]))
    owners = {}
    defs = {}
    for i in range(word(96)):
        pos = word(100) + 32 * i
        owners[types[word(pos)]] = (word(pos + 4), types[word(pos + 8)] if word(pos + 8) != 4294967295 else None, tuple(types[short(word(pos + 12) + 4 + 2 * i)] for i in range(word(word(pos + 12)))) if word(pos + 12) else ())
        pos = word(pos + 24)
        if not pos:
            continue
        counts = []
        for _ in range(4):
            count, pos = leb(pos)
            counts.append(count)
        # Skip the encoded static and instance fields before reading the two method lists.
        for _ in range(counts[0] + counts[1]):
            _, pos = leb(pos)
            _, pos = leb(pos)
        for count in counts[2:]:
            index = 0
            for _ in range(count):
                delta, pos = leb(pos)
                index += delta
                flags, pos = leb(pos)
                code, pos = leb(pos)
                defs[methods[index]] = (flags, code)
    return (owners, set(methods), defs)

def scan(path):
    owners, refs, defs = ({}, set(), {})
    with zipfile.ZipFile(path) as z:
        for name in z.namelist():
            if name.endswith('.dex'):
                o, r, d = dex_members(z.read(name))
                owners.update(o)
                refs.update(r)
                defs.update(d)
    return (owners, refs, defs)
TRACE = 'Landroidx/tracing/Trace;'
LAMBDA = 'Lkotlin/jvm/internal/Lambda;'
AJR = 'Landroidx/test/runner/AndroidJUnitRunner;'
TRACER = 'Landroidx/test/platform/tracing/AndroidXTracer;'
DIR = 'Landroidx/test/platform/io/TestDirCalculator;'
LAZIES = ['Landroidx/test/platform/io/TestDirCalculator$' + kind + 'Dir$2;' for kind in ('input', 'output')]
BEGIN = (TRACE, 'beginSection', '(Ljava/lang/String;)V')
END = (TRACE, 'endSection', '()V')
ENABLE = (TRACE, 'forceEnableAppTracing', '()V')
CTOR = (LAMBDA, '<init>', '(I)V')

FACADE = 'Lkotlin/LazyKt;'
FUNCTION = 'Lkotlin/jvm/functions/Function0;'
LAZY = 'Lkotlin/Lazy;'
CREATE = (FACADE, 'lazy', '(' + FUNCTION + ')' + LAZY)
GET = (LAZY, 'getValue', '()Ljava/lang/Object;')
CALL = (FUNCTION, 'invoke', '()Ljava/lang/Object;')
DIR_CTOR = (DIR, '<init>', '()V')

def required_sites():
    sites = {}
    for name, proto in [('onCreate', '(Landroid/os/Bundle;)V'), ('onStart', '()V'), ('sendStatus', '(ILandroid/os/Bundle;)V')]:
        sites[AJR, name, proto] = {('invoke-static', BEGIN), ('invoke-static', END)}
    sites[TRACER, 'enableTracing', '()' + TRACER] = {('invoke-static', ENABLE)}
    for owner in LAZIES:
        sites[owner, '<init>', '(' + DIR + ')V'] = {('invoke-direct', CTOR)}
    sites[DIR_CTOR] = {('invoke-static', CREATE)}
    for name in ('getInputDir', 'getOutputDir'):
        sites[DIR, name, '()Ljava/io/File;'] = {('invoke-interface', GET)}
    return sites

def parse(lines):
    sites = defaultdict(Counter)
    owner = method = caller = None
    for line in lines:
        if (match := re.fullmatch("  Class descriptor  : '(L[^']+;)'", line)):
            owner = match[1]
            method = caller = None
        elif (match := re.fullmatch("      name          : '([^']+)'", line)):
            method = match[1]
            caller = None
        elif method and (match := re.fullmatch("      type          : '(\\([^']+)'", line)):
            caller = (owner, method, match[1])
        elif caller and (match := re.fullmatch('\\s*[A-Fa-f0-9]+:\\s+([0-9A-Fa-f]{4}) [0-9A-Fa-f ]+\\|[0-9A-Fa-f]+:\\s+(invoke-(?:static|direct|interface)(?:/range)?)\\s+\\{[^}]*\\}, (L[^;]+;)\\.([^: ]+):(\\([^ ]+) // method@[0-9A-Fa-f]+', line)):
            opcode = match[2]
            expected = {'invoke-static': '71', 'invoke-static/range': '77', 'invoke-direct': '70', 'invoke-direct/range': '76', 'invoke-interface': '72', 'invoke-interface/range': '78'}[opcode]
            if match[1][:2].lower() != expected:
                raise ValueError('opcode bytes differ from disassembly')
            sites[caller][opcode.split('/')[0], (match[3], match[4], match[5])] += 1
    return sites

def issues(target, runner, sites):
    errors = []
    for owner in [TRACE, LAMBDA]:
        flags = target[0].get(owner, (0, None))[0]
        if not flags & 1 or flags & 512 or (owner == LAMBDA and flags & 16) or (owner in runner[0]):
            errors.append(['target class', owner])
    for key in (BEGIN, END, ENABLE, CTOR):
        flags, code = target[2].get(key, (0, 0))
        if not code or not flags & 1 or bool(flags & 8) != (key != CTOR):
            errors.append(['target method', key])
    for owner in LAZIES:
        if runner[0].get(owner, (0, None))[1] != LAMBDA or owner in target[0]:
            errors.append(['runner superclass', owner])
    # A public Kotlin file facade can inherit the static method from a nonpublic part.
    # Resolve the first matching declaration; a wrong-flag declaration cannot be skipped.
    owner = FACADE
    resolved = False
    visited = set()
    while owner in target[0] and owner not in visited and owner not in runner[0]:
        flags = target[0][owner][0]
        if (owner == FACADE and not flags & 1) or flags & 0x200:
            break
        visited.add(owner)
        definition = target[2].get((owner, *CREATE[1:]))
        if definition is not None:
            flags, code = definition
            resolved = flags & 9 == 9 and bool(code)
            break
        owner = target[0][owner][1]
    if not resolved:
        errors.append(['unresolved public static lazy factory', CREATE])
    for interface, method in [(LAZY, GET), (FUNCTION, CALL)]:
        flags = target[0].get(interface, (0,))[0]
        method_flags = target[2].get(method, (0, 0))[0]
        if flags & 0x201 != 0x201 or method_flags & 1 == 0 or method_flags & 8 or interface in runner[0]:
            errors.append(['target interface or method', method])
    for cl in LAZIES:
        bridge = runner[2].get((cl, *CALL[1:]), (0, 0))
        if FUNCTION not in runner[0].get(cl, (0, None, ()))[2] or not bridge[0] & 1 or bridge[0] & 8 or not bridge[1]:
            errors.append(['runner Function0 implementation', cl])
    if sites.get(DIR_CTOR, {}).get(('invoke-static', CREATE), 0) != 2:
        errors.append(['two test-directory delegate constructions required', DIR_CTOR])
    for caller, expected in required_sites().items():
        if caller[0] in target[0] or not runner[2].get(caller, (0, 0))[1]:
            errors.append(['runner caller', caller])
        for pair in sorted(expected - set(sites.get(caller, {}))):
            errors.append(['missing instruction', caller, pair])
    return errors

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--dexdump', type=Path, required=True, help='Android SDK build-tools dexdump executable')
    parser.add_argument('inventory', type=Path, help='JSON artifact inventory with target and runner APK paths and SHA-256 hashes')
    args = parser.parse_args()
    inventory = json.loads(args.inventory.read_bytes())['apks']
    tables = {}
    for role in ('target', 'runner'):
        path = Path(inventory[role]['path'])
        if sha(path) != inventory[role]['sha256']:
            raise ValueError(role + ' hash mismatch')
        tables[role] = scan(path)
    dump = str(args.dexdump.resolve(strict=True))
    raw = subprocess.check_output([dump, '-d', inventory['runner']['path']])
    sites = parse((line.decode('utf8', 'surrogateescape') for line in raw.split(b'\n')))
    errors = issues(tables['target'], tables['runner'], sites)
    print(json.dumps(dict(target=inventory['target']['sha256'], runner=inventory['runner']['sha256'], issues=errors, qualified=not errors)))
    return bool(errors)
if __name__ == '__main__':
    sys.exit(main())
