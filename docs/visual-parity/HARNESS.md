> Current verified result: native settings root and home captures passed and were reviewed. Actual Display leaf then crashed in production ReverbPreferenceCategory binding before capture; the settings owner is investigating, and Interaction remains held. Original-source comparison and broader UI/accessibility coverage remain pending. No inset defect or blanket parity is claimed.

This document records the historical visual capture harness. The [QA worktree guide](../../tools/qa/README.md) gives its exact source revision and the setup for current native instrumentation.

# Visual verification and isolated capture plan

The latest user direction is a Reverb reskin across the app, with home and the email list remaining familiar. This replaces the earlier blanket original-screen pixel-identity target. No accepted screenshots or rendered design pass exists; the capture harness is source-prepared and has not been compiled or run.

## Acceptance and priority

1. Prioritize the actual home and email-list experience against the same upstream source. Review recognizable hierarchy, information density, sender/subject/preview ordering, account/folder navigation and action placement. Pixel differences are diagnostic; zero differing pixels is not the acceptance rule.
2. Review settings, setup/server/OAuth UI, reader/composer, import/export, notifications and prompts against the current Reverb/native design. Old upstream images remain content/behavior evidence, not layout goldens.
3. Check state, lifecycle and accessibility separately from screenshots: retained drafts/selection during palette changes, typed choices, validation, password visibility, busy/disabled states, keyboard/insets, RTL, long labels, font scaling and minimum input targets.

Use [the shared Reverb mapping](../REVERB_UI.md). The authoritative library pin is recorded in `third_party/native-ui/source.json` and fetched on RD under `$GRADLE_USER_HOME/caches/rc-kotlin-ui/<pin>/`. The inspected guidance checkout remains `build/termux/gradle-home/caches/rc-kotlin-ui/8e61fca8434598620ab77cf04e91ee0e4a5733f3/`; its guidance is unchanged by the canonical ripple accessor. Read `docs/appearance-controls.md`, `README.md` and `SOURCE-appearance-controls.md`; the latter records Reverb source snapshot `88446459ac2ce5e43ad224eb27af18fa80208e98`. The local Reverb guide is `../reverb-reference/docs/native-ui.md` at inspected checkout `a161b50b087ee0412d1eb310fb526bbb2f6153fd`. These are design/component references, not instructions to copy Reverb's unrelated product screens.

Review actual NativeUiAppearance.Default recipes and semantic palette/typography roles. Use grouped settings surfaces, real NativeLabeledTextField/joined fields, stable typed selectors and native sheets. Palette-only changes retain controls and drafts; density/font changes preserve owner state. Use actual window metrics, accessible targets and localized descriptions. Requested settings restrictions and licensing/backup compatibility still apply.

Earlier server centered-dialog/anchored-menu and caption/floating-label observations remain historical source facts. Matching old Material geometry is no longer their goal. Judge current fields/menus against the pinned native recipes and correct behavior.

## Current personal install: do not instrument

The parent verified a debug APK installation and startup, and the user confirmed manual Google sign-in testing. Browser-return behavior is under active repair. `app.smallthings.email.debug` is therefore a personal, in-use installation; its account count is unknown and has not been inspected by this workstream.

Do not launch this harness against it, even if a zero-account check would pass. Do not retry live authentication, inspect mail/accounts, take foreground screenshots, clear data, uninstall, force-stop or alter its settings. The existing test adapters still hardcode this package: documentation does not make them safe to run against the personal install. This restriction concerns visual-fixture automation; separate user-authorized build/install work remains with the parent.

Before future instrumentation, centrally prepare a distinct visual application ID/test package with a separate UID/data sandbox, or a dedicated emulator. Update exact-package guards for that isolated build; keep the synchronous zero-account checks and fresh-install provenance requirements. Verify the merged manifest: visual-only builds must not intercept the personal app's live OAuth/browser callbacks or share provider authorities. Synthetic OAuth fixtures retain inert callbacks. No isolated package, source/graph change, installation or device action is performed by this plan.

Application initialization happens before test guards, so a zero-account assertion alone cannot establish safe installation provenance. Both isolated fork and reference must be verified independently. Never repurpose an existing installation.

## Source and fixture inventory

The unchanged upstream base is `2d881297d9005af4d8035d382f078d07aaa0e079` at `build/reference-visual/repo`. The durable `reference-android-test-sources.patch` preserves its fifteen test files; the fork has seventeen. Do not change reference production UI to manufacture matching images.

`fixtures.json` retains all 36 source-prepared cases. Existing message-list and new/unread/read-row fixtures support the upstream familiarity review. **Home has no complete fixture yet**: welcome/onboarding is not home. Add a real synthetic primary-home/navigation adapter first, and confirm the list adapter follows the active production path.

Other cases retain useful settings, server, OAuth, notification, import/export, theme-selector and reader states for the Reverb review. The original theme dialog is historical-only. Revalidate adapters against the active production renderer after each reskin; retained class names or an obsolete renderer are not proof of production coverage.

Existing runners and scopes:

