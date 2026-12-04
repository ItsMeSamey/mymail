package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.view.View
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import java.text.NumberFormat
import org.smallthingz.ui.choiceIcon
import org.smallthingz.ui.ChoiceCounts
import org.smallthingz.ui.ChoiceDecoration

internal fun Context.homeOptionIcon(@DrawableRes icon: Int): View = choiceIcon(
    this, requireNotNull(ContextCompat.getDrawable(this, icon)), nativeThemeIsDark(),
)

internal fun Context.homeOptionContent(
    leading: View,
    unread: Int,
    starred: Int,
    previous: ChoiceDecoration?,
): ChoiceDecoration = homeOptionContent(leading, unread, starred, previous, null, null)

internal fun Context.homeOptionContent(
    leading: View,
    unread: Int,
    starred: Int,
    previous: ChoiceDecoration?,
    unreadForm: Int?,
    starredForm: Int?,
): ChoiceDecoration {
    val badge = if (unread > 0 || starred > 0) {
        (previous?.trailing as? ChoiceCounts ?: ChoiceCounts(this, nativeThemeIsDark(),
            ContextCompat.getDrawable(this, R.drawable.ic_unread_dot),
            ContextCompat.getDrawable(this, Icons.Filled.Star))).apply {
            bind(unread.takeIf { it > 0 }?.let { context.countLabel(it, unreadForm) },
                starred.takeIf { it > 0 }?.let { context.countLabel(it, starredForm) })
        }
    } else null
    val description = listOfNotNull(
        unread.takeIf { it > 0 }?.let { getString(R.string.home_folder_unread_count, it) },
        starred.takeIf { it > 0 }?.let { getString(R.string.home_folder_starred_count, it) },
    ).joinToString(", ").ifEmpty { null }
    return ChoiceDecoration(leading, badge, description)
}

private fun Context.countLabel(count: Int, projected: Int?): String {
    val form = projected ?: when {
        count > 1000 -> 3
        count > 99 -> 2
        else -> 1
    }
    return when (form) {
        3 -> getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_1_000)
        2 -> getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_99)
        else -> NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(count)
    }
}
