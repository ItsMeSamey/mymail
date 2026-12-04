#!/usr/bin/env python3
"""Focused identity/compatibility regressions; never rename the checkout."""
from pathlib import Path
import runpy
import unittest

ROOT = Path(__file__).resolve().parents[1]
PLANNER = runpy.run_path(str(ROOT / "scripts/rename-fork.py"), run_name="rename_tests")


class RenameCompatibilityTest(unittest.TestCase):
    def transform(self, path, text):
        symbols = PLANNER["external_symbols"]({Path(path): text})
        result, _ = PLANNER["rewrite_text"](Path(path), text, symbols)
        again, _ = PLANNER["rewrite_text"](Path(path), result, symbols)
        self.assertEqual(result, again, "Transform must be idempotent")
        return result

    def test_local_packages_modules_and_classes(self):
        result = self.transform("sample.kt",
            "package net.thunderbird.android\nimport com.fsck.k9.K9\n"
            "import app.k9mail.core.ui.compose.common.FoldableState\n")
        self.assertIn("package app.smallthings.email.android", result)
        self.assertIn("app.smallthings.email.legacy.LegacyMail", result)
        self.assertIn("app.smallthings.email.compat.core.ui.nativeui.common", result)
        self.assertEqual(str(PLANNER["destination"](Path(
            "app-thunderbird/src/main/kotlin/net/thunderbird/android/ThunderbirdApp.kt"
        ))), "app-email/src/main/kotlin/app/smallthings/email/android/EmailApp.kt")
        self.assertEqual(str(PLANNER["destination"](Path(
            "core/ui/compose/common/build.gradle.kts"
        ))), "core/ui/native/common/build.gradle.kts")

    def test_external_library_identities_and_symbols(self):
        text = ("import net.thunderbird.components.ui.bolt.theme.thunderbird.ThunderbirdBoltTheme\n"
                "fun render() = ThunderbirdBoltTheme {}\n")
        self.assertEqual(self.transform("sample.kt", text), text)
        coordinate = 'module = "net.thunderbird.components.core:outcome"'
        self.assertEqual(self.transform("gradle/libs.versions.toml", coordinate), coordinate)

    def test_legal_attribution_and_urls(self):
        text = ("// Copyright Thunderbird contributors\n"
                "package net.thunderbird.sample\n"
                'val source = "https://github.com/thunderbird/thunderbird-android"\n')
        result = self.transform("sample.kt", text)
        self.assertIn("// Copyright Thunderbird contributors", result)
        self.assertIn("package app.smallthings.email.sample", result)
        self.assertIn("https://github.com/thunderbird/thunderbird-android", result)

    def test_serialization_annotation_names(self):
        text = ('@SerialName("thunderbird") val thunderbird: String\n'
                '@Json(name = "k9mail") val k9mail: String\n'
                '@JsonProperty("Thunderbird") val thunderbirdValue: String\n')
        result = self.transform("core/serialization/Registry.kt", text)
        self.assertIn('@SerialName("thunderbird") val email', result)
        self.assertIn('@Json(name = "k9mail") val compat', result)
        self.assertIn('@JsonProperty("Thunderbird") val emailValue', result)

    def test_json_catalog_schema_and_fixture(self):
        data = '{"thunderbird": {"k9": 1}}'
        self.assertEqual(self.transform("catalog.json", data), data)
        fixture = 'val rawJson = """{"thunderbird": "Thunderbird"}"""'
        self.assertEqual(self.transform("tests/DefaultFeatureFlagCatalogJsonParserTest.kt", fixture), fixture)

    def test_import_export_wire_formats(self):
        text = 'val root = "k9settings"; val suffix = ".k9s"'
        self.assertEqual(self.transform("legacy/preferences/SettingsExporter.kt", text), text)

    def test_registered_gradle_callback_single_line(self):
        text = ('namespace = "net.thunderbird.android"\n'
                'applicationId = "app.smallthings.email"\n'
                'buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\\"net.thunderbird.android\\"")\n'
                'manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android"\n')
        result = self.transform("app-thunderbird/build.gradle.kts", text)
        self.assertIn('namespace = "app.smallthings.email.android"', result)
        for line in text.splitlines()[1:]:
            self.assertIn(line, result)

    def test_registered_gradle_callback_multiline(self):
        text = ('buildConfigField(\n    "String",\n    "OAUTH_REDIRECT_SCHEME",\n'
                '    "\\"net.thunderbird.android.debug\\"",\n)\n')
        self.assertEqual(self.transform("app-thunderbird/build.gradle.kts", text), text)

    def test_manifest_callback_and_local_activity(self):
        text = ('<activity android:name="net.thunderbird.android.Screen">'
                '<data android:scheme="net.thunderbird" android:host="oauth" android:path="/yahoo" />'
                '</activity>')
        result = self.transform("legacy/common/src/main/AndroidManifest.xml", text)
        self.assertIn('android:name="app.smallthings.email.android.Screen"', result)
        self.assertIn('android:scheme="net.thunderbird"', result)
        message = self.transform("manifest.xml", '<data android:scheme="k9mail" />')
        self.assertIn('android:scheme="' + "$" + '{applicationId}"', message)

    def test_donor_profile_and_authentication_literals(self):
        for name in ["ClientIdPreset.kt", "ClientIdPreference.kt",
                     "ClientIdentityResolutionTest.kt", "RealImapConnectionTest.kt",
                     "IncomingServerSettingsViewModelTest.kt", "AccountServerSettingsUpdaterTest.kt"]:
            with self.subTest(name=name):
                text = 'THUNDERBIRD_MOBILE("thunderbird_mobile", "Thunderbird for Android", "133.0")'
                result = self.transform("sample/" + name, text)
                self.assertIn('EMAIL_MOBILE("thunderbird_mobile", "Thunderbird for Android", "133.0")', result)
        text = 'val callback = "net.thunderbird://oauth/yahoo"; val name = "Thunderbird"'
        self.assertEqual(self.transform("core/oauth/OAuthClientAuthentication.kt", text), text)

    def test_identity_preference_array_wire_values(self):
        text = ('<string-array name="client_id_preset_values">'
                '<item>thunderbird_mobile</item><item>thunderbird_desktop</item></string-array>')
        self.assertEqual(self.transform("values/arrays_general_settings_strings.xml", text), text)

    def test_local_reflection_and_proguard_classnames(self):
        text = '-keep class com.fsck.k9.controller.MessagingControllerCommands$* { *; }'
        self.assertIn("app.smallthings.email.legacy.controller.MessagingControllerCommands",
                      self.transform("proguard-rules.pro", text))
        reflected = 'Class.forName("net.thunderbird.android.Screen")'
        self.assertIn('"app.smallthings.email.android.Screen"', self.transform("Reflection.kt", reflected))

    def test_migration_provider_class_is_not_a_persisted_literal(self):
        text = '<provider android:name="app.k9mail.feature.migration.provider.SettingsProvider" />'
        result = self.transform("feature/migration/provider/src/main/AndroidManifest.xml", text)
        self.assertIn("app.smallthings.email.compat.feature.migration.provider.SettingsProvider", result)

    def test_local_compiler_plugin_coordinate_is_not_oauth_uri(self):
        text = 'substitute(module("net.thunderbird:piisafe-compiler-plugin"))'
        result = self.transform("PiiSafeGradleSubplugin.kt", text)
        self.assertIn("app.smallthings.email:piisafe-compiler-plugin", result)

    def test_long_non_callback_lines(self):
        text = "x" * 100_000
        self.assertEqual(self.transform("drawable/logo.xml", text), text)

    def test_provenance_and_helper_files_are_exempt(self):
        for path in ["LICENSE", "NOTICE", "native/android-runtime/source.json",
                     "native/android-runtime/engine.json", "native/android-runtime/artifacts.json",
                     "native/android-runtime/components.json",
                     "docs/FORK_PROVENANCE.md", "docs/verification/upstream-issues.json",
                     "docs/reviews/data-auth.md", "docs/fork/oauth-profiles.md",
                     "scripts/test_rename_fork.py"]:
            with self.subTest(path=path):
                self.assertTrue(PLANNER["is_protected"](Path(path)))


