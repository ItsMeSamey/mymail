package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.view.View
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeToolbarStyle
import kotlin.math.roundToInt

/** Mail uses leading titles while Native continues to own the measured navigation/action lanes. */
open class ReverbStartTopBarLayout(
    context: Context,
    density: Float,
    navigation: View,
    title: View,
    actions: View,
    style: NativeToolbarStyle = NativeToolbarStyle.Default,
) : NativeCenteredTopBarLayout(context, density, navigation, title, actions, style) {
    private var titleDensity = density
    private var titleStyle = style

    /** Rebind both the Native lane geometry and Mail's logical-start inset together. */
    fun bindStartStyle(density: Float, style: NativeToolbarStyle) {
        titleDensity = density
        titleStyle = style
        bindStyle(density, style)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val gap = (titleStyle.centeredPaddingDp * titleDensity).roundToInt()
        val inset = (titleStyle.centeredTitleStartDp * titleDensity).roundToInt()
        val navigationEnd = if (navigationView.visibility == GONE || navigationView.width == 0) 0
            else if (rtl) width - navigationView.left else navigationView.right
        val actionStart = if (actionView.visibility == GONE || actionView.width == 0) width - inset
            else (if (rtl) width - actionView.right else actionView.left) - gap
        val desiredStart = maxOf(inset, if (navigationEnd == 0) inset else navigationEnd + gap)
        // Native's AT_MOST title measurement already reserves both lanes. Even when no title
        // space remains, keep this clamp valid and leave the action hit targets untouched.
        val start = desiredStart.coerceAtMost((actionStart - titleView.width).coerceAtLeast(0))
            .coerceAtLeast(0)
        val titleLeft = if (rtl) width - start - titleView.width else start
        titleView.offsetLeftAndRight(titleLeft - titleView.left)
    }
}
