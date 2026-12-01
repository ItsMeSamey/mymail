package app.smallthings.email.compat.feature.account.server.settings.domain.usecase

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerSettingsDomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

internal class ValidateUsername : UseCase.ValidateUsername {

    override fun execute(username: String): ValidationOutcome {
        return when {
            username.isBlank() -> Outcome.Failure(ValidateUsernameError.EmptyUsername)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateUsernameError : ValidationError {
        data object EmptyUsername : ValidateUsernameError
    }
}
