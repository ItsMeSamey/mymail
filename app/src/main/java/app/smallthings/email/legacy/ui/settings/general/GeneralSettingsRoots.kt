package app.smallthings.email.legacy.ui.settings.general

import androidx.annotation.XmlRes
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R

internal enum class GeneralSettingsSection(val key: String, @XmlRes val preferences: Int) {
    Display("display_preferences", R.xml.general_settings_display),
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

/** Keep current/restored links to the two retired sections pointed at their surviving controls. */
internal fun canonicalGeneralSettingsRoot(rootKey: String?): String? = when (rootKey) {
    "notification_preferences", "privacy_preferences" -> GeneralSettingsSection.Interactions.key
    else -> rootKey
}
