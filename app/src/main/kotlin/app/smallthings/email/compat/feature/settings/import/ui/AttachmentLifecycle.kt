package app.smallthings.email.compat.feature.settings.import.ui

import android.view.View

/** Keeps setup and cleanup paired when a native navigation route retains and reattaches its view. */
internal fun View.observeAttachmentLifecycle(onAttached: () -> Unit, onDetached: () -> Unit) {
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = onAttached()
        override fun onViewDetachedFromWindow(view: View) = onDetached()
    })
    if (isAttachedToWindow) onAttached()
}
