"""Check the archive locale regressions from upstream issue 11893 against current Mail resources."""
import json
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
DATA = json.loads((ROOT / "docs/verification/upstream-11893-regression.json").read_text())
RES = ROOT / "app/src/main/res"

def strings(path):
    return {e.attrib["name"]: "".join(e.itertext()) for e in ET.parse(path).getroot() if e.tag == "string"}

def current_strings(case):
    qualifier = Path(case["path"]).parent.name
    values = {}
    for path in (RES / qualifier).glob("*.xml"):
        values.update(strings(path))
    return values

class ArchiveLocaleResourcesTest(unittest.TestCase):
    def test_foreign_language_copies_do_not_override_locale_fallback(self):
        for case in DATA["incorrect_values"]:
            with self.subTest(locale=case["locale"], name=case["name"]):
                self.assertNotEqual(current_strings(case).get(case["name"]), case["incorrect_value"])

    def test_missing_translations_have_valid_default_resources(self):
        defaults = {}
        for path in (RES / "values").glob("*.xml"):
            defaults.update(strings(path))
        for case in DATA["incorrect_values"]:
            with self.subTest(name=case["name"]):
                self.assertIn(case["name"], defaults)
                self.assertTrue(defaults[case["name"]].strip())

    def test_current_mail_archive_and_message_list_labels_are_preserved(self):
        for case in DATA["preserved_values"]:
            with self.subTest(path=case["path"], name=case["name"]):
                self.assertEqual(current_strings(case).get(case["name"]), case["value"])

if __name__ == "__main__":
    unittest.main()
