package app.smallthings.email.legacy.preferences

internal class GeneralSettingsValidator {
    fun validate(contentVersion: Int, settings: SettingsMap): InternalSettingsMap {
        return GeneralSettingsDescriptions.validate(contentVersion, settings)
    }
}
