# Email stabilization, 25 November 2026

Candidate 51 passed 58 focused host tests and eight optimized visual
instrumentation scenarios. Reviewers inspected 14 screenshots from those
scenarios. Two earlier Android SQLite attachment-stream tests also apply to
the unchanged harness and implementation. Independent review found no
unresolved high-severity issue in the paths and scenarios examined.

## Build and delivery

| Item | Verified identity |
| --- | --- |
| App source | `78ad40ea90df45e0c7b3d54acc1cae2c98328d0a` |
| App tree | `54391361f31e2e9fb0a787025b3a766929b72864` |
| App version | 0.1.0, version code 4 |
| Shared native UI source | `0399f5717f586f81cb9aab3e7abe8cd4380fe249` |
| Unsigned shipping APK | 13,464,007 bytes, SHA-256 `b3bb18b9ed55b7e9e64d763ae36c9f951af8d2346cf789b45c2e9a042b02fe5e` |

The signed 13,471,848-byte APK was installed in place on CM. Its SHA-256 is
`d13ea26339220539ad3c2a6c1b8b9dabce7d2bb5605e8c87c26cb459756d69eb`.
Read-back matched the signed bytes. The existing certificate, application UID,
first-install record and both data-directory identities were preserved. The
personal app was not launched for testing, and foreground state was unchanged.

Candidate 51 was published to `main` by fast-forward on 25 November 2026.
The read-back showed `main` as the only remote branch. No force update was used.

| Delivery evidence | SHA-256 |
| --- | --- |
| Signing receipt | `233e49297342ddab08002f04eff14a866f55da337fc32cd0e0aa6029f72ffe64` |
| Installation receipt | `3efa613b2f18021921754c2788aa7bfd4a64ce6bc3ab8c5399134eccde4c1e58` |
| Source publication receipt | `f01abe72edc82ea26fb5e1c9de76d7e201faf080414846201fb357197b1af25f` |

The final report and index update are documentation-only. Candidate 51 is the
producer of both the shipping artifact and the isolated visual pair.

## Behavior verified on the device

| Scenario | Observed result |
| --- | --- |
| Local compose draft | Save and reopen retained authored fields. Canceling discard preserved the draft. |
| Send admission | Missing recipients and an unavailable reply source prevented submission. |
| Queued send | The synthetic outbox row reached READY with zero delivery attempts before release. |
| Message selection | Batch read/unread changed only the selected messages. Leaving selection preserved the mailbox. |
| Drawer counts | Star and unread counts followed account, preference and message changes. |
| Avatar editor | Save, cancel and reopen preserved the expected color and icon at 224 dp. |
| Theme and reader | The actual theme selector switched mode. Stored mail opened, and Sort and account-name surfaces remained usable. |
| Special Folders | The selected value persisted across reopening, including the empty choice and restored Inbox. |

The tests ran in isolated packages using synthetic Demo accounts without
network permission. A guarded recovery first removed the two exact fixtures
left by the interrupted C50 run. C49 had stopped before test discovery.
C50 reached the compose scenario and exposed a local-only draft incorrectly
entering the remote replacement queue. C51 completed the affected scenario.

At 360 dp, the drawer showed inset selected rows, subtle dividers and separate
trailing counts. Sort placed a trailing circled check beside Date. The narrow avatar
sheet kept Cancel and Save visible with side and bottom clearance. Account name
showed an inset editor and separate close, Cancel and OK actions.

Seven of the eight theme-route screenshots matched the corresponding C35
decoded pixels. The dark reader differed only over the body text used by the
fixture's WebView search. The earlier capture showed a search highlight.
The rest of the reader raster, including the blank background, matched.

## Source review and changes

Reviewers classified all 6,744 tracked C51 paths. The first-party implementation,
behavior resources, build configuration and support inventory comprises 2,779
files and 221,323 lines. Recorded source ranges cover 215,295 lines. The
remaining 6,028 are classified imports, package declarations, comments, blanks
and delimiters. All 3,965 excluded paths have a recorded reason. Tests,
translations, media, third-party code and prose have distinct classifications.

