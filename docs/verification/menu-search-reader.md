# Menu, search and reader follow-up

The production changes are `d7726f8230a76364c3c7acc58b50fb83cc9844fc`.
The optimized FOSS debug APK was built from the production-equivalent
`1c82d8d92249f8448d6494bbd4ab9900b448721d`. Email remains **0.1.0/code 4**.

## Changes

- Inbox, reader, reply and participant action menus share semantic icons.
  Non-destructive commands, including Mark all as read, use normal ink.
  Deletion, Empty spam, Empty trash and Expunge have explicit destructive
  classification. Sort keeps its checkmark behavior.
- Search uses a flat inline field with 16sp text, integrated search and Clear
  controls, and a focus underline. Expanding search notifies its owning
  screen. Pending focus survives the toolbar's internal reparenting; an
  explicit focus cancellation remains authoritative.
- The reader loads the selected document once without an initial blank-page
  navigation. It can draw the body without waiting for full-resource loading
  and the old completion/fade sequence. Provider preparation begins alongside
  first-reader preparation. Direct textual MIME parts are decoded once.
- Each message still owns a fresh WebView and attachment resolver. Remote
  images retain their existing blocking policy, HTML remains sanitized, and
  printing retains its full-resource completion callback.

## Measured reader latency

Runtime testing used the **DC-connected physical Xiaomi M2101K7BG**, API 36,
arm64, WebView 153.0.8010.36. Both sides used the same isolated visual-debug
variant, offline synthetic message and exact `6d2b2e6d` timing APK
(SHA-256 `908df82dc4b1843a730965cb5e0893fbbcdda5affa448dfbd04c9d3647c87956`).
The baseline `d11864438a` app has production inputs equivalent to the
previous installed `df2d255ac4` app. The candidate visual app is `d7726f8230`.

Each side ran three fresh app processes, with one first open and two
same-process reopens in each process. All 18 openings verified the expected
subject and exact body. The recorded body endpoint also includes the text
find/highlight-clear, finished ancestor view animations, WebView visual-state
callback and frame fence. It measures **verified settled drawable body**
latency, not first visible glyphs or isolated MIME/CPU time.

| Open | Samples per side | Baseline median (range), ms | Candidate median (range), ms | Median reduction |
| --- | ---: | ---: | ---: | ---: |
| First in fresh app process | 3 | 1,068 (1,066–1,096) | 741 (716–756) | 30.6% |
| Reopen in same process | 6 | 755 (748–768) | 472 (444–482) | 37.5% |

Visible subject medians were 607 → 557 ms on first opens and 438 → 438 ms
on reopens. The baseline and candidate full reader captures for this synthetic
message were byte-identical. Raw measurements, definitions and artifact
identities are in [the measured samples](reader-latency-2026-11-24.json).

These are small same-device visual-debug samples, taken baseline then candidate.
Fresh process does not imply a cold system or cold WebView engine. No separate
contribution is assigned to provider startup, MIME decoding or animation
removal. These results do not measure live downloads, remote images, large or
encrypted mail, all devices, startup, memory, or the optimized installed variant.

## Build and regression evidence

- `d7726f8230` assembled both visual APKs. Its selected JVM run completed
  64 cases, with one test-fixture failure: the newly visible Clear action had
  not yet been laid out for accessibility-node discovery.
- `1c82d8d922` adds that layout frame and retains all behavior assertions,
  including that Clear disappears again. The same eight selected classes
  passed **64/64**, with zero failures, errors or skips: 17 legacy-core and
  47 legacy-UI cases. These cover MIME extraction, menu/search behavior,
  reader paging, activity restoration, attachments and context menus.
- The optimized unsigned FOSS debug assembly at `1c82d8d922` passed. Its
  fresh package has zero ZIP gaps and is 13,120,226 bytes: 2,219 bytes
  (+0.017%) above the preceding unsigned build. Packaged native XML and
  reader constructors, search action-view registration and new icons passed
  the static audit. Static serialization checks also passed for the recorded
  names, UIDs, fields, Recipient hooks, enum constants and Parcelable CREATORs.
  The historical old-producer runtime replay remains unavailable; no new
  replay result is inferred from these static checks.
