# Shared native XML controls: council source review

Independent source review, 2026-11-23. Reviewed the staged adapters against SmallThingz Native UI pin `8e61fca8434598620ab77cf04e91ee0e4a5733f3` and the repository Reverb guidance. Production sources were read only. No build, test execution, device action, account access or visual comparison was performed.

## Exact reviewed artifacts

| Artifact | SHA-256 |
| --- | --- |
| Button source | `061ec257166359f834216b613ac410365b150aca62fecf1bd9b8bce037e6cf92` |
| Button tests | `4fa68596320f512c0d12b506206734d8b82202c8027c6bb66471ecf4d1a61ba6` |
| Button manifest | `0e94da47b3b8e066a19338814e4ed6122a905573d2ed2b80f90aa3255c3a0c6b` |
| Text source | `c0b0d5826361950fda34a889882865e77df1618ac439c8c74130c29a60a62559` |
| Text tests | `48e7b443332cd54b9b0908facc2505715d21a6639d8143282ba0bb7473b0c73c` |
| Text manifest | `d7fc78e4c416404123e028f2dd4766cc58cca18c540573eeb3bb027c48ef4f0d` |

Stages are under `build/native-ui-retirement/shared-adapters/buttons` and `text`. Source/test hashes were independently read and verified; staged files belong to UID 10533. All four production destinations were absent during the add-preimage check. Parent must recheck these guards when applying the coordinated batch.

## Button: source clear

`NativeXmlButton` subclasses the actual library `NativeMaterialButtonView`, not a Google Material widget or a replica. The native tonal recipe, renderer, typography, pointer/key admission, merged accessibility and lifecycle owners remain in control. The standalone XML surface uses the recipe's own 48dp minimum touch target as minimum height because this bounded XML bridge cannot add the library's external target wrapper. It retains ordinary View identity and consumer listeners, supports the documented current XML attribute subset and plain action labels, and mutates the leading drawable. Configuration rebinding retains the label/input owner; visibility or window interruption cancels admitted input. Temporary detach remains reusable and explicit close remains terminal.

A concrete accessibility defect was found and fixed before source clearance. Originally the external View listener handled pointer clicks while the native merged accessibility delegate invoked an empty private action. The final bridge clears only the native constructor-installed forwarding listener once, then binds the native action to guarded `performClick()`. Both paths now reach the same consumer listener; the one-time clear avoids recursion before a listener exists. The actual native host delegate and its enabled/attachment/terminal guards were read. The synthetic role child is not the action target.

Four focused staged tests cover XML/state/48dp behavior, retained listeners and temporary detach, actual host accessibility activation including replacement/rebind/closed states, and cancellation after admitted pointer/key input. They have not run.

## Text: source clear

`NativeXmlTextView` subclasses the actual library `NativeText`, whose TextView backing preserves rich CharSequences, spans, selection, links, layout and baselines. A disposable framework TextView parses supported XML attributes; the parsed view is released after construction. Retained size/typeface/letter spacing/font padding/line spacing or fixed line height redirect native refresh setters before framework measurement, preserving reader/header font overrides and recipient measurement behavior. Explicit programmatic state colors remain authoritative. Android textAppearance lineHeight is resolved with direct XML precedence.

Two concrete framework translation defects were fixed before clearance. Unconditionally assigning the parsed default textLocales marks the locale explicit and prevents later default-locale updates; the final bridge copies only an explicitly supplied locale. Raw inherited layout/text direction and alignment enums, plus the automatic-focus enum, are preserved instead of freezing resolved detached-view values. The old color fallback reconstructed a TextView with incorrect style priority and then let textAppearance override widget style colors. The final resolver preserves direct XML, explicit style, default style, theme and appearance precedence, resolving colors against the active theme while detecting attributes actually supplied by inherited styles.

Seven focused staged tests cover rich text/selection/baseline, retained caller typography and fixed height, normal/bold/monospace changes, pixel sizes/state colors, style-versus-appearance colors, default locale/direction/automatic focus and explicit locale preservation. They have not run.

## Scope and remaining gates

Both exact sources are clear for the documented existing XML consumers and coordinated dependency merge. This is not a general replacement guarantee for every TextView or Button XML attribute. XML-aware palette rebinding must use `bindNativePalette`; the inherited library `applyPalette` is final and does not preserve this adapter's XML color contract. The adapter owner checked reader/header/recipient consumers do not call that inherited method.

