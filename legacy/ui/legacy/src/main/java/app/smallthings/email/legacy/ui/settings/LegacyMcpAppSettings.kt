package app.smallthings.email.legacy.ui.settings

import android.content.res.Resources
import androidx.preference.PreferenceDataStore
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.legacy.core.R
import app.smallthings.email.legacy.ui.R as UiR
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

    override fun read(accountId: String?, key: String): String {
        val field = field(accountId, key)
        val store = store(accountId)
        return when (field) {
            Setting.FixedOn, Setting.Toggle -> store.getBoolean(key, false).toString()
            is Setting.Integer -> store.getInt(key, 0).toString()
            is Setting.MultiChoice -> store.getStringSet(key, emptySet()).orEmpty().sorted().joinToString(",")
            else -> checkNotNull(store.getString(key, null))
        }
    }

    override fun write(accountId: String?, key: String, value: String, commit: (() -> String) -> String): String {
        val field = field(accountId, key)
        when (field) {
            Setting.FixedOn -> require(value == "true")
            Setting.Toggle -> require(value == "true" || value == "false")
            is Setting.Choice -> require(value in resources.getStringArray(field.array))
            is Setting.Integer -> require(value.toIntOrNull()?.let { it in field.range } == true)
            is Setting.MultiChoice -> {
                val choices = resources.getStringArray(field.array)
                val selected = parseSelection(value)
                require(selected.distinct().size == selected.size && selected.all { it in choices })
            }
            is Setting.Text -> require(value.length <= field.maxLength && value.none { it.isISOControl() })
        }
        return commit {
            val store = store(accountId)
            when (field) {
                Setting.FixedOn -> Unit
                Setting.Toggle -> store.putBoolean(key, value.toBooleanStrict())
                is Setting.Integer -> store.putInt(key, value.toInt())
                is Setting.MultiChoice -> store.putStringSet(key, parseSelection(value).toMutableSet())
                else -> store.putString(key, value)
            }
            read(accountId, key)
        }
    }

    private fun parseSelection(value: String) = if (value.isEmpty()) emptyList() else value.split(',')

    private fun field(accountId: String?, key: String) =
        requireNotNull(schema(accountId)[key]) { "Unsupported setting" }

    private fun schema(accountId: String?) = if (accountId == null) generalSettings else accountSettings

    private fun account(id: String) = requireNotNull(accounts.findById(AccountIdFactory.of(id))) { "Unknown account" }

    private fun store(accountId: String?): PreferenceDataStore =
        if (accountId == null) general() else factory.create(account(accountId), saveImmediately = true)
}

private sealed interface Setting {
    data object FixedOn : Setting
    data object Toggle : Setting
    data class Choice(val array: Int) : Setting
    data class Text(val maxLength: Int) : Setting
    data class Integer(val range: IntRange) : Setting
    data class MultiChoice(val array: Int) : Setting
}

