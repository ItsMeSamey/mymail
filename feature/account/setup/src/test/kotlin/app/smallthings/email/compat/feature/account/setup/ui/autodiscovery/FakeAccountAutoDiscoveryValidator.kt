package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.ValidationSuccess

class FakeAccountAutoDiscoveryValidator(
    private val emailAddressAnswer: ValidationOutcome = ValidationSuccess,
    private val passwordAnswer: ValidationOutcome = ValidationSuccess,
    private val configurationApprovalAnswer: ValidationOutcome = ValidationSuccess,
) : AccountAutoDiscoveryContract.Validator {
    override fun validateEmailAddress(emailAddress: String): ValidationOutcome = emailAddressAnswer
    override fun validatePassword(password: String): ValidationOutcome = passwordAnswer
    override fun validateConfigurationApproval(
        isApproved: Boolean?,
        isAutoDiscoveryTrusted: Boolean?,
    ): ValidationOutcome = configurationApprovalAnswer
}
