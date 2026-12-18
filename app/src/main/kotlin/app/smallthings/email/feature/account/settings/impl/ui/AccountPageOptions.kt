package app.smallthings.email.feature.account.settings.impl.ui

import app.smallthings.email.android.R
import app.smallthings.email.core.common.resources.StringsResourceManager
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
import kotlinx.collections.immutable.toImmutableList
import net.thunderbird.components.core.logging.Logger

/** Static pages only; the localized label is read lazily for the current locale. */
internal class AccountPageOptions private constructor(
    private val field: String,
    private val options: Map<String, Int>,
) {
    fun option(id: String, resources: StringsResourceManager): SelectOption {
        val label = options[id] ?: error("Invalid $field value: $id")
        return SelectOption(id) { resources.stringResource(label) }
    }

    fun choices(resources: StringsResourceManager) = options.keys.map { option(it, resources) }.toImmutableList()

    companion object {
        val reading: AccountPageOptions
        val search: AccountPageOptions

        init {
            val rows = SettingsSearchNative.accountV1(5).lineSequence().filter { it.isNotEmpty() }
                .map { it.split('\t') }.groupBy { it.first() }
            fun page(key: String, field: String, count: Int): AccountPageOptions {
                val source = rows.getValue(key)
                val options = source.associate { it[1] to label(it[2]) }
                check(source.size == count && options.size == count)
                return AccountPageOptions(field, options)
            }
            reading = page("reading", "showPictures", 3)
            search = page("search", "serverSearchLimit", 8)
        }

        private fun label(key: String): Int = when (key) {
            "account_settings_show_pictures_never" -> R.string.account_settings_show_pictures_never
            "account_settings_show_pictures_only_from_contacts" -> R.string.account_settings_show_pictures_only_from_contacts
            "account_settings_show_pictures_always" -> R.string.account_settings_show_pictures_always
            "account_settings_remote_search_num_results_entries_10" -> R.string.account_settings_remote_search_num_results_entries_10
            "account_settings_remote_search_num_results_entries_25" -> R.string.account_settings_remote_search_num_results_entries_25
            "account_settings_remote_search_num_results_entries_50" -> R.string.account_settings_remote_search_num_results_entries_50
            "account_settings_remote_search_num_results_entries_100" -> R.string.account_settings_remote_search_num_results_entries_100
            "account_settings_remote_search_num_results_entries_250" -> R.string.account_settings_remote_search_num_results_entries_250
            "account_settings_remote_search_num_results_entries_500" -> R.string.account_settings_remote_search_num_results_entries_500
            "account_settings_remote_search_num_results_entries_1000" -> R.string.account_settings_remote_search_num_results_entries_1000
            "account_settings_remote_search_num_results_entries_all" -> R.string.account_settings_remote_search_num_results_entries_all
            else -> error("Unknown account page label")
        }
    }
}

internal fun Logger.accountPageError(tag: String, failure: AccountSettingError) {
    when (failure) {
        is AccountSettingError.NotFound -> error(tag = tag, message = { failure.message })
        is AccountSettingError.StorageError -> error(tag = tag, message = { failure.message })
        is AccountSettingError.UnsupportedFormat -> error(tag = tag, message = { failure.message })
    }
}
