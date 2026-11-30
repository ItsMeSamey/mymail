"""Materialize the synthetic reader validation variant in a separate checkout."""
import argparse
from pathlib import Path
import shutil
import subprocess


def git(root, *args):
    return subprocess.check_output(["git", "-C", str(root), *args], text=True).strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="new directory outside this checkout")
    args = parser.parse_args()
    root = Path(git(Path(__file__).resolve().parent, "rev-parse", "--show-toplevel"))
    destination = args.destination.resolve()
    if destination.exists() or root == destination or root in destination.parents:
        parser.error("choose a new directory outside this checkout")
    head = git(root, "rev-parse", "HEAD")
    git(root, "worktree", "add", "--detach", str(destination), head)
    # Read the committed recipe and overlays from the detached source itself.
    recipe = destination / "tools/reader-qa"
    git(destination, "apply", "--check", str(recipe / "instrumentation.patch"))
    additions = [(p, destination / p.relative_to(recipe / "files"))
                 for p in sorted((recipe / "files").rglob("*")) if p.is_file()]
    for _, target in additions:
        if target.exists():
            raise FileExistsError(f"Validation overlay would overwrite {target}")
    git(destination, "apply", str(recipe / "instrumentation.patch"))
    for source, target in additions:
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
    print(f"Prepared synthetic validation checkout at {destination}")


if __name__ == "__main__":
    main()
