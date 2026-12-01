package app.smallthings.email.legacy.mail.server

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

/**
 * Validate [ServerSettings] by trying to connect to the server and log in.
 */
fun interface ServerSettingsValidator {
    fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult
}
