# Independent storage council review

Status: **applied source accepted after QR graph correction; rebuild and 19 focused Android tests remain unverified**. The coordinator applied the reviewed mail, preferences and direct-QR stages at an authorized inactive checkpoint. This reviewer independently checked manifests, applied receipts, after-images and current source. The reviewer changed only this document; no Gradle, account-data or installed-app actions were performed.

The independent 2026-11-22 21:29:03 UTC check found all 128 mail-stage and 50 preference-stage entries correct: written files match their after-image hashes with UID 10533, and deleted files are absent. All three manifests match their applied-receipt datasets, and receipt digests match the coordinator's post-apply check. Evidence remains under `build/agent-staging/fresh-mail-storage`, `fresh-preferences`, and the nested `qr-launcher-cleanup`.

At the 21:29:03 UTC checkpoint, seventeen of the 18 QR-stage entries matched the original apply. The remaining `SettingsImportFragment.kt` has the subsequent native/Reverb presentation change anticipated by the coordinator; its SHA at that checkpoint was `402a0a805fd40a705fa99c8ae7d821c5402bdd393070e0226d1ca27bc3fa2d47`. Its narrow diff and current source retain the direct `QrCodeScannerActivityContract`, URI result callback and action dispatch. That newer UI layer is distinct from the verified storage/QR application and is outside this storage review's visual approval.

The coordinator subsequently reported an actual build failure from the new dependency cycle `settings/import → qrcode → legacy/common → launcher → account/setup → settings/import`. The original direct-QR source approval did not establish an acyclic Gradle graph. The applied five-file repair moves concrete scanner construction into the app composition module through `SettingsImportExternalContract.QrCodeScannerContractProvider`; settings import no longer depends on QR. The app explicitly depends on settings import, which exports `androidx.activity` with `api` because `ActivityResultContract<Unit, Uri?>` is public.

This reviewer independently checked all five current files against `build/agent-staging/qr-boundary-repair/after/` and `applied-receipt.json`; every hash matched and every file retained UID 10533. Patch SHA: `674718a712d1d35f0f87e138e92d26ac5e2565aafff284028f80db71df4076e8`. The fragment changes only its scanner import, provider injection and contract construction. Its Reverb view body/lifecycle, shared URI callback, cancellation path, action dispatch and Unit launch remain unchanged. The concrete public scanner still returns the result URI only for RESULT_OK. No old migration manager or feature gate was restored.

DI source shows `BaseApplication.attachBaseContext()` starts Koin with the app module, whose feature module registers the provider before activities and fragments are constructed. Provider construction does not require an attached fragment context. These checks establish the intended dependency direction and wiring at source level; a successful rebuild and QR import/recreation runtime check are still pending. Current reviewed fragment SHA: `e7c16d7d479dd680d5164dc92232b9e741a07989db24287b789f57c2407d4c7a`.

The checkpoint rebase of `MessageComposeIncompleteDraftTest.kt` was independently reconstructed from its saved preimage: exactly the obsolete interceptor import and test binding were removed. All other bytes, including the latest draft-test fixes, were preserved. Current SHA `074e963fb8bdd8e6e6c4481bc0881e74c31ef25c8085bd2f4c3cc33787938d11` matches `checkpoint-rebase.json`.

Mail schema 92 and preference schema 32 identify the current on-device data format created by the first fork build. They are independent of the product version 0.1.0. Retaining those schema identifiers lets existing fork data open without rewriting it. Historical mail and preference upgrade chains are removed; current `.k9s` import/export version conversions, stored keys, current pending-command serialization and QR import are retained.

The applied mail initializer creates the complete current schema in one transaction. Current-schema mail tables and values are not migrated or rewritten by this initializer. Unsupported versions and nonempty unversioned databases fail without dropping tables or resetting the version. The preferences initializer applies the same boundary. Old startup interception, upgrade Activity/service, global version cache and their resources are removed; stores initialize on demand.

Independent checks completed:

