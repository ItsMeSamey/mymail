package app.smallthings.email.legacy.ui.messageview

import android.net.Uri
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ReaderDocumentRequestTest : RobolectricTest() {
    private val message = MessageReference(AccountIdFactory.create(), 1L, "message")
    private val destination = Uri.parse("content://fixture-documents/output")
    private val attachmentUri = Uri.parse("content://fixture-attachments/account/1")
    private val original = attachment(attachmentUri)

    @Test
    fun restoredAttachmentSaveWaitsForTheMatchingMessageMetadata() {
        val request = restore(ReaderDocumentRequest.saveAttachment(message, original)).withDestination(destination)
        val restoredAgain = restore(request)
        val reloadedAttachment = attachment(attachmentUri)

        assertEquals(ReaderDocumentRequest.Resolution.Waiting, restoredAgain.resolve(message, null, loadFailed = false))
        val resolution = restoredAgain.resolve(message, info(reloadedAttachment), loadFailed = false)
            as ReaderDocumentRequest.Resolution.SaveAttachment
        assertSame(reloadedAttachment, resolution.attachment)
        assertEquals(destination, resolution.destination)
    }

    @Test
    fun restoredSaveRejectsDifferentMessageAndUnavailableOrAmbiguousAttachment() {
        val request = restore(ReaderDocumentRequest.saveAttachment(message, original)).withDestination(destination)

        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message.copy(uid = "different"), info(original), loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message, null, loadFailed = true))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message, info(attachment(Uri.parse("content://fixture-attachments/account/2"))),
                loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message, info(original, attachment(attachmentUri)), loadFailed = false))
    }

    @Test
    fun liveSaveKeepsTheExplicitPartWhenTwoPartsShareTheSameUri() {
        val request = ReaderDocumentRequest.saveAttachment(message, original).withDestination(destination)
        val resolution = request.resolve(message, info(attachment(attachmentUri), original), loadFailed = false)
            as ReaderDocumentRequest.Resolution.SaveAttachment

        assertSame(original, resolution.attachment)
    }

    @Test
    fun restoredMessageExportKeepsItsOperationAndRequiresTheOriginalMessage() {
        val request = restore(ReaderDocumentRequest.exportMessage(message)).withDestination(destination)

        assertEquals(ReaderDocumentRequest.Resolution.ExportMessage(destination),
            request.resolve(message, null, loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message.copy(uid = "different"), null, loadFailed = false))
    }

    @Test
    fun restoredBulkSaveWaitsForOriginalMessageAndExcludesInlineAttachments() {
        val directory = Uri.parse("content://fixture-documents/tree/destination")
        val request = restore(restore(checkNotNull(ReaderDocumentRequest.saveAttachmentsToDirectory(message, listOf(original)))).withDestination(directory))
        val visible = attachment(attachmentUri)
        val inline = attachment(Uri.parse("content://fixture-attachments/inline"), inline = true)

        assertEquals(ReaderDocumentRequest.Resolution.Waiting, request.resolve(message, null, loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message.copy(uid = "other"), info(visible), loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable, request.resolve(message, null, loadFailed = true))
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable, request.resolve(message, info(inline), loadFailed = false))
        assertEquals(ReaderDocumentRequest.Resolution.SaveAttachments(listOf(visible), directory),
            request.resolve(message, info(inline, visible), loadFailed = false))
    }

    @Test
    fun attachmentSaveRejectsTheEmptyAttachmentUri() {
        val attachment = attachment(Uri.EMPTY, downloaded = false)
        val request = ReaderDocumentRequest.saveAttachment(message, attachment).withDestination(destination)

        assertEquals(
            ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message, info(attachment), loadFailed = false),
        )
    }

    @Test
    fun restoredBulkSaveSkipsAttachmentsWithoutContentUrisAndKeepsRemoteAttachments() {
        val request = restore(
            checkNotNull(ReaderDocumentRequest.saveAttachmentsToDirectory(message, listOf(original))).withDestination(destination),
        )
        val exportFailed = attachment(Uri.EMPTY, downloaded = false)
        val remoteAttachment = attachment(attachmentUri, downloaded = false)

        assertEquals(
            ReaderDocumentRequest.Resolution.Unavailable,
            request.resolve(message, info(exportFailed), loadFailed = false),
        )
        assertEquals(
            ReaderDocumentRequest.Resolution.SaveAttachments(listOf(remoteAttachment), destination),
            request.resolve(message, info(exportFailed, remoteAttachment), loadFailed = false),
        )
    }

    @Test
    fun bulkSaveAcceptsReorderedEquivalentPartsAndRejectsChangedOrAmbiguousSelection() {
        val second = attachment(Uri.parse("content://fixture-attachments/second"))
        val request = restore(checkNotNull(ReaderDocumentRequest.saveAttachmentsToDirectory(message, listOf(original, second))))
            .withDestination(destination)
        val reloaded = attachment(attachmentUri, downloaded = false)
        val reordered = request.resolve(message, info(second, reloaded), loadFailed = false)
        assertEquals(ReaderDocumentRequest.Resolution.SaveAttachments(listOf(second, reloaded), destination), reordered)
        val renamed = attachment(attachmentUri, name = "different.pdf")
        for (current in listOf(info(second), info(second, renamed), info(original, second, reloaded))) {
            assertEquals(ReaderDocumentRequest.Resolution.Unavailable, request.resolve(message, current, loadFailed = false))
        }
        org.junit.Assert.assertNull(ReaderDocumentRequest.saveAttachmentsToDirectory(message, listOf(original, reloaded)))
    }

    @Test
    fun olderInFlightBulkPickerCannotExpandToWhateverIsCurrentlyDisplayed() {
        val state = checkNotNull(ReaderDocumentRequest.saveAttachmentsToDirectory(message, listOf(original))).toBundle()
        state.remove("bulkSelectionV1")
        val older = checkNotNull(ReaderDocumentRequest.fromBundle(state)).withDestination(destination)
        assertEquals(ReaderDocumentRequest.Resolution.Unavailable, older.resolve(message, info(original), loadFailed = false))
    }

    private fun restore(request: ReaderDocumentRequest): ReaderDocumentRequest =
        checkNotNull(ReaderDocumentRequest.fromBundle(request.toBundle()))

    private fun attachment(uri: Uri, inline: Boolean = false, downloaded: Boolean = true, name: String = "fixture.pdf") = AttachmentViewInfo(
        mimeType = "application/pdf",
        displayName = name,
        size = 1,
        internalUri = uri,
        inlineAttachment = inline,
        part = null,
        isContentAvailable = downloaded,
    )

    private fun info(vararg attachments: AttachmentViewInfo) = MessageViewInfo(
        null, false, null, null, false, null, null, attachments.asList(), null, null, null, null, null,
    )
}
