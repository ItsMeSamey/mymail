package app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.advanced

import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.State
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsId
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun AdvancedFetchingMailSettingsContent(
    context: Context,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    existingView: View? = null,
): View = provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_push_advanced_title),
        subtitle = state.subtitle,
        settings = builder.buildAdvancedFetchingMailSettings(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
    )

private fun handleSettingChange(
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Switch -> {
            when (setting.id) {
                FetchingMailSettingsId.SYNC_SERVER_DELETIONS -> onEvent(
                    Event.OnSyncServerDeletionsToggle(setting.value),
                )

                FetchingMailSettingsId.MARK_AS_READ_WHEN_DELETED -> onEvent(
                    Event.OnMarkAsReadWhenDeletedToggle(setting.value),
                )

                else -> Unit
            }
        }

        is SettingValue.Select -> {
            when (setting.id) {
                FetchingMailSettingsId.MAX_FOLDER_TO_CHECK_WITH_PUSH -> {
                    onEvent(Event.OnMaxFolderToCheckWithPushChange(setting.value))
                }

                FetchingMailSettingsId.REFRESH_IDLE_CONNECTION -> {
                    onEvent(Event.OnRefreshIdleConnectionFrequencyChange(setting.value))
                }

                else -> Unit
            }
        }

        else -> Unit
    }
}
