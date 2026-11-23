# Isolated cross-UID MCP verification

This test setup is separate from production. Build the normal app and run the focused MCP/SQLite tests first; source review alone does not establish device behavior.

The fixture tests the real `McpProviderService`, AIDL, protocol codecs, installed Android caller identity, policy journal, runtime and WorkManager worker. Its only backend is a memory-only synthetic implementation; it cannot open mail accounts, contact servers or deliver mail. This complements the real-store unit fixtures; it does not prove SMTP, OAuth, MIME conversion or production Control session interoperability.

## Isolation

Three test-only, debuggable APKs are required:

| APK | Application ID |
|---|---|
| Library instrumentation/provider host | `app.smallthings.email.mcp.tests` |
| Primary broker | `app.smallthings.email.mcp.broker` |
| Secondary broker | `app.smallthings.email.mcp.broker.other` |

The host's custom Application checks its exact package, test/debug flags and denied network permissions **before** creating the real runtime. No real-backend fallback or production Koin graph is registered.

The host manifest replaces the provider service declaration, leaving it exported for explicit component binding but removing its discovery filter. OAuth return activities and INTERNET/ACCESS_NETWORK_STATE permissions are removed. Existing private UI fixture activities remain available.

Each broker has a different UID. Its test bridge accepts only the exact host package/UID, with the same signing certificate and test/debug flags. Its target component is hardcoded to the isolated host; there is no arbitrary package/component parameter. Neither broker has a network permission or discovery action.

The host and broker APKs must have the **same actual signing certificate**. Separate Gradle invocations may use different debug keys, so artifact verification compares certificate SHA-256 values. If they differ, configure the same test-only debug signing key for these fixtures. Do not change production signing or put passwords in commands/reports.

## Build, after the coordinated source checkpoint

Apply this stage's guarded manifest only after council review and parent approval. The existing main MCP snapshot and application graph are unchanged by this stage.

From the repository root, on the central build environment:

```sh
./gradlew :feature:mcp:impl:assembleDebugAndroidTest
./gradlew -p tools/mcp-broker-fixture assemblePrimaryDebug assembleSecondaryDebug
```

The broker project is standalone and Java/AIDL only. It is not included in the production Gradle settings and is not an application dependency. Use the same SDK/JDK and test debug key as the library instrumentation APK.

Locate the actual output APK names from each `output-metadata.json`; do not assume filenames. Verify them with the installed SDK's `apkanalyzer` and `apksigner`:

```sh
python tools/mcp-broker-fixture/verify-fixture-apks.py \
  --apkanalyzer /absolute/path/to/apkanalyzer \
  --apksigner /absolute/path/to/apksigner \
  --host /absolute/path/to/library-androidTest.apk \
  --primary /absolute/path/to/primary-debug.apk \
  --secondary /absolute/path/to/secondary-debug.apk \
  --receipt build/mcp-binder-artifacts.json
```

This command is read-only except for its local receipt. It rejects wrong application IDs, shared UIDs, version/code, non-test APKs, network permissions, production provider discovery, browser/OAuth callback routes, the wrong Application/instrumentation target, missing explicit services or different verified signing certificates.

After reviewing that receipt and selecting the isolated test device, repeat the same command with `--adb /path/to/adb --serial DEVICE_SERIAL --install-reset-and-run`. That explicit option installs **only these verified test packages**, clears **only `app.smallthings.email.mcp.tests`**, and runs one instrumentation class:

`app.smallthings.email.feature.mcp.fixture.McpCrossUidBinderTest`

It then attempts to force-stop all three fixtures, recording any cleanup failures separately from the instrumentation result. It never clears, stops or uninstalls the personal Email or Control apps. APK bytes are checked again before installation. A signature mismatch or installation failure stops the process; there is no automatic uninstall/reinstall fallback. Equivalent CM install/run actions may be used only after the same artifact checks.

## What the bounded test asserts

The single 45-second instrumentation sequence verifies:

- Three distinct application UIDs and matching fixture signing certificates.
- Broker consent is required initially; returned consent belongs to the isolated host and is an immutable Activity PendingIntent on API 31+. It does not launch consent UI. One-shot behavior remains source/input-test evidence.
- A connection claimed through the primary broker cannot be used through the other authenticated broker.
- READ returns only the permitted synthetic account/message; excluded-account access never reaches the backend. READ Ask requires an operation ID and returns no account data before local approval; its approved status result stays scoped, and a later policy revision removes that result.
- SEND denied and SEND ask produce no synthetic write.
- Local review and exact-fingerprint approval permit the real worker to return a **queued** synthetic Outbox receipt. Repeating the same operation does not repeat the write.
- Revocation blocks subsequent access; protocol errors preserve valid request IDs.
- A delayed synthetic read enters the backend exactly once and receives the real service's timeout response after at least four seconds (the service deadline is 4.5 seconds). Late duplicate callbacks are not asserted by this harness; one-reply behavior remains source-level evidence.

The test intentionally starts from a clean fixture host. A reused dirty fixture fails before any grant, which is why the explicit run option resets that dedicated package. Test tokens and mail fields are never printed. Only synthetic `example.invalid` data exists.

The receipt distinguishes verification from execution. On execution it records pass/fail and bounded instrumentation output. Do not describe the harness as tested until the actual APK build and this device run succeed.
