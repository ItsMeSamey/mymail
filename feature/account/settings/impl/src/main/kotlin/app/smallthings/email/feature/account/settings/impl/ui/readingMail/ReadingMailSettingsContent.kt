package app.smallthings.email.feature.account.settings.impl.ui.readingMail

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.readingMail.ReadingMailSettingsContract.State
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun ReadingMailSettingsContent(
    context: Context,
    state: State,
    onEvent: (Event) -> Unit,
    onAccountRemove: () -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    appNameProvider: AppNameProvider,
    existingView: View? = null,
): View = provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_reading_mail),
        subtitle = state.subtitle,
        settings = builder.build(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
        actions = listOf(nativeRemoveAccountAction(context, state.subtitle, appNameProvider, onAccountRemove)),
    )

private fun handleSettingChange(
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Switch -> onEvent(Event.OnIsMarkMessageAsReadOnViewToggle(setting.value))
        is SettingValue.Select -> onEvent(Event.OnShowPicturesChange(setting.value))
        else -> Unit
    }
}
