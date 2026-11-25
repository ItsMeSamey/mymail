# Settings simplification ledger

Removed controls and menus are listed below with their replacement behavior.
Mail capabilities, compatible backup keys and meaningful accessibility/privacy
choices remain.

## Removed or automatic

| Removed setting or entry | Current behavior |
| --- | --- |
| Get Help, Support Thunderbird, About; promotional/disclaimer UI | Removed from product settings; required licenses and provenance retained. |
| Import K-9/Thunderbird/Mozilla wording | Import settings / Export settings; compatible `.k9s` format and `k9settings` XML remain. |
| General settings landing submenu | Display and Interaction are direct main entries. Backup and accounts remain. |
| Message theme, fixed message theme and composer theme | Follow the effective application theme. |
| Animation choice | Follow Android system animation settings. Animations are retained. |
| Noncompact density choices | Always compact. |
| Volume-key navigation | Disabled. |
| Swipe-actions submenu | Left/right swipe choices appear directly in Interaction. |
| Global background-sync switch | Master policy stays on. Account polling, folder rules, network and Android scheduling constraints remain. |
| Release Debugging, secret-debug entry and debugging search results | Debug builds only. Imported/persisted settings cannot enable sensitive release logging. |
| Quiet time, start/end and suppression choices | Android DND and notification channels govern interruptions. |
| Lock-screen content selector | Names, content and photos are private; the public notification shows only the count. Android controls sensitive-content visibility. |
| Multi-message Delete toggle | Summary Delete stays on; existing confirmation and Wear constraints remain. |
| Notification contact-picture toggle | Pictures stay on in private notifications and are omitted from public/redacted notifications. |
| Empty global Notifications and Privacy sections | Removed after their controls moved or became automatic. |
| Show compose button | Compose stays available, preserving existing contextual selection, scrolling and accessibility behavior. |
| Change contact name color / Contact name color | Contact names use native theme text color; name/picture visibility remains configurable. |
| Duplicate account-root Notifications entry | Use Sync and notifications → Notification style; account notification controls remain. |

Fixed choices are enforced at runtime and in preference/import/export boundaries,
not just hidden in the UI. Existing stored and wire keys remain compatible.
The `FixedSettingsPolicy`, preference managers, import/export overlays and
notification builders enforce those defaults.

## Streamlined controls that remain

After-delete and mark-unread navigation choices use existing native dropdown
rows in `b41b3dbd`; values and callbacks are unchanged. They are not removed
settings. The shorter option labels and dropdown layout address crowding found
during actual visual review.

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

Fonts retains 11 accessibility choices; Folders retains seven mappings/policies.
The existing compact Confirm actions dialog remains.

## Validation boundary

Historical `08e6098` passed 48 selected unit-test bodies, including fixed-policy,
import/export, search and native-preference cases. At `dbf749c5`, seven selected
native-settings cases passed; the nine-case toolbar batch passed at `3705e1b8`.
These counts are not added together or relabeled as final-revision executions.

At `4a1cf067`, mailbox privacy, Display and Interaction captured successfully;
main Settings failed settling twice. Four affected static captures passed at
`4894cc1`, but Interaction was still visually crowded. The final `b41b3dbd`
capture passed, and root/council accepted its two full-width native dropdown rows.
Keys, values and callbacks remain unchanged.

The accepted final view is dark 360×504dp, font scale 0.9, en-AU, API 36. Inline
swipes and global Incognito keyboard are readable; Notification actions begins
below the fold. Popup selection, other fonts/locales, complete settings behavior,
live Google and animation coverage are not established by this static check.

All five final APK assemblies and full release lint passed. The exact signed
optimized debug passed its Java/nested-Bundle compatibility proof and was
installed with the same signer, UID and version without clearing data. All eight
QA packages were verified absent after the update.

The `f5225893` cleanup removed 275 obsolete adapter lines (11,614 source bytes)
without another setting removal. Earlier picker cleanup removed two source files,
handlers, 219 translated labels and two editor resources (35,604 source bytes).
`4894cc1` removed unused Google support copy and 101 translated strings
(15,896 source bytes). These counts are not APK savings.
See [the historical settings and Google increment](latest-increment.md#historical-google-and-settings-increment) for exact artifact boundaries.
