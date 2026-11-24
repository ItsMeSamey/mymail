# Account settings, folders and Agent access

The installed optimized FOSS debug build is `85a216f64d290d7a1282e558d19c8e4c35cb9791`,
tree `c86319a6e22e79d686b862bb7627ebf6f679551a`. Email remains **0.1.0, code 4**.

## Baseline on the physical device

Captures used the isolated visual app and a synthetic account on the DC-connected
Xiaomi M2101K7BG, API 36, in a 720 × 1008 px private display at 320 dpi and
font scale 1. The account captures identify production revision `d7726f8230`.
The folder and Agent access driver `94823d8fd8950d4f1e6f26f59ce6cd8e65e073d5`
adds instrumentation to `2ef2e01712`, which has equivalent production code.

- The account root and standalone editor both placed the preview on the right.
  The editor's preview card extended to the screen edges, beyond the inset
  settings group below it.
- The real Agent access activity reached its empty connections state, but its
  toolbar title measured **0 px wide**. The folder captures reached both the
  management list and an individual folder's settings.

## Changes

- Account settings centers the avatar between Color and Edit, with Monogram,
  Icon and Image choices underneath. The native editor keeps the draft until
  Save or Cancel. Picker results stay tied to their initiating draft, and failed
  image imports retain the preview for retry. Custom settings content now uses the same gutter as grouped
  rows. Sending mail joins the picture and search controls in Mail, Encryption
  joins Privacy, and Special folders has a folder-star icon. The root toolbar's
  delete action opens the existing account-specific confirmation.
- Manage folders uses native grouped rows with stable folder IDs. Folder details
  follow the app theme and retain their account and folder context. Agent access
  gives its toolbar title room, distinguishes loading, empty and unavailable
  states, and provides a retry action. Request actions recheck their current
  state and expiry before opening.
- Opening the active reader page marks that message read. Preloaded neighbors
  and an inactive reader do not qualify. Opening and manual read changes share
  the controller queue. A later Mark unread wins, and reopening reads the
  message again even if its loaded metadata is stale. The legacy backup key
  `markMessageAsReadOnView` remains compatible and normalizes to true on
  import, storage and export. Mark as read on delete remains independent.

## Source review

Council source review identified an automatic read that could overwrite a
later manual unread, and a stale read bit when reopening. The fixes keep the
latest pending flag in the message-list cache through earlier writes and check
the durable read bit when needed. An inactive container rejects late metadata,
and activation rechecks an already-loaded selected page. Independent rereview
found no remaining source blocker in those paths.

## Build and physical evidence

- At `e1b6a658a9`, all 203 focused JVM cases passed across five modules,
  with zero skips. RD assembled the visual app and its test APK plus the MCP
  test APK and verified their isolation. At `f1bf7e0f85`, 13 focused image
  and editor-session cases passed, including one new regression for a content
  provider denying access during MIME lookup. The remaining cases overlap
  earlier coverage.
- On the physical device at `e1b6a658a9`, the real Agent access activity
  reached its empty connections state with a **270 px** toolbar title, up
  from **0 px**. Account checks covered section placement, row icons, the
  toolbar removal action, the centered selector, four avatar sheets,
  cancellation and the standalone editor. Folder management and detail
  screens opened. The selected unread message became read and its adjacent
  preloaded message stayed unread.
- The first removal-confirmation capture used the generic popup API and was
  rejected. The driver at `85a216f64d` captures the retained Dialog itself.
  The original light-theme captures passed their capture checks. Visual review
  found a dark window despite the light palette selection. The final change
  disables Android Force Dark on the MCP root with the pinned noise backdrop,
  and the driver compares the captured toolbar pixel against the selected
  surface color, allowing up to 18 levels per sRGB channel for the grain.
  This revision also uses a bare Back icon and gives the account
  root's avatar type selector more room.

The exact `85a216f64d` visual build completed successfully on RD.
The real Agent access activity opened with a 270 px title and bare Back icon.
The physical account-removal check opened the existing confirmation, cancelled
it and verified that the account remained. The new avatar header and all
four editor sheets passed cancellation checks. The folder action opened its
clear confirmation, and cancelling preserved all seven local message IDs.
The final light-theme pixel check **failed** at this revision.

