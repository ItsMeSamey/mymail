package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import java.text.NumberFormat
import smallthingz.ui.common.ControlTheme
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.components.NativeAnchoredDropdown
import smallthingz.ui.components.NativeBadge
import smallthingz.ui.components.NativeBadgeStyle
import smallthingz.ui.components.NativeDecorativeIconView
import smallthingz.ui.components.NativeDropdownChoicePresentation
import smallthingz.ui.components.NativeDropdownOptionContent
import smallthingz.ui.components.NativeSurfaceStyle

/** Presents existing Home anchors through the shared explicit choice dropdown. */
internal class HomeDropdown(
    private val anchor: View,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) : AutoCloseable {
    private var dropdown: NativeAnchoredDropdown? = null
    val isShowing: Boolean get() = dropdown?.isShowing == true

    fun <T> show(
        content: DropdownContent<T>,
        presentation: NativeDropdownChoicePresentation<T>,
        showSelectionMark: Boolean = true,
        onTerminal: () -> Unit = {},
        onSelected: (T) -> Unit,
    ) {
        close()
        val host = anchor.rootView.findViewById<FrameLayout>(android.R.id.content)
        if (host == null || !admitsInput()) {
            onTerminal()
            return
        }
        val context = anchor.context
        val control = NativeAnchoredDropdown.forChoiceAnchor(context, host,
            ControlTheme.resolve(context, context.reverbUiEnvironment().darkTheme))
        dropdown = control
        fun retire() {
            if (dropdown === control) {
                dropdown = null
                onTerminal()
                onVisibilityChanged(false)
            }
        }
        val start = content.options.indexOf(content.selected)
        val choices = if (start > 0) content.copy(options = content.options.drop(start) + content.options.take(start)) else content
        val opened = control.openChoices(anchor, choices, presentation, showSelectionMark, onTerminal = ::retire) {
            if (dropdown === control && admitsInput()) onSelected(it)
        }
        if (!opened) retire() else if (dropdown === control) onVisibilityChanged(true)
    }

    fun admitsInput(): Boolean = anchor.isAttachedToWindow && anchor.isShown && anchor.hasWindowFocus() &&
        anchor.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    fun refresh() = dropdown?.refreshOptionContent()

    override fun close() {
        val current = dropdown ?: return
        dropdown = null
        try { current.close() } finally { onVisibilityChanged(false) }
    }
}

internal fun Context.homeOptionIcon(@DrawableRes icon: Int): View = NativeDecorativeIconView(
    this, requireNotNull(ContextCompat.getDrawable(this, icon)), reverbUiEnvironment().colors.ink,
)

internal fun Context.homeOptionContent(
    leading: View,
    unread: Int,
    starred: Int,
    previous: NativeDropdownOptionContent?,
): NativeDropdownOptionContent {
    val badge = if (unread > 0 || starred > 0) {
        (previous?.trailing as? HomeOptionCounts)?.also { it.bind(unread, starred) }
            ?: HomeOptionCounts(this).apply { bind(unread, starred) }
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

    fun bind(unread: Int, starred: Int) {
        unreadBadge.visibility = if (unread > 0) VISIBLE else GONE
        starredBadge.visibility = if (starred > 0) VISIBLE else GONE
        if (unread > 0) unreadBadge.setContent(unreadIcon, countLabel(unread))
        if (starred > 0) starredBadge.setContent(starredIcon, countLabel(starred))
    }

    private fun countLabel(count: Int): String = when {
        count > 1000 -> context.getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_1_000)
        count > 99 -> context.getString(R.string.navigation_drawer_dropdown_folder_item_badge_count_greater_than_99)
        else -> format.format(count)
    }
}