- Executed the exact original and staged fresh-mail SQL in separate in-memory SQLite databases. All 31 creation statements and 40 schema objects match. The frozen Android-test fixture also matches those statements. This establishes SQL-schema parity, not Android execution.
- Scanned 5,793 source/build/XML files with both staged overlays. No obsolete upgrade interceptor/service/activity/helper or removed initialization API reference remained.
- Compared the staged manifest structurally with current production after removing only the old upgrade Activity and service. Other components and filters were preserved.
- Compared all 54 changed locale resource files after removing the two obsolete upgrade-string keys. Exactly 108 entries were removed; other resource values were preserved.
- Read seven actual SQLite mail-schema tests, four mail open-failure tests, and eight preferences tests. They cover fresh schema, current-data reopen, unsupported versions, nonempty version-zero databases, SQL triggers, failure cleanup and corruption callbacks. All 19 are prepared but unexecuted.

Findings corrected during review:

- SQL `LIKE 'sqlite_%'` treated the underscore as a wildcard and ignored an ordinary `sqlitex` table. Both guards now use `GLOB 'sqlite_*'`; preservation regressions cover that boundary.
- Preferences originally rejected only an existing same-named table. The applied guard now rejects unrelated objects before creating or stamping a schema.
- Android's default corruption handler deletes database files. Both open paths now install handlers that preserve files; preferences throws a corruption exception. The mail handler returns without deletion, so Android may still perform its internal second open attempt. Its regression asserts one wrapper `Context.openOrCreateDatabase` call, not the absence of framework-internal retry. This distinction follows the [AOSP default handler](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/master/core/java/android/database/DefaultDatabaseErrorHandler.java) and [SQLiteDatabase open implementation](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/master/core/java/android/database/sqlite/SQLiteDatabase.java).
- Mail bootstrap no longer deletes a file occupying the expected parent-directory path. Its real-file regression checks unchanged bytes and no Context-open call.
- Failure cleanup catches runtime exceptions and errors, avoids self-suppression, and retains the primary failure.

Reviewed production after-image hashes:

- `StoreSchemaDefinition.java`: `7b2cba1c22bfc1b7cd3c4b4adc0b525141e3e595142db59bbef4881c7609e7cc`
- `LockableDatabase.java`: `0c96971a0cc04123ee32a44db36bc3c496a7907a14eab6847ef315d9942269a7`
- `LegacyMailStoragePersister.java`: `f8ec1ba8c617285a41ae389cf5a5ca9f06cfe8602130aecb0755aeca37cdb97f`

All independently read staged files retained UID 10533. The corrected mail failure test uses the actual Kotlin `StorageFilesProvider.getDatabaseFile()` API; its final reviewed SHA is `9c0fa6f8fe164a8b80039b8bc83ff489e4aa76cba03f512b135519ec3b36b672`.

No remaining blocking source finding was identified in this scope. Still required: compile the applied changes, execute the focused Android/host regressions, verify first launch and current-data reopen on a controlled test installation, and recheck the merged manifest and release shrinking. Source review does not establish provider sign-in, UI parity, or safe behavior on every corrupted database.

## Actual Android SQLite fixture closure

The isolated Android run exercised the real current mail and preferences schemas: preferences 8/8 and schema 6/7 initially passed. The remaining schema case stopped before deletion because its synthetic message_parts INSERT omitted required `seq`. The reviewed correction adds only `seq=0` to both host and Android fixtures; production schema, deletion behavior and every assertion remain unchanged.

The root's updated APK passed the native mocking/isolation preflight and then passed exactly `StoreSchemaDefinitionTest#folderDeletionRemovesRelatedMessageContentAndQueueState`. An independent backend audit verified the original and corrected raw outputs, unique method names, receipt/APK hashes, preserved isolated UID 10636, unchanged successful fixtures, and the exact seed-only diff. The seven schema and eight preferences cases therefore all have passing real-Android evidence across two runs. Together with the unchanged 15 controller passes, this covers all 30 SQLite cases; it is not a new complete 30-case run.

See the [SQLite closure record](../verification/sqlite-android-closure.json) for exact source and artifact provenance. The earlier failed run is preserved. These synthetic Android results supersede the unexecuted status for these 15 schema/preferences cases; they do not establish personal-account behavior, provider sign-in, UI parity, exhaustive corruption handling or power-loss behavior. No runtime rerun or device write was performed for this documentation audit.
