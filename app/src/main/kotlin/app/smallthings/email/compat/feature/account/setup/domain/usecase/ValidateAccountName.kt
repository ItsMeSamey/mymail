package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.domain.DomainContract
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

internal class ValidateAccountName : DomainContract.UseCase.ValidateAccountName {
    override fun execute(accountName: String): ValidationOutcome {
        return when {
            accountName.isEmpty() -> ValidationSuccess
            accountName.isBlank() -> Outcome.Failure(ValidateAccountNameError.BlankAccountName)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateAccountNameError : ValidationError {
        data object BlankAccountName : ValidateAccountNameError
    }
}
