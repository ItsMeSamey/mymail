#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Fingerprint actual fork inputs, independently of the upstream Git revision."""
import argparse
import hashlib
import json
import os
from pathlib import Path

PRUNED = {".git", ".gradle", ".kotlin", ".idea", ".cxx", ".externalNativeBuild",
          ".signing", "build", "out", "node_modules", "__pycache__", ".tmp"}
ROOT_EXCLUDED = {"docs", "doc", ".github", ".vscode", "screenshots"}
ROOT_FILES = {"gradlew", "gradlew.bat", "gradle.properties", "settings.gradle.kts",
              "build.gradle.kts", "LICENSE", "NOTICE", ".gitmodules"}
BUILD_NAMES = {"build.gradle", "build.gradle.kts", "settings.gradle",
               "settings.gradle.kts", "gradle.properties"}
TEST_SETS = {"test", "commonTest", "jvmTest", "androidHostTest",
             "androidUnitTest", "testFixtures"}
DEVICE_SETS = {"androidTest", "androidDeviceTest"}

def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, ensure_ascii=False,
                                     separators=(",", ":")).encode()).hexdigest()

def category(relative):
    parts = relative.parts
    if not parts or parts[0] in ROOT_EXCLUDED:
        return None
    if relative.suffix in {".md", ".rst", ".adoc"} and not any(part in {"assets", "res", "resources"} for part in parts):
        return None
    if parts[0] == "tools":
        return "instrumentation"
    if "src" in parts:
        pos = parts.index("src")
        source_set = parts[pos + 1] if pos + 1 < len(parts) else ""
        if source_set in DEVICE_SETS or source_set.endswith("AndroidTest"):
            return "instrumentation"
        if source_set in TEST_SETS or source_set.endswith("UnitTest"):
            return "unit_test"
        return "production"
    if parts[0] in {"gradle", "config", "scripts", "third_party"}:
        return None if relative.suffix == ".md" else "build_config"
    if relative.name in BUILD_NAMES or relative.suffix in {".pro", ".rules"}:
        return "build_config"
    if len(parts) == 1 and relative.name in ROOT_FILES:
        return "build_config"
    return None

def record(path, name, group):
    data = path.read_bytes()
    return {"path": name, "group": group, "bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "executable": bool(path.stat().st_mode & 0o111)}

def snapshot(root, native_override):
    entries = []
    for current, dirs, files in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d not in PRUNED and
                         not (Path(current) == root and d in ROOT_EXCLUDED))
        for name in sorted(files):
            path = Path(current) / name
            relative = path.relative_to(root)
            group = category(relative)
            if group and path.is_file():
                entries.append(record(path, relative.as_posix(), group))
    pin = json.loads((root / "third_party/native-ui/source.json").read_text())
    native = native_override or root / "build/termux/gradle-home/caches/rc-kotlin-ui" / pin["base_commit"]
    mismatches = []
    for name, expected in sorted(pin["files"].items()):
        path = native / name
        if not path.is_file():
            mismatches.append(name)
            continue
        item = record(path, "@native-ui/" + name, "native_ui")
        if item["sha256"] != expected:
            mismatches.append(name)
        if category(Path(name)):
            entries.append(item)
    if mismatches:
        raise SystemExit("Pinned native UI source mismatch: " + ", ".join(mismatches))
    # Also detect additional untracked compiler inputs in the external source tree.
    for current, dirs, files in os.walk(native):
        dirs[:] = sorted(d for d in dirs if d not in PRUNED)
        for name in sorted(files):
            path = Path(current) / name
            relative = path.relative_to(native)
            if relative.as_posix() not in pin["files"] and category(relative):
                entries.append(record(path, "@native-ui/" + relative.as_posix(), "native_ui"))
    entries.sort(key=lambda item: item["path"])
    groups = {}
    for group in sorted({item["group"] for item in entries}):
        selected = [item for item in entries if item["group"] == group]
        groups[group] = {"files": len(selected), "sha256": digest(selected)}
    production = [item for item in entries if item["group"] not in {"unit_test", "instrumentation"}]
    return {"schema": 1, "policy": "working-tree inputs including untracked files; outputs/docs/signing excluded",
            "native_ui_commit": pin["base_commit"], "native_ui_verified_files": len(pin["files"]),
            "production_sha256": digest(production), "all_inputs_sha256": digest(entries),
            "groups": groups, "files": entries,
            "limits": "Source/config identity, not a claim of hermetic toolchain or dependency reproducibility."}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--compare", type=Path)
    parser.add_argument("--native-ui-dir", type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    result = snapshot(root, args.native_ui_dir)
    if args.compare:
        previous = json.loads(args.compare.read_text())
        old = {item["path"]: item for item in previous["files"]}
        new = {item["path"]: item for item in result["files"]}
        changed = sorted(path for path in old.keys() | new.keys() if old.get(path) != new.get(path))
        result["comparison"] = {
            "production_stable": previous["production_sha256"] == result["production_sha256"],
            "all_inputs_stable": not changed, "changed_paths": changed}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
    print(json.dumps({key: value for key, value in result.items() if key not in {"files", "limits"}}, sort_keys=True))

if __name__ == "__main__":
    main()
