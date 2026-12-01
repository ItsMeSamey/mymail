"""Create an isolated Mail worktree with the synthetic reader diagnostics enabled."""
from pathlib import Path
import subprocess
import sys

if __name__ == "__main__":
    script = Path(__file__).resolve().parents[1] / "qa" / "prepare.py"
    raise SystemExit(subprocess.call([sys.executable, script, "--reader-validation", *sys.argv[1:]]))
