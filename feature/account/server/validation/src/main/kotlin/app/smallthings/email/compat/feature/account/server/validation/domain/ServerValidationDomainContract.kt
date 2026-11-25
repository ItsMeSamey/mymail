package app.smallthings.email.compat.feature.account.server.validation.domain

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult

interface ServerValidationDomainContract {

    interface UseCase {

        fun interface ValidateServerSettings {
            suspend fun execute(settings: ServerSettings): ServerSettingsValidationResult

            suspend fun execute(
                settings: ServerSettings,
                authStateStorage: AuthStateStorage?,
            ): ServerSettingsValidationResult = execute(settings)
        }
    }
}
