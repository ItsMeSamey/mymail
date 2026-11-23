package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.domain.DomainContract
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

internal class ValidateDisplayName : DomainContract.UseCase.ValidateDisplayName {

    override fun execute(displayName: String): ValidationOutcome {
        return when {
            displayName.isBlank() -> Outcome.Failure(ValidateDisplayNameError.EmptyDisplayName)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateDisplayNameError : ValidationError {
        data object EmptyDisplayName : ValidateDisplayNameError
    }
}