The baseline settings inventory has 199 definitions. It identified 121
source-wired settings, 44 navigation/category records and 34 follow-ups.
Reconciliation found 20 implemented fixes, 12 feature-gated fixes, one
unreachable identifier and one retired experiment. Reviewers revisited 38
changed or ambiguous implementation anchors and recorded 19 fixed-policy
dispositions. The 295 route-scoped action records include 84 XML declarations
and 211 programmatic or dependent actions across 183 programmatic groups.
Actions can recur across routes. Seventeen programmatic records link to
historical device witnesses, which identify their original producer.

- Composer recovery binds queued actions to the current owner, retains inline
  attachment bytes through recreation and keeps local-only drafts out of remote
  replacements. The reader preserves image policy when printing and handles a
  revoked bulk-save destination without crashing.
- Attachment file retirement follows the database transaction. Missing or
  partial attachment data reaches the viewer as failure. Thread search uses a
  matching message as its representative and clears stale plaintext indexes.
- IMAP verifies UID, body section and tagged completion before adopting fetched
  bytes. POP3 requires complete response framing and confirms deletion on an
  isolated session. SMTP serializes sessions and refreshes negotiated limits.
- Setup binds authorization and certificate decisions to the current account
  and server. Restored flows recover from interruption. The OpenPGP chooser
  preserves settings on dismiss and excludes unsupported automatic choices.
- The published shared UI source provides an Email demo section, retained
  dropdowns, composer fields and recipient rows used by the app. Every one of
  the 1,015 pinned library inputs was checked against its source blob.

## Host regression evidence

The runtime archive retains the latest passing result per exact task and class
from seven archived C43–C51 runs. Its host table and JSON identify source
revisions, XML checksums and 19 earlier failed or unrun classes closed by later
passing results. Each previously failed named test appears in its later passing
XML. C51's 58-case transaction suite supersedes the older 56-case result.
Historical batches retain their original failures in other classes; the carry
table selects passing class results. There is no cross-run aggregate or claim
that the entire host suite reran on C51.

## Evidence and limits

The [portable source evidence archive](stabilization-source-evidence-2026-11-25.tar.gz)
contains per-file Git/SHA-256 identities, line provenance, review receipts,
the exclusion roster and the settings/action crosswalk. Its source-risk snapshot
predates the C51 device run. The producer receipts and the reformatted archive
members have separate checksums.

The [runtime evidence archive](stabilization-runtime-evidence-2026-11-25.tar.gz)
contains all 14 synthetic screenshots, the physical matrix, independent UI and
integrity reviews, and the host carry table and JSON. Its manifest identifies
portable member hashes and original producer hashes separately. Referenced raw
logs, historical XML and prior comparison captures are retained separately;
they are not claimed to be included in the archive.

| Evidence | SHA-256 |
| --- | --- |
| Source archive, 1,217,086 bytes | `4121f4c4746f70fa1982dd4f0c7d45ec4377ffce2fdfd51141f18ff95f3fb3d5` |
| Runtime archive, 5,714,881 bytes | `75eec82ca54107c8a198cbbeb61e0d4a5f96173af684e47e17c842d659aa7c4d` |
| C51 physical matrix | `6aa6da78419cd9db7c6a341d14cf7652c7316db3fbf876d2b9036e4bff4cfc7d` |
| Independent screenshot review (original producer) | `8754f6f417aafaf005f71faf70a3262db3d11dde7322c5268403b129d192a466` |
| Independent final verification | `184dfc83d9c1d95a5b7814bd78326117e2bbc3d62d7c3e2b29e00d9925a77458` |

The physical run covered the eight listed flows. Enhanced inversion and system
animation scales of 0/0/0.5 limit interpretation of Light rendering and motion.
Uninverted physical Light, normal-speed transitions, live providers, real mail
delivery, live OAuth/OpenPGP integration and every settings combination remain
unverified. Account reorder followed immediately by Back and reopen, and Android
channel changes followed by app rebinding, retain source/host evidence only.
Writing directly to a selected external document cannot guarantee atomic
replacement if its provider fails or the process dies. Orderly cleanup and
atomic file replacement checks do not establish power-loss or multiprocess
durability. Private temporary files may remain after abrupt process termination.

The performance comparison belongs to C35. Across four matched optimized
pairs on one phone and one synthetic local HTML workload, median time to the
visible document fell from 1.181 s to 1.061 s. The scroll-frame median and
95th percentile were slightly higher. C51 has no new speed measurement.

These checks support the stated scope; they do not prove absence of bugs or lag.
