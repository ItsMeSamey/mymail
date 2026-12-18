package app.smallthings.email.legacy.ui.settings.general

import androidx.annotation.XmlRes
import app.smallthings.email.core.preference.LiveSettings
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R

internal enum class GeneralSettingsSection(@XmlRes val preferences: Int) {
    MessageList(R.xml.general_settings_message_list),
    Fonts(R.xml.general_settings_fonts),
    Interactions(R.xml.general_settings_interactions),
    Storage(R.xml.general_settings_storage),
    Debugging(
        if (BuildConfig.FEATURE_DEBUG) R.xml.general_settings_debugging else R.xml.empty_preferences,
    ),
    ;

    val key get() = LiveSettings.sections[ordinal]

    companion object {
        fun fromKey(key: String?): GeneralSettingsSection? = entries.firstOrNull { it.key == key }
    }
}

/** Keep saved settings routes valid after their sections move. */
internal fun canonicalGeneralSettingsRoot(rootKey: String?, target: String? = null): String? =
    rootKey?.let { LiveSettings.resolve(it, target) }
