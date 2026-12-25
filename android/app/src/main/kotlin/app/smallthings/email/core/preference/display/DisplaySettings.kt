package app.smallthings.email.core.preference.display

import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettings
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings

data class DisplaySettings(
    val coreSettings: DisplayCoreSettings = DisplayCoreSettings(),
    val inboxSettings: DisplayInboxSettings = DisplayInboxSettings(),
    val visualSettings: DisplayVisualSettings = DisplayVisualSettings(),
    val miscSettings: DisplayMiscSettings = DisplayMiscSettings(),
)

interface DisplaySettingsPreferenceManager : PreferenceManager<DisplaySettings>
