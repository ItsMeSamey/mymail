package app.smallthings.email.core.ui.theme.api

import android.graphics.Color
import android.widget.ImageView
import kotlin.math.roundToInt
import smallthingz.ui.icons.MaterialRoundedIcon
import smallthingz.ui.icons.MaterialRoundedIconDrawable

internal fun ImageView.bindPasswordGlyph(visible: Boolean) {
    val icon = if (visible) MaterialRoundedIcon.VisibilityOff else MaterialRoundedIcon.Visibility
    val density = resources.displayMetrics.density
    val current = drawable as? MaterialRoundedIconDrawable
    if (current?.icon != icon || current.intrinsicWidth != (24f * density).roundToInt()) {
        // The owning button publishes the enabled/disabled tint through this ImageView.
        setImageDrawable(MaterialRoundedIconDrawable(icon, density, imageTintList?.defaultColor ?: Color.BLACK))
    }
}
