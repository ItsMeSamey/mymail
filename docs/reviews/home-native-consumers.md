# Home native consumer council review

## Final home28 integration follow-up

The bounded final stage build/native-ui-retirement/home-final/manifest.json, SHA-256 5e9a78d2c2dea72b16f3c7657e368dd670b302583f80f13f8c4ad7c38d391326, was compared against reviewed home27. All 28 live preimages and final afterimages matched. The integration-delta patch identity supplied by the owner is 6b62e4e4bfc3916b999c64ba5e8e026a5bb5b0a5c491e285e65cc6103a781572.

New classic Fragment changes are bounded to NativeSearchView types/listener, an open modifier for the saved-state alias, removal of three obsolete constructor arguments and their unused ContactPicture import, and NativeMessageViewHolder for focused-row keyboard lookup. Reviewed footer2 and FAB focus cancellation are included unchanged. MessageListSwipeCallback is deliberately excluded; its combined obsolete/native closure is an explicit prerequisite.

The final native search menu XML declares the same class cast by the Fragment. Its maxWidth, queryHint, query, isIconified, setQuery and OnQueryTextListener APIs match the retained caller. Submit still requests the same search then collapses it; initial/saved query and iconified state keys are unchanged. Full search/menu lifecycle acceptance remains with navigation council.

The staged native-only MessageListAdapter constructor (85b5e9b142c38d94d42d614e0d844d3abb6342065f55aae92d6b4695814fb547) has exactly the remaining named arguments and creates NativeMessageViewHolder. That holder assigns uniqueId from the bound item, and getItemById uses the same ID map, so the focused-row cast now matches the actual row. The saved-name alias (0f4fe39faa561a133872f2c8c7d1e13089312f4c5d043e7ddee6ba9286121a28) is @Keep, has a public no-argument constructor and extends the now-open classic Fragment. Restoration behavior tests belong to the separate navigation/obsolete lane.

The final NativeMailToolbar source a7ea15630b23ab15d31e1fb2ee7b97d3557b878aabfe672102f2b4726f71c18b was compared with the earlier b6b71700… source. Account heading adoption, same-instance retention and normal-row width/height measurement are unchanged; expansion/search fixes are outside this limited heading verdict.

No new blocker was found in this bounded home delta. **Integration remains held on prerequisites:** the native-row-retirement owner explicitly reported DO_NOT_APPLY while mapper/renderer/font/accessibility fixes, tests and navigation review remain pending. This review checks only its constructor/holder contract and does not clear native-row parity or the combined SwipeCallback. Full toolbar/graph acceptance and integrated compilation/device checks also remain required.

Source-only review of build/native-ui-retirement/home/manifest.json SHA-256 f13ca1865f9d17f237d73a882faefc344a596a5d9d9b4b41d13ae2817b4fa0c1. All 27 live preimages and staged afterimage hashes matched. No production source, build, device, account, or mail action was performed.

## Corrected finding

The first reviewed stage changed message_list_empty_message and message_list_empty_hint to NativeXmlTextView while LegacyMessageListFragment still cast both to MaterialTextView. This would fail when the empty state was rendered. The corrected Fragment afterimage 03aa0d97fcb4cd1867f3d72df838789ca64b28b422a22c18de613dbd361a7148 was reread: both empty labels and the paired error-banner label now use android.widget.TextView. The new message_list_error.xml substitution is consistent with the classic Fragment.

## Reviewed consumer behavior

NativeMailAppBar is a fixed vertical host using the actual pinned NativeToolbarBackground API. The affected outer layouts place content explicitly below this host. BaseActivity retains its system/cutout/IME padding logic and support-toolbar setup, widening only the app-bar host type to ViewGroup. Classic message-list and split-list measurement relationships remain unchanged. The obsolete NativeComposerAppBar has one XML replacement and is deleted.

