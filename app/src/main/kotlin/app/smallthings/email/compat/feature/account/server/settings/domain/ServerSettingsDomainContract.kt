package app.smallthings.email.compat.feature.account.server.settings.domain

import app.smallthings.email.core.validation.ValidationOutcome

interface ServerSettingsDomainContract {

    interface UseCase {

        fun interface ValidatePassword {
            fun execute(password: String): ValidationOutcome
        }
    }
}
