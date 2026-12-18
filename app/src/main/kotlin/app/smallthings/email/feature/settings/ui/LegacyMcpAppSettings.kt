package app.smallthings.email.legacy.ui.settings

import android.content.res.Resources
import androidx.preference.PreferenceDataStore
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.core.preference.network.NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.legacy.ui.settings.general.SettingsSearchNative
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.api.McpSettingDefinition
import app.smallthings.email.feature.mcp.api.McpSettingDefinition.Kind
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.api.McpSettingException.Reason
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore

internal class LegacyMcpAppSettings(
    private val general: () -> GeneralSettingsDataStore,
    private val accounts: LegacyAccountManager,
    private val factory: AccountSettingsDataStoreFactory,
    private val resources: Resources,
) : McpAppSettings {
    override fun keys(accountId: String?): List<String> {
        if (accountId != null) account(accountId)
        return schema(accountId).keys.sorted()
    }

    override fun describe(accountId: String?, key: String): McpSettingDefinition {
        if (accountId != null) account(accountId)
        val definition = when (val field = field(accountId, key)) {
            Setting.FixedOn -> McpSettingDefinition(Kind.BOOLEAN, writable = false, choices = listOf("true"))
            is Setting.Fixed -> McpSettingDefinition(field.kind, writable = false, choices = listOf(field.value))
            Setting.ReadOnlyToggle -> McpSettingDefinition(Kind.BOOLEAN, writable = false)
            Setting.Toggle -> McpSettingDefinition(Kind.BOOLEAN, writable = true)
            is Setting.Choice -> McpSettingDefinition(Kind.CHOICE, writable = field.writable, choices = choices(field))
            is Setting.Integer -> McpSettingDefinition(Kind.INTEGER, writable = true, range = field.range)
            is Setting.Text -> McpSettingDefinition(Kind.TEXT, writable = true, maxLength = field.maxLength)
            is Setting.MultiChoice -> McpSettingDefinition(
                Kind.MULTI_CHOICE, writable = true, choices = resources.getStringArray(field.array).toList(),
            )
        }
        if (accountId == null && key == StorageLimitKey.EXPIRED_PREVIEWS.key) {
            return definition.copy(description = "Target in MiB for expired temporary attachment previews. Zero disables this cleanup.")
        }
        if (accountId == null && key == StorageLimitKey.RENDERED_MESSAGES.key) {
            return definition.copy(description = "Maximum disk use in MiB for saved message layouts. Zero clears the cache and disables future writes.")
        }
        return if (accountId == null && StorageLimitKey.fromKey(key)?.isMailCacheTarget == true) {
            definition.copy(description = "A nonzero target in MiB allows cleanup of existing cached IMAP copies. " +
                "They can be downloaded again only while the server retains them. Zero turns cleanup off.")
        } else definition
    }

    override fun read(accountId: String?, key: String): String {
        val field = field(accountId, key)
        return readValue(store(accountId), key, field)
    }

    private fun readValue(store: PreferenceDataStore, key: String, field: Setting): String =
        when (field) {
            Setting.FixedOn -> "true"
            is Setting.Fixed -> field.value
            Setting.Toggle, Setting.ReadOnlyToggle -> store.getBoolean(key, false).toString()
            is Setting.Integer -> store.getInt(key, 0).toString()
            is Setting.MultiChoice -> store.getStringSet(key, emptySet()).orEmpty().sorted().joinToString(",")
            else -> checkNotNull(store.getString(key, null))
        }

    override fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String): String {
        val field = field(accountId, key)
        if (field == Setting.FixedOn && value != "true") throw McpSettingException(Reason.FIXED_SETTING)
        val valid = when (field) {
            Setting.FixedOn -> true
            is Setting.Fixed, Setting.ReadOnlyToggle -> throw McpSettingException(Reason.FIXED_SETTING)
            Setting.Toggle -> value == "true" || value == "false"
            is Setting.Choice -> {
                if (!field.writable) throw McpSettingException(Reason.FIXED_SETTING)
                value in choices(field)
            }
            is Setting.Integer -> value.toIntOrNull()?.let { it in field.range } == true
            is Setting.MultiChoice -> {
                val choices = resources.getStringArray(field.array)
                val selected = parseSelection(value)
                selected.distinct().size == selected.size && selected.all { it in choices }
            }
            is Setting.Text -> value.length <= field.maxLength && value.none { it.isISOControl() }
        }
        if (!valid) throw McpSettingException(Reason.INVALID_VALUE)
        if (accountId != null) account(accountId)
        return commit {
            val store = store(accountId)
            when (field) {
                Setting.FixedOn -> Unit
                is Setting.Fixed, Setting.ReadOnlyToggle -> error("Read-only setting reached commit")
                Setting.Toggle -> store.putBoolean(key, value.toBooleanStrict())
                is Setting.Integer -> store.putInt(key, value.toInt())
                is Setting.MultiChoice -> store.putStringSet(key, parseSelection(value).toMutableSet())
                else -> store.putString(key, value)
            }
            if (accountId == null) readValue(store, key, field) else read(accountId, key)
        }
    }

    private fun choices(field: Setting.Choice): List<String> =
        when (field) {
            is Setting.Choice.Resource -> resources.getStringArray(field.array).toList()
            is Setting.Choice.Values -> field.values
        }

    private fun parseSelection(value: String) = if (value.isEmpty()) emptyList() else value.split(',')

    private fun field(accountId: String?, key: String): Setting {
        // Older clients may still address the retired list of direct reader shortcuts.
        if (accountId == null && key == "messageview_visible_refile_actions") return Setting.Fixed(Kind.MULTI_CHOICE, "delete")
        return schema(accountId)[key] ?: throw McpSettingException(Reason.UNSUPPORTED_SETTING)
    }

    private fun schema(accountId: String?) = if (accountId == null) generalSettings else accountSettings

    private fun account(id: String) =
        accounts.findById(AccountIdFactory.of(id)) ?: throw McpSettingException(Reason.UNKNOWN_ACCOUNT)

    private fun store(accountId: String?): PreferenceDataStore =
        if (accountId == null) general() else factory.create(account(accountId), saveImmediately = true)
}

