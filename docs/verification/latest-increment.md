# Google and settings increment

The built application revision is `b41b3dbd`; subsequent changes are limited
to dependency baselines and documentation. Version remains **0.1.0/code 4**.
The optimized debug update is installed on CM, and all eight QA packages
have been removed.

## Changes

- **Sign in with Google** uses trusted Google discovery to launch the existing
  browser OAuth flow once, including hosted domains. Client IDs, profiles and
  callback URIs remain unchanged.
- Main settings directly expose Display and Interaction. Swipes are inline;
  identity/client/time-zone preferences are per mailbox; Incognito keyboard
  remains global. The [complete ledger](settings-simplification.md) records
  removals, fixed defaults and retained capabilities.
- Compose stays available, contact names use native theme colors, and the
  duplicate account Notifications entry is removed.
- Back glyph centering uses the `3705e1b8` local-origin drawable painter.
  `4894cc1` adds crisp shared-vector dropdown chevrons and shorter option
  labels; `b41b3dbd` routes after-delete and mark-unread choices through
  existing native dropdown rows, preserving keys, values and callbacks.
- `4894cc1` removed unused Google support copy and 101 translated strings
  (15,896 source bytes). Earlier adapter cleanup removed 275 lines
  (11,614 source bytes). These are source counts, not APK or speed measurements.
- Bounded static-window settling preserves ownership, privacy and stability
  checks. System animation settings were not changed.

Licensing and required dependency attribution remain intact. Current-format
mail/account data, compatible `.k9s` import/export and requested OAuth/client
identity values remain preserved. Six dependency baselines were regenerated
with the official offline task; the metadata update does not rebuild the APK.

## Actual final qualification

| Scope | Result |
| --- | --- |
| Build | All five APK assemblies passed across QA/main phases. Main exit 0 in 28m 1s; source inputs stable. |
| Full release lint | Zero errors, 4,087 warnings, two hints. |
| Final Interaction capture | One invocation passed. Root and council accepted both full-width native dropdown rows without visible overlap/clipping. |
| Signed-debug compatibility | One actual run passed in 3.521s: eight Java recipient cases, four crypto states, real nested Bundle/Parcel restoration and both identity layouts. |
| Personal installation | `pm install -r` returned Success/0; actual installed APK hash matched. Package, certificate, UID 10605 and version retained; no data clear, uninstall or personal-app launch. |
| QA cleanup | All eight QA package IDs verified absent after testing and after the personal update. |

The final capture covers dark 360×504dp, font scale 0.9, en-AU, API 36.
Notification actions begins below the fold. Popup opening/selection, other
locales/font sizes, complete UI and animations are outside that static proof.
The compatibility proof covers synthetic serialization, not live account data
or Application/Activity/View lifecycle. No new runtime tests ran inside the
build; the historical nine toolbar cases retain their bounded evidence scope.

## Artifacts

| Artifact | Signed bytes | SHA-256 |
| --- | ---: | --- |
| Release | 7,619,047 | `b873bf7e9f25d76769017bfdc0bd9c4c42038d5aa5920fe833b6369c87cc9e9a` |
| Optimized debug, installed | 13,144,044 | `5d39ab3ffede1b8ad1c85a9884c1d868edd0ef13eaa46e0852a33f2eb6b6176f` |

Compared with the same-variant `54f10a7e` signed candidates, release is 8,136
bytes smaller and debug 4,012 bytes smaller. Resources account for 48.37% and
DEX 45.31% of the signed release. The additional compressed DEX in debug explains
91.39% of its 5,524,997-byte gap from release. These are artifact measurements,
not performance gains. [APK_SIZE.md](APK_SIZE.md) records exact composition.

The fresh release graph contains 160 external and 109 project artifacts, with
none of the checked Compose, Glance, Google Material or NavigationUI families.
Packaged DEX/R8 checks and exact legal-asset checks passed for release/debug;
no fresh debug dependency graph is claimed.

## Earlier evidence and preserved failures

- `4a1cf067`: nine JUnit invocations, six passes/three failures. Home, mailbox
  privacy, Display, Interaction, later Google OAuth and initial Google entry
  supplied six reviewed PNGs. Main Settings failed settling twice; Motion
  missed its timely committed-frame check and supplied no PNG.
- `4894cc1`: four static captures passed. Root/council accepted main Settings,
  Display and later Google OAuth. Interaction was still crowded despite its
  capture pass; the final dropdown correction resolved that observed finding.
  A separate pre-input lease stop was not a JUnit invocation.
- The `4894cc1` main build was interrupted; exit and full-lint outcomes remain
  unknown. Its preserved release/MCP APKs were historical `54f10a7e` files,
  not fresh outputs. They were not substituted for the final artifacts.
- The nine-case toolbar pass at `3705e1b8`, earlier 48-case/193-case checks,
  MCP preview and standalone theme captures keep their original labels.
  Overlapping counts are not added.

Home/mailbox/initial-Google evidence remains `4a1cf067`; the later Google
renderer evidence remains `4894cc1`. No full current-revision UI cohort or
animation pass is inferred.

## Receipts and remaining limits

Current main records are in `build/termux/evidence/rd-qualification-b41b3db-main/`:
`extracted/completed-receipt.json` (SHA-256 `9953ae89d6bc382e89c4d034ca9edafcde6d69ee999fd3cfe7daba5733b9562c`),
`signing-index.json`, `signed-size-summary.json` and `installed-receipt.json`.
The installation receipt is `e6d7e674575ff4e52c98d9f85242f7d2c8c8ecc47b2763fb36a6e5f6a9c2cfe5`.

The exact signed-debug proof is
`build/release-serialization-compatibility-stage/b41-debug-proof-1/final-summary.json`
(SHA-256 `776c123fb286bc4e4bf821cf57141d1602be7d93ddfbfe4f7b3fe96f6b00b402`).
The final UI/cleanup summary is
`build/termux/device-verification/visual-pair-b41b3db-actual/final-summary.json`
(SHA-256 `1764786b94624fc8339ceee79c82e7f29762b9449970deece22ba82b4596c389`);
it links the exact PNG, metadata, retention and run receipts.

Browser OAuth remains available with or without Play Services. Native Play
Services authorization requires a verified Google registration for this app's
package and signer plus mail-scope authorization; an identity token is insufficient.
The installed Google callback resolves to exactly one expected AppAuth receiver,
but that proves registration only. Live Google completion and resolution of the
reported browser-return failure remain unverified. See [Google sign-in](google-sign-in.md)
and the [callback investigation](../bugs/oauth-callback-routing.md).

No real email was sent. Complete UI parity, animation behavior, all upstream
bugs fixed, faster startup and lower memory use remain unverified.
