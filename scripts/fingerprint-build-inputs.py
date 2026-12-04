#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Fingerprint actual fork inputs, independently of the upstream Git revision."""
import argparse
import hashlib
import json
import os
import re
import sys
from pathlib import Path

RUNTIME = Path("native/android-runtime")
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / RUNTIME))
from packaged import LIBRARY, verified as verify_hash
from ui_source import verified as verify_checkout

PRUNED = {".git", ".gradle", ".kotlin", ".idea", ".cxx", ".externalNativeBuild",
          ".signing", "build", "target", "out", "node_modules", "__pycache__", ".tmp"}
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
    if parts[:2] == RUNTIME.parts:
        return "native_ui"
    if parts[0] == "native":
        return "production"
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

def native_provenance(root, sdk, engine, distribution, host):
    runtime = root / RUNTIME
    release = json.loads((runtime / "artifacts.json").read_text())
    registry = json.loads((runtime / "components.json").read_text())
    repositories = {}
    checkouts = {}
    for project, manifest, checkout in (
        ("native-ui-components", "source.json", sdk), ("native-ui", "engine.json", engine)
    ):
        pin = json.loads((runtime / manifest).read_text())
        if pin["repository"] != f"https://github.com/SmallThingz/{project}.git" or not re.fullmatch("[0-9a-f]{40}", pin["commit"]):
            raise ValueError(f"Invalid registered {project} source")
        repositories[project] = pin
        if checkout is not None:
            checkouts[project] = verify_checkout(checkout, pin["commit"])

    required = {(RUNTIME / name).as_posix() for name in ("source.json", "engine.json", "components.json", "Cargo.lock")}
    if not required <= release["inputs"].keys():
        raise ValueError("Incomplete registered native input set")
    for path, checksum in release["inputs"].items():
        verify_hash(root / path, checksum)
    if not set(release["keep"]) <= set((root / "app/proguard-rules.pro").read_text().splitlines()):
        raise ValueError("Missing native runtime shrinker rule")
    if not set(release["components"]) <= registry.keys():
        raise ValueError("Unknown native runtime component")
    android = release["android"]
    if set(android) != {"armeabi-v7a", "arm64-v8a", "x86", "x86_64"}:
        raise ValueError("Incomplete registered Android ABI set")
    for checksum in [*android.values(), release["linuxX86_64"]]:
        if not re.fullmatch("[0-9a-f]{64}", checksum):
            raise ValueError("Invalid native library SHA-256")
    if sdk:
        for entry in release["bindings"].values():
            verify_hash(sdk / entry["source"], entry["sha256"])
    for path, entry in release["legal"].items():
        checkout = checkouts.get(entry.get("repository", "native-ui-components"))
        if checkout:
            verify_hash(checkout / path, entry["sha256"])
        if "existing" in entry:
            verify_hash(root / entry["existing"], entry["sha256"])
    if host:
        verify_hash(host, release["linuxX86_64"])
    if distribution:
        for abi, checksum in android.items():
            verify_hash(distribution / abi / LIBRARY, checksum)
    return {
        "repositories": repositories, "components": release["components"],
        "android_sha256": android, "linux_x86_64_sha256": release["linuxX86_64"],
        "registered_bindings": len(release["bindings"]), "verified_checkouts": sorted(checkouts),
        "verified_android_libraries": len(android) if distribution else 0, "verified_host_library": bool(host),
    }

def snapshot(root, sdk=None, engine=None, distribution=None, host=None):
    provenance = native_provenance(root, sdk, engine, distribution, host)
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
    entries.sort(key=lambda item: item["path"])
    groups = {}
    for group in sorted({item["group"] for item in entries}):
        selected = [item for item in entries if item["group"] == group]
        groups[group] = {"files": len(selected), "sha256": digest(selected)}
    production = [item for item in entries if item["group"] not in {"unit_test", "instrumentation"}]
    return {"schema": 2, "policy": "working-tree inputs including untracked files; outputs/docs/signing excluded",
            "native_ui": provenance,
            "production_sha256": digest(production), "all_inputs_sha256": digest(entries),
            "groups": groups, "files": entries,
            "limits": "Source/config identity, not a claim of hermetic toolchain or dependency reproducibility."}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--compare", type=Path)
    parser.add_argument("--native-ui-dir", type=Path, help="Audit a clean, pinned native-ui engine checkout")
    parser.add_argument("--native-ui-components-dir", type=Path, help="Audit the pinned SDK checkout and registered bindings")
    parser.add_argument("--native-distribution", type=Path, help="Audit four local Android ABI directories")
    parser.add_argument("--native-host", type=Path, help="Audit the local Linux x86-64 test library")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    result = snapshot(root, args.native_ui_components_dir, args.native_ui_dir, args.native_distribution, args.native_host)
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
