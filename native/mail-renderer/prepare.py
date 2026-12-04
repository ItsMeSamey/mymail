#!/usr/bin/env python3
"""Install the locked Stylo crate and Mail's patch for ordinary Cargo commands."""
import argparse
import fcntl
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

ROOT = Path(__file__).resolve().parent
VENDOR = ROOT / "vendor"
CRATE = "stylo-0.24.0.crate"
URL = "https://static.crates.io/crates/stylo/" + CRATE
SHA256 = "bcaf37ee278f57db8274561000dd859cb94d82871fbfde34bbf3045914855376"


def content_digest(files, root):
    digest = hashlib.sha256()
    for path in sorted(files):
        digest.update(path.relative_to(root).as_posix().encode() + b"\0")
        digest.update(hashlib.sha256(path.read_bytes()).digest())
    return digest.hexdigest()


def prepare(crate=None, offline=False):
    recipes = list(VENDOR.iterdir()) + [Path(__file__).resolve()]
    recipe = content_digest(recipes, ROOT)
    generated = ROOT / "third_party"
    generated.mkdir(exist_ok=True)
    with (generated / ".stylo.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        destination = generated / ("stylo-" + recipe)
        link = generated / "stylo"
        if not destination.exists():
            with tempfile.TemporaryDirectory(dir=generated) as directory:
                work = Path(directory)
                cargo_home = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
                archive = Path(crate) if crate else next(
                    (cargo_home / "registry/cache").glob("*/" + CRATE), None
                )
                if archive is None:
                    if offline:
                        raise SystemExit("Offline build requires MAIL_STYLO_CRATE or cached " + CRATE)
                    archive = work / CRATE
                    urllib.request.urlretrieve(URL, archive)
                if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
                    raise SystemExit("Incorrect Stylo 0.24.0 crate SHA-256")
                with tarfile.open(archive) as source:
                    source.extractall(work, filter="data")
                tree = work / "stylo-0.24.0"
                subprocess.run(
                    ["patch", "--batch", "--silent", "--fuzz=0", "-p1", "-i", VENDOR / "stylo.patch"],
                    cwd=tree, check=True,
                )
                for name in ("LICENSE-MPL-2.0", "MAIL-FORK.md"):
                    shutil.copyfile(VENDOR / name, tree / name)
                tree.rename(destination)
        if link.is_symlink() and link.readlink() == Path(destination.name):
            return
        with tempfile.TemporaryDirectory(dir=generated) as directory:
            replacement = Path(directory) / "stylo"
            replacement.symlink_to(destination.name, target_is_directory=True)
            replacement.replace(link)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--crate", default=os.environ.get("MAIL_STYLO_CRATE"))
    parser.add_argument("--offline", action="store_true")
    arguments = parser.parse_args()
    prepare(arguments.crate, arguments.offline)
