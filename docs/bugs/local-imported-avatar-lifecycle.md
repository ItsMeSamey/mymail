# Local finding: imported avatar staging lifecycle

Status: implementation and council source review complete; AccountSettingsWriterTest passed 8/8, including the deterministic staged-avatar regression. No upstream issue ID is assigned.

The importer stages an embedded image before constructing the account and committing folder/account settings. On failure or cancellation it now discards only this call's staged image after rereading the authoritative account and comparing canonical paths. Ambiguous commit or lookup failure retains the possibly published image.

Successful fresh imports perform no account-wide sweep. Council identified that a retained-URI snapshot followed by an unlocked sweep could delete another editor's newly staged or published image. Historical orphan cleanup remains with serialized settings updates or account removal.

The regression fake stages replacement B as soon as account A becomes observable. At the old sweep boundary it can publish B before enumeration. The assertions require B to remain referenced and stored, and successful import to make no sweep call. This covers the reviewed race deterministically without relying on thread timing. The old race was identified from source; no failing-before runtime result is claimed.

The export schema is unchanged: embedded bytes are read through the stored avatar URI, independent of its local filename.

Focused verification completed: `:legacy:core:testDebugUnitTest --tests '*AccountSettingsWriterTest'` passed all 8 tests with zero failures, errors or skips. Preserved XML: `build/termux/evidence/focused-regressions-retry/legacy/core/TEST-app.smallthings.email.legacy.preferences.AccountSettingsWriterTest.xml`. The baseline did not execute assertions; no red→green claim is made. Real-device importer lifecycle, account-removal orchestration and process death during durable commit remain unverified.
