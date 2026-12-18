# Reverb UI direction for Email

The current user instruction replaces global pixel identity with a Reverb-style
reskin. Keep the home screen and email list familiar in structure, information
density and interaction. Modernize settings, setup, editors, prompts and the new
MCP controls using the actual SmallThingz native library. No Jetpack Compose.

## Source of truth

Mail pins the engine in [engine.json](../native/android-runtime/engine.json) and the component SDK in [source.json](../native/android-runtime/source.json). Mail records binding, notice, producer input and binary checksums in [artifacts.json](../native/android-runtime/artifacts.json). The normal Gradle generators resolve these inputs. [Portable runtime](../native/android-runtime/README.md)

Local reference sources inspected read-only:

- `../reverb-reference/docs/native-ui.md`: native owners, immutable environment,
  palette rebinding and preservation of drafts/gestures.
- `../reverb-reference/AGENTS.md`, UI invariants: Reverb sheets for editors,
  confirmations, errors and permission prompts; stable typed choice identity.
- `../control/app/src/main/java/dev/aicore/app/phone/PhoneStyle.kt`: direct production
  use of `NativeUiAppearance.Default`, grouped settings, fields and selectors.

These are design and integration references. Do not copy Reverb's recording,
storage, branding or product-specific controls into Email. No dedicated Reverb
skill was present in the inspected CM skill catalog.

## Shared visual contract

Use the app window’s effective light or dark theme, density and font scale. Use the registered SDK’s palette, typography, backdrop, button and motion contracts. Preserve the home and list geometry.

Toolbar search retains the original flat inline query layout, readable text,
and integrated search and clear controls. Expansion must notify the owning
screen so search results, keyboard focus and Back follow the same state.
Action menus use consistent semantic icons and ordinary ink for non-destructive
commands; destructive ink is reserved for deletion, emptying and expunging.

Retain views for the logical owner's lifetime. Rebind current values, callbacks,
enabled state and palette on the same controls. Palette-only changes must not
replace a sheet, clear text, restart a gesture or reset selection. Refresh
typography/density using supported bindings; if a component must be recreated,
preserve its owner-held draft and selection. Close controls and release listeners
when their logical owner retires.

## Settings and forms

Account settings starts with a centered avatar, a color action on the left,
a bare edit action on the right and avatar-type choices underneath. Editors
keep a draft until Save; cancellation must preserve the existing image/profile.
Use the same outer gutter for custom settings content and grouped rows.
Native sheets already own their content insets; do not double those insets.
Keep Sending mail with the mail controls and Encryption inside Privacy.
Account removal belongs in the root toolbar with its confirmation retained.

Use grouped settings rows, labeled editors and toggles from the shared SDK. Keep wrapping, surfaces, accessories and accessibility consistent across settings screens.

Use stable typed identifiers for choices and rebind the committed value. Longer option lists use a same-window anchored dropdown. Scrolling and keyboard browsing stage a choice. Tapping the option, tapping
outside, pressing Back or using accessibility dismissal commits the staged
choice. Escape and lifecycle dismissal discard it. Closing an untouched
field preserves its value. Revalidate that
selection in its current owner and rebind the authoritative value. Retained
values that are no longer among the choices remain visible until the user
explicitly chooses a valid replacement. Localized labels are never persistence
keys. Keep multi-choice drafts and compound editors in their staged sheets.
Use the actual theme selector already integrated into Display.

Use the SDK’s MailFormEditor and MailFormGroup for labeled editors, supporting text, validation and vertically grouped fields. The app owns the input type, selection, IME actions, validation and draft. Palette changes preserve the current editor.

The composer retains its Subject editor, recipient popup and typed sender choices. App owners handle contacts, account selection, draft persistence and message sending.

Preserve behavioral corrections independently of this reskin: inline password
authentication warnings, validation precedence, required-field meaning,
password visibility and localized action descriptions, secure-window behavior,
input normalization, autofill, focus and in-progress selection.

Use concise labels. Avoid explanation banners, duplicated headings and technical
implementation details. Preserve the requested settings restrictions: one app
theme, system animations, compact density, no volume-key navigation, inline
swipe actions, background syncing fixed on, and debug controls only in debug
builds. Keep accounts and compatible Backup/Import/Export; do not restore Help,
Support, About, telemetry or promotional branding.

## Prompts and MCP

Use library modal/sheet recipes for editors, confirmations, errors and permission
prompts instead of stock alert dialogs. A modal owns its real window, input,
dismissal and cleanup lifetime. Use proper 48dp input targets around compact
visuals, including icon-only controls; preserve keyboard, RTL and accessibility.

MCP connection controls should use the same grouped rows, typed selectors and
native sheets. Permission labels should describe the operation clearly, such as
Read, Drafts, Send or Delete. The server owns authoritative grants and approval
admission; UI selection alone must never authorize an operation. Preserve
current connection selection and unsaved edits during palette or list updates.

## Review and verification

Home/list comparisons retain their familiar reference layout and behavior.
Other old-reference captures are useful for content and behavior, but are no
longer exact pixel goldens for the redesigned UI. Review those surfaces against
this actual native appearance, app theme consistency and concise presentation.

Source review is not a rendered or runtime pass. Verify actual windows at the
unchanged device density/font scale, long localized text, RTL, large fonts,
keyboard/insets, palette changes with open drafts and control retirement.
Do not weaken fixture isolation or use personal mail/sign-in data to create
visual evidence.
