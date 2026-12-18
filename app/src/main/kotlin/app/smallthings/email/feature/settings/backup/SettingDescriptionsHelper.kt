package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.Settings.SettingsDescription
import java.util.TreeMap

internal typealias SettingDescriptionVersions = TreeMap<Int, SettingsDescription<*>?>
internal typealias SettingsDescriptions = Map<String, SettingDescriptionVersions>

internal fun versions(vararg pairs: Pair<Int, SettingsDescription<*>?>): SettingDescriptionVersions {
    return pairs.toMap(TreeMap<Int, SettingsDescription<*>?>())
}
