#!/usr/bin/env python3
"""Verify an unsigned delivery APK against its packaged input and report the exact size delta."""

import argparse
import hashlib
import json
from pathlib import Path
import zipfile


def compare(source, result):
    with zipfile.ZipFile(source) as before, zipfile.ZipFile(result) as after:
        if before.namelist() != after.namelist():
            raise ValueError("APK entry names or order changed")
        for original, packed in zip(before.infolist(), after.infolist(), strict=True):
            if original.compress_type != packed.compress_type or before.read(original) != after.read(packed):
                raise ValueError(f"APK entry payload or method changed: {original.filename}")
        count = len(before.infolist())
    return {
        "entries": count,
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
