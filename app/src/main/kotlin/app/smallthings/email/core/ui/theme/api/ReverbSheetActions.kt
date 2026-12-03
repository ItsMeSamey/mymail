package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.view.View
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.compat.core.android.common.activity.findActivity
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetStyle
import smallthingz.ui.components.NativeMaterialButtonView

/** An Activity that needs to distinguish an actual modal takeover from transient window focus loss. */
interface ReverbSheetWindowOwner {
    val sheetWindowListener: View.OnAttachStateChangeListener
}

/** Mail owns dismissal; Back, backdrop and explicit actions retain the shared sheet lifecycle. */
fun reverbActionSheet(
    anchor: View,
    style: NativeActionSheetStyle,
    title: String,
    onDismiss: () -> Unit,
    entryEdge: smallthingz.ui.components.NativeDialogEdge = smallthingz.ui.components.NativeDialogEdge.BOTTOM,
): NativeActionSheet = NativeActionSheet.create(anchor, style, title, onDismiss, entryEdge = entryEdge).apply {
    // This existing library option also owns Back and once-only dismissal admission.
    setAnimateCloseButton(true)
    val owner = anchor.rootView.findViewTreeLifecycleOwner() as? ReverbSheetWindowOwner
        ?: (anchor.context.findActivity() as? ReverbSheetWindowOwner)
    if (owner != null) window?.decorView?.addOnAttachStateChangeListener(owner.sheetWindowListener)
}

/** The library owns merged shape, minimum targets, narrow-width stacking and footer clearance. */
class ReverbSheetActionRow(context: Context, buttons: List<NativeMaterialButtonView>) :
    smallthingz.ui.components.NativeMergedActionLayout(context, buttons, context.reverbUiEnvironment().colors) {
    init { if (buttons.size > 1) asActionFooter() }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPalette(context.reverbUiEnvironment().colors)
    }
}

/** Explicit single-child forwarding; arbitrary content containers never become action footers. */
internal fun android.view.ViewGroup.hasReverbActionFooter(): Boolean =
    childCount == 1 && (getChildAt(0) as? smallthingz.ui.components.NativeActionFooter)?.isActionFooter == true

internal class ReverbActionFooterFrame(context: Context) : android.widget.FrameLayout(context), smallthingz.ui.components.NativeActionFooter {
    override val isActionFooter: Boolean get() = hasReverbActionFooter()
}
