# Google and settings increment

Source `0c48b9bc` is committed and pushed; its five AndroidTest changes leave
production at `058929ec`. Compilation and the toolbar rerun are pending.
The prepared `058929ec` run was superseded before launch.
Version remains **0.1.0/code 4**. The latest completed artifacts are from
`54f10a7e`; the personal CM app still runs `08e6098`.

## Changes

- The native **Sign in with Google** button uses trusted Google discovery to
  launch existing browser authorization once, including hosted domains.
  Client IDs, profiles and callback URIs remain unchanged.
- Compose stays available, contact names follow native theme colors, and the
  duplicate account-root Notifications entry is removed. See the complete
  [settings-removal ledger](settings-simplification.md).
- Obsolete picker resources and UI adapters are removed. The `f5225893`
  adapter cleanup removed 275 lines (11,614 source bytes), without another
  visible setting removal or a backup-format change.
- Both mail and composer popup registration fixes passed their original
  assertions at `54f10a7e`, including all five menu-contract cases.
- `058929ec` corrects a remaining production search-focus problem and a
  Back-button test selector. The eight affected toolbar tests await rerun.

Play Services authorization requires a verified Google Android registration for
this app's package and signing certificate. It is not enabled. Browser OAuth is
available with or without Play Services; successful live Google completion is
still unverified. The button alone does not fix or explain the reported browser
return problem. See [Google sign-in](google-sign-in.md).

## Completed checks and remaining work

| Scope | Actual result |
| --- | --- |
| `54f10a7e` build | All five APK assemblies passed. Full release lint: zero errors, 4,088 warnings, two hints. |
| `54f10a7e` focused tests | 13 completed: 11 passed, two failed, none skipped. Normal exit 1 after 18m23s. Failures were search focus and the Back test selector; source corrections await rerun. |
| Earlier `dbf749c5` tests | 19 completed: 17 passed, two failed. All eight native-progress and seven native-settings cases passed. Its two popup failures were corrected and passed in the successor. |
| DBF MCP preview | One isolated private-display preview passed and produced a retained PNG. Root and independent council visually reviewed it. MCP QA was removed afterward. No real email was sent. |
| `54f10a7e` physical captures | Home and standalone light/dark native theme selectors passed; root and council reviewed their retained images. |
| Display capture | Failed because Android excludes the private display from UiAutomation; no PNG. This test-path failure does not establish an app defect. |
| Motion capture | Stopped on a known read-only fixture label before animation/capture; no PNG or motion pass. This does not establish an animation defect. |
| Pending | Eight toolbar tests and app FossVisualAndroidTest Kotlin compilation, then five APK assemblies/full lint if that first phase passes. |

The reviewed AndroidTest corrections validate retained windows only for named
private-display fixtures and allow only the known localized no-certificate
placeholder in the motion fixture. The new `google-signin-entry` fixture renders
the actual initial email-address screen with inert blank input. Existing
`oauth-google-signin` remains a distinct later OAuth renderer. These corrections
are committed but have no compilation or runtime result yet.

A main-settings preflight stopped before instrumentation because foreground-
window metadata was unavailable; it supplies no Settings result. Interaction,
the initial Google entry, settings appearance and forward motion remain
incomplete. The visual QA pair remains installed and was last observed stopped;
fresh device reconciliation is pending. MCP QA was removed.

## Artifacts and evidence

| Artifact | Signed bytes | State |
| --- | ---: | --- |
| `54f10a7e` optimized release | 7,627,183 | Signed candidate |
| `54f10a7e` optimized debug | 13,148,056 | Signed candidate |
| `08e6098` optimized debug | 13,160,344 | Installed personal app |

The newer candidates are not installed over the personal app. Its existing
data, certificate and version are preserved. Build/signing evidence:
`build/termux/evidence/rd-qualification-54f10a7/`.
Physical records: `build/termux/device-verification/`, including
`mcp-owned-dbf749c-actual/` and the fixture-named `54f10a7-actual-run.json`
receipts. Original failed attempts remain recorded.

Earlier 48-case and 193-case qualifications remain tied to their original
revisions; overlapping counts are not added. [APK_SIZE.md](APK_SIZE.md) separates
payload savings from archive/signing effects. These checks establish neither
full UI parity, live-provider success, all-bugs-fixed status nor performance gains.
