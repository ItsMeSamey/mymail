use super::*;

// Fixtures exercise planning and text rules, never the actual checkout.
fn transform(path: &str, text: &str) -> String {
    let symbols = external_symbols([text]);
    let (result, _) = rewrite_text(path, text, &symbols);
    assert_eq!(rewrite_text(path, &result, &symbols).0, result, "{path}");
    result
}

#[test]
fn local_packages_modules_and_native_runtime_keywords() {
    let actual = transform("sample.kt", "package net.thunderbird.android\nimport com.fsck.k9.K9\nimport app.k9mail.core.ui.compose.common.FoldableState\n");
    for expected in [
        "package app.smallthings.email.android", "app.smallthings.email.legacy.LegacyMail",
        "app.smallthings.email.compat.core.ui.nativeui.common",
    ] {
        assert!(actual.contains(expected), "{actual}");
    }
    for (path, expected) in [
        ("app-thunderbird/src/main/kotlin/net/thunderbird/android/ThunderbirdApp.kt",
         "app-email/src/main/kotlin/app/smallthings/email/android/EmailApp.kt"),
        ("core/ui/compose/common/build.gradle.kts", "core/ui/native/common/build.gradle.kts"),
        ("feature/widget/message-list/build.gradle.kts", "feature/widget/message-list/build.gradle.kts"),
        ("feature/widget/message-list-glance/build.gradle.kts", "feature/widget/message-list-native/build.gradle.kts"),
        ("core/ui/compose/common/src/main/kotlin/app/k9mail/core/ui/compose/common/Flow.kt",
         "core/ui/native/common/src/main/kotlin/app/smallthings/email/compat/core/ui/nativeui/common/Flow.kt"),
    ] {
        assert_eq!(destination(path), expected);
    }
    for (text, expected) in [
        ("projects.feature.widget.messageListGlance", "projects.feature.widget.messageListNative"),
        ("app.k9mail.core.ui.compose.common.Flow", "app.smallthings.email.compat.core.ui.nativeui.common.Flow"),
        ("net.thunderbird.core.ui.compose.common.Flow", "app.smallthings.email.core.ui.nativeui.common.Flow"),
        ("app.smallthings.email.compat.core.ui.native.common.Flow", "app.smallthings.email.compat.core.ui.nativeui.common.Flow"),
        ("projects.core.ui.compose.common", "projects.core.ui.native.common"),
        (":core:ui:compose:common", ":core:ui:native:common"),
    ] {
        assert_eq!(rewrite_plain(text), expected);
    }
}

#[test]
fn external_libraries_workflows_and_web_links_stay_upstream() {
    let imported = "import net.thunderbird.components.ui.bolt.theme.thunderbird.ThunderbirdBoltTheme\nfun render() = ThunderbirdBoltTheme {}\n";
    assert_eq!(transform("sample.kt", imported), imported);
    let coordinate = r#"module = "net.thunderbird.components.core:outcome""#;
    assert_eq!(transform("gradle/libs.versions.toml", coordinate), coordinate);
    let symbols = external_symbols([imported]);
    let text = "class ThunderbirdBoltTheme";
    assert_eq!(rewrite_text("src/main/kotlin/Local.kt", text, &symbols).0, "class EmailBoltTheme");
    let text = "uses: thunderbird/actions/build@v1\nrun: ./gradlew :app-thunderbird:assemble";
    let path = ".github/workflows/build.yml";
    assert!(!is_protected(path));
    assert_eq!(transform(path, text), "uses: thunderbird/actions/build@v1\nrun: ./gradlew :app-email:assemble");
    let legal = "// Copyright Thunderbird contributors\npackage net.thunderbird.sample\nval source = \"https://github.com/thunderbird/thunderbird-android\"\n";
    assert_eq!(transform("sample.kt", legal), legal.replace("package net.thunderbird", "package app.smallthings.email"));
}

