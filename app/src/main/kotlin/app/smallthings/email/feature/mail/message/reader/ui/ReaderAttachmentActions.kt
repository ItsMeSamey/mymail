package app.smallthings.email.legacy.ui.messageview

import android.net.Uri
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo

/** One live traversal order for summary, fullscreen count and the sheet.
 * Do not filter unavailable rows or deduplicate equal URIs. */
internal inline fun MessageViewInfo.visibleAttachments(visit: (AttachmentViewInfo, Boolean, Int) -> Unit): Int {
    var count = 0
    for (part in attachments.orEmpty()) if (!part.inlineAttachment) visit(part, false, count++)
    for (part in extraAttachments.orEmpty()) if (!part.inlineAttachment) visit(part, true, count++)
    return count
}

internal val AttachmentViewInfo.hasReaderActions: Boolean
    get() = !isUnavailable && internalUri != Uri.EMPTY

internal val AttachmentViewInfo.canSaveToReaderDirectory: Boolean
    get() = !inlineAttachment && hasReaderActions
