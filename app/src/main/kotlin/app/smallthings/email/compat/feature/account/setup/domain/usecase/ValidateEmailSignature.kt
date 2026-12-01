package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.domain.DomainContract
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateEmailSignature.ValidateEmailSignatureError.BlankEmailSignature
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

// TODO check signature for input validity
internal class ValidateEmailSignature : DomainContract.UseCase.ValidateEmailSignature {

    override fun execute(emailSignature: String): ValidationOutcome {
        return when {
            emailSignature.isEmpty() -> ValidationSuccess
            emailSignature.isBlank() -> Outcome.Failure(error = BlankEmailSignature)
            else -> ValidationSuccess
        }
    }

    sealed interface ValidateEmailSignatureError : ValidationError {
        data object BlankEmailSignature : ValidateEmailSignatureError
    }
}
