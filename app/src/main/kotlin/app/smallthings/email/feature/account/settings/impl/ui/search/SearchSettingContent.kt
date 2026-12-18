package app.smallthings.email.feature.account.settings.impl.ui.search

import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.android.R
import android.content.Context
import android.view.View

internal fun SearchSettingContent(
    context: Context,
    state: SearchSettingsContract.State,
    onEvent: (SearchSettingsContract.Event) -> Unit,
    provider: SettingViewProvider,
    builder: SearchSettingsContract.SettingsBuilder,
    existingView: View? = null,
): View = provider.bindView(
    existingView = existingView,
    context = context,
    title = context.getString(R.string.account_settings_search_action),
    subtitle = state.subtitle,
    settings = builder.build(state = state, onEvent = onEvent),
    onSettingValueChange = { setting ->
        if (setting is SettingValue.Select) onEvent(SearchSettingsContract.Event.OnServerSearchLimitChange(setting.value.id.toInt()))
    },
    onBack = { onEvent(SearchSettingsContract.Event.OnBackPressed) },
)
