package app.smallthings.email.legacy.view

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.TextViewCompat
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.metrics
import app.smallthings.email.legacy.FontSizes
import org.smallthingz.ui.NativeSurfaceMaterial
import kotlin.math.roundToInt

internal fun TextView.bindHeaderTypography(role: MailParagraphRole, customSp: Int = FontSizes.FONT_DEFAULT) {
    val metrics = role.metrics(context, customSp)
    setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.sizePx)
    typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(typeface, role.weight, false)
        else Typeface.create(typeface, if (role.weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    letterSpacing = if (role.trackingSp == 0f) 0f else
        NativeSurfaceMaterial.textMetrics(context, role.trackingSp, role.trackingSp).sizePx / metrics.sizePx
    TextViewCompat.setLineHeight(this, metrics.lineHeightPxF.roundToInt())
}

internal fun Context.readerActionBackground(accent: Int, radiusDp: Int = 12): RippleDrawable {
    val density = resources.displayMetrics.density
    fun shape(fill: Int, focused: Boolean = false) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = (radiusDp * density).roundToInt().toFloat()
        if (focused) setStroke((2 * density).roundToInt().coerceAtLeast(1), accent)
    }
    val states = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused), shape(Color.TRANSPARENT, true))
        addState(intArrayOf(), shape(Color.TRANSPARENT))
    }
    return RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 40)), states, shape(Color.WHITE))
}
