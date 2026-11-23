#!/usr/bin/env python3
"""Compare selected runtime dependencies' exact legal texts with app assets or a real APK."""
from __future__ import annotations
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

LEGAL_NAME = re.compile(r"license|licence|notice|copying|copyright", re.I)
BINARY_SUFFIXES = {".class", ".dex", ".so", ".kotlin_module"}
ROOT = Path(__file__).resolve().parents[1]

def sha(data):
    return hashlib.sha256(data).hexdigest()

def legal_entries(archive, prefix=""):
    for name in archive.namelist():
        if name.endswith("/"):
            continue
        if name.endswith(".jar"):
            try:
                with zipfile.ZipFile(io.BytesIO(archive.read(name))) as child:
                    yield from legal_entries(child, prefix + name + "!")
            except zipfile.BadZipFile:
                pass
        elif LEGAL_NAME.search(name.rsplit("/", 1)[-1]) and Path(name).suffix not in BINARY_SUFFIXES:
            data = archive.read(name)
            if b"\0" not in data:
                yield prefix + name, data

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inventory", type=Path, required=True)
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    inventory = json.loads(args.inventory.read_text())
    if not inventory.get("artifacts"):
        raise SystemExit("Inventory contains no selected runtime artifacts.")
    source_assets = {}
    for path in (ROOT / "app-email/src/main/assets/legal").rglob("*"):
        if path.is_file():
            source_assets.setdefault(sha(path.read_bytes()), []).append(str(path.relative_to(ROOT)))
    packaged = {}
    apk_record = None
    if args.apk:
        with args.apk.open("rb") as stream:
            apk_hash = hashlib.file_digest(stream, "sha256").hexdigest()
        with zipfile.ZipFile(args.apk) as archive:
            for name, data in legal_entries(archive):
                packaged.setdefault(sha(data), []).append(name)
        apk_record = {"path": str(args.apk.resolve()), "sha256": apk_hash}
    artifacts, embedded, failures = [], [], []
    selected = set()
    for artifact in inventory["artifacts"]:
        if not artifact.get("external", True):
            continue
        component = artifact["component"]
        selected.add(component)
        path = Path(artifact["path"])
        item = {"component": component, "path": str(path), "legal_texts": 0}
        try:
            with path.open("rb") as stream:
                item["sha256"] = hashlib.file_digest(stream, "sha256").hexdigest()
            with zipfile.ZipFile(path) as archive:
                for name, data in legal_entries(archive):
                    digest = sha(data)
                    embedded.append({
                        "component": component, "entry": name, "sha256": digest, "bytes": len(data),
                        "source_assets": source_assets.get(digest, []),
                        "apk_entries": packaged.get(digest, []) if args.apk else None,
                    })
                    item["legal_texts"] += 1
        except (OSError, zipfile.BadZipFile) as error:
            failures.append({"component": component, "path": str(path), "error": str(error)})
        artifacts.append(item)
    manual_path = ROOT / "docs/verification/current-dependency-notices.json"
    manual, inactive = [], []
    if manual_path.exists():
        for record in json.loads(manual_path.read_text()).get("records", []):
            if record["component"] not in selected:
                inactive.append(record)
                continue
            digest = record["text_sha256"]
            manual.append({
                **record, "source_assets": source_assets.get(digest, []),
                "apk_entries": packaged.get(digest, []) if args.apk else None,
            })
    unmatched = []
    if args.apk:
        unmatched = [record for record in embedded + manual if not record["apk_entries"]]
    runtime_candidates = {
        "compose": sorted(component for component in selected if re.search(r"(?:^androidx\.compose|^org\.jetbrains\.compose|:koin-compose)", component)),
        "glance": sorted(component for component in selected if component.startswith("androidx.glance:")),
        "telemetry_or_analytics_review": sorted(component for component in selected if re.search(r"glean|telemetry|analytics|measurement|crashlytics|sentry|posthog|amplitude", component, re.I)),
    }
    report = {
        "scope": "Exact-text comparison for the selected dependency graph. No embedded legal file does not mean no legal obligation; POM/source review remains necessary.",
        "variant": inventory.get("variant"), "inventory": str(args.inventory.resolve()),
        "runtime_stack_candidates": runtime_candidates,
        "apk": apk_record, "artifacts": artifacts, "embedded_legal_texts": embedded,
        "manual_source_notices": manual, "manual_notices_not_in_selected_graph": inactive,
        "unreadable_artifacts": failures, "unmatched_apk_legal_texts": unmatched,
        "artifacts_without_embedded_legal_texts": [item["component"] for item in artifacts if not item["legal_texts"]],
    }
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps({
        "report": str(args.report), "variant": report["variant"], "artifacts": len(artifacts),
        "embedded_legal_texts": len(embedded), "manual_notices": len(manual),
        "unreadable_artifacts": len(failures), "unmatched_apk_texts": len(unmatched) if args.apk else None,
        "inactive_manual_records": len(inactive), "apk_verified": bool(args.apk),
    }))
    return 2 if failures else 0

if __name__ == "__main__":
    raise SystemExit(main())
