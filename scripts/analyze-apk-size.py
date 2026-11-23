#!/usr/bin/env python3
"""Measure actual ZIP payload sizes; do not infer savings from source file sizes."""
import argparse
import hashlib
import json
import re
from pathlib import Path
from zipfile import ZipFile


def category(name):
    if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name):
        return "dex"
    if name == "resources.arsc" or name.startswith("res/"):
        return "resources"
    if name.startswith("lib/"):
        return "native_libraries"
    if name.startswith("assets/"):
        return "assets"
    return "other_entries"


def add(bucket, entry):
    bucket["stored_bytes"] += entry.compress_size
    bucket["expanded_bytes"] += entry.file_size
    bucket["entries"] += 1


def empty():
    return dict(stored_bytes=0, expanded_bytes=0, entries=0)


def analyze(path):
    size = path.stat().st_size
    groups, abis = {}, {}
    with ZipFile(path) as archive:
        entries = [entry for entry in archive.infolist() if not entry.is_dir()]
        for entry in entries:
            add(groups.setdefault(category(entry.filename), empty()), entry)
            if entry.filename.startswith("lib/") and len(entry.filename.split("/")) >= 3:
                add(abis.setdefault(entry.filename.split("/")[1], empty()), entry)
        largest = [
            dict(path=e.filename, stored_bytes=e.compress_size, expanded_bytes=e.file_size)
            for e in sorted(entries, key=lambda e: (-e.compress_size, e.filename))[:15]
        ]
    for group in groups.values():
        group["apk_percent"] = round(100 * group["stored_bytes"] / size, 2)
    with path.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    return dict(
        artifact=str(path.resolve()), apk_bytes=size, sha256=digest,
        groups=groups, abis=abis,
        zip_signing_alignment_overhead_bytes=size-sum(e.compress_size for e in entries),
        largest_entries=largest,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--label")
    parser.add_argument("--source-commit")
    parser.add_argument("--compare", type=Path, help="Prior JSON report; caller must check build comparability")
    args = parser.parse_args()
    report = analyze(args.apk)
    if args.label:
        report["label"] = args.label
    if args.source_commit:
        report["source_commit"] = args.source_commit
    if args.compare:
        baseline = json.loads(args.compare.read_text())
        baseline_size = baseline["apk_bytes"]
        names = sorted(set(baseline["groups"]) | set(report["groups"]))
        report["comparison"] = dict(
            reference_report=str(args.compare),
            reference_sha256=baseline["sha256"],
            apk_bytes_delta=report["apk_bytes"]-baseline_size,
            apk_percent_delta=round(100*(report["apk_bytes"]-baseline_size)/baseline_size, 2),
            stored_bytes_delta={
                name: report["groups"].get(name, empty())["stored_bytes"]
                - baseline["groups"].get(name, empty())["stored_bytes"]
                for name in names
            },
            limitation="Compare build type, signing, ABIs, locales and source revisions before attributing changes.",
        )
    text = json.dumps(report, indent=2) + "\n"
    if args.output:
        args.output.write_text(text)
    else:
        print(text, end="")


if __name__ == "__main__":
    main()
