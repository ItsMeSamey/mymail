package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.android.account.concreteClientIdentityExtras
import app.smallthings.email.core.preference.clientid.ClientIdPreference

/** Immutable defaults from the same backup, independent of mutable application settings. */
internal data class ImportedAccountPrivacy(
    val hideUserAgent: Boolean,
    val hideTimeZone: Boolean,
    val clientIdPresetKey: String,
) {
    fun apply(account: ValidatedSettings.Account, rawSettings: SettingsMap?): ValidatedSettings.Account {
        val raw = rawSettings.orEmpty()
        return account.copy(
            settings = account.settings + mapOf(
                "hideUserAgent" to if ("hideUserAgent" in raw) validatedBoolean(raw["hideUserAgent"]) else hideUserAgent,
                "hideTimeZone" to if ("hideTimeZone" in raw) validatedBoolean(raw["hideTimeZone"]) else hideTimeZone,
            ),
            incoming = account.incoming.copy(
                extras = concreteClientIdentityExtras(account.incoming.extras, clientIdPresetKey),
            ),
        )
    }

    companion object {
        fun fromGlobalSettings(settings: SettingsMap?): ImportedAccountPrivacy {
            val source = settings.orEmpty()
            return ImportedAccountPrivacy(
                hideUserAgent = validatedBoolean(source["hideUserAgent"]),
                hideTimeZone = validatedBoolean(source["hideTimeZone"]),
                clientIdPresetKey = source["client_id_preset_key"] ?: ClientIdPreference.EMAIL_MOBILE_KEY,
            )
        }

        private fun validatedBoolean(value: String?): Boolean {
            if (value == null) return false
            return try {
                Settings.BooleanSetting(false).fromString(value)
            } catch (_: Settings.InvalidSettingValueException) {
                // Match the existing Boolean import validator's default for invalid values.
                false
            }
        }
    }
}
