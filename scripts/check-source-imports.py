#!/usr/bin/env python3
"""Check Kotlin source imports against Mail's logger and test-assertion rules."""
import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
import os
from pathlib import Path
import re
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]
IDENTIFIER = r"(?:`[^`\n]+`|[\w*]+)"
IMPORT = re.compile(rf"(?:^|;)[ \t]*import\s+({IDENTIFIER}(?:\s*\.\s*{IDENTIFIER})*)", re.MULTILINE)
QUOTED = re.compile(r'''//[^\n]*|/\*|"""|"(?:\\.|[^"\\\n])*"|'(?:\\.|[^'\\\n])*'|`[^`\n]*`''')
COMMENT_MARK = re.compile(r"/\*|\*/")
TEST_ANNOTATIONS = {"kotlin.test.Test", "kotlin.test.BeforeTest", "kotlin.test.AfterTest", "kotlin.test.Ignore"}


def rule(name):
    if name == "android.util.Log" or name.startswith("timber.log."):
        return "Inject Mail's Logger."
    if name.startswith(("com.google.common.truth", "org.hamcrest", "org.assertj", "org.junit.Assert", "junit.framework")):
        return "Use assertk (ADR-0003)."
    if name.startswith("kotlin.test.") and name not in TEST_ANNOTATIONS:
        return "Use assertk for assertions and kotlin.test for test annotations."
    return None


def mask_literals(source):
    """Mask comments and string literals while retaining original offsets and line numbers."""
    parts = []
    pos = 0
    while token := QUOTED.search(source, pos):
        parts.append(source[pos:token.start()])
        end = token.end()
        if token[0] == '"""':
            closing = source.find('"""', end)
            end = len(source) if closing < 0 else closing + 3
        elif token[0] == "/*":
            depth = 1
            for mark in COMMENT_MARK.finditer(source, end):
                depth += 1 if mark[0] == "/*" else -1
                if depth == 0:
                    end = mark.end()
                    break
            else:
                end = len(source)
        body = source[token.start():end]
        if token[0].startswith("`"):
            parts.append(body)
        else:
            parts.append(re.sub(r"[^\n]", " ", body))
        pos = end
    parts.append(source[pos:])
    return "".join(parts)


def project_sources():
    result = subprocess.check_output(
        ["git", "-C", str(ROOT), "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "*.kt", "*.kts"]
    )
    return [ROOT / os.fsdecode(name) for name in result.split(b"\0") if name]


@dataclass
class Source:
    path: str
    package: str
    violations: list[tuple[str, int]]

    def move_key(self):
        parts = Path(self.path).parts
        if not self.package:
            return None
        if "src" in parts:
            source_set = parts[parts.index("src") + 1]
        elif parts[:3] == ("tools", "reader-qa", "files"):
            source_set = parts[3]
        else:
            return None
        if source_set in {"commonMain", "androidMain", "jvmMain"}:
            source_set = "main"
        elif source_set in {"commonTest", "androidUnitTest", "androidHostTest", "jvmTest"}:
            source_set = "test"
        elif source_set == "androidInstrumentedTest":
            source_set = "androidTest"
        # A copy in a QA recipe cannot grant an exception to product source.
        area = parts[0] if parts[0] in {"tools", "docs"} else "code"
        return area, source_set, self.package, parts[-1]


def scan(path, source):
    header = mask_literals(source)
    package = re.search(r"^\s*package\s+([\w.`]+)", header, re.MULTILINE)
    violations = []
    for match in IMPORT.finditer(header):
        name = re.sub(r"\s+", "", match[1]).replace("`", "")
        if rule(name):
            violations.append((name, header.count("\n", 0, match.start(1)) + 1))
    return Source(path, package[1] if package else "", violations)


def revision_sources(revision):
    tree = subprocess.check_output(
        ["git", "-C", str(ROOT), "rev-parse", "--verify", "--end-of-options", revision + "^{tree}"],
        text=True,
    ).strip()
    rows = subprocess.check_output(["git", "-C", str(ROOT), "ls-tree", "-r", "-z", tree])
    sources = {}
    with subprocess.Popen(
        ["git", "-C", str(ROOT), "cat-file", "--batch"], stdin=subprocess.PIPE, stdout=subprocess.PIPE
    ) as blobs:
        try:
            for row in rows.split(b"\0"):
                if not row:
                    continue
                metadata, filename = row.split(b"\t", 1)
                mode, kind, digest = metadata.split()
                if kind != b"blob" or mode == b"120000" or not filename.endswith((b".kt", b".kts")):
                    continue
                blobs.stdin.write(digest + b"\n")
                blobs.stdin.flush()
                response = blobs.stdout.readline().split()
                if len(response) != 3 or response[:2] != [digest, b"blob"]:
                    raise ValueError("Git did not return the requested source blob")
                data = blobs.stdout.read(int(response[2]))
                if blobs.stdout.read(1) != b"\n":
                    raise ValueError("Incomplete Git source blob")
                path = os.fsdecode(filename)
                sources[path] = scan(path, data.decode("utf-8"))
        finally:
            blobs.stdin.close()
        if blobs.wait() != 0:
            raise ValueError("Git could not read the comparison tree")
    return sources


def previous_sources(old, current):
    matched = {path: old[path] for path in current.keys() & old.keys() if old[path].package == current[path].package}
    removed = defaultdict(list)
    added = defaultdict(list)
    for source in old.values():
        if source.path not in current:
            removed[source.move_key()].append(source)
    for source in current.values():
        if source.path not in old:
            added[source.move_key()].append(source)
    # Only a unique move can carry the old file's imports across directories.
    for key, new_sources in added.items():
        if key is not None and len(new_sources) == 1 and len(removed[key]) == 1:
            matched[new_sources[0].path] = removed[key][0]
    return matched


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--since", metavar="REV", help="Reject imports newly introduced since this Git revision")
    parser.add_argument("files", nargs="*", type=Path, help="Check explicit files instead of the Mail working tree")
    args = parser.parse_args()
    if args.since and args.files:
        parser.error("--since compares the entire working tree")
    current = {}
    for path in args.files or project_sources():
        if path.is_symlink() or not path.is_file():
            continue
        name = str(path.relative_to(ROOT) if path.is_relative_to(ROOT) else path)
        current[name] = scan(name, path.read_text(encoding="utf-8"))
    previous = previous_sources(revision_sources(args.since), current) if args.since else {}
    violations = 0
    inherited = 0
    for path, source in sorted(current.items()):
        before = previous.get(path)
        allowance = Counter(name for name, _ in before.violations) if before else Counter()
        for name, line in source.violations:
            if allowance[name]:
                allowance[name] -= 1
                inherited += 1
            else:
                print(f"{path}:{line}: {name} — {rule(name)}")
                violations += 1
    if args.since:
        print(f"{violations} new forbidden imports, {inherited} inherited")
    elif violations:
        print(f"{violations} forbidden imports", file=sys.stderr)
    return int(bool(violations))


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
