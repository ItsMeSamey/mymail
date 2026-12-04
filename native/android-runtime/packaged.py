"""Verify and atomically stage a registered native artifact."""
import hashlib
import os
from pathlib import Path
import shutil
import tempfile

LIBRARY = "libsmallthingz_ui_jni.so"

def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()

def verified(path, expected):
    if not path.is_file() or digest(path) != expected:
        raise ValueError(f"Missing or changed registered native input: {path}")

def copy_verified(source, destination, expected):
    verified(source, expected)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent, prefix=".native-stage-") as tmp:
        copy = Path(tmp) / destination.name
        shutil.copyfile(source, copy)
        verified(copy, expected)
        os.replace(copy, destination)
