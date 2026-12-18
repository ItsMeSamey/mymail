package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import kotlin.math.roundToInt
import app.smallthings.email.android.R as LegacyR

internal fun GeneralSettingsProfileView(
    context: Context,
    color: Int,
    avatar: Avatar,
): View = NativeAccountProfileView(context).apply { bind(color, avatar) }

internal fun bindGeneralSettingsProfileView(
    existingView: View,
    context: Context,
    color: Int,
    avatar: Avatar,
): Boolean {
    val profile = existingView as? NativeAccountProfileView ?: return false
    if (profile.context !== context) return false
    profile.bind(color, avatar)
    return true
}

private class NativeAccountProfileView(context: Context) : FrameLayout(context) {
    private val avatarView = NativeAvatarView(context).apply {
        contentDescription = context.getString(LegacyR.string.account_settings_avatar_preview)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    init {
        val density = resources.displayMetrics.density
        val diameter = (64 * density).roundToInt()
        setPaddingRelative(0, (12 * density).roundToInt(), 0, (8 * density).roundToInt())
        addView(avatarView, LayoutParams(diameter, diameter, Gravity.CENTER))
    }

    fun bind(color: Int, avatar: Avatar) {
        val colors = context.nativeSemanticPalette()
        avatarView.bind(
            avatar = avatar,
            color = color,
            size = AvatarSize.LARGE,
            colors = AvatarColors(
                monogramSurface = colors.surface,
                iconTint = accountAvatarIconTint(
                    accountColor = color,
                    surfaceColor = colors.surface,
                    preferredColor = colors.onSurface,
                ),
            ),
        )
    }
}
