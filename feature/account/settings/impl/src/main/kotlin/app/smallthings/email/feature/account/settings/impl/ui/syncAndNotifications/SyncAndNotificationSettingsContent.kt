package app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications

import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.syncAndNotifications.SyncAndNotificationSettingsContract.State
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun SyncAndNotificationSettingsContent(
    context: Context,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
): View = provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_notificaction_and_sync),
        subtitle = null,
        settings = builder.build(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
    )

private fun handleSettingChange(
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Select -> onEvent(Event.OnEnablePushNotificationChange(setting.value))
        else -> Unit
    }
}
