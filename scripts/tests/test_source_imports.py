"""A moved Kotlin source keeps only its own existing import exceptions."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


CHECKER = Path(__file__).resolve().parents[1] / "check-source-imports.py"


class SourceImportTest(unittest.TestCase):
    def test_move_preserves_old_import_and_reports_new_import_in_each_file(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            checker = root / "scripts/check-source-imports.py"
            checker.parent.mkdir()
            shutil.copyfile(CHECKER, checker)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            old = root / "feature/src/androidHostTest/kotlin/mail/ReaderTest.kt"
            old.parent.mkdir(parents=True)
            old.write_text("package mail\nimport org.junit.Assert.assertTrue\n")
            subprocess.run(["git", "add", "."], cwd=root, check=True)
            subprocess.run(
                ["git", "-c", "user.name=Fixture", "-c", "user.email=qa@example.invalid",
                 "commit", "-qm", "test fixture"], cwd=root, check=True,
            )

            moved = root / "app/src/test/java/mail/ReaderTest.kt"
            moved.parent.mkdir(parents=True)
            old.rename(moved)

            def run(*args):
                return subprocess.run([sys.executable, checker, *args], cwd=root, text=True, capture_output=True)

            allowed = run("--since", "HEAD")
            self.assertEqual(allowed.returncode, 0, allowed.stderr + allowed.stdout)
            self.assertIn("1 inherited", allowed.stdout)
            self.assertEqual(run().returncode, 1)

            moved.write_text(moved.read_text() + "import org.junit.Assert.assertFalse\n")
            (moved.parent / "OtherTest.kt").write_text("package mail\nimport org.junit.Assert.assertTrue\n")
            rejected = run("--since", "HEAD")
            self.assertEqual(rejected.returncode, 1, rejected.stderr)
            self.assertIn("ReaderTest.kt:3: org.junit.Assert.assertFalse", rejected.stdout)
            self.assertIn("OtherTest.kt:2: org.junit.Assert.assertTrue", rejected.stdout)
            self.assertIn("2 new forbidden imports, 1 inherited", rejected.stdout)


if __name__ == "__main__":
    unittest.main()