#[test]
fn legal_code_assets_and_provenance_exceptions() {
    let source = "import net.thunderbird.LicenseNotice\nval notice = \"Copyright Thunderbird contributors\"\n";
    let path = "src/main/kotlin/net/thunderbird/LicenseNotice.kt";
    assert!(!is_protected(path));
    assert_eq!(transform(path, source), source.replace("net.thunderbird", "app.smallthings.email"));
    for path in [
        "LICENSE", "NOTICE", "crates/android-runtime/source.json",
        "crates/android-runtime/engine.json", "crates/android-runtime/artifacts.json",
        "crates/android-runtime/components.json", "docs/FORK_PROVENANCE.md",
        "docs/verification/upstream-issues.json", "docs/reviews/data-auth.md",
        "docs/fork/oauth-profiles.md", "scripts/mail-tools/src/rename.rs",
        "scripts/mail-tools/src/rename_tests.rs",
    ] {
        assert!(is_protected(path), "{path}");
    }
    for basename in ["LICENSE", "NOTICE", "native-ui-LICENSE.txt"] {
        let path = format!("app-thunderbird/src/main/assets/legal/{basename}");
        assert!(is_protected(&path));
        assert_eq!(destination(&path), format!("app-email/src/main/assets/legal/{basename}"));
    }
    for path in ["LICENSE", "third_party/app-thunderbird/LICENSE", "docs/verification/app-thunderbird/NOTICE"] {
        assert_eq!(destination(path), path);
    }
}