class LegalCodeRegression(unittest.TestCase):
    def test_legal_named_code_is_not_a_notice_document(self):
        self.assertFalse(PLANNER["is_protected"](Path("core/src/main/kotlin/net/thunderbird/LicenseNotice.kt")))

    def test_legal_import_and_literal_are_independent(self):
        source = 'import net.thunderbird.LicenseNotice\nval notice = "Copyright Thunderbird contributors"\n'
        actual, _ = PLANNER["rewrite_text"](Path("src/main/kotlin/net/thunderbird/LicenseNotice.kt"), source, set())
        self.assertIn("import app.smallthings.email.LicenseNotice", actual)
        self.assertIn('"Copyright Thunderbird contributors"', actual)


class WorkflowAndExternalScopeRegression(unittest.TestCase):
    def test_working_workflows_are_renamed(self):
        path = Path(".github/workflows/build-android.yml")
        self.assertFalse(PLANNER["is_protected"](path))
        actual, _ = PLANNER["rewrite_text"](path, "run: ./gradlew :app-thunderbird:assemble", set())
        self.assertIn(":app-email:assemble", actual)

    def test_external_name_does_not_shadow_local_declaration(self):
        actual, _ = PLANNER["rewrite_text"](Path("src/main/kotlin/Local.kt"), "class ThunderbirdBoltTheme", {"ThunderbirdBoltTheme"})
        self.assertEqual(actual, "class EmailBoltTheme")


