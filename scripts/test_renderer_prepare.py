import hashlib
import importlib.util
import io
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest


RENDERER = Path(__file__).resolve().parents[1] / "native" / "mail-renderer"


class RendererPrepareTest(unittest.TestCase):
    def test_failed_patch_preserves_active_tree_and_retry_can_reuse_cached_recipe(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            vendor = root / "vendor"
            vendor.mkdir()
            for name in ("LICENSE-MPL-2.0", "MAIL-FORK.md"):
                shutil.copyfile(RENDERER / "vendor" / name, vendor / name)

            script = root / "prepare.py"
            shutil.copyfile(RENDERER / script.name, script)
            spec = importlib.util.spec_from_file_location("renderer_prepare", script)
            producer = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(producer)

            archive = root / producer.CRATE
            content = b"default profile\ndefault tables\n"
            with tarfile.open(archive, "w:gz") as crate:
                member = tarfile.TarInfo("stylo-0.24.0/profile")
                member.size = len(content)
                crate.addfile(member, io.BytesIO(content))
            # The miniature offline crate has its own trusted digest.
            producer.SHA256 = hashlib.sha256(archive.read_bytes()).hexdigest()

            def prepare(profile, old_tables="default tables"):
                (vendor / "stylo.patch").write_text(
                    f"--- a/profile\n+++ b/profile\n@@ -1 +1 @@\n-default profile\n+{profile}\n"
                    f"@@ -2 +2 @@\n-{old_tables}\n+mail tables\n",
                    encoding="utf-8",
                )
                producer.prepare(archive, offline=True)

            active = root / "third_party" / "stylo"
            prepare("first profile")
            first = active.resolve(strict=True)
            self.assertEqual((first / "profile").read_bytes(), b"first profile\nmail tables\n")

            with self.assertRaises(subprocess.CalledProcessError):
                prepare("second profile", old_tables="missing prerequisite")
            self.assertEqual(active.resolve(strict=True), first)
            self.assertEqual((active / "profile").read_bytes(), b"first profile\nmail tables\n")
            self.assertEqual(set(active.parent.iterdir()), {first, active, active.parent / ".stylo.lock"})

            prepare("second profile")
            second = active.resolve(strict=True)
            self.assertNotEqual(first, second)
            self.assertEqual((second / "profile").read_bytes(), b"second profile\nmail tables\n")
            for name in ("LICENSE-MPL-2.0", "MAIL-FORK.md"):
                self.assertEqual((second / name).read_bytes(), (vendor / name).read_bytes())

            # The current recipe is already published. Re-select it from cache
            # even if a different tree is active and the archive is unavailable.
            active.unlink()
            active.symlink_to(first.name, target_is_directory=True)
            archive.unlink()
            producer.prepare(archive, offline=True)
            self.assertEqual(active.resolve(strict=True), second)
            self.assertEqual((first / "profile").read_bytes(), b"first profile\nmail tables\n")
