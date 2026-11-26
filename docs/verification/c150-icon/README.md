# C150 launcher icon verification

Source `02cca526dce45983d9f82dbe91dc44c62373bc86` replaces Email’s pale launcher tile with the shared UI library’s actual `reverb_brand_plate` drawable. Shared UI remains at reviewed pin `51de63ca323e068df1b485d550b03ea3e616ef68`. The plate supplies a `#111111` base and shared grain across light/night and API-specific resources; the foreground uses the library’s main/accent colors rather than separate app colors.

The new vector depicts an open envelope with a raised asymmetric flap. Dedicated launcher foreground and monochrome resources avoid debug/beta/daily app-logo overrides. Adaptive layers use 20% insets; the legacy fallback uses 5% insets to account for adaptive overscan. Android’s themed-icon palette remains launcher-controlled; it is not forced black. Original upstream artwork is preserved outside the active launcher chain.

## Rendered checks

Two temporary native-graphics Robolectric cases rendered the packaged `R.mipmap.ic_launcher` at API 28 and 35, in light/night mode, at 24, 32, 48 and 108 px. Both cases passed. The original exact Gradle method filter selected API 35 only; a separate SDK28-only fixture covered the omitted variant without claiming it passed in the first run. There are 28 captured PNGs, plus geometry reports. API 35 also covers the monochrome alpha layer and illustrative themed palettes.

Root inspected actual API35 108/48/24 px adaptive and 48 px themed output, and API28 108/24 px output. Independent Astra review inspected API35 108/48/32/24 and themed 48/24. Both found the envelope/flap seam readable at small size, with no visible clipping in the rendered default mask. Light/night adaptive pixels match. The nominal safe-circle measurement includes one partially transparent tip pixel at radius 33.354 dp (alpha 75/255), just outside the 33 dp geometric circle. No opaque pixels extend beyond it. This is not proof of every launcher's mask or animation behavior.

Two earlier desktop Chromium preview attempts produced no screenshots: the first was stopped after hanging and the second timed out. Those are not counted as passed checks. The Android renders supersede that preview route. The temporary fixtures and original receipts remain outside the repository; their hashes and raw XML are included here. No permanent tests were added for this resource-only change.

## Delivery

The optimized APK built locally on the exact source above and passed package/version, unsigned-state, 16 KiB alignment, OAuth callback and dependency-notice checks. All 160 runtime archives were accounted for. ZIP compaction removed 1,188,436 bytes of packaging gaps while preserving all 765 compressed and decoded entry payloads. The first static icon audit had a regular-expression interpolation bug; the parser was corrected and passed without changing the APK. Its failed-attempt note remains included.

The final unsigned APK is 13,535,261 bytes, SHA-256 `f3bb037247c9cd4a4ec46d712c94e5478a1a9047b9400e0e9eef0dd4e237683c`. APK resource inspection verified manifest → adaptive icon → shared plate → `#ff111111` and grain tile, plus the exact 20% foreground/monochrome insets. The production seal has SHA-256 `54793044c16349146165477e5ab2c22e9c75e7b1532c161fb0752080afb6ad83`; all three host/production seals were independently checked by the root agent.

CM signed and installed the update with its existing key. The installed APK is 13,541,845 bytes, SHA-256 `ed2edd63ebc1fe8d180eda743203a40705917c81608b31aec5ae453c6ff60a22`. Package `app.smallthings.email.debug`, version 0.1.0/code 4, signing certificate, app ID, first-install identity, CE/DE data directories and grants were preserved. The installer and independent readback both matched the exact bytes; all process receipts ended exit 0 with drained output. Foreground focus remained unchanged. The helper advanced only the expected installed-artifact baseline from C51 to verified C149; its original safeguards stayed unchanged. No compilation on CM, no DC/RD work, no foreground takeover and no account migration occurred.

This supersedes C149 as the last verified installed package. CM launcher appearance, launcher cache refresh and foreground startup have not been physically inspected. [Sanitized delivery and readback](delivery.json) · [Compiled resource chain](icon-resource-identity.json)

## Limits

These are actual Android drawable renders on the host, not a physical launcher screenshot. Account state, authorization, mail synchronization and reader performance are outside this icon-only change. C149’s failed fixture, subsequent passing tests and unresolved device qualification remain recorded in its separate report. This icon review is not whole-app signoff.
