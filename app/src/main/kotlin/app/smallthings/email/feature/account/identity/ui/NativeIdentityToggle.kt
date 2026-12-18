package app.smallthings.email.legacy.activity

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

/** Keeps the checkbox state contract while the library owns switch rendering and interaction. */
class NativeIdentityToggle(
    context: Context,
    title: Int,
    detail: Int? = null,
    detailId: Int = View.NO_ID,
) : FrameLayout(context), AutoCloseable {
    private var dark = NativeSurfaceMaterial.isDark(context, androidx.appcompat.R.attr.isLightTheme)
    private val initialColors = context.mailParagraphColors()
    private var closed = false
    private var listener: ((NativeIdentityToggle, Boolean) -> Unit)? = null
    private val titleView = MailParagraph(context, MailParagraphRole.BODY_LARGE, initialColors.onSurface).apply {
        setText(context.getString(title))
    }
    private val detailView = detail?.let { stringId ->
        MailParagraph(context, MailParagraphRole.BODY_SMALL, initialColors.onSurfaceVariant).apply {
            id = detailId
            setText(context.getString(stringId))
        }
    }
    private val nativeSwitch = SettingsSwitchMark(context, darkTheme = dark)
    private var row: SettingsToggleRow? = null

    var isChecked: Boolean = false
        set(value) {
            field = value
            bindToggle()
        }

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        row = SettingsToggleRow(context, titleView, detailView, nativeSwitch,
            onChanged = { checked ->
                if (!closed && isEnabled && isShown && isAttachedToWindow && checked != isChecked) {
                    isChecked = checked
                    listener?.invoke(this, checked)
                }
            }).also { addView(it, LayoutParams(-1, -2)) }
        bindToggle()
    }

    fun setOnCheckedChangeListener(listener: ((NativeIdentityToggle, Boolean) -> Unit)?) {
        this.listener = listener
    }

    private fun bindToggle() {
        row?.bindToggle(isChecked, isEnabled, dark, resources.displayMetrics.density)
    }

    internal fun rebind(dark: Boolean, colors: NativeSemanticPalette) {
        if (closed) return
        this.dark = dark
        titleView.setTextColor(colors.onSurface)
        detailView?.setTextColor(colors.onSurfaceVariant)
        bindToggle()
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        row?.close()
    }
}
