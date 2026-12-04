package app.smallthings.email.core.ui.theme.api

import android.view.View

/** An Activity that needs to distinguish an actual modal takeover from transient window focus loss. */
interface ReverbSheetWindowOwner {
    val sheetWindowListener: View.OnAttachStateChangeListener
}
