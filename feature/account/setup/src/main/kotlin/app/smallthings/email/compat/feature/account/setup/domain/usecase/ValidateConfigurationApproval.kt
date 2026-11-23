package app.smallthings.email.compat.feature.account.setup.domain.usecase

import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class ValidateConfigurationApproval : UseCase.ValidateConfigurationApproval {
    override fun execute(isApproved: Boolean?, isAutoDiscoveryTrusted: Boolean?): ValidationOutcome {
        return if (isApproved == null && isAutoDiscoveryTrusted == null) {
            ValidationSuccess
        } else if (isAutoDiscoveryTrusted == true) {
            ValidationSuccess
        } else if (isApproved == true) {
            ValidationSuccess
        } else {
            Outcome.Failure(ValidateConfigurationApprovalError.ApprovalRequired)
        }
    }

    sealed interface ValidateConfigurationApprovalError : ValidationError {
        data object ApprovalRequired : ValidateConfigurationApprovalError
    }
}