- Unsigned APK SHA-256:
  `bcd871f4be5f72e96a7120a496d12f1e5d39fcd675c36e0eae73148e6b3cd239`.
  R8 mapping SHA-256:
  `82b4cecdefc725863e4202893d260b5c30332210d162bf946d2611fa740c73b6`.

Build validation manifest `validation-manifest-followup-1c82d8d92249.json`
has SHA-256 `6221de5f80716a7226c3c672022afe245bffd33f6030dcdb99699925174212b2`.
The final test-only supplement `validation-supplement-search-3ab39e542522.json`
has SHA-256 `49cd7ac1bfa0094284ae5e218d6fd171aa2f32a41d487e80ea1c39967695e3e9`.

## Physical UI evidence

Both candidate overflow captures show an aligned icon for every visible command.
The Inbox capture shows Mark all as read in neutral ink. Its reported red text was not reproduced
in the baseline's dark test palette. The candidate Settings search fixture
passed focus, hint, query entry/filtering, Clear and Back. Queries were supplied
programmatically; this does not verify a physical keyboard or IME. Destructive
row colors have focused JVM/source evidence; those rows were not present in
these two physical menu captures. The inbox
search reached the focused input and saved its empty-state capture.

Two initial inbox typed-state captures failed the final exact-pixel stability
fence; their window identity, focus and size remained stable. These are retained
as capture failures. Both initial independent touch-driven diagnostic runs failed
before input because the test assumed every native view exposed an accessibility
node; `ecee2e4f96` corrects target discovery and reports changed-pixel geometry
without weakening screenshot acceptance.

The corrected touch diagnostic passed in both Inbox and Settings: the real
window-local Search tap focused the input, exposed its hint, and activated the
Settings results fragment. Reviewed empty and long-query captures show readable
text and separation from Clear. Long queries scroll horizontally without
overlapping the search icon. Replaying that diagnostic on the baseline confirmed
that both fields appeared but failed to focus; Settings also failed to activate
its search-results fragment. Baseline captures show the previous boxed field
and separate Clear control, including preferences remaining visible after query
entry in Settings.

An instrumented strict-capture retry localized all
5,432 changed pixels to the 8×679 right-hand scrollbar rectangle; the toolbar was
unchanged. A screenshot-only wait for the native scrollbar delay/fade retains
the exact whole-window comparison and subsequent Clear assertion.

The final `3ab39e542522` Inbox search fixture passed the complete workflow:
Search action, focused editor/hint, query entry, both full-window captures and
the visible Clear action resetting the query. Its AndroidTest APK has SHA-256
`62431d7195ed4cce8c92896f86051cbea6545c6a4960d7c585ab3e26800ab08f`.
It ran against the same `d7726f8230` visual app; only test sources differ in
the later revisions. Primary focus remained unchanged and the owned display
was released. No soft-keyboard or complete accessibility-service proof is
inferred from these isolated touch, semantic-action and programmatic-query checks.

## Final installation

The signed optimized update from `1c82d8d92249` installed successfully on CM
with `pm install -r --user 0`. Its installed bytes match SHA-256
`db658365799f5f52ef43a0f293ddb8877fbf5d2e3fa9e665d681915ce9751b14`
(13,194,125 bytes). The certificate, package `app.smallthings.email.debug`,
UID 10605, version 0.1.0/code 4, original first-install time and both data
directory inodes matched before and after installation.

CM was used for source/signing and the final personal installation. No QA
fixtures, tests, account access or personal-app launch ran there. All physical
runtime checks in this follow-up used DC and isolated synthetic accounts;
they did not log into a live provider or send mail.

Both task-created DC QA packages were removed and verified absent for user 0
after testing. Raw receipts, retained failed runs, accepted PNG/JSON captures,
the 18 timing observations, CM installation receipt and DC cleanup evidence
are preserved in `followup-device-evidence.tar.gz` (8,360,014 bytes, 145 entries),
SHA-256 `ee73ccdba08c0b6b065e15b99bf59faec5d87d06bd4813e74b5d0fb95be580cc`.
The verified source and documentation are published on `main`; no additional
remote branch was created.