NativeComposeButton retains the 56dp action and existing compose callback. Its native leaf owns pointer/keyboard/button accessibility; the wrapper is excluded as an accessibility node. Enabled state, description, typography, palette, z-order and configuration rebinding are retained. Logical owner destruction closes the native control; temporary detach and stop cancel input. The native icon/tint, bind, cancelInput and close APIs were read from the pinned library.

HideFabOnScrollBehavior still uses the retained CoordinatorLayout, hides on consumed downward scroll and reveals on upward scroll. It uses Android animation enablement and short animation timing. NativeNoticeHost remains a direct Coordinator child with BOTTOM insetEdge; the inspected notice contract permits one current host per parent. The compose behavior accounts for that host height and margin when hidden. This is source reasoning, not gesture or overlap verification on device.

Both previously empty notification callback paths now reach the existing onNotificationActionClick handler: native global banner actions and transient notice actions. That handler retains incoming/outgoing settings and notification-centre navigation. Notification filtering remains unchanged.

Classic swipe changes only substitute native color/text types and XML text tags. Thresholds, action selection, message operations, icon geometry and callback logic are unchanged. NativeColorRoles semantics are a separate prerequisite review.

## Additional cancellation supplement

The pinned NativeMaterialButtonView activation guard does not check window focus, and the wrapper previously cancelled at stop/detach/visibility boundaries only. A dialog may change focus before Activity stop. The separate fab-window-cancellation.patch adds guarded cancellation on lost window focus and non-visible window state. The exact two-override delta was read; no stale click was reproduced.

Patch SHA-256: bf7886065273bb2ae3d5e20b64c1ee6e4c42f5fd73af979e9978bd9c414f454f.
FAB before: 9b97c30b0de53537b22ff958014eebfac10e53c0eb4cb2bdee377e583e1611de.
Expected patched after: e635b8f926b26efe459c01fa63d7a3c7fe8bd488286bc694820ad54805156e6a.
The supplement is separate from the frozen main manifest and needs its own guarded application.

## Live footer supplement

The two-file build/native-ui-retirement/home-footer/manifest.json (edae1ee83591395de874dc6b44b7ce108a7de6965025c152b6de7a7521efdbdd) was reviewed separately. FooterViewHolder changes only its imported/declared text type; message_list_item_footer.xml changes the matching tag. Dimensions, ID, text assignment and whole-row load-more callback remain unchanged. Both before/after hashes were verified. This supplement remains dependent on the shared text adapter.

## Conditional verdict and integration holds

No remaining concrete classic-home consumer blocker was identified in the frozen slice after the cast correction. This is not standalone apply or release approval.

- Shared NativeNotice, NativeXmlTextView, NativeColorRoles, NativeMailToolbar and required graph edges must be accepted and integrated. NativeXmlTextView now has core-controls source clearance at c0b0d5826361950fda34a889882865e77df1618ac439c8c74130c29a60a62559; the reader/recipient consumer-fit record documents the exact follow-up. This does not remove the other shared integration gates.
- The account settings XML supplies a tagged match-parent AccountSelectionSpinner heading. Consumer fit was checked against NativeMailToolbar source b6b717006f50a2bf1491ff12b3c80bf710edbcaba08b409f5475ce558c1f1478 in build/reverb-ui-stage/native-mail-toolbar: onFinishInflate adopts the tagged child once; setHeadingView is a same-instance no-op, reparents into the weighted heading host and does not close caller-owned content; normal-row measurement grants the heading remaining width after navigation/actions and retains wrap-content height. No heading-contract blocker was found. Full toolbar menu/search/lifecycle acceptance remains separate, and no rendered header measurement was performed.
- Root-authorized retirement of the alternate experimental MessageListFragment must accompany the shared error-layout change: that excluded class still has a MaterialTextView cast for the same error ID. Do not treat the disabled branch as verified or expand it as new UI.
- The unchanged inner bodies of crypto_key_transfer.xml and edit_identity.xml still contain Material views owned by other lanes. This record does not certify complete Material retirement.
- Existing notice semantics and new text/color algorithms have separate source reviewers; this record checks their home integration assumptions only.

