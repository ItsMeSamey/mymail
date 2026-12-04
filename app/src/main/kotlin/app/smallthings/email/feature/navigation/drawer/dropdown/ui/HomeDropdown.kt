package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import java.text.NumberFormat
import smallthingz.ui.components.NativeBadge
import smallthingz.ui.components.NativeBadgeStyle
import smallthingz.ui.components.NativeDecorativeIconView
import smallthingz.ui.components.NativeDropdownOptionContent
import smallthingz.ui.components.NativeSurfaceStyle

internal fun Context.homeOptionIcon(@DrawableRes icon: Int): View = NativeDecorativeIconView(
    this, requireNotNull(ContextCompat.getDrawable(this, icon)), reverbUiEnvironment().colors.ink,
)

internal fun Context.homeOptionContent(
    leading: View,
    unread: Int,
    starred: Int,
    previous: NativeDropdownOptionContent?,
): NativeDropdownOptionContent = homeOptionContent(leading, unread, starred, previous, null, null)

internal fun Context.homeOptionContent(
    leading: View,
    unread: Int,
    starred: Int,
    previous: NativeDropdownOptionContent?,
    unreadForm: Int?,
    starredForm: Int?,
): NativeDropdownOptionContent {
    val badge = if (unread > 0 || starred > 0) {
        (previous?.trailing as? HomeOptionCounts)?.also { it.bind(unread, starred, unreadForm, starredForm) }
            ?: HomeOptionCounts(this).apply { bind(unread, starred, unreadForm, starredForm) }
    } else null
    val description = listOfNotNull(
        unread.takeIf { it > 0 }?.let { getString(R.string.home_folder_unread_count, it) },
        starred.takeIf { it > 0 }?.let { getString(R.string.home_folder_starred_count, it) },
    ).joinToString(", ").ifEmpty { null }
    return NativeDropdownOptionContent(leading, badge, description)
}

/** Compact unread and starred indicators, announced on the owning choice row. */
private class HomeOptionCounts(context: Context) : LinearLayout(context) {
    private val palette = context.reverbUiEnvironment().colors.pageControls
    private val style = NativeBadgeStyle(surface = NativeSurfaceStyle(Color.TRANSPARENT),
        iconSizeDp = 12f, horizontalPaddingDp = 0f, verticalPaddingDp = 0f, singleLine = true)
    private val unreadBadge = NativeBadge(context, palette, style)
    private val starredBadge = NativeBadge(context, palette, style)
    private val unreadIcon = ContextCompat.getDrawable(context, R.drawable.ic_unread_dot)
    private val starredIcon = ContextCompat.getDrawable(context, Icons.Filled.Star)
    private val format = NumberFormat.getIntegerInstance(resources.configuration.locales[0])

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        addView(unreadBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(starredBadge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(unread: Int, starred: Int, unreadForm: Int?, starredForm: Int?) {
        unreadBadge.visibility = if (unread > 0) VISIBLE else GONE
        starredBadge.visibility = if (starred > 0) VISIBLE else GONE
        if (unread > 0) unreadBadge.setContent(unreadIcon, countLabel(unread, unreadForm))
        if (starred > 0) starredBadge.setContent(starredIcon, countLabel(starred, starredForm))
    }

    private fun countLabel(count: Int, projected: Int?): String = when (projected ?: when {
        count > 1000 -> 3
        count > 99 -> 2
        else -> 1
    }) {
        3 -> context.getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_1_000)
        2 -> context.getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_99)
        else -> format.format(count)
    }
}
