package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerSettingsDomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class ValidatePassword : UseCase.ValidatePassword {

    // TODO change behavior to allow empty password when no password is required based on auth type
    override fun execute(password: String): ValidationOutcome {
        return when {
            '\r' in password || '\n' in password -> Outcome.Failure(ValidatePasswordError.ContainsLineBreak)
            password.isBlank() -> Outcome.Failure(ValidatePasswordError.EmptyPassword)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidatePasswordError : ValidationError {
        data object EmptyPassword : ValidatePasswordError
        data object ContainsLineBreak : ValidatePasswordError
    }
}
