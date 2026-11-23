package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.Settings.StringSetting

internal class StringEnumSetting(
    defaultValue: String,
    private val values: Set<String>,
) : StringSetting(defaultValue) {
    override fun fromString(value: String?): String {
        return value?.takeIf { it in values } ?: defaultValue
    }
}
