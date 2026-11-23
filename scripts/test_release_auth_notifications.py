"""Production catalog regression for release authentication recovery.

Run with: python -m unittest discover -s scripts -p test_release_auth_notifications.py
"""
import json
from pathlib import Path
import unittest


class ReleaseAuthenticationNotificationsTest(unittest.TestCase):
    def test_release_recovery_is_visible_without_enabling_new_system_sender(self):
        root = Path(__file__).resolve().parents[1]
        catalog = json.loads((root / "config/featureflag/email_mobile_featureflag.catalog.json").read_text())
        defaults = {flag["key"]: flag["default"] for flag in catalog["flags"]}
        for application in catalog["overrides"]:
            with self.subTest(application=application):
                release = defaults | catalog["overrides"][application].get("release", {})
                self.assertTrue(release["display_in_app_notifications"])
                self.assertFalse(release["use_notification_sender_for_system_notifications"])


if __name__ == "__main__":
    unittest.main()
