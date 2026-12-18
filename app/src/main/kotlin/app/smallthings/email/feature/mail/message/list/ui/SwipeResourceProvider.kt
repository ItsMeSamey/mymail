package app.smallthings.email.legacy.ui.messagelist

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.res.ResourcesCompat
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeColorRoles
import app.smallthings.email.core.ui.theme.api.nativeHarmonizeWithPrimary
import app.smallthings.email.core.common.action.SwipeAction

internal class SwipeActionConfig(
    val foregroundColor: Int, val backgroundColor: Int,
    val icon: Drawable?, val iconToggled: Drawable?,
    val actionName: String, val actionNameToggled: String?,
)

/** Only the platform resources for each Rust command, including Android's localized names. */
class SwipeResourceProvider(private val context: Context) {
    internal fun resolve(action: SwipeAction): SwipeActionConfig = when (action) {
        SwipeAction.None -> error("No resources for a disabled direction")
        SwipeAction.ToggleSelection -> bind(
            R.attr.messageListSwipeSelectColor, R.drawable.ic_check_circle, R.string.swipe_action_select,
            R.string.swipe_action_deselect,
        )
        SwipeAction.ToggleRead -> bind(
            R.attr.messageListSwipeToggleReadColor, R.drawable.ic_mark_email_read, R.string.swipe_action_mark_as_read,
            R.string.swipe_action_mark_as_unread, R.drawable.ic_mark_email_unread,
        )
        SwipeAction.ToggleStar -> bind(
            R.attr.messageListSwipeToggleStarColor, R.drawable.ic_star_filled, R.string.swipe_action_add_star,
            R.string.swipe_action_remove_star, R.drawable.ic_star,
        )
        SwipeAction.Archive -> bind(R.attr.messageListSwipeArchiveColor, R.drawable.ic_archive, R.string.swipe_action_archive)
        SwipeAction.ArchiveDisabled -> bind(
            R.attr.colorSurfaceContainerLowest, null, R.string.swipe_action_change_swipe_gestures,
        )
        SwipeAction.ArchiveSetupArchiveFolder -> bind(
            R.attr.colorSurfaceContainerLowest, R.drawable.ic_archive, R.string.swipe_action_archive_folder_not_set,
        )
        SwipeAction.Delete -> bind(R.attr.messageListSwipeDeleteColor, R.drawable.ic_delete, R.string.swipe_action_delete)
        SwipeAction.Spam -> bind(R.attr.messageListSwipeSpamColor, R.drawable.ic_report, R.string.swipe_action_spam)
        SwipeAction.Move -> bind(R.attr.messageListSwipeMoveColor, R.drawable.ic_drive_file_move, R.string.swipe_action_move)
    }

    private fun bind(
        @AttrRes color: Int, @DrawableRes icon: Int?, @StringRes name: Int,
        @StringRes otherName: Int? = null, @DrawableRes otherIcon: Int? = null,
    ): SwipeActionConfig {
        val tint = nativeHarmonizeWithPrimary(context, context.resolveColorAttribute(color))
        val roles = nativeColorRoles(context, tint)
        return SwipeActionConfig(
            roles.accent, roles.onAccent, icon?.let(context::loadDrawable), otherIcon?.let(context::loadDrawable),
            context.loadString(name), otherName?.let(context::loadString),
        )
    }
}

private fun Context.loadDrawable(@DrawableRes drawableResId: Int): Drawable {
    // mutate() is called to ensure that the drawable can be modified and doesn't affect other drawables
    return ResourcesCompat.getDrawable(resources, drawableResId, theme)!!.mutate()
}

fun Context.resolveColorAttribute(attrId: Int): Int {
    val typedValue = TypedValue()

    val found = theme.resolveAttribute(attrId, typedValue, true)
    if (!found) {
        error("Couldn't resolve attribute (${resources.getResourceName(attrId)}")
    }

    return typedValue.data
}

private fun Context.loadString(@StringRes stringResId: Int): String {
    return resources.getString(stringResId)
}
