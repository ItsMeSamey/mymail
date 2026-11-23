"""Regression coverage for final-artifact OAuth callback validation."""
import importlib.util
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

spec = importlib.util.spec_from_file_location("callbacks", Path(__file__).with_name("check_oauth_callbacks.py"))
callbacks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(callbacks)
A = callbacks.A


def manifest(variant="debug", scheme_override=None):
    package, scheme = callbacks.expected_identity(variant)
    scheme = scheme_override or scheme
    root = ET.Element("manifest", {"package": package})
    receiver = ET.SubElement(ET.SubElement(root, "application"), "activity",
                             {A + "name": callbacks.RECEIVER, A + "exported": "true"})
    for data in ({"scheme": scheme}, {"scheme": "msauth", "host": scheme},
                 {"scheme": "net.thunderbird", "host": "oauth", "path": "/yahoo"}):
        intent = ET.SubElement(receiver, "intent-filter")
        ET.SubElement(intent, "action", {A + "name": "android.intent.action.VIEW"})
        for category in ("DEFAULT", "BROWSABLE"):
            ET.SubElement(intent, "category", {A + "name": "android.intent.category." + category})
        ET.SubElement(intent, "data", {A + key: value for key, value in data.items()})
    return root


class CallbackArtifactTest(unittest.TestCase):
    def test_parses_aapt2_literal_and_typed_booleans(self):
        for value, expected in (("true", "true"), ("false", "false"),
                                ("(type 0x12)0xffffffff", "true"), ("(type 0x12)0x0", "false")):
            with self.subTest(value=value):
                tree = callbacks.parse_aapt2_xmltree(
                    'E: manifest (line=1)\n  E: application (line=2)\n    E: activity (line=3)\n'
                    '      A: android:exported(0x01010010)=' + value + '\n')
                self.assertEqual(expected, tree.find(".//activity").get(A + "exported"))

    def test_all_registered_variant_filters(self):
        for variant in callbacks.VARIANTS:
            with self.subTest(variant=variant):
                self.assertEqual([], callbacks.callback_errors(manifest(variant), variant))

    def test_rejects_observed_release_library_filter_in_debug_apk(self):
        errors = callbacks.callback_errors(manifest(scheme_override="net.thunderbird.android"), "debug")
        self.assertTrue(any("Google" in error for error in errors))
        self.assertTrue(any("Microsoft" in error for error in errors))
        self.assertTrue(any("another variant" in error for error in errors))

    def test_rejects_unexported_receiver(self):
        root = manifest()
        root.find("application/activity").set(A + "exported", "false")
        self.assertTrue(callbacks.callback_errors(root, "debug"))

    def test_rejects_wrong_microsoft_host(self):
        root = manifest()
        root.findall(".//data")[1].set(A + "host", "app.smallthings.email.debug")
        self.assertTrue(any("Microsoft" in e for e in callbacks.callback_errors(root, "debug")))

    def test_rejects_missing_browsable(self):
        root = manifest()
        intent = root.find(".//intent-filter")
        intent.remove(intent.findall("category")[1])
        self.assertTrue(any("Google" in e for e in callbacks.callback_errors(root, "debug")))

    def test_rejects_changed_yahoo_path(self):
        root = manifest()
        root.findall(".//data")[2].set(A + "path", "/other")
        self.assertTrue(any("Yahoo" in e for e in callbacks.callback_errors(root, "debug")))

    def test_rejects_wrong_variant_package(self):
        root = manifest()
        root.set("package", "app.smallthings.email")
        self.assertTrue(callbacks.callback_errors(root, "debug"))

    def test_reads_real_aapt2_expanded_namespaces_and_sibling_indentation(self):
        root = callbacks.parse_aapt2_xmltree('''N: android=http://schemas.android.com/apk/res/android
  E: manifest (line=1)
    A: package="app.smallthings.email.debug" (Raw: "app.smallthings.email.debug")
      E: application (line=10)
          E: activity (line=422)
            A: http://schemas.android.com/apk/res/android:name(0x01010003)="net.openid.appauth.RedirectUriReceiverActivity" (Raw: "net.openid.appauth.RedirectUriReceiverActivity")
            A: http://schemas.android.com/apk/res/android:exported(0x01010010)=true
              E: intent-filter (line=426)
                  E: action (line=427)
                    A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.action.VIEW"
                  E: category (line=429)
                    A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.category.DEFAULT"
                  E: category (line=430)
                    A: http://schemas.android.com/apk/res/android:name(0x01010003)="android.intent.category.BROWSABLE"
                  E: data (line=432)
                    A: http://schemas.android.com/apk/res/android:scheme(0x01010027)="net.thunderbird.android"
''')
        self.assertEqual("true", root.find(".//activity").get(A + "exported"))
        self.assertEqual(2, len(root.findall(".//category")))
        self.assertTrue(any("another variant" in e for e in callbacks.callback_errors(root, "debug")))


if __name__ == "__main__":
    unittest.main()
