package app.smallthings.email.core.preference.display.miscSettings

import app.smallthings.email.core.preference.PreferenceManager

enum class DisplayMiscSettingKey(val value: String) {

    ShowRecentChanges("showRecentChanges"),
    ShouldShowSetupArchiveFolderDialog("shouldShowSetupArchiveFolderDialog"),
}

interface DisplayMiscSettingsPreferenceManager : PreferenceManager<DisplayMiscSettings>
