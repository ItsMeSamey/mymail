package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.Settings.InvalidSettingValueException
import app.smallthings.email.legacy.preferences.Settings.StringSetting

internal class NoDefaultStringEnumSetting(
    private val values: Set<String>,
) : StringSetting(null) {
    override fun fromString(value: String?): String {
        return value?.takeIf { it in values } ?: throw InvalidSettingValueException("Unsupported value: $value")
    }
}
