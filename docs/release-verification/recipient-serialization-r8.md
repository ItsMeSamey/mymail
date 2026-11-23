# Recipient serialization: release verification

Status: narrow correction applied after successful retry8, at the inactive checkpoint confirmed by the build owner. The guarded original hash matched, ownership was preserved, and scoped diffcheck passed. No minified crash reproduced; optimized DEX and serialization roundtrip verification remain outstanding.

## Source evidence

- legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/view/RecipientSelectView.java:659 declares Recipient implements java.io.Serializable.
- photoThumbnailUri at line 673 is transient. The private writeObject(ObjectOutputStream) at line 770 and readObject(ObjectInputStream) at line 782 serialize and restore that URI in addition to default object fields.
- library/token-auto-complete/src/main/java/com/tokenautocomplete/TokenCompleteTextView.java:1429 and :1471 deserialize and serialize the recipient list as saved state.
- Current app-email/proguard-rules.pro, the actual AGP 9.5.1 bundled proguard-common.txt, and selected external artifacts' packaged consumer rules have no matching Java serialization hook protection. Kotlinx @Serializable rules address a different mechanism.
- AGP resource inspected: build/termux/gradle-home/caches/modules-2/files-2.1/com.android.tools.build/gradle/9.5.1/f16ab1ccf991364f9dfcf8020c41140120204570/gradle-9.5.1.jar!com/android/build/gradle/proguard-common.txt.
- R8's serialization access-relaxation regression test explicitly keeps these private hooks: https://r8.googlesource.com/r8/+/71b05a44376c5d97dff021f96a45b0f29d160471/src/test/java/com/android/tools/r8/accessrelaxation/NoRelaxationForSerializableTest.java

## Applied exact correction

Only two members are retained; existing class names, fields, and all other application rules remain unchanged.

    # Java serialization invokes these private hooks to preserve the recipient photo URI.
    -keepclassmembers class app.smallthings.email.legacy.view.RecipientSelectView$Recipient {
        private void writeObject(java.io.ObjectOutputStream);
        private void readObject(java.io.ObjectInputStream);
    }

Review artifacts under build/reports/release-verification:

- recipient-serialization-keep.patch
- recipient-serialization-keep.expected-sha256
- apply-recipient-serialization-keep.py

Pre-application reviewed rules SHA-256: 814a39ff34e8e8daad9f52d6d71858f6daa19f8c935907f84f5fa156d61d0042

The applicator requires --checkpoint-confirmed and UID 10533, refuses changed input, preserves file ownership/mode, and checks whitespace. Coordinate the inactive checkpoint with the build owner before applying.

## Required optimized-release proof

1. Build with minification enabled (explicit -Pminify=true); debug builds disable minification and cannot establish this result.
2. Inspect actual minified DEX/mapping. The Recipient implementation must retain private writeObject(Ljava/io/ObjectOutputStream;)V and readObject(Ljava/io/ObjectInputStream;)V with those exact names and descriptors.
3. Exercise Java serialization roundtrips against the optimized implementation with a synthetic recipient: verify recipient fields and non-null photo URI survive, and null photo URI also survives.
4. Recreate the composer with recipient saved state and verify restoration. A source-only or unminified JVM test does not prove R8 safety.

## Other release audit findings

- Pending command persistence uses fixed command strings and class literals. Existing MessagingControllerCommands$*, LegacyPending*, Flag, and XOAuth2Response rules match renamed source. Verify optimized fixture roundtrips including flags, UID maps, and legacy pending command migration.
- ServerSettingsDtoSerializer writes explicit stable JSON keys. FlagRegistryOverrideSerializer preserves historical k9/thunderbird keys intentionally.
- AGP's Parcelable CREATOR member rule covers inspected Attachment, MessageTopView.SavedState, TokenCompleteTextView.SavedState and CharacterTokenizer declarations. No extra broad Parcelable keep is indicated.
- Selected WorkManager 2.12.0 consumer rules preserve ListenableWorker class names/constructors. The custom factory's renamed allowlist and explicit Koin bindings match MailSyncWorker, SyncDebugWorker and AccountRemoverWorker.
- Current fossDebug merged manifest contains 45 app component names, all matched by production source declarations. No release AAPT keep output existed at audit time; inspect the actual optimized artifact and release generated rules.
- NativeSettingSegments, NativeSettingTopBar and SentFolderNotFoundConfirmationDialog use dynamic theme attribute lookup. Verify optimized resource-shrunk theme colors; no additional resource keep is justified by source evidence alone.
- AGP defaults include AndroidX warning suppression. Successful release compilation alone therefore does not prove absence of missing AndroidX types; inspect actual graph/DEX and exercise affected navigation and lifecycle paths.
