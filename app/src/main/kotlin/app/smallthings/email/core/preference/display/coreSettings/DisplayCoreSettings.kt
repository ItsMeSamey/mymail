package app.smallthings.email.core.preference.display.coreSettings

import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.SubTheme

const val DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE = ""
const val DISPLAY_SETTINGS_DEFAULT_FIXED_MESSAGE_VIEW_THEME = true
val DISPLAY_SETTINGS_DEFAULT_APP_THEME = AppTheme.FOLLOW_SYSTEM
val DISPLAY_SETTINGS_DEFAULT_MESSAGE_COMPOSE_THEME = SubTheme.USE_GLOBAL
val DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_THEME = SubTheme.USE_GLOBAL

// Historical storage and backup fields, not configurable display state.
internal inline fun writeFixedDisplayCoreValues(put: (String, String) -> Unit) {
    put(DisplayCoreSettingKey.AppLanguage.value, DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE)
    put(DisplayCoreSettingKey.FixedMessageViewTheme.value, DISPLAY_SETTINGS_DEFAULT_FIXED_MESSAGE_VIEW_THEME.toString())
    put(DisplayCoreSettingKey.MessageViewTheme.value, DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_THEME.name)
    put(DisplayCoreSettingKey.MessageComposeTheme.value, DISPLAY_SETTINGS_DEFAULT_MESSAGE_COMPOSE_THEME.name)
}

data class DisplayCoreSettings(val appTheme: AppTheme = DISPLAY_SETTINGS_DEFAULT_APP_THEME)
