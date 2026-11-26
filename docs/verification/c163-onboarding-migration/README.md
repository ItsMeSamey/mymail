# C163 onboarding, folder roles and offline migration preparation

This is bounded qualification, not whole-app acceptance. The application producer is
`2df7791f25c3e382f112bf8ba965163d3696131b`, tree
`78d6af2d73134826ac337b372c0542b221cc8237`, with shared UI
`2157cd709499b520e933ae250aa97134bf93300f`. The last independently verified personal
installation and published main remain `5337d0e`. C163 has not been installed.

## Changes and checks

The address entry screen now has one Next action. Provider discovery and the actual
subsequent OAuth action remain. Outlook fallback folder recognition uses only known
Outlook IMAP hosts and unique complete server IDs; it respects advertised roles and
does not guess nested or ambiguous folders. Automatic folder assignment reserves
manual choices, including unresolved imported server IDs. Reader color serialization
avoids general-purpose formatting without changing the emitted RGBA value. This is
not a measured rendering-speed improvement.

The focused results are 5 onboarding, 23 IMAP store, 19 special-folder updater and
6 HTML theme tests passing. The first IMAP execution had three failures because its
logger was not initialized. The test-only initialization fix preserved all assertions;
the complete 23-case recovery run passed. Both original failures and passing XML are
retained under `/workspace/verification/c162/c163-*` and summarized in
`c163-focused-tests.json` there.

## Exact artifacts

The optimized unsigned delivery APK is 8,073,033 bytes, SHA-256
`6342f0c0b7184fb5c8d7695ce7be1188e5c2dbcfd3b92f2983f5b6bb73d7dd19`.
The build completed in 8m17s. Its receipt and staged APK are in
`/workspace/verification/final-local-email/c163-optimized-delivery.abtbvAAs`.
All eight archived R8 outputs passed hash and length verification. The exact static
audit in `c163-delivery-static/verified.2yZPJuUR` confirms package/version, manifest
and referenced policy XML parity, product defaults, demo compatibility, persisted
worker names, launcher resources, notices and 16 KiB alignment. Independent council
review repeated artifact and mapping checks. The initial staging command omitted its
required directory argument and exited before staging; the corrected invocation passed.

The separately signed isolated QA target is 13,464,144 bytes, SHA-256
`d66539526c016cabb44b9aa821715d522b30e5d1db43a33617f2d61d30038568`.
Its runner is 9,014,678 bytes, SHA-256
`6632ef2afec132aa07bc55580dbd6e7480ccffc448e56d47e376b7c0017bf5ba`.
Both preserve the existing QA certificate, omit Internet permission, and pass
alignment checks. The receipt is `c163-onboarding-folders-qa.nHEplwOg` in the same
verification parent. They have not run on a device. The previous CM upload
`permission_denied` and missing cloud Git authentication remain delivery dependencies;
unsigned static checks do not establish signing, installed behavior or data preservation.

## Private migration status

The user authorized manual Thunderbird data migration on CM. Source-only conversion
remains external to Email. The donor has three schema-91 mail stores; the current
target mail schema is 92. Installed `5337d0e` and C163 have identical store definition,
extension DDL and settings-import implementation. One donor primary identity matches
the existing target account with a different UUID. That destination and its 143 message
rows are excluded from automatic replacement. No target account has been imported,
no cache promoted, no credentials transplanted, and no real mail sent.

Thunderbird was paused once for consistent staging. The last readback showed it stopped.
Root-private raw copies remain on CM. The first attempt failed an overly strict package
state parser; the next preserved zero-header cold SQLite journals but rejected them.
The next accepted those cold journals and stopped at an attachment decoded-size check.
The bytes were preserved: Apache MIME4j discards literal quoted-printable trailing
whitespace, unlike the initial Python count. The corrected counter passed 17 staging
checks, 19 independent pinned-MIME4j comparisons, and the affected real staged part.

The fresh v6 process subsequently received stdin through sequence 1, but sequence 2
and a later stop request were aborted before dispatch. No EOF or v6 execution was
observed. Reconcile that exact process before further migration; do not infer a
completed stage or replay it. Earlier incomplete stages remain preserved. Source and
target mail bytes were not modified by these staging attempts.

A separate credential-free settings converter passed 13 synthetic checks. Independent
target SettingsFileParser and AccountSettingsValidator checks used synthetic accounts,
including a failing pre-fix fixture and passing corrected names, signatures, inherited
client profiles and folder values. This does not qualify the Android writer, service
activation or a private import. Native import can enable services; authentication
omission alone is not network isolation. Safe activation, fresh provider authorization,
private duplicate mapping, folder-ID reconciliation and cache promotion remain open.

Rendered reader responsiveness, physical latency, broad accessibility and whole-app
production readiness remain unqualified. The next reader-layout work is a separate
candidate and must retain these original failures and artifact identities.
