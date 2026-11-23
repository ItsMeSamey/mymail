package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import android.view.View
import smallthingz.ui.components.NativeGroupLayout
import android.widget.ImageView
import app.smallthings.email.compat.feature.onboarding.permissions.R
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.UiPermissionState
import smallthingz.ui.components.NativeDetailCardMarker
import smallthingz.ui.components.NativePermissionRow
import smallthingz.ui.text.NativeTypographyRole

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
    private val glyph = ImageView(context).apply {
        setImageResource(icon)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val marker = NativeDetailCardMarker(
        context = context,
        textStyle = style.appearance.typography[NativeTypographyRole.LABEL_LARGE],
        density = style.environment.textDensity,
        resolver = style.environment.fontResolver,
        style = style.appearance.detailCards,
        glyph = glyph,
        onGlyphTint = { glyph.setColorFilter(it) },
    )
    private val row = NativePermissionRow(
        context = context,
        titleStyle = style.appearance.typography[NativeTypographyRole.TITLE_MEDIUM],
        bodyStyle = style.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        density = style.environment.textDensity,
        resolver = style.environment.fontResolver,
        marker = marker,
        trailing = trailing,
        style = style.appearance.detailCards,
    )
    val view = style.appearance.detailCards.createGroup(context).apply { addRow(row, NativeGroupLayout.LayoutParams(-1, -2)) }

    fun bind(next: UiPermissionState) {
        state = next
        val granted = next == UiPermissionState.Granted
        trailing.setImageResource(if (granted) R.drawable.onboarding_permissions_check
            else R.drawable.onboarding_permissions_request)
        trailing.setColorFilter(if (granted) style.colors.primary else style.colors.onSurfaceVariant)
        view.setPalette(style.colors.field, style.colors.border)
        row.bindPermission(
            title = context.getString(title),
            body = context.getString(description),
            granted = granted,
            statusDescription = context.getString(if (granted) R.string.onboarding_permissions_status_allowed
                else if (next == UiPermissionState.Denied) R.string.onboarding_permissions_status_not_allowed
                else R.string.onboarding_permissions_status_optional),
            palette = style.colors,
            requestEnabled = !closed,
            requestLabel = context.getString(R.string.onboarding_permissions_allow_button),
            onRequest = if (closed) null else action,
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        row.cancelPendingInputEvents()
        bind(state)
    }
}
