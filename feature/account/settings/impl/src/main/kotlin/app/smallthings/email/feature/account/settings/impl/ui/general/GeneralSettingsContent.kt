package app.smallthings.email.feature.account.settings.impl.ui.general

import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingValue.SegmentedButton.SegmentedButtonOption
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import android.content.Context
import app.smallthings.email.feature.account.settings.impl.ui.bindWithSettingTransition
import android.view.View

internal fun GeneralSettingsContent(
    context: Context,
    accountId: AccountId,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
): View = bindWithSettingTransition(existingView, state.avatar?.javaClass ?: Unit) {
    provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_general_avatar_title),
        subtitle = state.subtitle,
        settings = builder.build(accountId = accountId, state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(accountId, setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
    )
}

private fun handleSettingChange(
    accountId: AccountId,
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Text -> handleTextChange(accountId, setting, onEvent)
        is SettingValue.Color -> handleColorChange(setting, onEvent)
        is SettingValue.SegmentedButton<*> -> handleSegmentedChange(setting, onEvent)
        is SettingValue.IconList -> handleIconListChange(accountId, setting, onEvent)
        else -> Unit
    }
}

private fun handleTextChange(accountId: AccountId, setting: SettingValue.Text, onEvent: (Event) -> Unit) {
    when (setting.id) {
        GeneralSettingId.AVATAR_MONOGRAM -> onEvent(Event.OnAvatarChange(Avatar.Monogram(accountId, setting.value)))
        else -> Unit
    }
}

private fun handleColorChange(setting: SettingValue.Color, onEvent: (Event) -> Unit) {
    if (setting.id == GeneralSettingId.COLOR) {
        onEvent(Event.OnColorChange(setting.value))
    }
}

private fun handleSegmentedChange(setting: SettingValue.SegmentedButton<*>, onEvent: (Event) -> Unit) {
    when (setting.id) {
        GeneralSettingId.AVATAR_OPTIONS -> {
            @Suppress("UNCHECKED_CAST")
            val avatarOption = setting.value as SegmentedButtonOption<Avatar>
            onEvent(Event.OnAvatarChange(avatarOption.value))
        }

        GeneralSettingId.AVATAR_ICON -> {
            @Suppress("UNCHECKED_CAST")
            val iconOption = setting.value as SegmentedButtonOption<Avatar>
            onEvent(Event.OnAvatarChange(iconOption.value))
        }

        else -> Unit
    }
}

private fun handleIconListChange(
    accountId: AccountId,
    setting: SettingValue.IconList,
    onEvent: (Event) -> Unit,
) {
    when (setting.id) {
        GeneralSettingId.AVATAR_ICON -> {
            val iconOption = setting.icons.firstOrNull { it == setting.value }
            if (iconOption != null) {
                onEvent(
                    Event.OnAvatarChange(
                        Avatar.Icon(
                            accountId = accountId,
                            name = iconOption.id,
                        ),
                    ),
                )
            }
        }

        else -> Unit
    }
}