class WireAndFixtureRegression(unittest.TestCase):
    def test_persisted_uid_and_html_markers(self):
        for literal in ['"K9LOCAL:"', '"k9mail-signature"', '"k9mail"', '"fallback.k9mail.app"', '"ehlo.thunderbird.net"']:
            actual, _ = PLANNER["rewrite_text"](Path("src/main/kotlin/Provider.kt"), literal, set())
            self.assertEqual(actual, literal)

    def test_fixture_files_and_references_keep_identity(self):
        self.assertTrue(PLANNER["is_protected"](Path("mail/src/test/resources/thunderbird.eml")))
        source = 'load("thunderbird.eml"); val from = "test@k9mail.example"; val ua = "User-Agent: Thunderbird"'
        actual, _ = PLANNER["rewrite_text"](Path("mail/src/test/kotlin/ParseTest.kt"), source, set())
        self.assertEqual(actual, source)

    def test_external_workflow_action_preserved(self):
        source = "uses: thunderbird/actions/build@v1\nrun: ./gradlew :app-thunderbird:assemble"
        actual, _ = PLANNER["rewrite_text"](Path(".github/workflows/build.yml"), source, set())
        self.assertIn("uses: thunderbird/actions/build@v1", actual)
        self.assertIn(":app-email:assemble", actual)


class CommentQuoteRegression(unittest.TestCase):
    def test_comment_apostrophes_do_not_hide_local_code(self):
        source = "// Validate Thunderbird's flags.\nval item: ThunderbirdOverrides = catalog.overrides.thunderbird\n// Here's the diagnostic.\nval label = \"thunderbird\"\n"
        actual, _ = PLANNER["rewrite_text"](Path("build-plugin/CatalogValidator.kt"), source, set())
        self.assertIn("val item: EmailOverrides = catalog.overrides.email", actual)
        self.assertIn('val label = "thunderbird"', actual)


class WidgetModuleCollisionRegression(unittest.TestCase):
    def test_classic_and_native_widget_destinations_are_distinct(self):
        classic = PLANNER["destination"](Path("feature/widget/message-list/build.gradle.kts"))
        native = PLANNER["destination"](Path("feature/widget/message-list-glance/build.gradle.kts"))
        self.assertEqual(classic, Path("feature/widget/message-list/build.gradle.kts"))
        self.assertEqual(native, Path("feature/widget/message-list-native/build.gradle.kts"))
        self.assertNotEqual(classic, native)
        self.assertEqual(PLANNER["rewrite_plain"]("projects.feature.widget.messageListGlance"), "projects.feature.widget.messageListNative")


