# SPDX-License-Identifier: Apache-2.0
import json
from pathlib import Path
import runpy
import shutil
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("fingerprint-build-inputs.py")
SNAPSHOT = runpy.run_path(str(SCRIPT))["snapshot"]
MAIL = SCRIPT.parent.parent
RUNTIME = Path("native/android-runtime")


class NativeFingerprintTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        release = json.loads((MAIL / RUNTIME / "artifacts.json").read_text())
        files = set(release["inputs"]) | {RUNTIME / "artifacts.json", "app/proguard-rules.pro"}
        files.update(entry["existing"] for entry in release["legal"].values() if "existing" in entry)
        for name in files:
            target = self.root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(MAIL / name, target)

    def test_binary_pin_changes_the_production_digest(self):
        first = SNAPSHOT(self.root)
        manifest = self.root / RUNTIME / "artifacts.json"
        release = json.loads(manifest.read_text())
        release["android"]["x86"] = "0" * 64
        manifest.write_text(json.dumps(release))
        second = SNAPSHOT(self.root)
        self.assertNotEqual(first["production_sha256"], second["production_sha256"])
        self.assertNotEqual(first["groups"]["native_ui"], second["groups"]["native_ui"])
        self.assertNotEqual(first["native_ui"]["android_sha256"], second["native_ui"]["android_sha256"])

    def test_changed_engine_pin_and_producer_input_fail_verification(self):
        for relative in (RUNTIME / "engine.json", RUNTIME / "generate.py"):
            with self.subTest(relative=relative):
                path = self.root / relative
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                with self.assertRaisesRegex(ValueError, "changed registered native input"):
                    SNAPSHOT(self.root)
                path.write_bytes(original)

    def test_incomplete_abi_set_and_changed_distribution_are_rejected(self):
        manifest = self.root / RUNTIME / "artifacts.json"
        release = json.loads(manifest.read_text())
        with tempfile.TemporaryDirectory() as tmp:
            distribution = Path(tmp)
            for abi in release["android"]:
                subdir = distribution / abi
                subdir.mkdir()
                (subdir / "libsmallthingz_ui_jni.so").write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "changed registered native input"):
                SNAPSHOT(self.root, distribution=distribution)
        del release["android"]["x86"]
        manifest.write_text(json.dumps(release))
        with self.assertRaisesRegex(ValueError, "Incomplete registered Android ABI set"):
            SNAPSHOT(self.root)


if __name__ == "__main__":
    unittest.main()