Compilation, the eleven focused tests, actual RTL/font-scale/theme rendering and device accessibility still require the coordinated build/validation owners. No pixel parity, performance or complete screen coverage is certified by this source review. No production files, Gradle files, shared library files or git history were changed by this reviewer.

## Follow-up: button window fixture

The coordinated `native-combined-debug-check` / `63a987` run subsequently executed four button tests: three passed and the first merged accessibility ACTION_CLICK assertion failed at line 133. The archived test XML was read independently. The native standalone accessibility snapshot requires a nonempty global visible rectangle through the actual window ancestors; the previous fixture laid out only its content FrameLayout.

Source review clears the test-only follow-up under `build/native-ui-retirement/shared-adapters/button-window-fixture`: manifest `b53a157c0ab5fef92340d85d1011f47d1a15632fdf15c4f9cd25238e73fb56ab`, test `93ecfbe5e4b9b2bee5150eb5af5c7369fd7d2a3265c0576070ca833c0766c547`. The live test preimage `4fa68596320f512c0d12b506206734d8b82202c8027c6bb66471ecf4d1a61ba6` and unchanged production source `061ec257166359f834216b613ac410365b150aca62fecf1bd9b8bce037e6cf92` matched during review. The fixture now measures/layouts the real DecorView and asserts window visibility, nonempty global bounds and native node presence before interaction. All four tests and actual host accessibility/callback/rebind/disabled/closed assertions remain. The geometry explanation is an inference until the coordinated rerun; no runtime success is claimed for this follow-up.

## Follow-up: Typeface host fixture

The same coordinated run executed seven text tests, all failing at NativeTextStyle weight validation before their assertions. The failure XML and cached Robolectric 4.17 ShadowLegacyTypeface bytecode were read. The legacy shadow lacks a weight accessor, routes weighted creation through style bits and creates a fresh Typeface/native ID per factory call. Its base ShadowTypeface supplies no weight or bold/italic implementation.

Source review clears the class-scoped test-only follow-up under `build/native-ui-retirement/shared-adapters/text-typeface-fixture`: manifest `610f0bed7b6d3ed7b4237e24b9dfcd491b0cadc34ddfd39976bfb9d528b4e68c`, test `55f30e84c678d0cd88b647ae8ea445306368766b25c2eafac60204f2d3571ff6`, against verified test preimage `48e7b443332cd54b9b0908facc2505715d21a6639d8143282ba0bb7473b0c73c`. Production validation remains unchanged. The fixture derives ordinary 400/700 weights from existing shadow style and retains exact positive weights per weighted-factory result. Review caught another modeling mismatch: API28 bold/italic accessors read native fields rather than the shadow's style accessor. The final fixture explicitly derives those flags from shadow style as well.

The seven assertions remain and an eighth case checks exact 550 italic weight, separate 450 normal identity and ordinary 400/700 behavior across native refresh. This is a bounded host model for current system fonts and positive weighted factories, not an arbitrary custom zero-weight guarantee or real font-rendering evidence. Compilation and rerun remain pending; no test pass is claimed for the follow-up.

## Follow-up: shared test fixture coverage

Source review clears `build/native-ui-retirement/shared-adapters/shared-typeface-fixture/manifest.json` SHA-256 `4be5c4b26b373554f1d1a1f3b0f7c9fa6f106fbf4b25cca8613fa1fe5c57df0d`. All four staged hashes and live preimages matched, including the already-applied text fixture preimage `55f30e84c678d0cd88b647ae8ea445306368766b25c2eafac60204f2d3571ff6`. The extracted model body was independently checked as an exact dedented copy. Its new shared source hash is `1261ae909e06198b8ea8712e5c287f84d45d00bdda3a0ac60df468b30d587e1e`.

The existing core/android/testing module already supplies Robolectric and both consumers already depend on it for tests. The original eight text tests import the shared model, while RecipientTokenLayoutTest and MessageComposeIncompleteDraftTest add only imports and class-scoped shadow configuration. Their test bodies and SDK choices remain unchanged. The two positive construction paths were checked: direct recipient_token_item inflation and full composer setup reaching message_compose_recipients, both containing NativeXmlTextView nodes.

No global configuration, shared base class, production source or dependency graph changes are included. The sibling coverage audit `bf8be5d5d8bc665009d796ecfd9bdc24997776f6a2f096a367b2f22a405cd8a9` records the owner's fifteen-selector scan; this reviewer independently confirms the two affected paths and bounded changed classes, not exhaustive absence across the other thirteen. Compilation and coordinated test execution remain pending.
