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

    private fun restore(request: ReaderDocumentRequest): ReaderDocumentRequest =
        checkNotNull(ReaderDocumentRequest.fromBundle(request.toBundle()))

    private fun attachment(uri: Uri) = AttachmentViewInfo(
        mimeType = "application/pdf",
        displayName = "fixture.pdf",
        size = 1,
        internalUri = uri,
        inlineAttachment = false,
        part = null,
        isContentAvailable = true,
    )

    private fun info(vararg attachments: AttachmentViewInfo) = MessageViewInfo(
        null, false, null, null, false, null, null, attachments.asList(), null, null, null, null, null,
    )
}
