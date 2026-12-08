"""Incremental Android source generation on synthetic, local SDK inputs."""
import hashlib
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "native/android-runtime"))
from generate import generate_bindings


class GeneratedBindingsTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base = Path(tmp.name)
        self.ui, self.mail, self.out = base / "sdk", base / "mail", base / "generated"
        self.ui.mkdir()
        subprocess.run(["git", "init", "-q", self.ui], check=True)
        # Exercise generate_resources' real index lookup and XML validation.
        keys = ("in_progress", "native_theme_title", "native_theme_system", "native_theme_light",
                "native_theme_dark", "native_dropdown_previous_option")
        for path, names in (("translations/en/strings.xml", keys), ("app/mail/translations/en/strings.xml", ("mail",))):
            f = self.ui / path
            f.parent.mkdir(parents=True)
            f.write_text("<resources>" + "".join(f'<string name="{k}">{k}</string>' for k in names) + "</resources>")
        subprocess.run(["git", "-C", self.ui, "add", "translations", "app/mail/translations"], check=True)

    def source(self, name, text):
        (self.ui / name).write_text(text)
        return {"source": name, "sha256": hashlib.sha256(text.encode()).hexdigest()}

    def generate(self, bindings, legal=None):
        generate_bindings(self.ui, self.ui, self.mail, self.out, {"bindings": bindings, "legal": legal or {}})

    def actual_sources(self):
        return {str(p.relative_to(self.out)): p.read_text() for lang in ("java", "kotlin")
                for p in (self.out / lang).rglob("*") if p.is_file()}

    def test_removed_renamed_and_relocated_bindings_do_not_survive_reuse(self):
        keep = self.source("Shared", "keep")
        old = self.source("Old", "old")
        new = self.source("New", "new")
        self.generate({"java/a/Keep.java": keep, "kotlin/a/MailLaunch.kt": old, "java/a/Obsolete.java": old})
        sentinels = [self.out / "assets/unrelated", self.out / "res/raw/unrelated", self.mail / "src/a/Original.kt"]
        for f in sentinels:
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text("unchanged")
        self.generate({"java/a/Keep.java": keep, "java/b/RenamedLaunch.java": new})
        self.assertEqual(self.actual_sources(), {"java/a/Keep.java": "keep", "java/b/RenamedLaunch.java": "new"})
        self.generate({})
        self.assertEqual(self.actual_sources(), {})
        self.assertTrue(all((self.out / lang).is_dir() for lang in ("java", "kotlin")))
        self.assertTrue(all(f.read_text() == "unchanged" for f in sentinels))

    def test_late_verification_error_preserves_both_previous_source_trees(self):
        old = self.source("Old", "previous")
        self.generate({"java/A.java": old, "kotlin/B.kt": old})
        before = self.actual_sources()
        next_bindings = {"java/A.java": self.source("New", "replacement")}
        bad = {**old, "sha256": "0" * 64}
        for bindings, legal in (
            ({**next_bindings, "kotlin/C.kt": bad}, {}),
            (next_bindings, {"Old": {"sha256": bad["sha256"], "asset": "legal/license"}}),
            (next_bindings, {"Old": {"sha256": old["sha256"], "existing": "missing-license"}}),
            ({**next_bindings, "java/../outside.kt": old}, {}),
        ):
            with self.subTest(bindings=bindings, legal=legal):
                with self.assertRaises(ValueError):
                    self.generate(bindings, legal)
                self.assertEqual(self.actual_sources(), before)
        self.assertFalse((self.out / "outside.kt").exists())

    def test_does_not_follow_a_redirected_generated_source_root(self):
        self.generate({})
        self.mail.mkdir()
        original = self.mail / "Original.kt"
        original.write_text("keep")
        kotlin = self.out / "kotlin"
        kotlin.rmdir()
        kotlin.symlink_to(self.mail, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "generated binding directory"):
            self.generate({})
        self.assertTrue(kotlin.is_symlink())
        self.assertEqual(original.read_text(), "keep")


if __name__ == "__main__":
    unittest.main()
