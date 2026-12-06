"""Check the archive locale regressions from upstream issue 11893 against current Mail resources."""
import json
import os
import sys
import tempfile
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
DATA = json.loads((ROOT / "docs/verification/upstream-11893-regression.json").read_text())
RES = ROOT / "app/src/main/res"
sys.path.insert(0, str(ROOT / "native/android-runtime"))
from generate import generate_product_resources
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
            for locale in ("en", "pt", "pt-BR"):
                values(ui / "app/mail/translations" / locale / "strings.xml", key + plural)
                values(ui / "translations" / locale / "strings.xml", "")
            values(mail / "app/src/main/res/values-pt/overlay.xml",
                   '<item type="string" name="count">local</item>')
            generate_product_resources(ui, mail, out)

            parent = ET.parse(out / "values-pt/mail_product.xml")
            region = ET.parse(out / "values-pt-rBR/mail_product.xml")
            self.assertIsNone(parent.find("string[@name='count']"))
            self.assertEqual(region.findtext("string[@name='count']"), "catalog")
            for catalog in (parent, region):
                item = catalog.find("plurals[@name='count']/item[@quantity='other']")
                self.assertEqual((item.text, item[0].text, item[0].tail), ("%1$d ", "items", "!"))


class ArchiveLocaleResourcesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        generated = Path(temporary.name)
        generate_product_resources(resolve(os.getenv("MAIL_PORTABLE_UI_SOURCE"), offline=True), ROOT, generated)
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
