# Settings simplification ledger

This ledger records settings removed or made automatic, including the latest compose-button, contact-color and duplicate Notifications simplifications. Hidden controls are distinguished from removed capabilities.

## Latest simplifications

| Removed entry | Replacement behavior | Enforcement |
| --- | --- | --- |
| Display: Show compose button (`show_compose_button`) | Compose remains available on the message list. Existing contextual selection/scroll behavior and accessibility are preserved. | `FixedSettingsPolicy.normalize(DisplayInboxSettings)` and `DefaultDisplayInboxSettingsPreferenceManager` load/save/reload; import/export storage overlay sets `showComposeButtonOnMessageList=true`. |
| Display: Change contact name color and Contact name color (`messagelist_change_contact_name_color`, `messagelist_contact_name_color`) | Contact names use the surrounding native theme's text color. Contact names and pictures themselves remain configurable. | `FixedSettingsPolicy.normalize(DisplayMessageListSettings)` forces `isChangeContactNameColor=false`; existing MessageListPreferencesManager load/save/reload and import/export overlay set `changeRegisteredNameColor=false`. The old color value/wire key remains inert and compatible. |
| Account root: duplicate Notifications entry | Use Sync and notifications → Notification style. All account notification controls remain. | AccountSettingsFragment hides only the nested screen's root-list row when `preferenceScreen.key == main`; XML, `notifications` key, direct/restored destinations and back navigation are unchanged. |

The notification-style entry is added unconditionally by `SyncAndNotificationSettingsBuilder.build` for all account types/states. Its existing effect calls `AccountSettingsActivity.start(... startScreenKey = PREFERENCE_NOTIFICATION_STYLE)`. No route rewrite, new submenu, custom widget or label was introduced.

Runtime consumers checked: `LegacyMessageListFragment.initializeFloatingActionButton`, `MessageListActivityConfig`, `MessageListItemMapper`, `MessageHelper.toFriendly`, `NotificationContentCreator`, `MessageViewRecipientFormatter`, and `MessageDetailsParticipantFormatter`. These consume the normalized inbox/message-list preferences; fixed contact-color overrides no longer create ForegroundColorSpan while normal native text styling remains.

## Already removed or automatic from earlier requested work

| Previous setting/entry | Current behavior |
| --- | --- |
| Get Help, Support Thunderbird, About and upstream promotional/disclaimer UI | Removed from product settings; required license and provenance files retained. |
| Import K-9/Thunderbird/Mozilla settings wording | Neutral Import settings / Export settings; compatible `.k9s`, `k9settings` and file format remain. |
| General settings landing submenu | Display and Interaction are direct main-settings destinations; backup and accounts remain separate. |
| Message theme, fixed message theme, composer theme | The effective application theme is shared by reader and composer. |
| Animation choice | Follow Android system animation settings; animations remain supported. |
| Noncompact density choices | Compact density. |
| Volume-key navigation | Disabled. |
| Swipe-actions submenu | Left/right swipe controls are directly in Interaction. |
| Global background-sync master choice | Master policy on; per-account polling, folder rules, offline/network and Android scheduling constraints remain. |
| Release Debugging and secret-debug entry/search visibility | Debug builds only; imported or persisted release logging options cannot enable sensitive logging. |
| Quiet time, quiet start/end, suppress notifications during quiet time | No app quiet-period gate; Android DND/channel controls apply. |
| Lock-screen content selector | Full mail names/content/photos are PRIVATE; a fresh public representation contains only the count. Android controls sensitive-content visibility. |
| Multi-message Delete toggle | Summary Delete remains on; existing confirmation and Wear constraints remain. |
| Notification contact-picture toggle | Pictures are on in private notifications; public/redacted notifications omit them. |
| Empty Notifications and Privacy global sections | Removed after their retained controls moved or became automatic. |

Source enforcement: `core/preference/.../FixedSettingsPolicy.kt`; `legacy/core/.../preferences/GeneralSettingsWriter.kt` and `SettingsExporter.kt`; `legacy/core/.../notification/LockScreenNotificationCreator.kt`, `SummaryNotificationDataCreator.kt`; `legacy/common/.../notification/LegacyMailNotificationStrategy.kt`; `feature/notification/impl/.../AndroidSystemNotificationNotifier.kt`; `legacy/ui/legacy/.../general_settings.xml` and `GeneralSettingsRoots.kt`.

## Moved controls that still exist

- Client identity, Hide mail client, and Hide time zone are per mailbox.
- Incognito keyboard remains global, directly in Interaction.
- Notification actions remains in Interaction, opening its existing reorder/cutoff screen.
- Notification style remains under each account's Sync and notifications, as described above.

## Deliberately preserved

- Theme/language; all font and message-body size/accessibility choices; plain-text/HTML and fitting controls.
- Backup/import/export, account switching, account removal confirmation, identities/signatures, OAuth profiles and protocol/server/TLS controls.
- Send/delete confirmation, swipe choices, notification action ordering/cutoff, account notification eligibility and Android channels.
- Per-account synchronization/data limits, folder mappings, search, encryption/key/draft controls and meaningful privacy settings.
- Contact-name/picture visibility, threading, sender ordering and inbox/navigation preferences.

Further blanket flattening was rejected: Fonts contains11 accessibility controls, Folders contains7 mappings/policies, and notification/encryption groups contain multiple independent controls. Confirm actions is already one compact multiselect dialog, so replacing it with a long switch list would increase clutter. No giant single page was introduced.

## Validation boundary

The installed `08e6098` implementation passed 48 selected unit-test bodies,
including fixed-policy, import/export, search and native-preference cases.
At `dbf749c5`, all seven selected native-settings cases passed.
The later `54f10a7e` build produced all five APKs and passed full release lint;
its focused test batch was 11 passed/two failed. The `058929ec`
search-focus and Back-selector corrections await the eight-case rerun.

Actual standalone light/dark native theme-selector captures passed and were
visually reviewed. The Display screen capture failed because Android excludes private displays
from UiAutomation, before producing a PNG. The reviewed named-fixture retained-
window correction is committed in `0c48b9bc` but awaits compilation and runtime
checks. A separate main-settings preflight stopped before instrumentation;
it supplies no Settings result. Interaction remains pending.
These results do not establish complete settings rendering or behavior.

A bounded Display/Interaction audit found no further dead or duplicated visible
control. Interaction has seven rows without a nested preference screen; Fonts
retains 11 independent accessibility/typography choices. The `f5225893`
cleanup removed 275 obsolete adapter lines (11,614 source bytes), including
retired theme, animation, quiet-time and sync branches. It removed no additional
visible setting. Compatible stored/export keys, fixed-policy enforcement and
per-mailbox replacements remain.

The earlier picker cleanup removed two source files, handlers, 219 translated
labels and two editor resources (35,604 source/resource bytes). These source
counts are not APK savings. See [the latest increment](latest-increment.md)
for exact build, artifact and installation boundaries.
