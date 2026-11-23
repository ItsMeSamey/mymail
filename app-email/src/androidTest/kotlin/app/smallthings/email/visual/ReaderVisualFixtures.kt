package app.smallthings.email.visual

import android.app.Dialog
import android.view.View
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUri
import app.smallthings.email.feature.mail.message.reader.api.ui.component.organism.AttachmentCard
import app.smallthings.email.feature.mail.message.reader.api.domain.MessageReaderAction
import app.smallthings.email.feature.mail.message.reader.impl.ui.molecule.DefaultMessageReaderBottomSheet
import kotlinx.collections.immutable.persistentSetOf

/** Actual reader attachment card. This does not claim to cover the full legacy message reader. */
internal object ReaderVisualFixtures {
    val ids = setOf("reader-attachment-downloaded", "reader-attachment-download", "reader-reply-actions")

    fun create(host: FragmentActivity, id: String): View {
        require(id in ids)
        if (id == "reader-reply-actions") return View(host)
        return AttachmentCard(
            context = host,
            attachment = AttachmentUiItem.File<Unit>(
                id = AttachmentUri("fixture://report.pdf"),
                filename = "Project report.pdf",
                formattedSize = "245 KB",
                size = 250880L,
                mimeType = "application/pdf",
                downloaded = id == "reader-attachment-downloaded",
                encrypted = false,
            ),
            onClick = {},
            onDownloadClick = {},
        )
    }

    fun showDialog(anchor: View, id: String): Dialog? {
        if (id != "reader-reply-actions") return null
        return DefaultMessageReaderBottomSheet.show(
            anchor = anchor,
            actions = persistentSetOf(MessageReaderAction.Reply, MessageReaderAction.ReplyAll),
            onClick = {},
            onDismiss = {},
        )
    }
}