private sealed interface Setting {
    data object FixedOn : Setting
    data class Fixed(val kind: Kind, val value: String) : Setting
    data object ReadOnlyToggle : Setting
    data object Toggle : Setting
    sealed interface Choice : Setting {
        val writable: Boolean get() = true

        data class Resource(val array: Int, override val writable: Boolean = true) : Choice
        data class Values(val values: List<String>) : Choice
    }
    data class Text(val maxLength: Int) : Setting
    data class Integer(val range: IntRange) : Setting
    data class MultiChoice(val array: Int) : Setting
}

private val generalSettings = catalog(2, 37)
private val accountSettings = catalog(3, 35)

// Decode only trusted, versioned descriptors. No reflective resource lookup,
// implicit UI enumeration or fallback for unknown types.
private fun catalog(section: Int, expected: Int): Map<String, Setting> = buildMap {
    for (line in SettingsSearchNative.accountV1(section).lineSequence().filter { it.isNotEmpty() }) {
        val (key, descriptor) = line.split('\t').also { check(it.size == 2) }
        val parts = descriptor.split(':')
        val arity = when (parts[0]) {
            "integer", "fixed" -> 3
            "text", "choice", "view" -> 2
            else -> 1
        }
        check(parts.size == arity)
        val field = when (parts[0]) {
            "on" -> Setting.FixedOn
            "readonly" -> Setting.ReadOnlyToggle
            "toggle" -> Setting.Toggle
            "integer" -> Setting.Integer(parts[1].toInt()..parts[2].toInt())
            "text" -> Setting.Text(parts[1].toInt())
            "confirm" -> Setting.MultiChoice(R.array.confirm_action_values)
            "storage" -> Setting.Choice.Values(StorageLimits.CHOICES_MIB.map(Int::toString))
            "images" -> Setting.Choice.Values(NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB.sorted().map(Int::toString))
            "choice", "view" -> Setting.Choice.Resource(arrayId(parts[1]), writable = parts[0] == "choice")
            "delete-name" -> Setting.Fixed(Kind.CHOICE, FixedAccountSettings.DELETE_POLICY.name)
            "fixed" -> {
                val kind = when (parts[1]) {
                    "BOOLEAN" -> Kind.BOOLEAN
                    "CHOICE" -> Kind.CHOICE
                    "TEXT" -> Kind.TEXT
                    else -> error("Unknown fixed setting")
                }
                Setting.Fixed(kind, FixedAccountSettings.storageValues.getValue(parts[2]))
            }
            else -> error("Unknown setting descriptor")
        }
        check(put(key, field) == null)
    }
    check(size == expected)
}

private fun arrayId(name: String): Int = when (name) {
    "font_values" -> R.array.font_values
    "message_list_date_time_format_values" -> R.array.message_list_date_time_format_values
    "theme_values" -> R.array.theme_values
    "preview_lines_values" -> R.array.preview_lines_values
    "swipe_action_values" -> R.array.swipe_action_values
    "post_remove_navigation_values" -> R.array.post_remove_navigation_values
    "post_mark_as_unread_navigation_values" -> R.array.post_mark_as_unread_navigation_values
    "show_pictures_values" -> R.array.show_pictures_values
    "check_frequency_values" -> R.array.check_frequency_values
    "expunge_policy_values" -> R.array.expunge_policy_values
    "push_limit_values" -> R.array.push_limit_values
    "quote_style_values" -> R.array.quote_style_values
    "remote_search_num_results_values" -> R.array.remote_search_num_results_values
    else -> error("Unknown setting resource")
}