private val generalSettings = mapOf(
    "show_unified_inbox" to Setting.Toggle,
    "messagelist_show_correspondent_names" to Setting.Toggle,
    "messagelist_sender_above_subject" to Setting.Toggle,
    "messagelist_show_contact_name" to Setting.Toggle,
    "messagelist_show_contact_picture" to Setting.Toggle,
    "messagelist_colorize_missing_contact_pictures" to Setting.Toggle,
    "messagelist_background_as_unread_indicator" to Setting.Toggle,
    "threaded_view" to Setting.Toggle,
    "messageview_autofit_width" to Setting.Toggle,
    "drawerExpandAllFolder" to Setting.Toggle,
    "privacy_incognito_keyboard" to Setting.Toggle,
    "language" to Setting.Choice(R.array.language_values),
    "message_list_subject_font" to Setting.Choice(UiR.array.font_values),
    "message_list_sender_font" to Setting.Choice(UiR.array.font_values),
    "message_list_date_font" to Setting.Choice(UiR.array.font_values),
    "message_list_preview_font" to Setting.Choice(UiR.array.font_values),
    "message_view_account_name_font" to Setting.Choice(UiR.array.font_values),
    "message_view_sender_font" to Setting.Choice(UiR.array.font_values),
    "message_view_recipients_font" to Setting.Choice(UiR.array.font_values),
    "message_view_subject_font" to Setting.Choice(UiR.array.font_values),
    "message_view_date_font" to Setting.Choice(UiR.array.font_values),
    "message_compose_input_font" to Setting.Choice(UiR.array.font_values),
    "message_view_content_font_slider" to Setting.Integer(40..250),
    "confirm_actions" to Setting.MultiChoice(R.array.confirm_action_values),
    "messageview_visible_refile_actions" to Setting.MultiChoice(R.array.messageview_visible_refile_actions_values),
    "message_list_date_time_format" to Setting.Choice(UiR.array.message_list_date_time_format_values),
    "theme" to Setting.Choice(R.array.theme_values),
    "splitview_mode" to Setting.Choice(R.array.splitview_mode_values),
    "messagelist_preview_lines" to Setting.Choice(R.array.preview_lines_values),
    "swipe_action_left" to Setting.Choice(R.array.swipe_action_values),
    "swipe_action_right" to Setting.Choice(R.array.swipe_action_values),
    "post_remove_navigation" to Setting.Choice(R.array.post_remove_navigation_values),
    "post_mark_as_unread_navigation" to Setting.Choice(R.array.post_mark_as_unread_navigation_values),
)

private val accountSettings = mapOf(
    "mark_message_as_read_on_view" to Setting.FixedOn,
    "mark_message_as_read_on_delete" to Setting.Toggle,
    "account_sync_remote_deletetions" to Setting.Toggle,
    "always_show_cc_bcc" to Setting.Toggle,
    "message_read_receipt" to Setting.Toggle,
    "default_quoted_text_shown" to Setting.Toggle,
    "strip_signature" to Setting.Toggle,
    "account_notify" to Setting.Toggle,
    "account_notify_self" to Setting.Toggle,
    "account_notify_contacts_mail_only" to Setting.Toggle,
    "account_notify_sync" to Setting.Toggle,
    "openpgp_hide_sign_only" to Setting.Toggle,
    "openpgp_encrypt_subject" to Setting.Toggle,
    "openpgp_encrypt_all_drafts" to Setting.Toggle,
    "autocrypt_prefer_encrypt" to Setting.Toggle,
    "upload_sent_messages" to Setting.Toggle,
    "ignore_chat_messages" to Setting.Toggle,
    "subscribed_folders_only" to Setting.Toggle,
    "account_hide_mail_client" to Setting.Toggle,
    "account_hide_timezone" to Setting.Toggle,
    "show_pictures_enum" to Setting.Choice(R.array.show_pictures_values),
    "account_display_count" to Setting.Choice(R.array.display_count_values),
    "account_message_age" to Setting.Choice(R.array.message_age_values),
    "account_autodownload_size" to Setting.Choice(R.array.autodownload_message_size_values),
    "account_check_frequency" to Setting.Choice(R.array.check_frequency_values),
    "delete_policy" to Setting.Choice(R.array.delete_policy_values),
    "expunge_policy" to Setting.Choice(R.array.expunge_policy_values),
    "max_push_folders" to Setting.Choice(R.array.push_limit_values),
    "idle_refresh_period" to Setting.Choice(R.array.idle_refresh_period_values),
    "message_format" to Setting.Choice(R.array.message_format_values),
    "quote_style" to Setting.Choice(R.array.quote_style_values),
    "account_remote_search_num_results" to Setting.Choice(R.array.remote_search_num_results_values),
    "chip_color" to Setting.Integer(Int.MIN_VALUE..Int.MAX_VALUE),
    "account_description" to Setting.Text(256),
    "account_quote_prefix" to Setting.Text(128),
)