#[test]
fn serialized_names_settings_and_uid_wire_values() {
    let text = r#"@SerialName("thunderbird") val thunderbird: String
@Json(name = "k9mail") val k9mail: String
@JsonProperty("Thunderbird") val thunderbirdValue: String"#;
    let expected = r#"@SerialName("thunderbird") val email: String
@Json(name = "k9mail") val compat: String
@JsonProperty("Thunderbird") val emailValue: String"#;
    assert_eq!(transform("core/serialization/Registry.kt", text), expected);
    for (path, text) in [
        ("catalog.json", r#"{"thunderbird": {"k9": 1}}"#),
        ("tests/DefaultFeatureFlagCatalogJsonParserTest.kt", r#"val rawJson = """{"thunderbird": "Thunderbird"}""""#),
        ("legacy/preferences/SettingsExporter.kt", r#"val root = "k9settings"; val suffix = ".k9s""#),
        ("src/main/kotlin/Provider.kt", r#""K9LOCAL:"; "k9mail-signature"; "k9mail"; "fallback.k9mail.app"; "ehlo.thunderbird.net""#),
    ] {
        assert_eq!(transform(path, text), text, "{path}");
    }
}

#[test]
fn oauth_callbacks_and_profiles_do_not_follow_local_application_id() {
    let gradle = r#"namespace = "net.thunderbird.android"
applicationId = "app.smallthings.email"
buildConfigField("String", "OAUTH_REDIRECT_SCHEME", "\"net.thunderbird.android\"")
manifestPlaceholders["oauthRedirectScheme"] = "net.thunderbird.android"
buildConfigField(
    "String",
    "OAUTH_REDIRECT_SCHEME",
    "\"net.thunderbird.android.debug\"",
)
"#;
    assert_eq!(transform("app-thunderbird/build.gradle.kts", gradle),
        gradle.replacen("net.thunderbird.android", "app.smallthings.email.android", 1));
    let manifest = r#"<activity android:name="net.thunderbird.android.Screen"><data android:scheme="net.thunderbird" android:host="oauth" android:path="/yahoo" /></activity>"#;
    assert_eq!(transform("legacy/common/src/main/AndroidManifest.xml", manifest),
        manifest.replace("net.thunderbird.android.Screen", "app.smallthings.email.android.Screen"));
    assert_eq!(transform("manifest.xml", r#"<data android:scheme="k9mail" />"#),
        r#"<data android:scheme="${applicationId}" />"#);
    let text = r#"val callback = "net.thunderbird://oauth/yahoo"; val name = "Thunderbird""#;
    assert_eq!(transform("core/oauth/OAuthClientAuthentication.kt", text), text);
    for name in [
        "ClientIdPreset.kt", "ClientIdPreference.kt", "ClientIdentityResolutionTest.kt",
        "RealImapConnectionTest.kt", "IncomingServerSettingsViewModelTest.kt", "AccountServerSettingsUpdaterTest.kt",
    ] {
        let text = r#"THUNDERBIRD_MOBILE("thunderbird_mobile", "Thunderbird for Android", "133.0")"#;
        assert_eq!(transform(&format!("sample/{name}"), text), text.replacen("THUNDERBIRD", "EMAIL", 1));
    }
    let arrays = r#"<string-array name="client_id_preset_entries"><item>@string/global_settings_privacy_client_id_preset_thunderbird_mobile</item></string-array><string-array name="client_id_preset_values"><item>thunderbird_mobile</item><item>thunderbird_desktop</item></string-array>"#;
    assert_eq!(transform("res/values/arrays.xml", arrays), arrays.replacen("thunderbird_mobile", "email_mobile", 1));
}

#[test]
fn runtime_registrations_are_code_not_fixtures() {
    let raw = "mail/src/test/resources/thunderbird.eml";
    assert!(is_protected(raw));
    let fixture = r#"load("thunderbird.eml"); val from = "test@k9mail.example"; val ua = "User-Agent: Thunderbird""#;
    assert_eq!(transform("mail/src/test/kotlin/ParseTest.kt", fixture), fixture);
    for path in [
        "library/src/main/resources/META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar",
        "mail/src/test/resources/META-INF/services/java.nio.charset.spi.CharsetProvider",
    ] {
        assert!(!is_protected(path));
        assert!(is_text_source(path));
        assert_eq!(transform(path, "com.fsck.k9.mail.internet.TestCharsetProvider\n"),
            "app.smallthings.email.legacy.mail.internet.TestCharsetProvider\n");
    }
    for (path, old, new) in [
        ("proguard-rules.pro", "-keep class com.fsck.k9.controller.MessagingControllerCommands$* { *; }",
         "-keep class app.smallthings.email.legacy.controller.MessagingControllerCommands$* { *; }"),
        ("Reflection.kt", r#"Class.forName("net.thunderbird.android.Screen")"#, r#"Class.forName("app.smallthings.email.android.Screen")"#),
        ("feature/migration/provider/src/main/AndroidManifest.xml",
         r#"<provider android:name="app.k9mail.feature.migration.provider.SettingsProvider" />"#,
         r#"<provider android:name="app.smallthings.email.compat.feature.migration.provider.SettingsProvider" />"#),
        ("PiiSafeGradleSubplugin.kt", r#"substitute(module("net.thunderbird:piisafe-compiler-plugin"))"#,
         r#"substitute(module("app.smallthings.email:piisafe-compiler-plugin"))"#),
        ("core/preference/impl/build.gradle.kts", r#"namespace = "net.thunderbird.core.preference.impl""#,
         r#"namespace = "app.smallthings.email.core.preference.impl""#),
        ("legacy/storage/build.gradle.kts", r#"namespace = "com.fsck.k9.storage""#,
         r#"namespace = "app.smallthings.email.legacy.storage""#),
    ] {
        assert_eq!(transform(path, old), new);
    }
}

#[test]
fn comment_apostrophes_and_long_lines() {
    let source = "// Validate Thunderbird's flags.\nval item: ThunderbirdOverrides = catalog.overrides.thunderbird\n// Here's the diagnostic.\nval label = \"thunderbird\"\n";
    let actual = transform("build-plugin/CatalogValidator.kt", source);
    assert!(actual.contains("val item: EmailOverrides = catalog.overrides.email"));
    assert!(actual.contains(r#"val label = "thunderbird""#));
    let long_line = "x".repeat(100_000);
    assert_eq!(transform("drawable/logo.xml", &long_line), long_line);
}

#[cfg(unix)]
#[test]
fn linked_ancestors_and_dangling_destinations_are_not_writable() -> Result<()> {
    use std::os::unix::fs::symlink;

    let root = tempfile::tempdir()?;
    let outside = tempfile::tempdir()?;
    symlink(outside.path(), root.path().join("linked"))?;
    symlink(outside.path().join("missing"), root.path().join("dangling"))?;
    let change = |source: &str, target: &str| Change {
        source: source.to_owned(),
        target: target.to_owned(),
        before: b"old".to_vec(),
        after: b"new".to_vec(),
    };
    fs::write(outside.path().join("original"), b"old")?;
    assert!(verify_source(root.path(), &change("linked/original", "new")).is_err());
    assert!(verify_target(root.path(), &change("local", "linked/new")).is_err());
    assert!(verify_target(root.path(), &change("local", "dangling")).is_err());
    assert!(verify_target(root.path(), &change("local", "ordinary/new")).is_ok());
    Ok(())
}
