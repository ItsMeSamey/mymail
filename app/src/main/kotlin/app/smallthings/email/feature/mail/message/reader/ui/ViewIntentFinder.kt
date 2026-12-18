package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.annotation.WorkerThread
import app.smallthings.email.feature.mail.message.reader.ui.NativeMessageCapability
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.helper.MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider

/**
 * Tries to find an [Intent.ACTION_VIEW] Intent that can be used to view an attachment.
 */
internal class ViewIntentFinder(private val context: Context) {
    @WorkerThread
    fun getBestViewIntent(contentUri: Uri, displayName: String?, mimeType: String): Intent {
        val inferred = MimeTypeUtil.getMimeTypeByExtension(displayName)
        var order = NativeMessageCapability.viewerOrder(MimeTypeUtil.isDefaultMimeType(mimeType), inferred == mimeType)
        // Two bits per probe; even the last (unconditional launch) intent is queried.
        while (true) {
            val candidate = when (order and 3) {
                1 -> mimeType
                2 -> inferred
                3 -> DEFAULT_ATTACHMENT_MIME_TYPE
                else -> error("Invalid attachment viewer order")
            }
            val intent = createViewIntentForAttachmentProviderUri(contentUri, candidate)
            order = order ushr 2
            val matches = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            if (matches.size != 0 || order == 0) return intent
        }
    }

    private fun createViewIntentForAttachmentProviderUri(contentUri: Uri, mimeType: String): Intent {
        val uri = AttachmentTempFileProvider.getMimeTypeUri(contentUri, mimeType)

        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addUiIntentFlags()
        }
    }

    private fun Intent.addUiIntentFlags() {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
    }
}
