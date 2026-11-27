# C182 reader participant metadata

The candidate addresses a visible handoff in the fullscreen reader. The indexed row supplies a correspondent for the toolbar. The recipient row waits for the matching message envelope, clears stale names, and then displays actual recipients. The candidate also preserves the date position as the recipient row fills.

On the pre-fix source, `retainedFullscreenPagesShowActualRecipientsBeforeAndAfterToolbarOwnership` failed and `fullscreenMetadataDoesNotMoveDateWhenTheRecipientEnvelopeArrives` passed. The baseline wrapper expected two failures. The original XML records one failure and one passing geometry control. Its receipt is `c182-metadata-baseline.rqe7h7yz`.

The candidate host lane is `c182-metadata-candidate.z2km9oib`. It passed all seven checks with no failures, errors or skips and stable build inputs in 104.26 seconds. The source diff was `afa97bdfa372bab7eb55349b829a0eafc778702b4234016b1cf41c03d414b686`. These checks cover actual recipients, outgoing/self/alias identities, stale deferred contact lookup retirement, and split/compact geometry. Physical C182 qualification is pending. Personal CM remains C177 and isolated QA remains C181. [C181 swipe and transfer evidence](../c181-reader/README.md)

An additional source review found an RTL recipient label using its parent-relative right edge for child layout. The local-coordinate correction includes count and empty/LTR controls in the combined candidate lane below.

The additional RTL/split baseline `c182-rtl-split-baseline.lg1hwclx` reproduced both defects: an offset RTL label ended at 237 pixels instead of its 200-pixel local edge, and split mode retained the previous envelope recipient. Three controls passed. Both one-line corrections are applied.

Shared UI is now the reviewed upstream revision `cd7865cb6417fa3d7666b86e74327d417c7e96d6`, observed from main, with all 1,274 source inputs verified and unchanged licensing. The first combined run `c182-ui-metadata-candidate.36rtaau_` exceeded the cloud memory limit after compilation. It recorded zero fresh tests and no product qualification. The 1,536 MiB retry `c182-ui-metadata-lowmem-candidate.0xhvta6g` passed all 31 checks (11 Email, 20 shared appearance/dark/modal) in 124.94 seconds with stable inputs and no further OOM kill. The original failed run, daemon log and original exceptions remain separate.

Independent review found that the new light palette collapses the existing message-row selection and read-fill roles. The row now uses a distinct matched fill/ink pair for selection when those roles coincide. Normal unread rows reveal the shared page grain, read/selected rows use the shared foreground drawable, and swipe paint stops at the exposed strip. The existing ripple and accessibility state remain.

The row baseline `c182-row-baseline.3wwnpua7` reproduced three exact rendering failures with its press control passing: indistinguishable read/selected light fill, an opaque unread row, and swipe paint under the translated row. The candidate `c182-row-candidate.scn2vjb5` passed all four checks without failures, errors or skips and with unchanged inputs. NativeGraphics assertions cover actual bitmap paint, retained drawable recycling, shared grain, both swipe directions, and the existing pressed-state callback. These host pixels do not replace physical-device evidence.

Two independent source reviews found no blocker in recipient ownership, split/fullscreen actions, RTL layout, selection recycling or swipe clipping. Device checks of current light/dark/large-text recipient handoff, row selection and intermediate swipe icon/label remain pending. The earlier C181 physical evidence stays attached to its original source and shared UI pin. No C182 latency improvement or whole-app readiness is claimed.

The isolated batch fixture can now capture its actual read, selected and restored rows when explicitly requested. It checks the two synthetic mailboxes and native row selection before and after each owned-window capture. This instrumentation is prepared evidence collection; compilation and device results remain pending.
