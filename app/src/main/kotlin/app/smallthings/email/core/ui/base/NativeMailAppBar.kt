package app.smallthings.email.legacy.ui.base

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.widget.LinearLayout
import app.smallthings.email.legacy.ui.base.toolbar.MailToolbarBackdrop

/** Fixed toolbar host. The activity owns system-bar padding; content is laid out explicitly below it. */
class NativeMailAppBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    init { orientation = VERTICAL }
    private val backdrop = MailToolbarBackdrop(this)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        backdrop.bind()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        backdrop.bind()
    }

    override fun onDetachedFromWindow() {
        backdrop.settle()
        super.onDetachedFromWindow()
    }
}
