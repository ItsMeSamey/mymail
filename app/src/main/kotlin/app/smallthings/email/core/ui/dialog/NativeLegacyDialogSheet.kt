package app.smallthings.email.legacy.fragment

import android.content.DialogInterface
import android.os.Handler
import android.os.Looper
import android.app.Activity
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Retains Mail's listener and coalesces progress from MessagingController onto the window thread. */
class NativeLegacyDialogSheet private constructor(
    activity: Activity, title: String?, message: String?, confirmLabel: String?, cancelLabel: String,
    destructiveButton: Int?, private val maximum: Int?, private val unit: String?,
    onButton: ButtonAction?, onCancel: Runnable, entryEdge: NativeSheetEdge = NativeSheetEdge.BOTTOM,
) : AutoCloseable {
    fun interface ButtonAction { fun onClick(which: Int) }

    private val takeover = activity as? ReverbSheetWindowOwner
    private val window = PortableDialogWindow(activity, activity.window, title.orEmpty(), message.orEmpty(),
        cancelLabel, confirmLabel, AppCompatR.attr.isLightTheme, entryEdge,
        when (destructiveButton) {
            DialogInterface.BUTTON_NEGATIVE -> SheetDecision.SECONDARY
            DialogInterface.BUTTON_POSITIVE -> SheetDecision.PRIMARY
            else -> null
        }, maximum != null, takeover?.sheetWindowListener,
    ) { decision ->
        when (decision) {
            SheetDecision.PRIMARY -> onButton?.onClick(DialogInterface.BUTTON_POSITIVE)
            SheetDecision.SECONDARY -> if (maximum != null) onCancel.run() else onButton?.onClick(
                if (confirmLabel == null) DialogInterface.BUTTON_NEUTRAL else DialogInterface.BUTTON_NEGATIVE)
            SheetDecision.CANCEL -> onCancel.run()
        }
    }
    val dialog get() = window.dialog
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val pending = AtomicBoolean()
    private val latest = AtomicInteger()
    private val render = Runnable {
        pending.set(false)
        if (!closed) bindProgress()
    }

    init { bindProgress() }

    fun setProgress(value: Int) {
        if (closed) return
        latest.set(value)
        if (pending.compareAndSet(false, true)) {
            main.post(render)
            if (closed) main.removeCallbacks(render)
        }
    }

    private fun bindProgress() {
        val limit = maximum?.coerceAtLeast(0) ?: return
        val current = latest.get().coerceIn(0, limit)
        window.setProgress(current, limit, String.format(Locale.getDefault(), "%1d/%2d %s", current, limit, unit.orEmpty()))
    }

    fun rebindEnvironment() {
        if (!closed) {
            window.rebindEnvironment()
            bindProgress()
        }
    }

    fun setOwnerResumed(resumed: Boolean) = window.setOwnerResumed(resumed)

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(render)
        pending.set(false)
        window.close()
    }

    companion object {
        @JvmStatic
        fun confirmation(activity: Activity, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, onButton: ButtonAction, onCancel: Runnable): NativeLegacyDialogSheet =
            confirmation(activity, title, message, confirmLabel, cancelLabel, false, onButton, onCancel)

        @JvmStatic
        @JvmOverloads
        fun confirmation(activity: Activity, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, destructive: Boolean, onButton: ButtonAction, onCancel: Runnable,
            entryEdge: NativeSheetEdge = NativeSheetEdge.BOTTOM,
        ): NativeLegacyDialogSheet = NativeLegacyDialogSheet(activity, title, message, confirmLabel, cancelLabel,
            if (destructive) DialogInterface.BUTTON_POSITIVE else null, null, null, onButton, onCancel, entryEdge)

        @JvmStatic
        @JvmOverloads
        fun confirmation(activity: Activity, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, destructiveButton: Int?, onButton: ButtonAction, onCancel: Runnable,
            entryEdge: NativeSheetEdge = NativeSheetEdge.BOTTOM,
        ): NativeLegacyDialogSheet =
            NativeLegacyDialogSheet(activity, title, message, confirmLabel, cancelLabel, destructiveButton,
                null, null, onButton, onCancel, entryEdge)

        @JvmStatic
        fun progress(activity: Activity, message: String?, maximum: Int, unit: String,
            onCancel: Runnable): NativeLegacyDialogSheet =
            NativeLegacyDialogSheet(activity, message, null, null, activity.getString(android.R.string.cancel),
                null, maximum, unit, null, onCancel)
    }
}
