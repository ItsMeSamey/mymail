package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.android.R

/** One reader request owns this sheet and its progress display for the life of the request. */
internal fun showAttachmentDownloadProgress(
    activity: Activity,
    lifecycle: Lifecycle,
    bytes: Long,
    onCancel: () -> Unit,
): AttachmentDisplayController.DownloadProgress {
    val unit = AttachmentSizeUnit.entries.firstOrNull { bytes / it.bytes < 10 * 1024 } ?: AttachmentSizeUnit.PIB
    val sheet = NativeLegacyDialogSheet.progress(
        activity,
        activity.getString(R.string.dialog_attachment_progress_title),
        (bytes.coerceAtLeast(0L) / unit.bytes).toInt(),
        unit.label,
        Runnable(onCancel),
    )
    val observer = LifecycleEventObserver { owner, _ ->
        sheet.setOwnerResumed(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val handle = object : AttachmentDisplayController.DownloadProgress {
        override fun update(bytes: Int) {
            sheet.setProgress((bytes / unit.bytes).toInt())
        }

        override fun close() {
            lifecycle.removeObserver(observer)
            try {
                sheet.close()
            } finally {
                sheet.dialog.dismiss()
            }
        }
    }
    try {
        lifecycle.addObserver(observer)
        sheet.dialog.show()
    } catch (failure: RuntimeException) {
        handle.close()
        throw failure
    }
    return handle
}

private enum class AttachmentSizeUnit(val bytes: Long, val label: String) {
    BYTE(1, "B"),
    KIB(1L shl 10, "KiB"),
    MIB(1L shl 20, "MiB"),
    GIB(1L shl 30, "GiB"),
    TIB(1L shl 40, "TiB"),
    PIB(1L shl 50, "PiB"),
}
