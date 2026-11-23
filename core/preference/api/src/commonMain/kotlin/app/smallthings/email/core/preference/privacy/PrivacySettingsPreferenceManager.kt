package app.smallthings.email.core.preference.privacy

import app.smallthings.email.core.preference.PreferenceManager

enum class PrivacySettingKey(val value: String) {

    HideTimeZone("hideTimeZone"),
    HideUserAgent("hideUserAgent"),
    IncognitoKeyboard("incognitoKeyboard"),
}

interface PrivacySettingsPreferenceManager : PreferenceManager<PrivacySettings>
