package app.smallthings.email.core.ui.dialog

import app.smallthings.email.core.ui.theme.api.hasReverbActionFooter

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.FrameLayout
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests

internal class NativeSheetInteropFrame(
    context: Context,
    private val onEnvironmentChanged: () -> Unit,
    private val onInputInterrupted: () -> Unit,
) : FrameLayout(context), smallthingz.ui.components.NativeActionFooter, NativeAndroidInteropHost {
    override val isActionFooter: Boolean get() = hasReverbActionFooter()
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    private var callbacksReady = false

    init { callbacksReady = true }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (callbacksReady) onEnvironmentChanged()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (callbacksReady && !hasWindowFocus) onInputInterrupted()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (callbacksReady && visibility != View.VISIBLE && isAttachedToWindow) onInputInterrupted()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (callbacksReady && isAttachedToWindow && (visibility != View.VISIBLE || !isShown)) onInputInterrupted()
    }

    override fun onDetachedFromWindow() {
        if (callbacksReady) onInputInterrupted()
        super.onDetachedFromWindow()
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}
