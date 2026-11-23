package app.smallthings.email.feature.account.settings.impl.ui.search

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.feature.account.settings.R
import android.content.Context
import android.view.View
import app.smallthings.email.feature.account.settings.impl.ui.nativeRemoveAccountAction

internal fun SearchSettingContent(
    context: Context,
    state: SearchSettingsContract.State,
    onEvent: (SearchSettingsContract.Event) -> Unit,
    onAccountRemove: () -> Unit,
    provider: SettingViewProvider,
    appNameProvider: AppNameProvider,
    builder: SearchSettingsContract.SettingsBuilder,
    existingView: View? = null,
): View = provider.bindView(
        existingView = existingView,
        context = context,
        title = context.getString(R.string.account_settings_search_action),
        subtitle = state.subtitle,
        settings = builder.build(state = state, onEvent = onEvent),
        onSettingValueChange = { setting -> handleSettingChange(setting, onEvent) },
        onBack = { onEvent(SearchSettingsContract.Event.OnBackPressed) },
        actions = listOf(nativeRemoveAccountAction(context, state.subtitle, appNameProvider, onAccountRemove)),
    )

private fun handleSettingChange(
    setting: Setting,
    onEvent: (SearchSettingsContract.Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Select -> onEvent(
            SearchSettingsContract.Event.OnServerSearchLimitChange(setting.value.id.toInt()),
        )

        else -> Unit
    }
}
