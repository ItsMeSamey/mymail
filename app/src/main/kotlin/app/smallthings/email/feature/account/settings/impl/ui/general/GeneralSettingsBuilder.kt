package app.smallthings.email.feature.account.settings.impl.ui.general

import android.graphics.drawable.Drawable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import app.smallthings.email.feature.account.settings.impl.ui.general.components.AvatarImageSelection
import app.smallthings.email.feature.account.settings.impl.ui.general.components.bindAvatarImageSelection
import app.smallthings.email.feature.account.settings.impl.ui.general.components.bindGeneralSettingsProfileView
import app.smallthings.email.feature.account.settings.impl.ui.general.components.GeneralSettingsProfileView

/**
 * Builds the General Settings from [State].
 */
internal class GeneralSettingsBuilder(
    private val resources: StringsResourceManager,
    private val accountColors: ImmutableList<Int>,
    private val iconCatalog: AvatarIconCatalog<AvatarIcon<Drawable>>,
) : GeneralSettingsContract.SettingsBuilder {

    override fun build(
        accountId: AccountId,
        state: State,
        onEvent: (Event) -> Unit,
        onOpenAvatarEditor: (AvatarEditorTarget) -> Unit,
    ): Settings {
        val settings = mutableListOf<Setting>()

        settings += profile(
            color = (state.color.value ?: 0),
            avatar = state.avatar ?: Avatar.Icon(
                accountId = accountId,
                name = iconCatalog.defaultIcon.id,
            ),
        )

        settings += avatarMode(state.avatar, onOpenAvatarEditor)

        when (val avatar = state.avatar) {
            is Avatar.Monogram -> settings += avatarMonogram(avatar.value, onOpenAvatarEditor)

            is Avatar.Image -> settings += avatarImage(
                onSelectImageClick = { onEvent(Event.OnSelectAvatarImageClick) },
            )

            is Avatar.Icon -> settings += avatarIcon(avatar, onOpenAvatarEditor)

            null -> Unit
        }

        settings += color(color = state.color.value ?: 0)

        return settings.toImmutableList()
    }

    private fun profile(
        color: Int,
        avatar: Avatar,
    ): Setting = SettingDecoration.Custom(
        id = GeneralSettingId.PROFILE,
        bindUi = { existingView, context ->
            bindGeneralSettingsProfileView(existingView, context, color, avatar)
        },
    ) { context ->
        GeneralSettingsProfileView(
            color = color,
            avatar = avatar,
            context = context,
        )
    }

    private fun color(
        color: Int,
    ): Setting = SettingValue.Color(
        id = GeneralSettingId.COLOR,
        title = { resources.stringResource(R.string.account_settings_general_color_title) },
        description = { resources.stringResource(R.string.account_settings_general_color_description) },
        icon = { null },
        value = color,
        colors = accountColors,
    )

    private fun avatarImage(
        onSelectImageClick: () -> Unit,
    ): Setting = SettingDecoration.Custom(
        id = GeneralSettingId.AVATAR_IMAGE,
        bindUi = { existingView, context ->
            bindAvatarImageSelection(existingView, context, onSelectImageClick)
        },
    ) { context ->
        AvatarImageSelection(
            context = context,
            onSelectImageClick = onSelectImageClick,
        )
    }

    private fun avatarIcon(avatar: Avatar.Icon, open: (AvatarEditorTarget) -> Unit): Setting {
        // Preserve exact stored IDs for this preview, including the existing
        // default fallback when a differently cased ID is not an exact match.
        val selectedId = avatar.name.takeIf(iconCatalog::contains) ?: iconCatalog.defaultIcon.id
        val icons = iconCatalog.all()
        val selected = icons.firstOrNull { it.id == selectedId } ?: icons.first { it.id == iconCatalog.defaultIcon.id }
        return SettingValue.ActionText(
            id = GeneralSettingId.AVATAR_ICON,
            title = { resources.stringResource(R.string.account_settings_general_avatar_icon_title) },
            icon = { selected.icon },
            value = "",
            onClick = { open(AvatarEditorTarget.ICON) },
        )
    }

    private fun avatarMonogram(value: String, open: (AvatarEditorTarget) -> Unit): Setting = SettingValue.ActionText(
        id = GeneralSettingId.AVATAR_MONOGRAM,
        title = { resources.stringResource(R.string.account_settings_general_avatar_monogram_title) },
        value = value,
        onClick = { open(AvatarEditorTarget.MONOGRAM) },
    )

    private fun avatarMode(avatar: Avatar?, open: (AvatarEditorTarget) -> Unit): Setting {
        val selected = when (avatar) {
            is Avatar.Monogram, null -> AVATAR_MODES[0]
            is Avatar.Icon -> AVATAR_MODES[1]
            is Avatar.Image -> AVATAR_MODES[2]
        }
        fun bind(view: SettingsSegments) {
            view.bind(
                AVATAR_MODES.map { it.id to resources.stringResource(it.label) },
                selected.id,
                enabled = true,
            ) { id ->
                AVATAR_MODES.firstOrNull { it.id == id }?.let { open(it.target) }
            }
        }
        return SettingDecoration.Custom(GeneralSettingId.AVATAR_OPTIONS, bindUi = { view, context ->
            if (view is SettingsSegments && view.context === context) {
                bind(view)
                true
            } else false
        }) { context -> SettingsSegments(context).also(::bind) }
    }

    private data class AvatarMode(val id: String, val label: Int, val target: AvatarEditorTarget)

    private companion object {
        // Native visual/focus order: monogram, icon, image.
        val AVATAR_MODES = listOf(
            AvatarMode("avatar_monogram", R.string.account_settings_general_avatar_option_monogram, AvatarEditorTarget.MONOGRAM),
            AvatarMode("avatar_icon", R.string.account_settings_general_avatar_option_icon, AvatarEditorTarget.ICON),
            AvatarMode("avatar_image", R.string.account_settings_general_avatar_option_image, AvatarEditorTarget.IMAGE),
        )
    }
}
