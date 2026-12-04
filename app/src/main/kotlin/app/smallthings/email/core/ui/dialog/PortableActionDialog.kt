package app.smallthings.email.core.ui.dialog

import android.view.View
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner

/** Binds the Outbox decision to the original resumed fragment view. */
internal object PortableActionDialog {
    fun show(anchor: View, lifecycle: Lifecycle, title: String, message: String,
        dismiss: String, confirm: String?, selected: () -> Unit) {
        val activity = anchor.context.findActivity() ?: return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !anchor.isAttachedToWindow) return
        val owner = PortableDialogWindow(anchor.context, activity.window, title, message, dismiss, confirm,
            AppCompatR.attr.isLightTheme, dismissBeforeDecision = true, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        ) { decision ->
            if (decision == SheetDecision.PRIMARY && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) selected()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> owner.setOwnerResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_DESTROY -> {
                    owner.setOwnerResumed(false)
                    owner.dialog.dismiss()
                }
                else -> Unit
            }
        }
        fun release() {
            lifecycle.removeObserver(observer)
            owner.close()
        }
        owner.dialog.setOnDismissListener { release() }
        try {
            lifecycle.addObserver(observer)
            owner.dialog.show()
        } catch (failure: RuntimeException) {
            owner.dialog.dismiss()
            release()
            throw failure
        }
    }
}
