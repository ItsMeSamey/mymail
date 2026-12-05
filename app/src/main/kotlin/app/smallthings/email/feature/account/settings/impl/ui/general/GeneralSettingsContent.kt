package app.smallthings.email.feature.account.settings.impl.ui.general

import android.content.Context
import android.view.View
import kotlinx.collections.immutable.toImmutableList
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.feature.account.settings.impl.ui.bindWithSettingTransition
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State

internal fun GeneralSettingsContent(
    context: Context,
    accountId: AccountId,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
    onOpenAvatarEditor: (AvatarEditorTarget) -> Unit = {},
): View = bindWithSettingTransition(existingView, state.avatar?.javaClass ?: Unit) {
    val settings = builder.build(accountId = accountId, state = state, onEvent = onEvent).map { setting ->
        when {
            setting.id == GeneralSettingId.AVATAR_OPTIONS && setting is SettingValue.SegmentedButton<*> ->
                orderedAvatarOptions(setting)
            setting.id == GeneralSettingId.AVATAR_MONOGRAM && setting is SettingValue.Text ->
                SettingValue.ActionText(
                    id = setting.id,
                    title = setting.title,
                    value = setting.value,
                    onClick = { onOpenAvatarEditor(AvatarEditorTarget.MONOGRAM) },
                )
            setting.id == GeneralSettingId.AVATAR_ICON && setting is SettingValue.IconList ->
                SettingValue.ActionText(
                    id = setting.id,
                    title = setting.title,
                    icon = setting.value.icon,
                    value = "",
                    onClick = { onOpenAvatarEditor(AvatarEditorTarget.ICON) },
                )
            else -> setting
        }
    }.toImmutableList()
    provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_general_avatar_title),
        subtitle = state.subtitle,
        settings = settings,
        onSettingValueChange = { setting ->
            if (setting is SettingValue.SegmentedButton<*> && setting.id == GeneralSettingId.AVATAR_OPTIONS) {
                avatarTarget(setting.value.value)?.let(onOpenAvatarEditor)
            } else if (setting is SettingValue.Color && setting.id == GeneralSettingId.COLOR) {
                onEvent(Event.OnColorChange(setting.value))
            }
        },
        onBack = { onEvent(Event.OnBackPressed) },
    )
}

private fun <T> orderedAvatarOptions(setting: SettingValue.SegmentedButton<T>) = setting.copy(
    options = setting.options.sortedBy { avatarTarget(it.value)?.ordinal }.toImmutableList(),
)

private fun avatarTarget(value: Any?): AvatarEditorTarget? = when (value) {
    is Avatar.Monogram -> AvatarEditorTarget.MONOGRAM
    is Avatar.Icon -> AvatarEditorTarget.ICON
    is Avatar.Image -> AvatarEditorTarget.IMAGE
    else -> null
}