| Runner | Scope | Coverage |
| --- | --- | --- |
| WindowCaptureTest | empty-debug-install | Welcome/setup/settings/import/export navigation and synthetic import results |
| SyntheticWindowCaptureTest | synthetic-renderer | Actual forms, OAuth, list/rows, attachment/reply, notification and export renderers |
| NativeThemeSelectorCaptureTest | synthetic-native-theme | Real native application-theme preference in local light/dark hosts |
| ServerSelectorCaptureTest | synthetic-server-selector | Five actual protocol/security/authentication selectors; API 34+ |
| ReaderContentCaptureTest | synthetic-reader-content | Actual header/body for plain/HTML mail, excluding outer navigation |

These are static capture adapters, not passed behavioral tests. Renderer callbacks/VMs are inert; account and MIME values remain in memory. Import binds actual fragment rows without workflow events. Scoped DI substitutions must restore originals on construction failure and close. Reader WebView access is restricted before loading, with only synthetic resource-free content; its visual-state callback establishes readiness. Static theme/reader captures block window input. Contact photos/names are disabled equivalently in the reader-content scenario.

## Exact-window safeguards remain unchanged

Retain an actual Activity/Dialog Window. API 34+ uses UiAutomation.takeScreenshot(window); API 26–33 uses PixelCopy(window). Server popup roots use public API 34 PixelCopy.Request.Builder.ofWindow(View) with a window-local decor source rectangle to exclude the outer surface insets. The platform applies the inset translation; there is no post-capture crop, resize or hidden API. Current-process WindowInspector roots must belong to the retained fixture owner. Reference Compose-dialog discovery requires API 29+.

There is no full-display fallback. Preserve accessibility services. Before, between and after two identical frames 150 ms apart, verify the expected isolated package, zero accounts, resumed owner, attached/shown/focused decor, stable token/size/position, and matching density/font/locale/timezone/night/effective app theme. Editable fields must be blank or exactly whitelisted synthetic values. Disable autofill and hide the keyboard locally; never modify global display/theme/accessibility settings.

The two identical frames are a within-capture stability guard, separate from cross-app visual acceptance. Do not weaken it to accommodate a redesign. Popup pixels do not establish the appearance of other windows or screen dimming.

Captures are initially written under the isolated target's private files/visual-captures directory. Immediately retain each known synthetic PNG/JSON pair outside app-private storage as described below. Record source/build identity, PNG/APK hashes, fixture scope and actual window configuration; status remains captured-unreviewed until visual review. Export only those verified synthetic files through CM. No full-display/private screenshot or base64 log is required. Retain the historical rejected screenshot record, but not its deleted image.

## QA app lifecycle and cleanup

- Use the smallest isolated package set required by the test. Reuse verified fixtures within a session while preserving any distinct security identities the test needs.
- Immediately copy known synthetic PNG/JSON pairs to UID10533-owned evidence under `build/termux/evidence/`, outside app-private storage. Verify both copies against the capture receipt's SHA-256 and byte count before cleanup.
- After evidence retention, uninstall only the exact owned QA packages whose package, UID, known APK hash and applicable fixture/isolation checks match the recorded installation. Do not use wildcard removal. Record each removed or already-absent package and the uninstall result.
- Never instrument, clear or uninstall the personal `app.smallthings.email.debug` app. Verify its package identity remains unchanged without reading accounts or mail.
- A later fresh QA installation needs fresh UID/provenance guards. Do not reuse deleted app journals, grants or stale installation assumptions.

Cleanup completed on 2026-11-23: `app.smallthings.email.visual` (UID10624) was removed successfully after retaining three reviewed PNGs and their three JSON files under `build/termux/evidence/retained-visual-captures/`. Already absent: `app.smallthings.email.visual.tests`, `app.smallthings.email.sqlite.tests`, `app.smallthings.email.mcp.tests`, `app.smallthings.email.mcp.broker`, `app.smallthings.email.mcp.broker.other`, `net.thunderbird.android.visual` and `net.thunderbird.android.visual.tests`. The personal app's UID10605 and APK identity were unchanged.

Receipt: `build/termux/device-verification/qa-cleanup-visual-20261123.json`; SHA-256 `acc85327f51ce309ce72086fc92d2c17743880f927dba5bcbef20ffccf11f0c1`. This records cleanup and evidence retention, not additional visual approval.

## Deferred execution

The existing host/dependency patches remain staged by this workstream. Their current package mapping is unsuitable for the personal install; isolated-variant wiring must be reviewed before application. Reference debug declares telemetry.noop in source; verify the selected runtime graph before launch. No Compose dependency is introduced into the fork; original Compose remains only in the upstream reference.

After the central app/callback/build checkpoints and isolated-package review, compile the corresponding target and AndroidTest APKs, inspect manifests, then coordinate exclusive foreground testing. Do not run the old example command against app.smallthings.email.debug. No live Google authentication is part of synthetic visual testing.

Use the isolated matrix in fixtures.json: matching light/dark state, font scales, locale/RTL, viewport and API combinations. Device configuration recorded at 2026-11-22T18:52:52Z is historical; its package-absence observations became stale when manual testing began. Recheck future isolated targets without accessing personal data.

For home/list, preserve reference PNGs and use overlays/difference counts to review familiarity and intended changes. For other screens, establish reviewed Reverb/native baselines and evaluate state/interaction/accessibility. Neither source preparation nor stable screenshots establish complete functionality, security, performance or visual acceptance.
