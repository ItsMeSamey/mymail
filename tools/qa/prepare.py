#!/usr/bin/env python3
"""Prepare the current Mail instrumentation suite for an isolated Android package."""
import argparse
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="new directory outside the product checkout")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    destination = args.destination.resolve()
    if destination.exists() or destination.is_relative_to(root):
        parser.error("Choose a new directory outside the product checkout.")

    def git(*args):
        return subprocess.check_output(["git", "-C", root, *args])

    head = git("rev-parse", "HEAD").decode().strip()
    git("worktree", "add", "--detach", destination, head)
    try:
        recipe = destination / "tools/qa"
        # The detached checkout owns the opt-in. The ordinary Mail build has no QA variant.
        with (destination / "app/build.gradle.kts").open("ab") as build:
            build.write(b"\n" + (recipe / "native.gradle.kts").read_bytes())
        acceptance = "PortPresentationAcceptanceTest.kt"
        test_directory = destination / "app/src/androidTest/kotlin/app/smallthings/email/android"
        with (test_directory / acceptance).open("xb") as output:
            output.write((recipe / acceptance).read_bytes())
        # Variant manifests merge above the product and test manifests.
        for source, source_set in [
            ("target-manifest.xml", "fossDebug"),
            ("test-manifest.xml", "androidTestFossDebug"),
        ]:
            manifest = destination / "app/src" / source_set / "AndroidManifest.xml"
            manifest.parent.mkdir(parents=True, exist_ok=True)
            with manifest.open("xb") as output:
                output.write((recipe / source).read_bytes())
    except Exception:
        git("worktree", "remove", "--force", destination)
        raise
    print(f"Prepared isolated native instrumentation at {destination} from Mail {head}.")


if __name__ == "__main__":
    main()
