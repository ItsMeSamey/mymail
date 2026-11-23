package app.smallthings.email.feature.account.settings.impl.ui.general.components

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow

internal fun GeneralSettingsProfileView(
    context: Context,
    name: String,
    email: String?,
    color: Int,
    avatar: Avatar,
): View = NativeAccountProfileView(context).apply { bind(name, email, color, avatar) }

internal fun bindGeneralSettingsProfileView(
    existingView: View,
    context: Context,
    name: String,
    email: String?,
    color: Int,
    avatar: Avatar,
): Boolean {
    val profile = existingView as? NativeAccountProfileView ?: return false
    if (profile.context !== context) return false
    profile.bind(name, email, color, avatar)
    return true
}

/** The settings profile retains its row and avatar while the shared recipe owns its surface. */
private class NativeAccountProfileView(context: Context) : FrameLayout(context) {
    private val initial = context.reverbUiEnvironment()
    private val recipe = initial.appearance.groupSurfaces.settingsGroup
    private val group = recipe.create(context)
    private val row = NativeSettingsRow(context, initial.colors.settingsControls)
    private val avatarView = NativeAvatarView(context)

    init {
        row.setAccessory(avatarView)
        group.addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(name: String, email: String?, color: Int, avatar: Avatar) {
        val ui = context.reverbUiEnvironment()
        recipe.bind(group, ui.colors)
        row.applyPalette(ui.colors.settingsControls)
        row.bind(title = name, detail = email)
        avatarView.bind(
            avatar = avatar,
            color = color,
            size = AvatarSize.LARGE,
            colors = AvatarColors(
                monogramSurface = ui.colors.settingsControls.surface,
                iconTint = accountProfileIconTint(
                    accountColor = color,
                    surfaceColor = ui.colors.settingsControls.surface,
                    preferredColor = ui.colors.settingsControls.content,
                ),
            ),
        )
    }
}

/** Preserve the profile helper contract while sharing its contrast policy with other account avatars. */
internal fun accountProfileIconTint(accountColor: Int, surfaceColor: Int, preferredColor: Int): Int =
    accountAvatarIconTint(accountColor, surfaceColor, preferredColor)
