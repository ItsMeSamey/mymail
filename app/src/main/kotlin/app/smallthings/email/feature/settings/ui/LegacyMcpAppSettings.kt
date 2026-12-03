package app.smallthings.email.legacy.ui.settings

import android.content.res.Resources
import androidx.preference.PreferenceDataStore
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.core.preference.network.NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.feature.mcp.api.McpSettingDefinition
import app.smallthings.email.feature.mcp.api.McpSettingDefinition.Kind
import app.smallthings.email.feature.mcp.api.McpSettingException
import app.smallthings.email.feature.mcp.api.McpSettingException.Reason
import app.smallthings.email.android.R
import app.smallthings.email.android.R as UiR
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.READER_REPLY_FORWARD_MODE_PREFERENCE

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
            Setting.Choice.Language -> {
                val supported = resources.getStringArray(R.array.supported_languages).toSet()
                resources.getStringArray(R.array.language_values).filter { it in supported }
            }
            is Setting.Choice.Resource -> resources.getStringArray(field.array).toList()
            is Setting.Choice.Values -> field.values
        }

    private fun parseSelection(value: String) = if (value.isEmpty()) emptyList() else value.split(',')

    private fun field(accountId: String?, key: String) =
        schema(accountId)[key] ?: throw McpSettingException(Reason.UNSUPPORTED_SETTING)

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

        data object Language : Choice
        data class Resource(val array: Int, override val writable: Boolean = true) : Choice
        data class Values(val values: List<String>) : Choice
    }
    data class Text(val maxLength: Int) : Setting
    data class Integer(val range: IntRange) : Setting
    data class MultiChoice(val array: Int) : Setting
}

private val generalSettings = StorageLimitKey.entries.filterNot { it == StorageLimitKey.EXPIRED_PREVIEWS }.associate { key ->
    key.key to Setting.Choice.Values(StorageLimits.CHOICES_MIB.map(Int::toString))
} + mapOf(
    NetworkSettingKey.RemoteImageCacheSizeMiB.value to Setting.Choice.Values(
        NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB.sorted().map(Int::toString),
    ),
    "show_unified_inbox" to Setting.FixedOn,
    "messagelist_show_correspondent_names" to Setting.Toggle,
    "messagelist_sender_above_subject" to Setting.Toggle,
    "messagelist_show_contact_name" to Setting.Toggle,
    "messagelist_show_contact_picture" to Setting.Toggle,
    "messagelist_colorize_missing_contact_pictures" to Setting.FixedOn,
    "threaded_view" to Setting.Toggle,
    "messageview_autofit_width" to Setting.Toggle,
    "privacy_incognito_keyboard" to Setting.Toggle,
    "language" to Setting.Choice.Language,
    "message_list_subject_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_list_sender_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_list_date_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_list_preview_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_account_name_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_sender_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_recipients_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_subject_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_date_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_compose_input_font" to Setting.Choice.Resource(UiR.array.font_values),
    "message_view_content_font_slider" to Setting.Integer(40..250),
    "confirm_actions" to Setting.MultiChoice(R.array.confirm_action_values),
    "messageview_visible_refile_actions" to Setting.MultiChoice(R.array.messageview_visible_refile_actions_values),
    "message_list_date_time_format" to Setting.Choice.Resource(UiR.array.message_list_date_time_format_values),
    "theme" to Setting.Choice.Resource(R.array.theme_values),
    "splitview_mode" to Setting.Choice.Resource(R.array.splitview_mode_values),
    "messagelist_preview_lines" to Setting.Choice.Resource(R.array.preview_lines_values),
    "swipe_action_left" to Setting.Choice.Resource(R.array.swipe_action_values),
    "swipe_action_right" to Setting.Choice.Resource(R.array.swipe_action_values),
    "post_remove_navigation" to Setting.Choice.Resource(R.array.post_remove_navigation_values),
    "post_mark_as_unread_navigation" to Setting.Choice.Resource(R.array.post_mark_as_unread_navigation_values),
    READER_REPLY_FORWARD_MODE_PREFERENCE to Setting.Choice.Resource(R.array.reader_reply_forward_mode_values),
)

private fun fixed(kind: Kind, storedKey: String) =
    Setting.Fixed(kind, FixedAccountSettings.storageValues.getValue(storedKey))

private val accountSettings = mapOf(
    "mark_message_as_read_on_view" to Setting.FixedOn,
    "mark_message_as_read_on_delete" to fixed(Kind.BOOLEAN, "markMessageAsReadOnDelete"),
    "account_sync_remote_deletetions" to Setting.ReadOnlyToggle,
    "always_show_cc_bcc" to fixed(Kind.BOOLEAN, "alwaysShowCcBcc"),
    "message_read_receipt" to fixed(Kind.BOOLEAN, "messageReadReceipt"),
    "default_quoted_text_shown" to fixed(Kind.BOOLEAN, "defaultQuotedTextShown"),
    "strip_signature" to fixed(Kind.BOOLEAN, "stripSignature"),
    "account_notify" to Setting.Toggle,
    "account_notify_self" to Setting.Toggle,
    "account_notify_contacts_mail_only" to fixed(Kind.BOOLEAN, "notifyContactsMailOnly"),
    "account_notify_sync" to fixed(Kind.BOOLEAN, "notifyMailCheck"),
    "openpgp_hide_sign_only" to Setting.Toggle,
    "openpgp_encrypt_subject" to Setting.Toggle,
    "openpgp_encrypt_all_drafts" to Setting.Toggle,
    "autocrypt_prefer_encrypt" to Setting.Toggle,
    "upload_sent_messages" to Setting.ReadOnlyToggle,
    "ignore_chat_messages" to fixed(Kind.BOOLEAN, "ignoreChatMessages"),
    "subscribed_folders_only" to Setting.Toggle,
    "account_hide_mail_client" to Setting.Toggle,
    "account_hide_timezone" to Setting.Toggle,
    "show_pictures_enum" to Setting.Choice.Resource(R.array.show_pictures_values),
    "account_display_count" to fixed(Kind.CHOICE, "displayCount"),
    "account_message_age" to fixed(Kind.CHOICE, "maximumPolledMessageAge"),
    "account_autodownload_size" to fixed(Kind.CHOICE, "maximumAutoDownloadMessageSize"),
    "account_check_frequency" to Setting.Choice.Resource(R.array.check_frequency_values),
    "delete_policy" to Setting.Fixed(Kind.CHOICE, FixedAccountSettings.DELETE_POLICY.name),
    "expunge_policy" to Setting.Choice.Resource(R.array.expunge_policy_values),
    "max_push_folders" to Setting.Choice.Resource(R.array.push_limit_values, writable = false),
    "idle_refresh_period" to fixed(Kind.CHOICE, "idleRefreshMinutes"),
    "message_format" to fixed(Kind.CHOICE, "messageFormat"),
    "quote_style" to Setting.Choice.Resource(R.array.quote_style_values),
    "account_remote_search_num_results" to Setting.Choice.Resource(R.array.remote_search_num_results_values),
    "chip_color" to Setting.Integer(Int.MIN_VALUE..Int.MAX_VALUE),
    "account_description" to Setting.Text(256),
    "account_quote_prefix" to fixed(Kind.TEXT, "quotePrefix"),
)
