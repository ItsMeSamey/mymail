package app.smallthings.email.feature.account.settings.impl.ui.fetchingMail

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.SettingsBuilder
import app.smallthings.email.feature.account.settings.impl.ui.fetchingMail.FetchingMailSettingsContract.State
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun FetchingMailSettingsContent(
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
        title = context.getString(R.string.account_settings_fetching_mail),
        subtitle = state.subtitle,
        settings = builder.buildCoreFetchingMailSettings(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
        actions = listOf(nativeRemoveAccountAction(context, state.subtitle, appNameProvider, onAccountRemove)),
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
                FetchingMailSettingsId.LOCAL_FOLDER_SIZE -> {
                    onEvent(Event.OnLocalFolderSizeChange(setting.value))
                }

                FetchingMailSettingsId.SYNC_MESSAGE_FROM -> {
                    onEvent(Event.OnSyncMessageFromChange(setting.value))
                }

                FetchingMailSettingsId.FOLDER_POLL_FREQUENCY -> {
                    onEvent(Event.OnFolderPollFrequencyChange(setting.value))
                }

                FetchingMailSettingsId.WHEN_I_DELETE_A_MESSAGE -> {
                    onEvent(Event.OnWhenIDeleteAMessageChange(setting.value))
                }

                FetchingMailSettingsId.ERASE_DELETED_MESSAGE_ON_SERVER -> {
                    onEvent(Event.OnEraseDeletedMessageOnServerChange(setting.value))
                }

                FetchingMailSettingsId.FETCH_MESSAGE_UP_TO -> {
                    onEvent(Event.OnFetchMessageUpToChange(setting.value))
                }

                else -> Unit
            }
        }

        is SettingValue.Text -> {
            when (setting.id) {
                FetchingMailSettingsId.IN_COMING_SERVER -> {
                    onEvent(Event.OnInComingServerClick)
                }

                else -> Unit
            }
        }

        else -> Unit
    }
}
