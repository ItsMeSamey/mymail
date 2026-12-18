package app.smallthings.email.feature.account.settings.impl.ui.search

import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.settings.impl.ui.AccountPageOptions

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
