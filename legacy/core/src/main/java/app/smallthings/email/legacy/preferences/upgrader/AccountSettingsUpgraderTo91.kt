package app.smallthings.email.legacy.preferences.upgrader

import app.smallthings.email.legacy.preferences.SettingsUpgrader

/**
 * Rewrite `sendClientId` to `sendClientInfo`
 */
class AccountSettingsUpgraderTo91 : SettingsUpgrader {
    override fun upgrade(settings: MutableMap<String, Any?>) {
        settings["sendClientInfo"] = settings["sendClientId"]
    }
}
