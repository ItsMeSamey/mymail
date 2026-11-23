package app.smallthings.email.legacy.preferences.upgrader

import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.AUTHENTICATION_TYPE
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.PASSWORD
import app.smallthings.email.legacy.preferences.ServerSettingsDescriptions.USERNAME
import app.smallthings.email.legacy.preferences.SettingsUpgrader

/**
 * Updates server settings to use an authentication type value of "NONE" when appropriate.
 */
class ServerSettingsUpgraderTo95 : SettingsUpgrader {
    override fun upgrade(settings: MutableMap<String, Any?>) {
        val username = settings[USERNAME] as? String

        if (username.isNullOrEmpty()) {
            settings[AUTHENTICATION_TYPE] = "NONE"
            settings[USERNAME] = ""
            settings[PASSWORD] = null
        }
    }
}
