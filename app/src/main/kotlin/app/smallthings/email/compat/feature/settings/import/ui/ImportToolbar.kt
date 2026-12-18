package app.smallthings.email.compat.feature.settings.import.ui

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import kotlin.math.roundToInt

internal class ImportToolbar(context: Context, title: String, onBack: () -> Unit) : LinearLayout(context) {
    private val back = NativeToolbarBackAction(context).apply { bind(onBack = onBack) }
    private val heading = NativeRichTextView(context).apply {
        setTextAppearance(R.style.TextAppearance_Email_TitleLarge)
        text = title
        isAccessibilityHeading = true
    }
    private val backdrop = NativeWindowBackdrop.foreground(0, false)
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    init {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPaddingRelative(dp(4), 0, dp(16), 0)
        addView(back, LayoutParams(dp(48), dp(48)))
        addView(heading, LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        background = backdrop
    }
    fun bind(palette: NativeReaderPalette, dark: Boolean) {
        backdrop.bind(palette.background, dark)
        heading.setTextColor(palette.pageInk().toInt())
    }
    fun cancelInput() = back.cancelInput()
}

internal val Context.importDark get() = NativeSurfaceMaterial.isDark(this, AppCompatR.attr.isLightTheme)
