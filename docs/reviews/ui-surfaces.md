# Reverb UI surface council review

Independent source review of staged notification detail sheets, reader/composer action sheets and attachment controls, settings import/password UI, and QR permission UI. Reviewed against docs/REVERB_UI.md and the pinned native library 8e61fca8434598620ab77cf04e91ee0e4a5733f3, including actual appearance, sheet, dialog, joined-field and button APIs. The acceptance target is the latest Reverb reskin instruction with familiar home/message lists.

This review does not cover export/shared theme/settings (separate council owner), reader-header2, composer-chrome3, or the authentication/MCP implementation. No production source, build, device, account, or mail actions were performed.

## Concrete findings and corrections

1. **Owner callbacks during sheet destruction.** The pinned ordinary NativeActionSheet hide completion can invoke onDismiss when its coroutine is cancelled during window teardown. Notification and composer sheets initially forwarded this directly to Fragment/navigation callbacks. Notification constructor and retained bind now both call an owner guard requiring !closed and dialog.isShowing. Composer terminal actions now share a gate requiring a live visible owned sheet and a not-yet-requested action; this also prevents duplicate terminal requests. Exact corrected afterimages were reread. These are source-demonstrated risks, not reproduced device crashes.

2. **Attachment cleanup after Activity destruction.** The previous detach listener called Glide.with(image.context) while clearing the image. Glide 4.16.0 resolves an Activity and rejects destroyed activities in that lookup ([official RequestManagerRetriever source](https://raw.githubusercontent.com/bumptech/glide/v4.16.0/library/src/main/java/com/bumptech/glide/manager/RequestManagerRetriever.java)). The listener now retains the exact RequestManager obtained at attachment and clears through that manager on detach, then drops its reference. The corrected source was reread. The MessageContainerView diff also explicitly retires native attachment controls before both logical child-removal paths; its changes do not touch HTML or context-menu behavior.

3. **Import password owner teardown and narrow footer.** The same cancellation risk existed in the password sheet; it now uses a per-dialog token and actual isShowing admission for dismissal, positive actions, and later appearance rebinding. onDestroyView invalidates that owner before disposal. The old horizontal Cancel/OK container could truncate an action at narrow or large-font widths. PasswordActionsLayout now measures the same native targets using uncompressed preferred widths and minimum touch-target sizes, stacks when needed, and mirrors placement for RTL. The complete final source was reread; positive-only results and password draft handling remain intact.

4. **Notification API type exposure.** The owner identified that the inferred public NativeActionSheet handle exposed a native type to a consuming module without its own native dependency. The final source keeps that instance private and exposes only android.app.Dialog. The full final source was reread: window identity, show/close, retained bind, and owner-dismiss guard are preserved.

## Source conclusions

The reviewed surfaces use actual native sheet/dialog/group/button/field implementations, not imitation Material controls. NativeActionSheet propagates the anchor secure-window flag. Retained controls rebind palette and role typography instead of replacing editors or selected content. Native targets and concise resource-backed labels are used; password reveal state has separate Show password / Hide password labels. Source inspection supports API compatibility with the pinned library; compiler verification is still required.

Reader Reply/Reply all, attachment save/unlock/save-all, and composer assign-folder/cancel/send callbacks retain their original destinations and result payloads. Composer action widths adapt from native preferred widths. Notification event filtering and lifecycle collection remain in the owner; the detail window is explicitly owned and disposed.

Import retains stable selection identities, enabled-state checks, existing status transitions, document/QR result handling, OAuth/password activation, and positive-only password results. Cancel and Back do not manufacture a result. Transient password drafts and editor identities survive appearance rebinding. The private Fragment updateUi(ViewHolder, model) compatibility seam remains. QR preserves CameraX use cases, permission effects, settings intent and result delivery; its native floating dialog has explicit ownership and disposal.

New English labels are Android resources, so they can be localized; that does not establish translated-language visual fit. Existing localized strings are reused. Physical density changes still rely on normal Activity recreation where the pinned sheet owner captures density.

## Reviewed artifact identities

All paths below are relative to build/reverb-ui-stage.

| Stage manifest | SHA-256 |
| --- | --- |
| notifications/manifest.json | 0909d3cf087e4297e0e71871b2b35a7f7261b10154774d25641a2413699cc108 |
| reader-composer/manifest.json | c4322f2cca6d2290cef59cf8bf2df8419b8fa0b3ad7a072abc517ddc65965efe |
| reader-composer-composer/manifest.json | dd9ba6f97a09e83c4833cca746c7f40b741ed297a2f3de48c07d046677640c2d |
| import-export/qr-manifest.json | d98cecdabd0cee16430188bba7a11ac624af060a342a288d2c1e7b274f0a6709 |
| import-export/import-manifest.json | 02847c3269078f22f5500ea6576bcea5b7ff4f9787e292d5bd70e7eb6648448e |

Key corrected afterimages:
- NativeErrorNotificationsSheet.kt: 53a1d46915b422666e9fc7d99acf2881e0b544b0397735298e47c7171fedfdbe
- AttachmentCard.kt: 5f75a83c2cb254a09e66a0a76a41f95f09ec1cb72939bc1a439e938959e14f2f
- SentFolderNotFoundConfirmationDialog.kt: cb636aeec92dab2c793319a8619f5ceb760bbc4ff2fde4751c7ad6834a481c57
- PasswordPromptDialogFragment.kt: 891eaa1667d47e3038fb41ba03d959bf2c3b560560ed17cf0b60c3051b118c4c
- QrCodeScannerActivity.kt: 368a6148eaf2c83243ad8d987cd9c3b77553ccff4aef567485e4336524a45bdc

All listed staged afterimage hashes were checked against manifest entries. Import requires the QR launcher-cleanup prerequisite before its Fragment replacement, and both import and QR require core.ui.theme.api graph edges plus the shared ReverbUiEnvironment stage.

## Evidence limit

No remaining concrete source blocker was identified in the final reviewed slice. This is approval to integrate the specified guarded stage for compilation, not release or visual approval. No build, screenshot comparison, rotation/Back exercise, TalkBack, RTL/large-font rendering, camera permission flow or sign-in verification was executed by this reviewer. Those checks remain necessary on the integrated build; no old pixel geometry or pixel-identical claim is made.

