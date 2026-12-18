package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException

internal class IdentitySettingsValidator {
    fun validate(contentVersion: Int, identity: SettingsFile.Identity, last: Settings.Replay? = null): ValidatedSettings.Identity {
        val email = identity.email
        if (email == null || !MailboxNative.isValidAddressOnly(email)) {
            throw InvalidSettingValueException("Invalid email address: " + email)
        }

        val settings = identity.settings.orEmpty()
        val validatedSettings = Settings.validate(
            contentVersion, IdentitySettingsDescriptions.SETTINGS, settings, true, last,
        )

        return ValidatedSettings.Identity(
            name = identity.name.orEmpty(),
            email = email,
            description = identity.description,
            settings = validatedSettings,
        )
    }
}
