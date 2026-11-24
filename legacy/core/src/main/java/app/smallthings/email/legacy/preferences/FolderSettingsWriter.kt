package app.smallthings.email.legacy.preferences

import app.smallthings.email.feature.account.AccountId

internal object FolderSettingsWriter {
    fun pendingSettings(accountId: AccountId, folders: List<ValidatedSettings.Folder>): Map<String, String?> =
        buildMap {
            for (folder in folders) {
                val prefix = "$accountId.${folder.name}."
                for ((key, value) in FolderSettingsDescriptions.convert(folder.settings)) {
                    put(prefix + key, value)
                }
            }
        }
}