class ServiceLoaderRegistrationRegression(unittest.TestCase):
    def test_descriptors_are_runtime_registration_not_raw_fixtures(self):
        paths = [
            Path("library/src/main/resources/META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"),
            Path("mail/src/test/resources/META-INF/services/java.nio.charset.spi.CharsetProvider"),
        ]
        for path in paths:
            self.assertFalse(PLANNER["is_protected"](path))
            self.assertTrue(PLANNER["is_text_source"](path))
            actual, _ = PLANNER["rewrite_text"](path, "com.fsck.k9.mail.internet.TestCharsetProvider\n", set())
            self.assertEqual(actual, "app.smallthings.email.legacy.mail.internet.TestCharsetProvider\n")


class NativePackageKeywordRegression(unittest.TestCase):
    def test_runtime_packages_and_gradle_accessors_are_distinct(self):
        transform = PLANNER["rewrite_plain"]
        self.assertEqual(transform("app.k9mail.core.ui.compose.common.Flow"), "app.smallthings.email.compat.core.ui.nativeui.common.Flow")
        self.assertEqual(transform("net.thunderbird.core.ui.compose.common.Flow"), "app.smallthings.email.core.ui.nativeui.common.Flow")
        self.assertEqual(transform("app.smallthings.email.compat.core.ui.native.common.Flow"), "app.smallthings.email.compat.core.ui.nativeui.common.Flow")
        self.assertEqual(transform("projects.core.ui.compose.common"), "projects.core.ui.native.common")
        self.assertEqual(transform(":core:ui:compose:common"), ":core:ui:native:common")
        self.assertEqual(transform("core/ui/compose/common/src/main/kotlin/app/k9mail/core/ui/compose/common/Flow.kt"), "core/ui/native/common/src/main/kotlin/app/smallthings/email/compat/core/ui/nativeui/common/Flow.kt")


class ProtocolArrayReferenceRegression(unittest.TestCase):
    def test_resource_references_rename_but_wire_keys_do_not(self):
        source = '<string-array name="client_id_preset_entries"><item>@string/global_settings_privacy_client_id_preset_thunderbird_mobile</item></string-array><string-array name="client_id_preset_values"><item>thunderbird_mobile</item></string-array>'
        actual, _ = PLANNER["rewrite_text"](Path("res/values/arrays.xml"), source, set())
        self.assertIn("@string/global_settings_privacy_client_id_preset_email_mobile", actual)
        self.assertIn("<item>thunderbird_mobile</item>", actual)


class LegalAssetLocationRegression(unittest.TestCase):
    def test_local_legal_assets_follow_module_without_changing_basename(self):
        for basename in ["LICENSE", "NOTICE", "native-ui-LICENSE.txt"]:
            path = Path("app-thunderbird/src/main/assets/legal") / basename
            self.assertTrue(PLANNER["is_protected"](path))
            self.assertEqual(PLANNER["destination"](path), Path("app-email/src/main/assets/legal") / basename)
        for path in [Path("LICENSE"), Path("third_party/app-thunderbird/LICENSE"), Path("docs/verification/app-thunderbird/NOTICE")]:
            self.assertEqual(PLANNER["destination"](path), path)


class GradleNamespaceCompatibilityRegression(unittest.TestCase):
    def test_build_namespace_is_not_a_persisted_preference_key(self):
        source = 'namespace = "net.thunderbird.core.preference.impl"'
        actual, _ = PLANNER["rewrite_text"](Path("core/preference/impl/build.gradle.kts"), source, set())
        self.assertEqual(actual, 'namespace = "app.smallthings.email.core.preference.impl"')
        storage, _ = PLANNER["rewrite_text"](Path("legacy/storage/build.gradle.kts"), 'namespace = "com.fsck.k9.storage"', set())
        self.assertEqual(storage, 'namespace = "app.smallthings.email.legacy.storage"')


if __name__ == "__main__":
    unittest.main()
