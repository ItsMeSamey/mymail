# Reverb UI direction for Email

The current user instruction replaces global pixel identity with a Reverb-style
reskin. Keep the home screen and email list familiar in structure, information
density and interaction. Modernize settings, setup, editors, prompts and the new
MCP controls using the actual SmallThingz native library. No Jetpack Compose.

## Source of truth

The exact library revision and verified source hashes are recorded in
`third_party/native-ui/source.json`. Use that manifest as the source of truth;
builds fetch its pinned source under
`$GRADLE_USER_HOME/caches/rc-kotlin-ui/<commit>/` in the connected cloud environment.
The library provides the retained Email component namespace, including cached
wrapping for long mail choices and sender identities.

Read these library files before adding a local control replica:

- `docs/appearance-controls.md`: retained settings, fields, selectors and permission rows.
- `README.md`: construction, binding, input, accessibility and lifecycle contracts.
- `SOURCE-appearance-controls.md`: Reverb source provenance at
  `88446459ac2ce5e43ad224eb27af18fa80208e98`.
- `src/main/kotlin/smallthingz/ui/components/NativeUiAppearance.kt`: actual appearance APIs.
- `src/main/adapters/kotlin/smallthingz/ui/email`: Email dropdown groups, composer fields,
  recipient rows and popup appearance. The app supplies content and actions.
- `src/main/adapters/kotlin/smallthingz/ui/mail`: the shared Mail section's Kotlin
  aliases and delegates for those controls; selection and persistence remain owned
  by the app.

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

Use one immutable `NativeUiAppearance.Default` for a window's content. Resolve
the scheme from the app's effective light/dark theme, not an independent message
or composer preference. Use the actual window's `Density(context)` and font
resolver. Typography roles, shapes, spacing, button recipes and system motion
come from the library rather than scattered numeric approximations.

Use `colors.pageControls` for general content, `colors.settingsControls` for
grouped settings, `colors.switchPalette` for toggles, and
`colors.buttonPalette` for actions. Use the appearance's backdrop and toolbar
recipes where the surface is being reskinned. Do not change home/list geometry
merely to make it match Reverb's unrelated home screen.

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

Use `appearance.groupSurfaces.settingsGroup.create(context)` for related rows
and `recipe.bind(group, colors)` for palette changes. Use actual
`NativeSettingsRow` and `NativeToggleRow`; their choice of surface, accessory,
wrapping and accessibility must remain consistent across settings screens.

For a short set of peer choices use
`appearance.settingsSelectors.createSegmentedControl`, stable typed IDs and
authoritative selection rebinding. Dropdowns use the library's retained
`EmailDropdownGroup` and its same-window anchored overlay directly from the
field. Do not place a dropdown inside a separate choice dialog. Scrolling and keyboard browsing stage a choice. Tapping the option, tapping
outside, pressing Back or using accessibility dismissal commits the staged
choice. Escape and lifecycle dismissal discard it. Closing an untouched
field preserves its value. Revalidate that
selection in its current owner and rebind the authoritative value. Retained
values that are no longer among the choices remain visible until the user
explicitly chooses a valid replacement. Localized labels are never persistence
keys. Keep multi-choice drafts and compound editors in their staged sheets.
Use the actual theme selector already integrated into Display.

Use `NativeLabeledTextField` for a retained Android editor with its supplied
floating label, supporting text and error semantics. Prefer
`appearance.joinedFields.createField/createGroup` for vertically related
fields. The owner keeps editor input type, text, selection, IME actions,
validation and drafts. `setError(null)` clears validation; palette changes do
not reconstruct the editor. `appearance.pairedFields` supports paired fields.

Compose consumes `EmailComposerFields` and the Email recipient presentation
components. Its retained Subject editor, Android recipient popup carrier and
typed sender choices remain bound to the existing mail owners. Shared UI code
does not read contacts, switch accounts, save drafts or send messages.

The separate `appearance.outlinedField` recipe is a no-label outline for a
custom editor. This does not mean that all Reverb fields lack floating labels.
Do not apply the staged old-Material floating-label/cutout replica: use the
library's actual labeled field and remove old-source-only geometry overrides.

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
