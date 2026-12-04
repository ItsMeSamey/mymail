# Recipient serialization and optimized-build verification

## Latest artifact-specific proofs

The signed optimized release from `bf2c77b`,
`aa4d1fa9431bf122c248db0a123c0b1e9846f90646a7ffec017a9a669b6eeb31`,
passed eight unchanged old-producer Java recipient cases and the real nested
Bundle/Parcel boundary, spanning all four crypto states. It checks eight saved-
state and two tokenizer fields, actual CREATORs and consumer class loaders.
Its explicit R8 mapping branch needs zero identity-field fallbacks; validation
was not omitted. The final summary is
`build/release-serialization-compatibility-stage/bf2c77-release-proof-1/final-summary.json`,
SHA-256 `fdcb02174d047ec51644c9159410f87b7f9916731aa91770a054ea25e63b4682`.
Its report hashes
`8088471f27155a16e4f4dcc67be95ee6a23082d079bf404d95abd50aca731192`.

The signed optimized debug from `b174a3c`,
`f142f59c9723cc814fc161957c73c2379adf3745935195d1f9311acb2db83796`,
passed the same bounded proof and verified two identity-field layouts.
Its summary is
`build/release-serialization-compatibility-stage/b174-debug-proof-1/final-summary.json`,
SHA-256 `05f084304949e056535df8c210bb74ab5792efe57a4eb5f84f3e744ebdd63720`.

Both used the original `f50bf815...` producer and unchanged reviewed v2 verifier.
These runs do not exercise Application/Activity/View recreation, live provider
authentication or personal data. No installation or physical UI capture occurred.
The separate qualification is 193 distinct passed cases across equivalent
production snapshots; that result is not inferred from these ART proofs.
Earlier release/debug evidence below remains bound to `27633fb`.

## Earlier release/debug evidence

Source snapshot: `27633fbef3f1f47dcbf0d1248ae1f1e84d494fbc`.
The compatibility rules and explicit historical Recipient serialization ID are
applied. Both signed optimized release and debug passed the unchanged
old-producer Java and real nested Bundle/Parcel compatibility probe with the
reviewed verifier. Actual Activity/View lifecycle remains unverified.

## Explicit ID and held candidates

Commit `27633fbe` adds `private static final long serialVersionUID =
292286503460938408L` to Recipient. The value is the existing producer/control
ART stream identity. It adds no instance fields, changes no payload descriptors
or photo hooks, and leaves every noncomment keep directive unchanged.

The prior optimized-debug helper exited -9 without a Java report. That does not
identify the cause, establish OOM, or demonstrate a captured UID-mismatch
exception. The explicit ID removes dependence on a computed default UID; source
review alone does not establish restored optimized compatibility. The prior
optimized debug and `82e6236` release remain held.

The `27633fb` unsigned release has built and passed bounded package/legal/
dependency checks (SHA-256
`75ead73545fa077ac8704b941a763d93a470802b5c6261d29b8f4606eddd849d`).
The corresponding signed release consumer
`63bc2f65ef9e9e8293731ecbabc471232d8c626987ec98564c222706730d81ef`
passed all eight unchanged Java cases and real nested Parcel/Bundle restoration.
The report is
`build/release-serialization-compatibility-stage/corrected-release-276-art-1/run/report.json`,
SHA-256 `ccda42d5eee351ac5ea023554c7649465abdb34cbe4516492b7ec1b72289f76e`.
It checks four photo/four null-photo cases, all four crypto states, eight
saved-state fields and two tokenizer fields. It does not exercise Activity/View
recreation or a personal account.

Signed debug consumer
`ce046c7d61ebea6c4439feaff72f003faf51b0a8122c634b26bb7b6a2dbbcbdc`
passed the same eight Java cases and real nested Bundle/Parcel restoration
with the reviewed strict target-layout verifier. The debug mapping omits
unchanged identity-field entries; the verifier checked two complete declared
layouts against the actual target. Release required zero identity-layout
fallbacks and passed the same verifier's control run.

