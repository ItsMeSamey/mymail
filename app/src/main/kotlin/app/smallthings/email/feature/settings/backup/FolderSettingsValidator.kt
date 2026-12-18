package app.smallthings.email.legacy.preferences

internal class FolderSettingsValidator {
    fun validate(contentVersion: Int, folder: SettingsFile.Folder, last: Settings.Replay? = null): ValidatedSettings.Folder {
        val settings = folder.settings!!
        val folderName = folder.name!!

        val validatedSettings = Settings.validate(contentVersion, FolderSettingsDescriptions.SETTINGS, settings, true, last)

        return ValidatedSettings.Folder(
            name = folderName,
            settings = validatedSettings,
        )
    }
}
