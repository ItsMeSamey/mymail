package app.smallthings.email.legacy.ui.messageview

import android.net.Uri
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo

internal val AttachmentViewInfo.hasReaderActions: Boolean
    get() = !isUnavailable && internalUri != Uri.EMPTY

internal val AttachmentViewInfo.canSaveToReaderDirectory: Boolean
    get() = !inlineAttachment && hasReaderActions
