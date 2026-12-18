package app.smallthings.email.compat.feature.account.setup.ui.options.display

import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateAccountName
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateDisplayName
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateEmailSignature
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract.Validator
import app.smallthings.email.core.validation.ValidationOutcome

internal class DisplayOptionsValidator(
    private val accountNameValidator: ValidateAccountName = ValidateAccountName(),
    private val displayNameValidator: ValidateDisplayName = ValidateDisplayName(),
    private val emailSignatureValidator: ValidateEmailSignature = ValidateEmailSignature(),
) : Validator {
    override fun validateAccountName(accountName: String): ValidationOutcome {
        return accountNameValidator.execute(accountName)
    }

    override fun validateDisplayName(displayName: String): ValidationOutcome {
        return displayNameValidator.execute(displayName)
    }

    override fun validateEmailSignature(emailSignature: String): ValidationOutcome {
        return emailSignatureValidator.execute(emailSignature)
    }
}
