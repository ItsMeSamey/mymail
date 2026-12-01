package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.annotation.WorkerThread
import app.smallthings.email.compat.legacy.message.controller.SimpleMessagingListener
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import app.smallthings.email.android.R
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import org.apache.commons.io.IOUtils

private const val TAG = "AttachmentController"

class AttachmentController internal constructor(
    private val context: Context,
    private val controller: AttachmentLoadingController,
    private val attachmentDisplayController: AttachmentDisplayController,
    private val attachment: AttachmentViewInfo,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logger: Logger,
    private val downloadMutex: Mutex = Mutex(),
) {
    private val viewIntentFinder: ViewIntentFinder = ViewIntentFinder(context)

    fun viewAttachment(scope: CoroutineScope) {
        openAttachment(scope) {
            if (!attachment.isContentAvailable) {
                val success = downloadAttachment()
                if (success) {
                    attachmentDisplayController.refreshAttachmentThumbnail(attachment)
                    viewLocalAttachment()
                }
            } else {
                viewLocalAttachment()
            }
        }
    }

    fun saveAttachmentTo(scope: CoroutineScope, documentUri: Uri?) {
        if (documentUri == null) return

        openAttachment(scope) {
            if (!attachment.isContentAvailable) {
                val success = downloadAttachment()
                if (success) {
                    attachmentDisplayController.refreshAttachmentThumbnail(attachment)
                    saveLocalAttachmentTo(documentUri)
                }
            } else {
                saveLocalAttachmentTo(documentUri)
            }
        }
    }

    fun saveAttachmentToDirectory(scope: CoroutineScope, directoryUri: Uri?) {
        if (directoryUri == null) return
        openAttachment(scope) {
            if (!attachment.isContentAvailable) {
                val success = downloadAttachment()
                if (success) {
                    attachmentDisplayController.refreshAttachmentThumbnail(attachment)
                    saveLocalAttachmentToDirectory(directoryUri)
                }
            } else {
                saveLocalAttachmentToDirectory(directoryUri)
            }
        }
    }

    private fun openAttachment(scope: CoroutineScope, open: suspend () -> Unit) {
        scope.launch {
            StorageQuotaMaintenance.whileOpeningAttachment {
                if (attachment.isContentAvailable && StorageQuotaMaintenance.hasRemovedMailParts &&
                    withContext(ioDispatcher) { controller.isStoredPartMissing(attachment.part) }
                ) {
                    attachment.isContentAvailable = false
                }
                open()
            }
        }
    }

    private suspend fun saveLocalAttachmentTo(documentUri: Uri) {
        val success = withContext(ioDispatcher) {
            try {
                writeAttachment(documentUri)
                true
            } catch (_: SecurityException) {
                // The picker grant may have expired while a restored request waited for metadata.
                false
            } catch (e: IOException) {
                logger.error(tag = TAG, throwable = e) { "Error saving attachment" }
                false
            }
        }
        if (!success) displayAttachmentNotSavedMessage()
    }

    private suspend fun saveLocalAttachmentToDirectory(directoryUri: Uri) {
        val success = withContext(ioDispatcher) {
            try {
                val contentResolver = context.contentResolver
                val treeId = DocumentsContract.getTreeDocumentId(directoryUri)
                val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(directoryUri, treeId)

                val documentUri = attachment.mimeType?.let {
                    attachment.displayName?.let { displayName ->
                        DocumentsContract.createDocument(
                            contentResolver,
                            rootDocUri,
                            it,
                            displayName
                        )
                    }
                } ?: return@withContext false
                writeAttachment(documentUri)
                true
            } catch (_: SecurityException) {
                false
            } catch (e: IOException) {
                logger.error(tag = TAG, throwable = e) { "Error saving attachment to directory" }
                false
            }
        }
        if (!success) displayAttachmentNotSavedMessage()
    }

    private suspend fun downloadAttachment(): Boolean = downloadMutex.withLock {
        if (attachment.isContentAvailable) return@withLock true

        val operation = currentCoroutineContext()
        val progress = attachmentDisplayController.showAttachmentLoadingDialog(attachment) { operation.cancel() }
        try {
            suspendCancellableCoroutine { continuation ->
                controller.loadAttachment(
                    part = attachment.part,
                    listener = object : SimpleMessagingListener() {
                        override fun updateProgress(progressBytes: Int) = progress.update(progressBytes)

                        override fun loadAttachmentFinished(accountId: AccountId?, message: Message?, part: Part?) {
                            // The transport can finish and cache the part after the reader cancels.
                            attachment.setContentAvailable()
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun loadAttachmentFailed(
                            accountId: AccountId?,
                            message: Message?,
                            part: Part?,
                            reason: String?,
                        ) {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                )
            }
        } finally {
            progress.close()
        }
    }

    private suspend fun viewLocalAttachment() {
        val intent = withContext(ioDispatcher) { getBestViewIntent() }
        if (intent != null) {
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                val errorMsg = context.getString(R.string.message_view_no_viewer, attachment.mimeType)
                displayMessageToUser(errorMsg)
            }
        }
    }

    @Throws(IOException::class)
    private fun writeAttachment(documentUri: Uri) {
        val contentResolver = context.contentResolver
        val source = contentResolver.openInputStream(attachment.internalUri)
            ?: throw IOException("Attachment content unavailable")
        source.use { inputStream ->
            val destination = contentResolver.openOutputStream(documentUri, "wt")
                ?: throw IOException("Attachment destination unavailable")
            destination.use { outputStream ->
                IOUtils.copy(inputStream, outputStream)
                outputStream.flush()
            }
        }
    }

    @WorkerThread
    private fun getBestViewIntent(): Intent? {
        return try {
            val intentDataUri = AttachmentTempFileProvider.createTempUriForContentUri(
                context,
                attachment.internalUri,
                attachment.displayName,
            )
            attachment.mimeType?.let { viewIntentFinder.getBestViewIntent(intentDataUri, attachment.displayName, it) }
        } catch (e: IOException) {
            logger.error(tag = TAG, throwable = e) { "Error creating temp file for attachment!" }
            return null
        }
    }

    private fun displayAttachmentNotSavedMessage() {
        val message = context.getString(R.string.message_view_status_attachment_not_saved)
        displayMessageToUser(message)
    }

    private fun displayMessageToUser(message: String?) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}
