#!/usr/bin/env python3
"""Restore Mail's visual and reader fixtures into a new detached Git worktree."""
import argparse
import hashlib
from pathlib import Path
import re
import shutil
import subprocess

SOURCE_COMMIT = "44a313cc49671c7a10653888bd7e484b06f94bd4"
SOURCE_SETS = (
    "androidTest", "benchmarkDelivery", "disabledCache", "fossBenchmarkDelivery",
    "readerUiQa", "releaseReaderRunner", "validationCache", "visual",
)
PROGUARD_FILES = (
    "proguard-benchmark-reader-callback.pro", "proguard-benchmark-reader-runner.pro",
    "proguard-visual-fixture-abi.pro", "proguard-visual-tests.pro",
)
QA_DIGEST = "ef40220bd763a2ed3b8de8ab1834724f8b7e435ee502796001e3de21ffabed71"
DIAGNOSTICS_DIGEST = "583fffce94a04c5ae56aa9333911831093200bf37321279759d2996ec605b87d"
MAIL_RESOURCES = re.compile(rb"\bapp\.smallthings\.email(?:\.[a-z][a-z_0-9]*)+\.R\b")


def git(root, *args, input=None):
    return subprocess.check_output(["git", "-C", root, *args], input=input)


def published(root, path):
    return git(root, "show", f"{SOURCE_COMMIT}:{path}")


def inputs(root, diagnostics):
    if diagnostics:
        paths = ["tools/reader-qa/files"]
    else:
        paths = [f"app-email/src/{source_set}" for source_set in SOURCE_SETS]
        paths.extend(f"app-email/{name}" for name in PROGUARD_FILES)

    files = {}
    names = git(root, "ls-tree", "-r", "-z", "--name-only", SOURCE_COMMIT, "--", *paths)
    for name in names.decode().rstrip("\0").split("\0"):
        data = published(root, name)
        if diagnostics:
            destination = "app/src/" + name.split("/src/", 1)[1]
        else:
            destination = "app/" + name.removeprefix("app-email/")
            if destination.endswith((".kt", ".java", ".pro")):
                data = MAIL_RESOURCES.sub(b"app.smallthings.email.android.R", data)
            elif destination.endswith(".eml"):
                # The published .gitattributes checks out mail wire fixtures with CRLF.
                data = data.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
        files[destination] = data

    checksum = hashlib.sha256()
    for path, data in sorted(files.items()):
        checksum.update(f"{path}\0{hashlib.sha256(data).hexdigest()}\n".encode())
    expected = DIAGNOSTICS_DIGEST if diagnostics else QA_DIGEST
    if checksum.hexdigest() != expected:
        raise ValueError("The materialized QA input paths or bytes differ from the qualified source inventory.")
    return files


def diagnostic_patch(root):
    original = published(root, "tools/reader-qa/instrumentation.patch")
    sections = re.split(rb"(?=^diff --git )", original, flags=re.MULTILINE)
    # The two historical Gradle builds are replaced by the isolated single-app QA wiring.
    source_diff = b"".join(section for section in sections if section and b"build.gradle.kts" not in section.splitlines()[0])
    migrated = re.sub(rb"([ab]/)(?:app-email|core/android/common|legacy/ui/base|legacy/ui/legacy)/src/", rb"\1app/src/", source_diff)
    return MAIL_RESOURCES.sub(b"app.smallthings.email.android.R", migrated)


def write_inputs(destination, files):
    for name, data in files.items():
        path = destination / name
        if path.exists():
            raise FileExistsError(f"QA input would overwrite {path}")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def prepare(root, destination, reader_validation):
    root = root.resolve()
    destination = destination.resolve()
    if destination.exists() or destination.is_relative_to(root):
        raise ValueError("Choose a new directory outside the product checkout.")
    fixtures = inputs(root, False)
    diagnostics = inputs(root, True) if reader_validation else {}
    head = git(root, "rev-parse", "HEAD").decode().strip()
    git(root, "worktree", "add", "--detach", destination, head)
    try:
        # The historical visual suite uses its own target package, runner and offline test manifest.
        ordinary_tests = destination / "app/src/androidTest"
        if ordinary_tests.exists():
            shutil.rmtree(ordinary_tests)
        recipe = destination / "tools/qa"
        write_inputs(destination, fixtures)
        git(destination, "apply", str(recipe / "app-gradle.patch"))
        if reader_validation:
            git(destination, "apply", str(recipe / "reader-gradle.patch"))
            git(destination, "apply", "-", input=diagnostic_patch(root))
            write_inputs(destination, diagnostics)
    except Exception:
        git(root, "worktree", "remove", "--force", destination)
        raise
    print(f"Prepared QA checkout at {destination} from Mail {head} and fixtures {SOURCE_COMMIT}.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="new directory outside the product checkout")
    parser.add_argument("--reader-validation", action="store_true", help="add synthetic reader diagnostics and cache fixture")
    args = parser.parse_args()
    root = Path(git(Path(__file__).resolve().parent, "rev-parse", "--show-toplevel").decode().strip())
    prepare(root, args.destination, args.reader_validation)


if __name__ == "__main__":
    main()
