"""Check the archive locale regressions from upstream issue 11893 against current Mail resources."""
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
DATA = json.loads((ROOT / "docs/verification/upstream-11893-regression.json").read_text())
RES = ROOT / "app/src/main/res"
sys.path.insert(0, str(ROOT / "native/android-runtime"))
from generate import generate_product_resources, generate_resources
from ui_source import resolve

def strings(path):
    return {e.attrib["name"]: "".join(e.itertext()) for e in ET.parse(path).getroot() if e.tag == "string"}

class ProductLocaleOverlayTest(unittest.TestCase):
    def test_overlay_matches_the_resource_type_and_exact_qualifier(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            ui, mail, out = base / "ui", base / "mail", base / "out"

            def values(path, entries):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("<resources>" + entries + "</resources>", encoding="utf-8")

            key = '<string name="count">catalog</string>'
            plural = '<plurals name="count"><item quantity="other">%1$d <b>items</b>!</item></plurals>'
            common, product = {}, {}
            for locale in ("en", "pt", "pt-BR"):
                product[locale] = ui / "app/mail/translations" / locale / "strings.xml"
                common[locale] = ui / "translations" / locale / "strings.xml"
                values(product[locale], key + plural)
                values(common[locale], "")
            values(mail / "app/src/main/res/values-pt/overlay.xml",
                   '<item type="string" name="count">local</item>')
            generate_product_resources(common, product, mail, out)

            parent = ET.parse(out / "values-pt/mail_product.xml")
            region = ET.parse(out / "values-pt-rBR/mail_product.xml")
            self.assertIsNone(parent.find("string[@name='count']"))
            self.assertEqual(region.findtext("string[@name='count']"), "catalog")
            for catalog in (parent, region):
                item = catalog.find("plurals[@name='count']/item[@quantity='other']")
                self.assertEqual((item.text, item[0].text, item[0].tail), ("%1$d ", "items", "!"))

    def test_sparse_sdk_catalogs_match_full_output_and_missing_blob_preserves_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            ui, out = base / "ui", base / "out"
            ui.mkdir()

            def git(*args):
                return subprocess.check_output(["git", "-C", ui, *args], text=True).strip()

            def outputs():
                return {p.relative_to(out): p.read_bytes() for p in out.glob("*/*.xml")}

            git("init", "-q")
            for locale in ("en", "fr"):
                for directory, names in (
                    ("app/mail/translations", ["archive_action"]),
                    ("translations", ["in_progress", "native_theme_title", "native_theme_system",
                                      "native_theme_light", "native_theme_dark", "native_dropdown_previous_option"]),
                ):
                    path = ui / directory / locale / "strings.xml"
                    path.parent.mkdir(parents=True)
                    strings = "".join(f'<string name="{name}">{locale}-{name}</string>' for name in names)
                    path.write_text(f"<resources>{strings}</resources>", encoding="utf-8")
            git("add", ".")
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-qm", "catalogs")
            generate_resources(ui, base, out)
            expected = outputs()
            self.assertIn(b"fr-archive_action", expected[Path("values-fr/mail_product.xml")])
            self.assertIn(b"fr-native_theme_title", expected[Path("values-fr/shared_labels.xml")])
            git("sparse-checkout", "set", "translations/en", "app/mail/translations/en")
            skipped = Path("translations/fr/strings.xml")
            self.assertFalse((ui / skipped).exists())
            out = base / "sparse-output"
            generate_resources(ui, base, out)
            self.assertEqual(expected, outputs())
            self.assertFalse((ui / skipped).exists())
            blob = git("rev-parse", f"HEAD:{skipped}")
            (ui / ".git/objects" / blob[:2] / blob[2:]).unlink()
            for path in expected:
                (out / path).write_bytes(b"previous output")
            previous = outputs()
            with self.assertRaisesRegex(ValueError, "complete checkout"):
                generate_resources(ui, base, out)
            self.assertEqual(previous, outputs())


class ArchiveLocaleResourcesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        generated = Path(temporary.name)
        generate_resources(resolve(os.getenv("MAIL_PORTABLE_UI_SOURCE"), offline=True), ROOT, generated)
        qualifiers = {"values"} | {
            Path(case["path"]).parent.name
            for cases in (DATA["incorrect_values"], DATA["preserved_values"])
            for case in cases
        }
        cls.labels = {}
        for qualifier in qualifiers:
            values = {}
            for root in (RES, generated):
                for path in (root / qualifier).glob("*.xml"):
                    values.update(strings(path))
            cls.labels[qualifier] = values

    def current_strings(self, case):
        return self.labels[Path(case["path"]).parent.name]

    def test_foreign_language_copies_do_not_override_locale_fallback(self):
        for case in DATA["incorrect_values"]:
            with self.subTest(locale=case["locale"], name=case["name"]):
                self.assertNotEqual(self.current_strings(case).get(case["name"]), case["incorrect_value"])

    def test_missing_translations_have_valid_default_resources(self):
        defaults = self.labels["values"]
        for case in DATA["incorrect_values"]:
            with self.subTest(name=case["name"]):
                self.assertIn(case["name"], defaults)
                self.assertTrue(defaults[case["name"]].strip())

    def test_current_mail_archive_and_message_list_labels_are_preserved(self):
        for case in DATA["preserved_values"]:
            with self.subTest(path=case["path"], name=case["name"]):
                self.assertEqual(self.current_strings(case).get(case["name"]), case["value"])

if __name__ == "__main__":
    unittest.main()
