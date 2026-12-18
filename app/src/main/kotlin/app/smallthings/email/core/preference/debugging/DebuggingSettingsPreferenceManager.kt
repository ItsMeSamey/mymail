package app.smallthings.email.core.preference.debugging

import app.smallthings.email.core.preference.PreferenceManager

enum class DebugSettingKey(val value: String) {

    EnableDebugLogging("enableDebugLogging"),
    EnableSyncDebugLogging("enableSyncDebugLogging"),
    EnableSensitiveLogging("enableSensitiveLogging"),
}

interface DebuggingSettingsPreferenceManager : PreferenceManager<DebuggingSettings>
