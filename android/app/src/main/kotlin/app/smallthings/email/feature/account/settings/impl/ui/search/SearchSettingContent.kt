package app.smallthings.email.feature.account.settings.impl.ui.search

import android.content.Context
import android.view.View
import app.smallthings.email.android.R
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.feature.account.settings.impl.ui.AccountPageOptions
import kotlinx.collections.immutable.persistentListOf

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

class SearchSettingBuilder(
    private val resources: StringsResourceManager,
) : SearchSettingsContract.SettingsBuilder {
    private val options = AccountPageOptions.search.choices(resources)

    override fun build(
        state: SearchSettingsContract.State,
        onEvent: (SearchSettingsContract.Event) -> Unit,
    ): Settings = persistentListOf(
        SettingValue.Select(
            id = SearchSettingId.SERVER_SEARCH_LIMIT,
            title = { resources.stringResource(R.string.account_settings_remote_search_num_label) },
            description = { null },
            icon = { null },
            value = state.serverSearchLimit,
            options = options,
        ),
    )
}

@Suppress("MagicNumber")
enum class ServerSearchLimit(val count: Int) {
    ALL(0),
    TEN(10),
    TWENTY_FIVE(25),
    FIFTY(50),
    HUNDRED(100),
    TWO_HUNDRED_FIFTY(250),
    FIVE_HUNDRED(500),
    THOUSAND(1000),
}

object SearchSettingId {
    const val SERVER_SEARCH_LIMIT = "server_search_limit"
}

interface SearchSettingsContract {
    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val subtitle: String? = null,
        val serverSearchLimit: SelectOption,
    )

    sealed interface Event {
        data object OnBackPressed : Event
        data class OnServerSearchLimitChange(val serverSearchLimit: Int) : Event
    }

    sealed interface Effect {
        object NavigateBack : Effect
    }

    fun interface SettingsBuilder {
        fun build(
            state: State,
            onEvent: (Event) -> Unit,
        ): Settings
    }
}
