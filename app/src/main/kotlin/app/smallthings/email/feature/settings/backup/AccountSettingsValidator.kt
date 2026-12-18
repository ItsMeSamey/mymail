package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException

internal class AccountSettingsValidator {
    private val identitySettingsValidator = IdentitySettingsValidator()
    private val folderSettingsValidator = FolderSettingsValidator()
    private val serverSettingsValidator = ServerSettingsValidator()

    fun validate(contentVersion: Int, account: SettingsFile.Account): ValidatedSettings.Account {
        val validatedSettings = AccountSettingsDescriptions.validate(contentVersion, account.settings.orEmpty(), true)

        val last = Settings.Replay()
        fun server(value: SettingsFile.Server?, role: String) = serverSettingsValidator.validate(
            contentVersion, value ?: throw InvalidSettingValueException("Missing $role server settings"), last,
        )
        val incoming = server(account.incoming, "incoming")
        val outgoing = server(account.outgoing, "outgoing")
        val identities = account.identities
        if (identities.isNullOrEmpty()) {
            throw InvalidSettingValueException("Missing identities, there should be at least one.")
        }
        return ValidatedSettings.Account(
            uuid = account.uuid,
            name = account.name,
            incoming = incoming,
            outgoing = outgoing,
            settings = validatedSettings,
            identities = identities.map { identitySettingsValidator.validate(contentVersion, it, last) },
            folders = account.folders.orEmpty().map { folderSettingsValidator.validate(contentVersion, it, last) },
            avatarImage = account.avatarImage,
        )
    }
}
