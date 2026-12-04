"""Resolve the exact portable UI checkout registered for this Mail revision."""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

def git(checkout, *args):
    return subprocess.check_output(["git", "-C", checkout, *args], text=True).strip()

def verified(checkout, commit):
    if not checkout.is_dir() or git(checkout, "rev-parse", "HEAD") != commit:
        raise ValueError(f"Portable UI checkout {checkout} must be at {commit}")
    if git(checkout, "status", "--porcelain", "--untracked-files=normal"):
        raise ValueError(f"Portable UI checkout has local changes: {checkout}")
    return checkout

def resolve(override=None, offline=False, pin_file="source.json"):
    pin = json.loads(Path(__file__).with_name(pin_file).read_text())
    commit, url = pin["commit"], pin["repository"]
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise ValueError("The registered portable UI source must name an exact Git commit")
    if override:
        return verified(Path(override).resolve(), commit)
    cache = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "smallthingz" / url.rsplit("/", 1)[-1].removesuffix(".git")
    checkout = cache / commit
    if checkout.exists():
        return verified(checkout, commit)
    if offline:
        raise ValueError(f"Portable UI {commit} is missing from {cache}. Supply its checkout with --ui-source.")
    cache.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=cache, prefix=".fetch-") as tmp:
        staged = Path(tmp) / "source"
        staged.mkdir()
        git(staged, "init", "--quiet")
        git(staged, "remote", "add", "origin", url)
        env = {**os.environ, "GIT_TERMINAL_PROMPT": "0"}
        try:
            subprocess.run(["git", "-C", staged, "fetch", "--quiet", "--no-tags", "--depth=1", "origin", commit],
                           env=env, check=True)
        except subprocess.CalledProcessError as error:
            raise ValueError(f"Could not fetch {url} at {commit}. Configure Git access or supply --ui-source.") from error
        git(staged, "checkout", "--quiet", "--detach", "FETCH_HEAD")
        verified(staged, commit)
        try:
            staged.rename(checkout)
        except OSError:
            if not checkout.is_dir():
                raise
    return verified(checkout, commit)
