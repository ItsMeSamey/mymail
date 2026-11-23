# Google and settings increment

Recorded on 2026-11-24 (Australia/Brisbane). Application changes were built at
`08e6098f453397a9125ceb3e655692cd8ad6b107`. The two test-only compiler corrections
are committed as `8817db881089fac31e89afa7cb7790bedd858c6e`. Version remains
**0.1.0**, code **4**; no production change separates these revisions.

## Shipped changes

- Separate native **Sign in with Google** button below the email field. Trusted
  Google discovery starts the existing browser authorization once, including
  hosted domains. IDs, profiles and callbacks are unchanged. Native Play Services
  authorization still requires a verified registration for the actual package
  and signing certificate; no unused SDK or unavailable toggle was added.
- Compose remains available; its visibility toggle is removed.
- Contact names use native theme text colors; both custom-color controls are removed.
- The duplicate account-root Notifications entry is removed. Notification style
  remains under Sync and notifications, including direct/restored navigation.
- Dead picker code, handlers and 219 translated labels are removed.
  The cleanup removed 35,604 source/resource bytes; this is not an APK-size figure.

The complete [settings-removal and relocation ledger](settings-simplification.md)
distinguishes removed controls from retained capabilities. Accessibility,
privacy, confirmation, account, backup and protocol controls remain.

## Actual validation

| Check | Result and boundary |
| --- | --- |
| Optimized debug and visual app assembly | Completed at `08e6098`. |
| Selected unit tests | 48 distinct bodies across 10 classes passed; zero failures/errors/skips. Independent review checked actual XML identities and hashes. |
| Overall phase A | Exit 1, solely from two androidTest helper compiler errors on nullable `RecentTaskInfo`; no new test APKs were produced. |
| Compiler correction | Both helpers now require non-null preexisting task information before registering callbacks or allocating a display. Source-reviewed at `8817db8`; compilation remains pending. |
| Packaged dependency/legal checks | Passed: expected version, callbacks, exact legal assets, and checked graph/DEX/mapping exclusions. No new runtime dependency. |
| Actual signed-APK saved-state proof | Eight Java recipient serialization cases and the real nested Bundle/Parcel check passed once, using the old producer and current mapping. No app data, account, network or UI access. |
| CM update | `pm install -r` succeeded; installed bytes/hash, existing UID10605 and version were reverified. No data clear, added app or screen launch. |
| Owned-display observer | One actual read-only WMS/IME boundary passed. It qualifies the current metadata grammar only. |
| Still pending | Corrected test APKs, isolated screen/input/rendering checks, new release assembly and explicit `lintFossRelease`. Live Google completion and complete UI parity remain unverified. |

These 48 cases are separate execution evidence; they are not added blindly to
the earlier 193-case qualification because selected cases overlap.

## Installed artifact and evidence

- Package: `app.smallthings.email.debug`, version **0.1.0/code4**.
- Signed size: **13,160,344 bytes**, 12,288 fewer than installed `b174a3c`.
- Signed SHA-256: `cf121333939b85c34d8ff52978a43391a6966595ff408c5e0264584797735fdd`.
- Existing certificate SHA-256: `2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`.
- CM build/transfer/audit/install receipts:
  `build/termux/evidence/rd-candidates-08e6098/`.
- Actual unit-test receipt SHA-256:
  `c1bb0bbe62cabe25f7aafab6648419138a1208a5ff3888a2c2040f86220ae542`.
- Saved-state proof:
  `build/release-serialization-compatibility-stage/08e-debug-proof-1/final-summary.json`,
  SHA-256 `7a93a220326e66d183c96a02875a9b6fbf2a28862063cd19ef9d9ae970ec3208`.

The [source-footprint report](source-footprint-08e6098.json) repeats the previous
Git-blob filter exactly: 2,234 selected Kotlin/Java files, 7,754,667 bytes,
193,697 physical lines and 168,916 nonblank lines. That is 9,271 fewer source
bytes than the preceding baseline, including the new Google entry. External
native UI, resources and test-only source sets are excluded; test-support
`src/main` remains included. These counts do not measure shipped reachable code,
APK size or performance.
