package app.smallthings.email.feature.mail.message.list.internal.ui.component

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.TypedValue
import androidx.core.content.res.ResourcesCompat
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import com.google.android.material.color.ColorRoles
import com.google.android.material.color.MaterialColors
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.feature.mail.message.list.internal.R
import app.smallthings.email.feature.mail.message.list.ui.state.MessageItemUi

/** Reuses the source vector paths and action color roles instead of approximating swipe artwork. */
internal class NativeSwipeResources(private val context: Context) {
    private val colorCache = mutableMapOf<SwipeAction, ColorRoles>()
    private val iconCache = mutableMapOf<Pair<SwipeAction, Boolean>, Drawable?>()

    fun colors(action: SwipeAction): ColorRoles = colorCache.getOrPut(action) {
        val attribute = when (action) {
            SwipeAction.ToggleSelection -> R.attr.messageListSwipeSelectColor
            SwipeAction.ToggleRead -> R.attr.messageListSwipeToggleReadColor
            SwipeAction.ToggleStar -> R.attr.messageListSwipeToggleStarColor
            SwipeAction.Archive -> R.attr.messageListSwipeArchiveColor
            SwipeAction.Delete -> R.attr.messageListSwipeDeleteColor
            SwipeAction.Spam -> R.attr.messageListSwipeSpamColor
            SwipeAction.Move -> R.attr.messageListSwipeMoveColor
            SwipeAction.ArchiveDisabled, SwipeAction.ArchiveSetupArchiveFolder, SwipeAction.None ->
                com.google.android.material.R.attr.colorSurfaceContainerLowest
        }
        val value = TypedValue()
        val color = if (context.theme.resolveAttribute(attribute, value, true)) {
            if (value.resourceId != 0) context.getColor(value.resourceId) else value.data
        } else context.listPalette().surface
        MaterialColors.getColorRoles(context, MaterialColors.harmonizeWithPrimary(context, color))
    }

    fun icon(action: SwipeAction, message: MessageItemUi): Drawable? {
        val toggled = when (action) {
            SwipeAction.ToggleRead -> message.state == MessageItemUi.State.Read
            SwipeAction.ToggleStar -> message.starred
            else -> false
        }
        return iconCache.getOrPut(action to toggled) {
            val resource = when (action) {
                SwipeAction.None, SwipeAction.ArchiveDisabled -> null
                SwipeAction.ToggleSelection -> Icons.Outlined.CheckCircle
                SwipeAction.ToggleRead -> if (toggled) Icons.Outlined.MarkEmailUnread else Icons.Outlined.MarkEmailRead
                SwipeAction.ToggleStar -> if (toggled) Icons.Outlined.Star else Icons.Filled.Star
                SwipeAction.Archive, SwipeAction.ArchiveSetupArchiveFolder -> Icons.Outlined.Archive
                SwipeAction.Delete -> Icons.Outlined.Delete
                SwipeAction.Spam -> Icons.Outlined.Report
                SwipeAction.Move -> Icons.Outlined.DriveFileMove
            }
            resource?.let { ResourcesCompat.getDrawable(context.resources, it, context.theme)?.mutate() }
        }
    }
}