The verifier bytes remained
`6baf46f101173fb458ea380267dd630c71605f59085482bf4c0969e1c60ca931`,
mode 0444. The release v2 report hashes
`36d6141effdfb50736f960ad783b9a69118ab087ef94ce0234cead1d49f47066`;
debug hashes
`4aff843e143a19b6a765df394140e3c3585f2da592bfa1955b9a87cb3ea87167`.
Their paths, APK/mapping identities and limits are recorded in
`build/release-serialization-compatibility-stage/corrected-276-v2-compatibility-summary.json`,
SHA-256 `d8c71109b0e349e32fd332521c351c91343738ca9a8238fb9e8b059316314510`.

The earlier debug Bundle process -9 and all original helper reports remain
preserved. Its unknown cause is not relabeled as a new product bug. No payload
repair, replacement model or weakened layout check was used. These executions
did not install an app, access personal data or exercise UI.

Applied source and independent review:
`build/release-serialization-compatibility-stage/explicit-recipient-uid/applied-receipt.json`
and `independent-data-review.json` in the same directory.

## Current retention rules

`app/proguard-rules.pro` retains the compatibility surface used by saved
recipient state:

- The private `Recipient` serialization hooks and the complete serialized
  `Recipient` class shape, including its descriptor classes.
- The `Address` class name and its serialized `serialVersionUID`, `address` and
  `personal` fields. Unrelated methods can still be optimized.
- The `RecipientCryptoStatus` enum and its members.
- The class names of `TokenCompleteTextView.SavedState` and `CharacterTokenizer`,
  alongside the existing Parcelable creator rules.

The earlier two-hook-only patch is historical evidence. It does not describe
the current retention rules or establish optimized-build compatibility by itself.

## Existing bounded evidence

The diagnostic report at
`build/release-serialization-compatibility-stage/diagnostic-unminified/run3/report.json`
has SHA-256 `9f325fa859b9517d21c488978367423f593bc4679f266b825eb834a9e1be18b1`.
It records a successful old-producer to unminified-consumer ART round trip:

- Producer APK: `f50bf815f3ab21d1cf1d7c351004c3dc738300601e6ff72650b0b859d8b89be7`.
- Unminified consumer APK: `897fe137089cdef55f702b296bf5c2112319f922785a2183d57dda223e1aada5`.
- Eight recipient cases cover photo/null-photo values and all four crypto states.
- The nested Bundle/Parcel lane checks saved-state and tokenizer fields.

This verifies those serialized payloads for that exact pair. It does not verify
R8 output, activity recreation, the actual composer view lifecycle or the new
integrated source build.

## Remaining lifecycle coverage

The existing optimized debug was built on RD with the supported task-local JDK 21
and the workflow in `AGENTS.md`:

```sh
./gradlew -PunsignedDebug=true -PoptimizeDebug=true :app-email:assembleFossDebug
```

`optimizeDebug=true` enables debug shrinking and minification. `-Pminify=true`
alone is not the optimized-debug switch. The visual harness is unminified and
cannot substitute for the optimized consumer.

The preserved signed release and debug APKs now have bounded Java and nested
Parcel/Bundle proofs against their exact mappings. Repeat those checks if the
shipping APK changes; test-support-only commits do not change these artifact
identities. Separately exercise the actual composer saved-state Activity/View
lifecycle with synthetic data on the physical device. That UI/lifecycle work
remains outstanding.

Keep signing keys on CM. Hash-verify the transferred unsigned APK, sign with the
existing key and complete artifact/update compatibility checks before updating
the personal app. Preserve its data. Report the exact artifact hashes and
individual checks; the unminified pass is not an optimized pass.

See [current fork status](https://github.com/ItsMeSamey/email/blob/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/verification/current-fork-status.md) for the broader
source snapshot and remaining validation limits.
