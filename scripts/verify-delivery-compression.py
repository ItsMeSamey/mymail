#!/usr/bin/env python3
"""Verify an unsigned delivery APK against its packaged input and report the exact size delta."""

import argparse
import hashlib
import json
import runpy
import struct
from pathlib import Path
import zipfile


def verify_order(original, packed):
    if original.keys() != packed.keys():
        raise ValueError("APK contains duplicate, missing or additional entries")
    moved = set()
    source = iter(original)
    expected = next(source, None)
    for name in packed:
        if name == expected:
            expected = next(source, None)
            while expected in moved:
                moved.remove(expected)
                expected = next(source, None)
        elif expected and expected.endswith(".so") and original[expected].compress_type == zipfile.ZIP_STORED:
            if not (name.startswith("res/") and original[name].compress_type == zipfile.ZIP_DEFLATED):
                raise ValueError(f"Unexpected APK entry before native library: {name}")
            moved.add(name)
        else:
            raise ValueError(f"Unexpected APK entry order at {name}")
    if expected is not None or moved:
        raise ValueError("Incomplete APK entry order")


def ordered_entries(archive):
    entries = archive.infolist()
    by_name = {entry.filename: entry for entry in entries}
    if len(by_name) != len(entries):
        raise ValueError("Duplicate APK entry")
    if entries != sorted(entries, key=lambda entry: entry.header_offset):
        raise ValueError("APK central directory differs from physical order")
    return by_name


def verify_storage_alignment(result, entries):
    with result.open("rb") as source:
        for entry in entries.values():
            source.seek(entry.header_offset)
            header = source.read(30)
            if len(header) != 30 or header[:4] != b"PK\x03\x04":
                raise ValueError(f"Invalid APK local header: {entry.filename}")
            flags, method = struct.unpack_from("<HH", header, 6)
            if (flags, method) != (entry.flag_bits, entry.compress_type):
                raise ValueError(f"APK local flags or method differ: {entry.filename}")
            if method == zipfile.ZIP_STORED:
                name_bytes, extra_bytes = struct.unpack_from("<HH", header, 26)
                payload = entry.header_offset + 30 + name_bytes + extra_bytes
                alignment = 16384 if entry.filename.endswith(".so") else 4
                if payload % alignment:
                    raise ValueError(f"Unaligned stored APK entry: {entry.filename}")


def compare(source, result):
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(result) as after:
        originals = ordered_entries(before)
        outputs = ordered_entries(after)
        verify_order(originals, outputs)
        verify_storage_alignment(result, outputs)
        if before.comment != after.comment:
            raise ValueError("APK comment changed")
        attributes = (
            "compress_type", "date_time", "CRC", "file_size", "create_system", "create_version",
            "extract_version", "internal_attr", "external_attr", "extra", "comment",
        )
        resource_table = None
        for name, original in originals.items():
            packed = outputs[name]
            if name == "resources.arsc" and before.read(original) != after.read(packed):
                resource_table = runpy.run_path(str(Path(__file__).with_name("verify-private-text-resources.py")))["verify"](
                    before.read(original), after.read(packed), before.read("AndroidManifest.xml"),
                )
                if packed.file_size > original.file_size or packed.compress_type != zipfile.ZIP_STORED:
                    raise ValueError("Resource table must shrink and remain directly mappable")
                checked = set(attributes) - {"CRC", "file_size"}
            else:
                checked = attributes
            if any(getattr(original, key) != getattr(packed, key) for key in checked):
                raise ValueError(f"APK entry metadata changed: {name}")
            # SDK Zopfli marks deflated streams as maximum compression. Preserve all other flags.
            allowed_flags = {original.flag_bits}
            if original.compress_type == zipfile.ZIP_DEFLATED:
                allowed_flags.add((original.flag_bits & ~6) | 2)
            if packed.flag_bits not in allowed_flags or (name != "resources.arsc" and before.read(original) != after.read(packed)):
                raise ValueError(f"APK entry flags or payload changed: {name}")
        count = len(originals)
    return {
        "entries": count,
        "resourceTable": resource_table,
        "inputBytes": source.stat().st_size,
        "outputBytes": result.stat().st_size,
        "bytesSaved": source.stat().st_size - result.stat().st_size,
        "inputSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "outputSha256": hashlib.sha256(result.read_bytes()).hexdigest(),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    print(json.dumps(compare(args.input, args.output), indent=2))
