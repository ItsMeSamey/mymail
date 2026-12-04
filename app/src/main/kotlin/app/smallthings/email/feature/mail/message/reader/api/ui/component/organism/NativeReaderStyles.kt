package app.smallthings.email.feature.mail.message.reader.api.ui.component.organism

import android.app.Dialog
import android.view.View
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner

/** Android delivers input to the mounted rows; the shared sheet owns the scroll, dismissal and window lifetime. */
internal fun showReaderSheet(
    anchor: View,
    onDismiss: () -> Unit,
    title: String = anchor.context.getString(R.string.reader_actions_title),
    onDispose: () -> Unit = {},
    content: (canActivate: () -> Boolean) -> SheetContentSlots,
): Dialog {
    val activity = requireNotNull(anchor.context.findActivity())
    val lifecycle = requireNotNull(anchor.findViewTreeLifecycleOwner()).lifecycle
    var owner: PortableDialogWindow? = null
    val slots = content { owner?.acceptsContentAction() == true }
    val window = PortableDialogWindow(
        anchor.context, activity.window, title, "", "", null, AppCompatR.attr.isLightTheme,
        takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener, contentSlots = slots,
    ) { /* The Fragment observes OS dismissal below, including programmatic retirement. */ }
    owner = window
    val observer = LifecycleEventObserver { _, event ->
        window.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (event == Lifecycle.Event.ON_DESTROY) window.dialog.dismiss()
    }
    fun retire() {
        if (owner == null) return
        owner = null
        lifecycle.removeObserver(observer)
        try { window.close() } finally { onDispose() }
    }
    window.dialog.setOnDismissListener { retire(); onDismiss() }
    try {
        lifecycle.addObserver(observer)
        window.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        window.dialog.show()
    } catch (failure: RuntimeException) {
        retire()
        throw failure
    }
    return window.dialog
}