| APK | Bytes | SHA-256 |
| --- | ---: | --- |
| Visual app | 60,257,432 | `a0186e348263d5307f7e78ad80448d35bf4833ac8f08ca785c1266f6555f61b9` |
| Visual instrumentation | 10,345,424 | `7d0fc396d37f01e7597cae6f9182f32bcb589c2060df29bece37787dee908d2a` |
| MCP instrumentation | 32,729,669 | `7b19b45d2781df92da0214bfd57581301b664f09dd367d3ca9d5075d915e5702` |

The optimized unsigned FOSS debug APK at `85a216f64d` is 13,145,612 bytes,
25,386 bytes larger than the preceding unsigned build, with zero ZIP gaps.
SHA-256 is `6d3161f75b4ed8f496a33a0ef733de2d93270bc3e7c00be723f1dbd31e3f8d9c`.
The R8 mapping is 65,427,992 bytes, SHA-256
`fb809ed01889f5da21e94f43261622d905389c1a1a8594a40768486af444ad80`.
Packaged OAuth, MCP, folder and resource checks passed, alongside native
constructor and static serialization audits. Historical runtime replay
remains unverified because the old producer artifacts were unavailable.
The validation manifest `validation-manifest-settings-85a216f64d29.json`
has SHA-256 `99c6591a9aedcb2bed9e712d4fda74dc90d8ac072ffc93c53115dd9df10c1720`.
The signed CM artifact is 13,218,863 bytes, SHA-256
`44252f5cb3444d51c56401074e0be52d82ec4d89a341dce35cd90d7fa6eb63d7`.

The diagnostic MCP instrumentation was built from test-only revision
`2e9a06d02874a276d9356a57c9a78f9099f3c916`, APK SHA-256
`7c8bb4acd88a9a10faae1e56997eff8f76b6adc07adb888bd7557a1444ba478f`.
It confirmed the light palette and sampled
its software-drawn backdrop as `#FFF6FAFB` in both runs. At the same window
position (x=1, y=64), both GPU captures showed `#FF0F1315`, including the
run with theme, decor and root Force Dark opt-outs. The Android 16 device had
`accessibility_force_invert_color_enabled=1` and system night mode enabled.
Android 16's [accessibility inversion path](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/ViewRootImpl.java#2087)
ignores app Force Dark opt-outs and local night-mode overrides. The setting
was preserved. A physical rendering of the normal
light palette remains unverified on this device. Dark-theme and 2.0 font-scale
interactions passed.

| Evidence | Status |
| --- | --- |
| In-place CM installation | Passed. The optimized signed `85a216f64d` update retained package `app.smallthings.email.debug`, UID 10605 and version 0.1.0/code 4. |
| Publication | Production and diagnostic commits were fast-forwarded to `2e9a06d028` on GitHub. Remote HEAD resolved to `main`, the default and sole branch. |

The CM signing certificate SHA-256 remained
`2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987`.
The original install time (`2026-11-23 06:37:19`) and both data directory
inodes (credential-encrypted `1376577`, device-encrypted `1376448`) were
preserved. The primary display kept its focus. The personal app was not launched.

The DC user-0 cleanup removed the three isolated QA packages and verified
their absence with primary focus unchanged. The device evidence archive
`settings-device-evidence.tar.gz` is 23,189,669 bytes and contains 169 entries,
including 41 PNGs and their capture metadata. SHA-256 is
`e9cdb10251f954802d5171c4e0f81eb729d2f51f45b5f5bb36b1109245f1994f`.

The sanitized installation receipt `cm-personal-install.txt` has SHA-256
`8a83f6f8814e127635ff3ce558719393e11e2304f104b2e417b984debd595a89`;
the cleanup receipt `dc-qa-cleanup.txt` has SHA-256
`2e383593588d35cec3678453459e37ebad797436d428c5f1b34ff6ccfe253d2c`.

This increment has no new reader-latency benchmark. The prior measurements
remain documented in [the menu, search and reader follow-up](menu-search-reader.md).
