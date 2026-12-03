package app.smallthings.email.legacy.ui.settings.general

import androidx.annotation.XmlRes
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R

internal enum class GeneralSettingsSection(val key: String, @XmlRes val preferences: Int) {
    MessageList("messagelist_preferences", R.xml.general_settings_message_list),
    Fonts("font_size", R.xml.general_settings_fonts),
    Interactions("interaction_preferences", R.xml.general_settings_interactions),
    Storage("storage_preferences", R.xml.general_settings_storage),
    Debugging(
        "debug_preferences",
        if (BuildConfig.FEATURE_DEBUG) R.xml.general_settings_debugging else R.xml.empty_preferences,
    ),
    ;

    companion object {
        fun fromKey(key: String?): GeneralSettingsSection? = entries.firstOrNull { it.key == key }
    }
}

/** Keep saved settings routes valid after their sections move. */
internal fun canonicalGeneralSettingsRoot(rootKey: String?): String? = when (rootKey) {
    "display_preferences" -> GeneralSettingsSection.MessageList.key
    "notification_preferences", "privacy_preferences" -> GeneralSettingsSection.Interactions.key
    else -> rootKey
}
