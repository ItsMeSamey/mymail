package app.smallthings.email.feature.mail.message.reader.api.ui.bridge

import android.app.Dialog
import android.view.View
import kotlinx.collections.immutable.ImmutableSet
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction

/** A caller-owned native window. Dismiss it when the reader view is destroyed. */
fun interface MessageReaderBottomSheet {
    fun show(
        anchor: View,
        actions: ImmutableSet<MessageReaderAction>,
        onClick: (MessageReaderAction) -> Unit,
        onDismiss: () -> Unit,
    ): Dialog
}
