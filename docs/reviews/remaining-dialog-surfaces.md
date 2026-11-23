# Remaining app-owned dialog surfaces

Status: final bounded source recheck completed after reader15, vibration3 and account crypto3 applied. 0 old-builder constructors remain in this scan scope. Compilation and isolated device checks remain pending; this is not runtime or complete visual signoff.

## Final account-closure recheck

Recorded 2026-11-22T22:46:04.644828+00:00. Account crypto3 apply was confirmed settled (UID 10533, exit 0, guarded patch/helper/fragment hashes and scoped diffcheck) before this scan. The same included-production constructor scan found **0 remaining matches** after all 13 previously identified construction sites were ported.

The machine-readable final result is build/reports/remaining-dialog-surfaces-final.json. This bounded result covers MaterialAlertDialogBuilder, AlertDialog.Builder and platform ProgressDialog construction only. It does not certify every external/resource-inflated surface or replace compilation, lifecycle, accessibility and isolated visual verification. No production source/graph changes or build hold were introduced by this scan.

## Earlier partial post-apply source recheck

Recorded 2026-11-22T22:36:12.862796+00:00. Reader15 and vibration3 were settled before the scan; account crypto3 was still staged at the observed source boundary. The scan was not held for later account review, and documentation did not hold the build.

Remaining construction sites:

- legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/ui/settings/account/AutocryptPreferEncryptDialogFragment.kt:33 — return MaterialAlertDialogBuilder(requireContext())
- legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/ui/settings/account/OpenPgpAppSelectDialog.java:175 — MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(getActivity());
- legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/ui/settings/account/OpenPgpAppSelectDialog.java:243 — MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireActivity());

No MaterialAlertDialogBuilder, AlertDialog.Builder or platform ProgressDialog constructor remains in the other ten previously inventoried reader/composer/progress/vibration sites. ProgressDialogFragment's retained name is an existing lifecycle API, not proof of a platform ProgressDialog renderer.

Machine-readable source evidence: build/reports/remaining-dialog-surfaces-final.json. Search scope is included production modules, excluding build/staging/reference/test/debug/preview/visual trees. This does not certify all external/resource-inflated surfaces, appearance or lifecycle behavior. Recheck the three account sites after their own apply receipt.

## Original 13-site inventory

## Original scan scope

The scan inspected Kotlin/Java under production source sets of modules included by settings.gradle.kts. It excluded build outputs, staging/reference trees, test, debug and preview source sets. Search targets were MaterialAlertDialogBuilder, AlertDialog.Builder and ProgressDialog. Imports, callback names and helper declarations were distinguished from actual construction sites.

All 13 construction sites below are app-owned prompts. None is a platform permission/file-picker dialog or an intentional home/email-list familiarity exception. This is a bounded renderer inventory, not a claim that every third-party or resource-inflated surface has been audited.

All paths below are relative to legacy/ui/legacy/src/main/java/app/smallthings/email/legacy/. Line numbers identify the scanned pre-final-renderer snapshot and may shift after integration.

| Owner | File and line | Existing purpose |
| --- | --- | --- |
| Reader/composer | activity/MessageCompose.java:1495 | Save or discard draft |
| Reader/composer | activity/MessageCompose.java:1528 | Confirm discard on Back |
| Reader/composer | activity/MessageCompose.java:1551 | Choose sending identity |
| Reader/composer | activity/MessageCompose.java:1564 | Confirm explicit discard |
| Reader/composer | activity/compose/PgpEnabledErrorDialog.java:42 | Encryption-enabled error guidance |
| Reader/composer | activity/compose/PgpEncryptDescriptionDialog.java:37 | Encryption description |
| Reader/composer | activity/compose/PgpInlineDialog.java:41 | Inline OpenPGP choice |
| Reader/composer | activity/compose/PgpSignOnlyDialog.java:41 | Signing-only choice |
| Reader/composer | fragment/ProgressDialogFragment.kt:21 | Composer encryption/attachment progress |
| Account edit | ui/settings/account/AutocryptPreferEncryptDialogFragment.kt:33 | Autocrypt encryption preference |
| Account edit | ui/settings/account/OpenPgpAppSelectDialog.java:175 | OpenPGP provider picker |
| Account edit | ui/settings/account/OpenPgpAppSelectDialog.java:243 | OpenKeychain information |
| Settings | ui/settings/account/VibrationDialogFragment.kt:55 | Account notification vibration choice |

ProgressDialogFragment is active: MessageCompose.java:1046 constructs encryption progress and :2244 constructs attachment-wait progress. Its CancelListener and AttachmentPresenter callback names are callers/behavior, not additional rendering sites.

## Ownership and verification boundary

Reader/composer owns four managed prompts, four OpenPGP prompts and one progress renderer. Account edit owns the Autocrypt prompt and two OpenPGP provider/info prompts. Settings owns vibration. Preserve existing callbacks, choices, cancellation and state restoration while replacing presentation.

Re-run this exact included-production source scan after all owner applies. Absence of these constructors alone does not prove appearance, lifecycle or accessibility correctness; the central build and isolated visual verification remain required.
