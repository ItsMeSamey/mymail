package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.UiPermissionState
import org.smallthingz.ui.SettingsActionRow

/** The row only renders platform permission state supplied by the retained ViewModel. */
internal class PermissionBox(
    private val context: Context,
    private val style: PermissionStyle,
    private val title: Int,
    private val description: Int,
    icon: Int,
    private val action: () -> Unit,
) : AutoCloseable {
    private var closed = false
    private var state = UiPermissionState.Unknown
    private val trailing = ImageView(context).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val glyph = context.getDrawable(icon)?.mutate()
    val view = SettingsActionRow(context, AppCompatR.attr.isLightTheme).apply {
        setAccessory(trailing, FrameLayout.LayoutParams(style.dp(24), style.dp(24)))
    }

    fun bind(next: UiPermissionState) {
        state = next
        val granted = next == UiPermissionState.Granted
        trailing.setImageResource(if (granted) R.drawable.onboarding_permissions_check
            else R.drawable.onboarding_permissions_request)
        trailing.setColorFilter(if (granted) style.colors.primary else style.colors.onSurfaceVariant)
        val status = context.getString(if (granted) R.string.onboarding_permissions_status_allowed
            else if (next == UiPermissionState.Denied) R.string.onboarding_permissions_status_not_allowed
            else R.string.onboarding_permissions_status_optional)
        val label = context.getString(title)
        val summary = context.getString(description)
        view.bind(label, summary, glyph, if (!closed && !granted) action else null)
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        view.contentDescription = "$label, $summary"
        androidx.core.view.ViewCompat.setScreenReaderFocusable(view, true)
        androidx.core.view.ViewCompat.setStateDescription(view, status)
        if (!granted && !closed) {
            androidx.core.view.ViewCompat.replaceAccessibilityAction(view,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                context.getString(R.string.onboarding_permissions_allow_button)) { _, _ ->
                view.performClick()
            }
        } else {
            androidx.core.view.ViewCompat.removeAccessibilityAction(view, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
        }

    }

    override fun close() {
        if (closed) return
        closed = true
        view.cancelPendingInputEvents()
        bind(state)
    }
}