The reviewed layouts and callbacks require integrated compilation, large-font/RTL and accessibility checks, scroll/notice/FAB interaction, configuration changes, account-heading layout, and familiar classic home/list visual verification. None was executed here, and no pixel parity or performance result is claimed.


## Bounded placeholder and editor-metadata followups

Source-clear for `build/native-ui-retirement/home-placeholder/manifest.json` SHA `3e49e69702f0c596e09e767d0331b8b178ef3a075444ea6f808479e1b1d2b38d`: independently verified live preimage and staged afterimage `1b76396f6f5647fc526a6f858668573b4f6ae1761fe13d0320df6c28540c566c`. The entire diff is the MaterialTextView tag replaced by accepted NativeXmlTextView; every attribute, geometry, localization key and theme reference remains exact. Actual PlaceholderFragment only inflates the layout as View and has no incompatible text cast.

Source-clear for `build/native-ui-retirement/home-final-v2/manifest.json` SHA `0c8e42a0ce82a485cc9a469333de9b04a0bd3ea089c88fd9489836986a5bb878`. All 28 live preimages and staged afterimages verified. Compared every entry against the previously reviewed home-final manifest: the only different afterimage is message_list_fragment.xml (`6c580ac51b7aa6df5f04e7a5180d8a6c6b07ef5e657d02fa8f8bb4c8f8e698e2`), and its entire delta removes tools:listitem referencing the retiring row layout. This is editor-only metadata; runtime list geometry and callbacks remain unchanged.

These narrow followups retain all earlier shared dependency, native-row parity, compile, runtime and visual gates. No production edit, build or device action was performed by this review.

Account-heading contract is also pinned to final NativeMailToolbar revision `489ac61c4affc0d96719fb52f2cf043a8c230a3a162580f4d51b539658e153f7`. Independently read the exact diff from the original reviewed toolbar: setHeadingView, tagged XML adoption, heading ownership, normal-heading measurement and normal layout remain unchanged. New changes concern expanded-search ownership, callbacks and geometry; their full acceptance belongs to council_navigation, not this bounded heading review.

## Home v3 constructor prerequisite

The home-final-v3 manifest `fd3cd63db79f842ad94feedeed748a2f59f1e6596bcc6bdea5b17b0bbc977cf5` has verified guards for all 28 entries. Its sole difference from cleared v2 is three deletions in LegacyMessageListFragment: AvatarMonogramCreator import, injected property, and adapter named argument. The cleanup is source-clear, but constructor integration is held until the row owner supplies the matching no-monogram adapter. At review time the old prepared MessageListAdapter hash `85b5e9b142c38d94d42d614e0d844d3abb6342065f55aae92d6b4695814fb547` still requires that argument. This is an explicit stage prerequisite, not a new claim of source compatibility or row parity.

## Home v4 constructor hold resolved

Bounded constructor integration is source-clear at home-final-v4 manifest `c86618eeadc72190bea1ff1b91c6918df3a73b98bdb07bbb974ee3a5de322f11`, classic Fragment `3761183c7553b150c415dd55a2a34d4e093815f7ef280824411e50de5a5d99b8`, paired with the row owner's prepared MessageListAdapter `54fa99057d5f7be8c09f70b7889453c6c7430a51aa34029cf9810205e312431b`. All 28 preimage/afterimage guards were independently verified. The only delta from v3 restores ContactPicture import and contactsPictureLoader argument while removing the unused ContactRepository import/property/argument. No repository or monogram names remain in the Fragment.

Read the actual seven-argument adapter constructor and the complete Fragment invocation: named arguments match. Production ContactPicture.getContactPictureLoader returns the exact ContactPictureLoader type expected by that constructor, and the adapter forwards that instance to NativeMessageViewHolder construction. This resolves the earlier v3 constructor mismatch; it does not independently approve async-avatar behavior, native-row parity, dependency graph, compilation or device rendering. Those remain their owners' separate gates. No production edits or builds were performed.
